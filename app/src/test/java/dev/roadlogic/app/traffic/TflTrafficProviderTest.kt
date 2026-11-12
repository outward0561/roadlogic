package dev.roadlogic.app.traffic

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RouteManeuver
import dev.roadlogic.app.routing.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TflTrafficProviderTest {
    private val provider = TflTrafficProvider()
    private val now = Instant.parse("2026-11-11T12:00:00Z").toEpochMilli()

    @Test fun parsesActiveClosureWithSourceFreshnessAndPolygonGeometry() {
        val records = provider.parseIncidents(activeClosureJson, setOf("A1"), now)

        assertEquals(1, records.size)
        val closure = records.single()
        assertEquals("TIMS-test-1", closure.id)
        assertEquals(setOf("A1"), closure.roadIds)
        assertEquals(TrafficDataConfidence.HIGH, closure.confidence)
        assertTrue(closure.hasClosure)
        assertTrue(closure.geometryIsArea)
        assertEquals("Open Government Licence v3.0", closure.licence)
        assertEquals("Northbound", closure.direction)
    }

    @Test fun dropsExpiredAndNonActiveRecords() {
        val expired = activeClosureJson
            .replace("2026-11-12T13:00:00Z", "2026-11-11T11:00:00Z")
            .replace("TIMS-test-1", "TIMS-expired")
        val cleared = activeClosureJson.replace("TIMS-test-1", "TIMS-cleared").replace("\"status\":\"Active\"", "\"status\":\"Cleared\"")
        val json = "[${expired.removePrefix("[").removeSuffix("]")},${cleared.removePrefix("[").removeSuffix("]")}]"

        val records = provider.parseIncidents(json, setOf("A1"), now)

        assertTrue(records.isEmpty())
    }

    @Test fun treatsFutureUpdateTimeAsLowConfidence() {
        val json = activeClosureJson.replace("2026-11-11T11:55:00Z", "2030-11-11T11:55:00Z")

        val record = provider.parseIncidents(json, setOf("A1"), now).single()

        assertEquals(TrafficDataConfidence.LOW, record.confidence)
        assertTrue(record.expiresAtMillis <= now + 6 * 60 * 60 * 1_000L)
        assertFalse(RouteTrafficMatcher.match(route("route-a1", listOf(Coordinates(51.5, -0.005), Coordinates(51.5, 0.005)), "A1"), listOf(record)).single().confirmedClosure)
    }

    @Test fun matchesOnlyWhenRoadIdentifierAndGeometryBothAgree() {
        val closure = provider.parseIncidents(activeClosureJson, setOf("A1"), now).single()
        val route = route("route-a1", listOf(Coordinates(51.5, -0.005), Coordinates(51.5, 0.005)), "A1")
        val otherRoad = route.copy(maneuvers = listOf(RouteManeuver(2, "Continue", 0, 1_000.0, null, streetNames = listOf("A2"))))
        val farRoute = route.copy(points = listOf(Coordinates(52.0, 0.0), Coordinates(52.0, 0.01)))

        val match = RouteTrafficMatcher.match(route, listOf(closure)).single()

        assertTrue(match.confirmedClosure)
        assertEquals(TrafficDataConfidence.HIGH, match.confidence)
        assertTrue(RouteTrafficMatcher.match(otherRoad, listOf(closure)).isEmpty())
        assertTrue(RouteTrafficMatcher.match(farRoute, listOf(closure)).isEmpty())
    }

    @Test fun doesNotMatchRouteInsideAnAreaGeometryHole() {
        val polygonWithHole = activeClosureJson.replace(
            "\"coordinates\":[[[-0.001,51.499],[-0.001,51.501],[0.001,51.501],[0.001,51.499],[-0.001,51.499]]]},",
            "\"coordinates\":[[[-0.05,51.45],[-0.05,51.55],[0.05,51.55],[0.05,51.45],[-0.05,51.45]],[[-0.02,51.48],[-0.02,51.52],[0.02,51.52],[0.02,51.48],[-0.02,51.48]]]},",
        )
        val closure = provider.parseIncidents(polygonWithHole, setOf("A1"), now).single()
        val route = route("route-a1-hole", listOf(Coordinates(51.5, -0.005), Coordinates(51.5, 0.005)), "A1")

        assertTrue(RouteTrafficMatcher.match(route, listOf(closure)).isEmpty())
    }

    @Test fun extractsUkRoadNumbersWithoutMatchingEmbeddedWords() {
        assertEquals(setOf("A1", "A406", "M25", "B4100"), RoadIdentifierExtractor.fromNames(listOf("A1", "A406 North Circular", "M25", "B 4100", "Road 1A")))
        assertFalse(RoadIdentifierExtractor.fromNames(listOf("Station Road 12")).isNotEmpty())
    }

    private fun route(id: String, points: List<Coordinates>, roadName: String) = RoutePlan(
        id = id,
        points = points,
        maneuvers = listOf(RouteManeuver(2, "Continue", 0, 1_000.0, null, streetNames = listOf(roadName))),
        distanceMetres = 1_000.0,
        durationSeconds = 120.0,
    )

    private val activeClosureJson = """
        [{
          "id":"TIMS-test-1",
          "status":"Active",
          "category":"Works",
          "subCategory":"Road works",
          "severity":"Serious",
          "comments":"A1 lane closure test record",
          "currentUpdate":"Use an alternative route",
          "currentUpdateDateTime":"2026-11-11T11:55:00Z",
          "startDateTime":"2026-11-11T11:00:00Z",
          "endDateTime":"2026-11-12T13:00:00Z",
          "corridorIds":["a1"],
          "hasClosures":true,
          "location":"A1 test section",
          "point":"[-0.001,51.5]",
          "geometry":{"type":"Polygon","coordinates":[[[-0.001,51.499],[-0.001,51.501],[0.001,51.501],[0.001,51.499],[-0.001,51.499]]]},
          "streets":[{"name":"A1 test section","closure":"Closed","directions":"Northbound"}]
        }]
    """.trimIndent()
}
