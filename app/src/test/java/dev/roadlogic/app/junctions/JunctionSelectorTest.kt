package dev.roadlogic.app.junctions

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RoutingPreferences
import org.junit.Assert.*
import org.junit.Test

class JunctionSelectorTest {
    private fun route(id: String, time: Double, offset: Double = 0.0) = RoutePlan(
        id, listOf(Coordinates(52.0, 0.0), Coordinates(52.005, offset), Coordinates(52.01, 0.0)),
        emptyList(), 1000.0, time,
    )

    @Test fun enforcesHardDetourAndKeepsRealEta() {
        val routes = listOf(route("base", 1200.0), route("better", 1260.0, 0.001), route("tooSlow", 1560.0, 0.002))
        val counts = mapOf("base" to JunctionAnalysis(12, 0), "better" to JunctionAnalysis(2, 0), "tooSlow" to JunctionAnalysis(0, 0))
        val ranked = JunctionSelector.rank(routes, counts, JunctionSettings())
        assertEquals(listOf("better", "base"), ranked.map { it.id })
        assertEquals(1260.0, ranked.first().durationSeconds, 0.0)
    }

    @Test fun offAndMissingDataKeepOriginalRoutes() {
        val routes = listOf(route("base", 1200.0), route("other", 1300.0, 0.001))
        assertEquals(routes, JunctionSelector.rank(routes, emptyMap(), JunctionSettings()))
        assertEquals(routes, JunctionSelector.rank(routes, emptyMap(), JunctionSettings(enabled = false)))
    }

    @Test fun fourMinuteDetourDoesNotBeat135SecondPenaltySaving() {
        val routes = listOf(route("base", 1200.0), route("other", 1440.0, 0.001))
        val counts = mapOf("base" to JunctionAnalysis(12, 0), "other" to JunctionAnalysis(3, 0))
        assertEquals("base", JunctionSelector.rank(routes, counts, JunctionSettings()).first().id)
    }

    @Test fun uncertaintyDoesNotCancelComparisonOrGiveAlternativeFreePass() {
        val routes = listOf(route("base", 1200.0), route("other", 1260.0, 0.001))
        val counts = mapOf("base" to JunctionAnalysis(12, 0, 3), "other" to JunctionAnalysis(2, 0, 1))
        assertEquals("other", JunctionSelector.rank(routes, counts, JunctionSettings()).first().id)
        val ambiguous = counts + ("other" to JunctionAnalysis(2, 0, 6))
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
}
