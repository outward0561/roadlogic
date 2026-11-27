package dev.roadlogic.app.junctions

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RoutingPreferences
import org.junit.Assert.*
import org.junit.Test

class JunctionSelectorTest {
    private fun route(id: String, time: Double, offset: Double = 0.0) = RoutePlan(
        id, listOf(Coordinates(52.0, 0.0), Coordinates(52.005, offset), Coordinates(52.01, 0.0)),
        emptyList(), 1000.0, time, usesStockValhallaSpeeds = true,
    )

    private fun junctions(count: Int, roundabouts: Int = 0, uncertain: Int = 0) = JunctionAnalysis(
        List(count) { MappedSignal(SignalApproach(it.toLong(), 10, true), (it + 1.0) / (count + 1), 1) },
        roundabouts, uncertain,
    )

    @Test fun enforcesHardDetourAndKeepsRealEta() {
        val routes = listOf(route("base", 1200.0), route("better", 1260.0, 0.001), route("tooSlow", 1560.0, 0.002))
        val counts = mapOf("base" to junctions(12, 0), "better" to junctions(2, 0), "tooSlow" to junctions(0, 0))
        val ranked = JunctionSelector.rank(routes, counts, JunctionSettings())
        assertEquals(listOf("better", "base"), ranked.map { it.id })
        assertEquals(1260.0, ranked.first().durationSeconds, 0.0)
        assertEquals(1286.0, ranked.first().estimatedDurationSeconds, 0.0)
        assertEquals(30.0, ranked.first().signalDelay!!.expectedSeconds, 0.0)
    }

    @Test fun offAndMissingDataKeepOriginalRoutes() {
        val routes = listOf(route("base", 1200.0), route("other", 1300.0, 0.001))
        assertEquals(routes, JunctionSelector.rank(routes, emptyMap(), JunctionSettings()))
        assertEquals(routes, JunctionSelector.rank(routes, emptyMap(), JunctionSettings(enabled = false)))
    }

    @Test fun fourMinuteDetourDoesNotBeatSignalTimeSaving() {
        val routes = listOf(route("base", 1200.0), route("other", 1440.0, 0.001))
        val counts = mapOf("base" to junctions(12, 0), "other" to junctions(3, 0))
        assertEquals("base", JunctionSelector.rank(routes, counts, JunctionSettings()).first().id)
    }

    @Test fun uncertaintyDoesNotCancelComparisonOrGiveAlternativeFreePass() {
        val routes = listOf(route("base", 1200.0), route("other", 1260.0, 0.001))
        val counts = mapOf("base" to junctions(12, 0, 3), "other" to junctions(2, 0, 1))
        assertEquals("other", JunctionSelector.rank(routes, counts, JunctionSettings()).first().id)
        val ambiguous = counts + ("other" to junctions(2, 0, 6))
        assertEquals("base", JunctionSelector.rank(routes, ambiguous, JunctionSettings()).first().id)
    }

    @Test fun exactDuplicatesClosuresAndAvoidedTollsAreExcluded() {
        val standard = route("base", 1200.0)
        val candidates = listOf(
            standard, standard.copy(id = "same"), route("closed", 1250.0, 0.001).copy(hasConfirmedClosure = true),
            route("toll", 1260.0, 0.002).copy(hasToll = true), route("other", 1290.0, 0.003),
        )
        val eligible = JunctionSelector.eligibleRoutes(candidates, JunctionSettings(), RoutingPreferences(avoidTolls = true))
        assertEquals(listOf("base", "other"), eligible.map { it.id })
    }

    @Test fun fasterAdjustedRouteCanHaveMoreSignals() {
        val slow = route("slow", 200.0)
        val fast = route("fast", 160.0, 0.001)
        val counts = mapOf(slow.id to junctions(0), fast.id to junctions(2))
        assertEquals(fast.id, JunctionSelector.rank(listOf(slow, fast), counts, JunctionSettings()).first().id)
    }

    @Test fun groupCreditsValhallaPerNodeButAddsOnlyOneExpectedWait() {
        val route = route("only", 120.0)
        val analysis = JunctionAnalysis(listOf(MappedSignal(null, 0.5, 2)), 0)
        val ranked = JunctionSelector.rank(listOf(route), mapOf(route.id to analysis), JunctionSettings(defaultWaitSeconds = 20))
        assertEquals(1, ranked.single().signalDelay!!.junctionCount)
        assertEquals(20.0, ranked.single().signalDelay!!.expectedSeconds, 0.0)
        assertEquals(136.0, ranked.single().estimatedDurationSeconds, 0.0)
        val smallWait = JunctionSelector.rank(listOf(route), mapOf(route.id to analysis), JunctionSettings(defaultWaitSeconds = 2))
        assertEquals(120.0, smallWait.single().estimatedDurationSeconds, 0.0)
    }

    @Test fun unverifiedRouterHasSignalStatsButNoEtaSurcharge() {
        val route = route("only", 120.0).copy(usesStockValhallaSpeeds = false)
        val ranked = JunctionSelector.rank(listOf(route), mapOf(route.id to junctions(3)), JunctionSettings())
        assertEquals(45.0, ranked.single().signalDelay!!.expectedSeconds, 0.0)
        assertEquals(120.0, ranked.single().estimatedDurationSeconds, 0.0)
    }

    @Test fun capUsesOriginalTimeAndIncludesExactlyFiveMinutes() {
        val routes = listOf(route("a", 1000.0), route("b", 1300.0, 0.001), route("c", 1300.01, 0.002))
        val eligible = JunctionSelector.eligibleRoutes(routes, JunctionSettings(extraMinutes = 15))
        assertEquals(listOf("a", "b"), eligible.map { it.id })
    }

    @Test fun analysisPoolCanIncludeCrossTrafficDetourWithoutIncreasingSignalPreferenceLimit() {
        val routes = listOf(route("base", 1000.0), route("six-minute", 1360.0, 0.001))
        val analysisPool = JunctionSelector.routesForAnalysis(routes, maximumAdditionalMinutes = 11)
        assertEquals(listOf("base", "six-minute"), analysisPool.map { it.id })

        val signals = mapOf("base" to junctions(0), "six-minute" to junctions(0))
        val signalRanked = JunctionSelector.rank(analysisPool, signals, JunctionSettings(), standard = listOf(routes.first()))
        assertEquals(listOf("base"), signalRanked.map { it.id })
    }

    @Test fun learnedWaitUsesPredictedArrivalAtTheSignal() {
        val route = route("only", 120.0)
        val start = 1_000_000L
        val ranked = JunctionSelector.rank(
            listOf(route), mapOf(route.id to junctions(1)), JunctionSettings(learnWaits = true), departureMillis = start,
        ) { approach, arrival ->
            assertEquals(SignalApproach(0, 10, true), approach)
            assertEquals(start + 60_000, arrival)
            33.0
        }
        assertTrue(ranked.single().signalDelay!!.waits.single().learned)
        assertEquals(151.0, ranked.single().estimatedDurationSeconds, 0.0)
    }
}
