package dev.roadlogic.app.junctions

import dev.roadlogic.app.Coordinates
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DftHistoricalTrafficTest {
    @Test fun countPointArchiveParsesCsvQuotesAndRoadReferences() {
        val bytes = ByteArrayOutputStream().also { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("count_points.csv"))
                zip.write("count_point_id,year,road_name,latitude,longitude\n100,2025,\"A45, Coventry Road\",52.4,-1.5\n".toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()

        val point = DftDataParser.countPoints(bytes).single()

        assertEquals(100L, point.id)
        assertEquals("A45, Coventry Road", point.roadName)
        assertEquals(setOf("A45"), DftCountPointMatcher.roadReferences(point.roadName))
    }

    @Test fun rawCountResponseParsesDirectionalHourlyObservations() {
        val json = """{"last_page":1,"data":[{"count_point_id":20,"direction_of_travel":"N","count_date":"2023-11-24","hour":8,"all_motor_vehicles":123}]}"""

        val row = DftDataParser.rawCounts(json).single()

        assertEquals(20L, row.countPointId)
        assertEquals("N", row.direction)
        assertEquals(8, row.hour)
        assertEquals(123.0, row.motorVehicles, 0.0)
    }

    @Test fun routeRoadMatchingRequiresSameRoadNumberAndNearbyGeometry() {
        val point = DftCountPoint(7, "A45", 52.40001, -1.50000, 2025)
        val exactRoad = TrafficRoadway(
            wayId = 10,
            ref = "A45",
            oneWay = false,
            coordinates = listOf(Coordinates(52.4, -1.51), Coordinates(52.4, -1.49)),
        )
        val otherRoad = exactRoad.copy(wayId = 11, ref = "A46")
        val farRoad = exactRoad.copy(wayId = 12, coordinates = listOf(Coordinates(52.5, -1.5), Coordinates(52.51, -1.5)))

        val matches = DftCountPointMatcher.match(listOf(exactRoad, otherRoad, farRoad), listOf(point))

        assertEquals(listOf(10L), matches.map { it.wayId })
        assertTrue(matches.single().distanceMetres < 5.0)
    }

    @Test fun estimatorUsesMatchingHourAndWeekdayAndMapsCompassToRoadDirection() {
        val friday = LocalDate.of(2023, 11, 24)
        val records = listOf(
            DftRawCount(1, "N", friday, 8, 100.0),
            DftRawCount(1, "S", friday, 8, 200.0),
            DftRawCount(1, "N", friday, 9, 500.0),
            DftRawCount(1, "E", friday, 8, 300.0),
        )
        val at = ZonedDateTime.of(2026, 11, 27, 8, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()

        val estimate = DftTrafficEstimator.estimate(records, bearingDegrees = 0.0, oneWay = false, atMillis = at)

        assertNotNull(estimate)
        assertEquals(100.0, estimate!!.forwardVehiclesPerHour, 0.0)
        assertEquals(200.0, estimate.backwardVehiclesPerHour, 0.0)
        assertEquals(TrafficVolumeKind.HISTORICAL, estimate.kind)
        assertTrue(estimate.completeDirections)
        assertTrue(estimate.source.contains("matching weekday/hour"))
    }

    @Test fun estimatorUsesWeekdayProxyButDoesNotApplyWeekdayCountsToWeekend() {
        val thursday = LocalDate.of(2023, 11, 23)
        val records = listOf(
            DftRawCount(1, "N", thursday, 8, 100.0),
            DftRawCount(1, "S", thursday, 8, 200.0),
        )
        val friday = ZonedDateTime.of(2026, 11, 27, 8, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()
        val saturday = ZonedDateTime.of(2026, 11, 28, 8, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()

        val proxy = DftTrafficEstimator.estimate(records, 0.0, false, friday)

        assertNotNull(proxy)
        assertTrue(proxy!!.source.contains("weekday proxy"))
        assertNull(DftTrafficEstimator.estimate(records, 0.0, false, saturday))
    }

    @Test fun estimatorRejectsOldOrIncompleteTwoWayRecords() {
        val at = ZonedDateTime.of(2026, 11, 27, 8, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()
        val stale = listOf(
            DftRawCount(1, "N", LocalDate.of(2020, 11, 27), 8, 100.0),
            DftRawCount(1, "S", LocalDate.of(2020, 11, 27), 8, 100.0),
        )
        val incomplete = listOf(DftRawCount(1, "N", LocalDate.of(2023, 11, 24), 8, 100.0))

        assertNull(DftTrafficEstimator.estimate(stale, 0.0, false, at))
        assertNull(DftTrafficEstimator.estimate(incomplete, 0.0, false, at))
        assertNotNull(DftTrafficEstimator.estimate(incomplete, 0.0, true, at))
    }

    @Test fun historicFreshnessUsesSurveyDateAndRequiresBothDirections() {
        val at = ZonedDateTime.of(2026, 11, 27, 8, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()
        val survey = ZonedDateTime.of(2023, 11, 24, 0, 0, 0, 0, ZoneId.of("Europe/London")).toInstant().toEpochMilli()
        val provider = CrossTrafficVolumeProvider { _, _ ->
            CrossTrafficVolume(400.0, 350.0, at, TrafficVolumeKind.HISTORICAL, "DfT", surveyedAtMillis = survey, sampleCount = 6)
        }

        val estimate = CrossTrafficWaitModel(provider, ZoneId.of("Europe/London"))
            .estimate(1, "primary", 2, at, 7.5, oneWay = false)

        assertTrue(estimate.hasMeasuredFlow)
        assertEquals("DfT", estimate.source)
        assertFalse(estimate.waitSeconds.isNaN())
    }
}
