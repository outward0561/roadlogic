package dev.roadlogic.app.junctions

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class OsmRouteQueryTest {
    @Test fun longRouteIsSplitIntoNarrowCorridorBoxesThatCoverItsGeometry() {
        val points = listOf(
            Coordinates(52.40, -1.96),
            Coordinates(52.40, -1.95),
            Coordinates(52.405, -1.945),
            Coordinates(52.41, -1.94),
            Coordinates(52.415, -1.935),
            Coordinates(52.42, -1.93),
        )

        val boxes = OsmRouteQuery.corridorBounds(listOf(route("one", points)))

        assertTrue("the path should use multiple local boxes", boxes.size >= 2)
        assertTrue(points.all { point -> boxes.any { it.contains(point) } })
        assertTrue(boxes.all { it.north - it.south < 0.04 && it.east - it.west < 0.04 })
    }

    @Test fun queryIncludesEveryCandidateCorridorAndLimitsCrossRoadsToThoseCorridors() {
        val first = route("first", listOf(Coordinates(52.40, -1.96), Coordinates(52.40, -1.94)))
        val second = route("second", listOf(Coordinates(52.42, -1.96), Coordinates(52.42, -1.94)))
        val boxes = OsmRouteQuery.corridorBounds(listOf(first, second))

        val query = OsmRouteQuery.buildQuery(boxes, includeCrossTraffic = true)

        assertTrue(boxes.all { query.contains("${it.overpassBox()}") })
        assertTrue(query.contains("node(w.busy)("))
        assertTrue(query.contains("way(bn.busy_nodes)[highway~"))
        assertTrue(query.contains("node(w.crossing_roads)("))
        assertTrue(query.contains("[out:json][timeout:25]"))
    }

    @Test fun shortBoxesAlongAnIntercityRouteDoNotGrowIntoOneLargeArea() {
        val start = Coordinates(52.48, -1.74)
        val end = Coordinates(51.50, -0.11)
        val boxes = OsmRouteQuery.corridorBounds(
            listOf(route("intercity", listOf(start, end))),
            chunkLengthMetres = 300.0, paddingMetres = 55.0, gridDegrees = 0.0001,
        )
        assertTrue(boxes.size > 100)
        assertTrue(boxes.all { it.north - it.south < 0.01 && it.east - it.west < 0.012 })
        for (step in 0..100) {
            val fraction = step / 100.0
            val point = Coordinates(
                start.latitude + (end.latitude - start.latitude) * fraction,
                start.longitude + (end.longitude - start.longitude) * fraction,
            )
            assertTrue("Missing coverage at $point", boxes.any { it.contains(point) })
        }
    }

    @Test fun signalOnlyQueryDoesNotLoadBusyRoadTopology() {
        val boxes = OsmRouteQuery.corridorBounds(
            listOf(route("one", listOf(Coordinates(52.40, -1.96), Coordinates(52.40, -1.95)))),
        )

        val query = OsmRouteQuery.buildQuery(boxes, includeCrossTraffic = false)

        assertTrue(query.contains("node[highway=traffic_signals]"))
        assertTrue(query.contains("way[junction=roundabout]"))
        assertFalse(query.contains(".busy"))
        assertFalse(query.contains("way(bn.busy_nodes)"))
        assertTrue(query.contains("way(bn.junctions)[highway~"))
        assertTrue(query.contains("way(bn.junctions)[highway~\"^(footway|pedestrian|cycleway|steps|path|bridleway)$\"]"))
        assertTrue(query.contains("node(w.approaches)("))
    }

    @Test fun longRouteQueryUsesPostAndRegionalServiceHasOneControlledFallback() {
        val route = route(
            "long",
            listOf(Coordinates(52.40, -1.96), Coordinates(52.40, -1.94), Coordinates(52.42, -1.94)),
        )
        val boxes = OsmRouteQuery.corridorBounds(listOf(route))
        val query = OsmRouteQuery.buildQuery(boxes, includeCrossTraffic = true)
        val request = OsmRouteQuery.buildRequest(
            "https://ovp.dresel.systems/api/interpreter",
            query,
            "RoadLogic test",
        )

        assertEquals("POST", request.method)
        assertNull(request.url.query)
        assertTrue(request.url.isHttps)
        assertEquals(
            listOf("https://ovp.dresel.systems/api/interpreter", "https://overpass-api.de/api/interpreter"),
            OsmRouteQuery.queryEndpoints("https://ovp.dresel.systems/api/interpreter", boxes),
        )
        assertEquals(
            listOf("https://custom.example/api/interpreter"),
            OsmRouteQuery.queryEndpoints("https://custom.example/api/interpreter", boxes),
        )
        assertTrue(OsmRouteQuery.mayTryFallback(IOException("timeout")))
        assertTrue(OsmRouteQuery.mayTryFallback(OsmSignalHttpClient.HttpFailure(503, null)))
        assertFalse(OsmRouteQuery.mayTryFallback(OsmSignalHttpClient.HttpFailure(429, null)))
        assertFalse(OsmRouteQuery.mayTryFallback(OsmSignalHttpClient.HttpFailure(400, null)))
    }

    @Test fun ordinaryFailuresUseOnlyShortRetrySpacing() {
        val now = 1_000_000L

        assertEquals(now + 5_000L, OsmRouteQuery.nextQueryAllowedAt(now))
        assertEquals(now + 5_000L, OsmRouteQuery.nextQueryAllowedAt(now, IOException("timeout")))
        assertEquals(now + 5_000L, OsmRouteQuery.nextQueryAllowedAt(now, OsmSignalHttpClient.HttpFailure(503, null)))
    }

    @Test fun rateLimitUsesRetryAfterAndUnspecifiedLimitHasConservativeBackoff() {
        val now = 1_000_000L

        assertEquals(
            now + 120_000L,
            OsmRouteQuery.nextQueryAllowedAt(now, OsmSignalHttpClient.HttpFailure(429, 120_000L)),
        )
        assertEquals(
            now + 60_000L,
            OsmRouteQuery.nextQueryAllowedAt(now, OsmSignalHttpClient.HttpFailure(429, null)),
        )
        assertEquals(
            now + 5_000L,
            OsmRouteQuery.nextQueryAllowedAt(now, OsmSignalHttpClient.HttpFailure(429, 1_000L)),
        )
    }

    @Test fun cooldownMessageCanReportRemainingSecondsWithoutRoundingDown() {
        assertEquals(3L, OsmRouteQuery.queryCooldownSeconds(12_001L, 10_000L))
        assertEquals(0L, OsmRouteQuery.queryCooldownSeconds(9_999L, 10_000L))
    }

    @Test fun slowQueryHasAlreadySatisfiedRequestSpacingWhenItReturns() {
        val started = 1_000_000L
        val nextAllowed = OsmRouteQuery.nextQueryAllowedAt(started)
        assertEquals(0L, OsmRouteQuery.queryCooldownSeconds(nextAllowed, started + 30_000L))
    }

    @Test fun adjacentStraightCorridorsMergeButSharpBendsStaySeparate() {
        val straight = listOf(
            OsmRouteQuery.Bounds(52.400, -1.960, 52.404, -1.940),
            OsmRouteQuery.Bounds(52.400, -1.942, 52.404, -1.922),
        )
        val bend = listOf(
            OsmRouteQuery.Bounds(52.400, -1.960, 52.404, -1.940),
            OsmRouteQuery.Bounds(52.402, -1.942, 52.422, -1.938),
        )

        assertEquals(1, OsmRouteQuery.compactAdjacentBounds(straight).size)
        assertEquals(2, OsmRouteQuery.compactAdjacentBounds(bend).size)
    }

    private fun route(id: String, points: List<Coordinates>) = RoutePlan(
        id = id,
        points = points,
        maneuvers = emptyList(),
        distanceMetres = 1_000.0,
        durationSeconds = 600.0,
    )
}
