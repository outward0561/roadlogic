package dev.roadlogic.app.zones

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadZoneMatcherTest {
    private val data = RoadZoneData.parse(
        """{"type":"FeatureCollection","features":[
            {"type":"Feature","properties":{"id":"city-caz","name":"Example Clean Air Zone","kind":"CLEAN_AIR","source":"City Council","licence":"OGL v3","updated_at":"2026-11-27"},"geometry":{"type":"Polygon","coordinates":[[[0,0],[2,0],[2,2],[0,2],[0,0]],[[0.8,0.8],[1.2,0.8],[1.2,1.2],[0.8,1.2],[0.8,0.8]]]}}
        ]}""".replace("\n+", "\n")
    )

    @Test fun warnsWhenRoutePassesThroughZoneAndRetainsSourceDetails() {
        val route = route(listOf(Coordinates(1.0, -1.0), Coordinates(1.0, 3.0)))

        val warnings = RoadZoneMatcher.warningsForRoute(route, data)

        assertEquals(1, warnings.size)
        assertEquals("city-caz", warnings.single().zoneId)
        assertEquals("Example Clean Air Zone", warnings.single().name)
        assertEquals("City Council", data.zones.single().source)
        assertEquals("OGL v3", data.zones.single().licence)
    }

    @Test fun routeStayingInsidePolygonHoleDoesNotWarn() {
        val route = route(listOf(Coordinates(1.0, 0.9), Coordinates(1.0, 1.1)))

        assertTrue(RoadZoneMatcher.warningsForRoute(route, data).isEmpty())
    }

    @Test fun touchingOnlyTheBoundaryDoesNotWarn() {
        val route = route(listOf(Coordinates(0.0, -1.0), Coordinates(0.0, 3.0)))

        assertTrue(RoadZoneMatcher.warningsForRoute(route, data).isEmpty())
    }

    @Test fun nearbyRouteOutsideBoundaryDoesNotWarn() {
        val route = route(listOf(Coordinates(3.0, 0.1), Coordinates(3.0, 1.9)))

        assertTrue(RoadZoneMatcher.warningsForRoute(route, data).isEmpty())
    }

    @Test fun parsesAndMatchesMultiPolygonZoneFeatures() {
        val multi = RoadZoneData.parse(
            """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"id":"islands","name":"Island Zone","kind":"LEZ"},"geometry":{"type":"MultiPolygon","coordinates":[[[[0,0],[1,0],[1,1],[0,1],[0,0]]],[[[3,0],[4,0],[4,1],[3,1],[3,0]]]]}}]}"""
        )

        val warnings = RoadZoneMatcher.warningsForRoute(route(listOf(Coordinates(0.5, 2.0), Coordinates(0.5, 5.0))), multi)

        assertEquals(listOf("islands"), warnings.map { it.zoneId })
    }

    private fun route(points: List<Coordinates>) = RoutePlan(
        id = "test",
        points = points,
        maneuvers = emptyList(),
        distanceMetres = 1_000.0,
        durationSeconds = 600.0,
    )
}
