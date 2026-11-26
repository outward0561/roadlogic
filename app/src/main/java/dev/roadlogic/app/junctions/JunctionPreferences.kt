package dev.roadlogic.app.junctions

import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RoutingPreferences
import kotlin.math.roundToInt

data class JunctionSettings(val enabled: Boolean = true, val preferRoundabouts: Boolean = true, val extraMinutes: Int = 5)
data class JunctionAnalysis(val signals: Int, val roundabouts: Int, val uncertain: Int = 0)

object JunctionSelector {
    fun eligibleRoutes(
        routes: List<RoutePlan>,
        settings: JunctionSettings,
        preferences: RoutingPreferences = RoutingPreferences(),
    ): List<RoutePlan> {
        val valid = routes.filter { it.durationSeconds.isFinite() && it.durationSeconds > 0 && !it.hasConfirmedClosure }
        val preferred = valid.filter {
            (!preferences.avoidTolls || !it.hasToll) && (!preferences.avoidFerries || !it.hasFerry)
        }.ifEmpty { valid }
        val fastest = preferred.minOfOrNull { it.durationSeconds } ?: return emptyList()
        return preferred.filter { it.durationSeconds - fastest <= settings.extraMinutes.coerceIn(0, 15) * 60 }
            .sortedBy { it.durationSeconds }
            .distinctBy { it.points }
    }

    fun rank(
        routes: List<RoutePlan>,
        analyses: Map<String, JunctionAnalysis>,
        settings: JunctionSettings,
        standard: List<RoutePlan> = routes,
        preferences: RoutingPreferences = RoutingPreferences(),
    ): List<RoutePlan> {
        if (!settings.enabled) return standard
        val eligible = eligibleRoutes(routes, settings, preferences)
        if (eligible.isEmpty() || eligible.any { it.id !in analyses }) return standard
        val fastest = eligible.first()
        val baseline = eligible.firstOrNull { it.points == standard.firstOrNull()?.points } ?: fastest

        fun junctionPenalty(route: RoutePlan, includeUncertain: Boolean): Double {
            val counts = analyses.getValue(route.id)
            val signals = counts.signals + if (includeUncertain) counts.uncertain else 0
            val roundaboutReward = if (settings.preferRoundabouts) counts.roundabouts.coerceAtMost(6) * 5.0 else 0.0
            return signals * 15.0 - roundaboutReward
        }

        val baselinePenalty = junctionPenalty(baseline, includeUncertain = false)
        val baselineScore = baseline.durationSeconds + baselinePenalty
        val chosen = eligible.filter { it.id != baseline.id }
            .map { route -> route to junctionPenalty(route, includeUncertain = true) }
            .filter { (_, penalty) -> penalty < baselinePenalty }
            .minWithOrNull(compareBy<Pair<RoutePlan, Double>> { (route, penalty) -> route.durationSeconds + penalty }
                .thenBy { it.first.durationSeconds })
            ?.takeIf { (route, penalty) -> baselineScore - (route.durationSeconds + penalty) >= 5.0 }
            ?.first ?: baseline
        return (listOf(chosen) + eligible.filter { it.id != chosen.id }).map { route ->
            val counts = analyses.getValue(route.id)
            val outcome = when {
                route.id == baseline.id && chosen.id != baseline.id -> "Standard route."
                route.id == chosen.id && chosen.id != baseline.id -> "Junction preference changed the recommendation."
                route.id == chosen.id -> "No eligible alternative improved the junction score."
                else -> "Alternative route."
            }
            val extra = (route.durationSeconds - fastest.durationSeconds).roundToInt()
            val uncertainty = if (counts.uncertain > 0) " ${counts.uncertain} possible signals could not be confirmed." else ""
            val roundabouts = if (settings.preferRoundabouts) " ${counts.roundabouts} mapped unsignalised roundabouts." else ""
            route.copy(selectionReason = "$outcome ${counts.signals} estimated signal junctions. " +
                "${extra / 60} min ${extra % 60} sec longer than the fastest eligible route.$roundabouts$uncertainty")
        }
    }
}
