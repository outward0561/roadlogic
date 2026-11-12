package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteScorerTest {
    @Test fun balancedUsesTheSmallerOfTenPercentAndFiveMinutes() {
        val fastest = route("fast", 1_000.0, 1_000.0, RouteProfile.FASTEST, offset = 0.0).copy(
            maneuvers = List(5) { RouteManeuver(2, "Turn", 0, 0.0, null) },
        )
        val balancedWithinCap = route("balanced", 1_080.0, 1_050.0, RouteProfile.BALANCED, offset = 0.01)
        val outsideCap = route("outside", 1_101.0, 1_010.0, RouteProfile.BALANCED, offset = 0.02)

        val ranked = RouteScorer.rank(listOf(fastest, balancedWithinCap, outsideCap), RoutingPreferences())

        assertFalse(ranked.any { it.id == "outside" })
        assertEquals("balanced", ranked.first().id)
        assertEquals(1_080.0, ranked.first().cost!!.predictedTimeSeconds, 0.0)
        assertEquals(1_080.0, ranked.first().durationSeconds, 0.0)
    }

    @Test fun shortestRanksDistanceRatherThanTravelTime() {
        val fast = route("fast", 500.0, 2_000.0, RouteProfile.FASTEST, offset = 0.0)
        val short = route("short", 700.0, 1_000.0, RouteProfile.SHORTEST, offset = 0.01)

        val ranked = RouteScorer.rank(listOf(fast, short), RoutingPreferences(mode = RoutingMode.SHORTEST))

        assertEquals("short", ranked.first().id)
        assertEquals("metres", ranked.first().cost!!.selectionMetric)
    }

    @Test fun mainRoadModeCanSelectMajorRoadWithinAllowance() {
        val direct = route("direct", 1_000.0, 900.0, RouteProfile.FASTEST, offset = 0.0)
        val mainRoads = route("main", 1_080.0, 1_050.0, RouteProfile.MAIN_ROADS, offset = 0.01, highway = true)

        val ranked = RouteScorer.rank(listOf(direct, mainRoads), RoutingPreferences(mode = RoutingMode.MAIN_ROADS_PREFERRED))

        assertEquals("main", ranked.first().id)
        assertTrue(ranked.first().selectionReason.contains("major-road"))
    }

    @Test fun avoidPreferencesDropThoseRoutesWhenAValidAlternativeExists() {
        val toll = route("toll", 400.0, 800.0, RouteProfile.FASTEST, offset = 0.0, toll = true)
        val ordinary = route("ordinary", 700.0, 1_000.0, RouteProfile.BALANCED, offset = 0.01)

        val ranked = RouteScorer.rank(listOf(toll, ordinary), RoutingPreferences(mode = RoutingMode.FASTEST, avoidTolls = true))

        assertEquals(listOf("ordinary"), ranked.map { it.id })
    }

    @Test fun nearIdenticalCandidatesAreCollapsed() {
        val first = route("first", 400.0, 900.0, RouteProfile.FASTEST, offset = 0.0)
        val duplicate = first.copy(id = "duplicate", profile = RouteProfile.BALANCED, durationSeconds = 850.0)
        val different = route("different", 450.0, 950.0, RouteProfile.MAIN_ROADS, offset = 0.02)

        val ranked = RouteScorer.rank(listOf(first, duplicate, different), RoutingPreferences(mode = RoutingMode.FASTEST))

        assertEquals(2, ranked.size)
        assertFalse(ranked.any { it.id == "duplicate" })
    }

    @Test fun rerouteMustMeetTheConfiguredSaving() {
        assertFalse(ReroutePolicy.isUseful(900.0, 700.0, 4.0))
        assertTrue(ReroutePolicy.isUseful(900.0, 660.0, 4.0))
        assertFalse(ReroutePolicy.isUseful(Double.NaN, 600.0, 4.0))
    }

    @Test fun confirmedClosureIsExcludedWhenAClosureFreeCandidateExists() {
        val closed = route("closed", 500.0, 800.0, RouteProfile.FASTEST, offset = 0.0).copy(hasConfirmedClosure = true)
        val open = route("open", 700.0, 1_000.0, RouteProfile.BALANCED, offset = 0.02)

        val ranked = RouteScorer.rank(listOf(closed, open), RoutingPreferences(mode = RoutingMode.FASTEST))

        assertEquals(listOf("open"), ranked.map { it.id })
        assertEquals(700.0, ranked.single().cost!!.predictedTimeSeconds, 0.0)
    }

    @Test fun retainsAndFlagsRouteWhenEveryReturnedCandidateHasAClosure() {
        val closed = route("closed", 500.0, 800.0, RouteProfile.FASTEST, offset = 0.0).copy(hasConfirmedClosure = true)

        val ranked = RouteScorer.rank(listOf(closed), RoutingPreferences(mode = RoutingMode.FASTEST))

        assertEquals("closed", ranked.single().id)
        assertTrue(ranked.single().selectionReason.contains("no closure-free candidate"))
        assertEquals(500.0, ranked.single().cost!!.predictedTimeSeconds, 0.0)
    }

    private fun route(
        id: String,
        time: Double,
        distance: Double,
        profile: RouteProfile,
        offset: Double,
        highway: Boolean = false,
        toll: Boolean = false,
    ) = RoutePlan(
        id = id,
        points = listOf(Coordinates(0.0 + offset, 0.0), Coordinates(0.0 + offset, 0.01), Coordinates(0.01 + offset, 0.01)),
        maneuvers = emptyList(),
        distanceMetres = distance,
        durationSeconds = time,
        profile = profile,
        hasHighway = highway,
        hasToll = toll,
    )
}
