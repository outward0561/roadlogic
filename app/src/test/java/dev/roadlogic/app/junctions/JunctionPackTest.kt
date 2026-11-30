package dev.roadlogic.app.junctions

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JunctionPackTest {
    @Test fun routeCoverageChecksSegmentsBetweenVertices() {
        val pack = JunctionPackManifest.parse("""
            {
              "schemaVersion":1, "licence":"ODbL-1.0", "snapshot":"2026-11-27T20:00:00Z",
              "tiles":{"208_-8":{"bytes":4096,"sha256":"${"0".repeat(64)}"}},
              "coverage":{"type":"Polygon","coordinates":[
                [[-2,52],[-1,52],[-1,53],[-2,53],[-2,52]],
                [[-1.7,52.4],[-1.3,52.4],[-1.3,52.6],[-1.7,52.6],[-1.7,52.4]]
              ]}
            }
        """.trimIndent().reader())

        val first = Coordinates(52.5, -1.9)
        val second = Coordinates(52.5, -1.1)
        assertEquals("2026-11-27", pack.date)
        assertFalse(pack.covers(listOf(first, second))) // A straight segment crosses the uncovered hole.
        assertTrue(pack.covers(listOf(first, Coordinates(52.7, -1.9), Coordinates(52.7, -1.1), second)))
        assertFalse(pack.covers(listOf(first, Coordinates(52.5, -2.1))))
    }

    @Test fun emptyMappedAreaCanReportZeroWhileUnknownCoverageCannot() {
        val route = route("ordinary road", 52.5)
        assertTrue(OsmRouteJunctions(emptyMap(), emptyList(), completeMappedCoverage = true)
            .analyseCrossTraffic(route).dataAvailable)
        assertFalse(OsmRouteJunctions(emptyMap(), emptyList()).analyseCrossTraffic(route).dataAvailable)
    }

    @Test fun keepingManualSelectionAlsoKeepsTheRoutesOrder() {
        val first = route("first", 52.5)
        val second = route("second", 52.6)
        val improved = first.copy(selectionReason = "Checked")
        val displayed = listOf(first, second)
        val ranked = listOf(second, improved)

        assertEquals(ranked, reconcileRoutePreview(displayed, ranked, null))
        assertEquals(listOf(improved, second), reconcileRoutePreview(displayed, ranked, second.id))
        val result = reconcileRoutePreview(displayed, listOf(improved), second.id)
        assertEquals(second, result[1])
        assertNull(result[1].crossTraffic)
        val detour = route("detour", 52.7)
        assertEquals(listOf(improved, second, detour),
            reconcileRoutePreview(displayed, listOf(detour, improved), second.id))
        assertEquals(listOf(detour, improved),
            reconcileRoutePreview(displayed, listOf(detour, improved), second.id, onlyRanked = true))
        assertEquals(listOf(improved, detour),
            reconcileRoutePreview(displayed, listOf(detour, improved), first.id, onlyRanked = true))
    }

    @Test fun incompleteBaselineKeepsTheExistingRecommendationWithAReason() {
        val first = route("first", 52.5)
        val second = route("second", 52.6)
        val current = listOf(second, first)
        val unverified = mapOf("first" to CrossTrafficRouteAnalysis(emptyList(), dataAvailable = false))
        val ranked = CrossTrafficSelector.rank(listOf(first, second), unverified, CrossTrafficSettings(), current)
        assertEquals(listOf(second.id), ranked.map { it.id })
        assertTrue(ranked.first().selectionReason.contains("could not verify"))
    }

    private fun route(id: String, latitude: Double) = RoutePlan(
        id, listOf(Coordinates(latitude, -1.9), Coordinates(latitude, -1.8)),
        emptyList(), 7_000.0, 500.0,
    )
}
