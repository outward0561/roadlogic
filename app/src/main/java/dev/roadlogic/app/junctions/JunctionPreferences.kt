package dev.roadlogic.app.junctions

import dev.roadlogic.app.routing.RoutePlan

data class JunctionSettings(val enabled: Boolean = true, val preferRoundabouts: Boolean = true, val extraMinutes: Int = 5)
data class JunctionAnalysis(val signals: Int, val roundabouts: Int, val uncertain: Int = 0)

object JunctionSelector {
    fun rank(routes: List<RoutePlan>, analyses: Map<String, JunctionAnalysis>, settings: JunctionSettings): List<RoutePlan> {
        if (!settings.enabled || routes.any { it.id !in analyses }) return routes
        val valid = routes.filter { it.durationSeconds.isFinite() && it.durationSeconds > 0 && !it.hasConfirmedClosure }
        val baseline = valid.minByOrNull { it.durationSeconds } ?: return routes
        val eligible = valid.filter { it.durationSeconds - baseline.durationSeconds <= settings.extraMinutes.coerceIn(0,15) * 60 }
        fun score(route: RoutePlan): Double {
            val counts = analyses.getValue(route.id)
            return route.durationSeconds + counts.signals * 15.0 - if (settings.preferRoundabouts) counts.roundabouts.coerceAtMost(6) * 5.0 else 0.0
        }
        val best = eligible.minWithOrNull(compareBy<RoutePlan> { score(it) }.thenBy { it.durationSeconds }) ?: baseline
        val chosen = if (score(baseline) - score(best) >= 5.0) best else baseline
        return (listOf(chosen) + eligible.filter { it.id != chosen.id }).map {
            val counts = analyses.getValue(it.id)
            it.copy(selectionReason = "Estimated ${counts.signals} signal junctions, ${counts.roundabouts} unsignalised roundabouts; standard ${baseline.durationSeconds.toInt()/60} min, extra ${(it.durationSeconds-baseline.durationSeconds).toInt()} sec. Partial OSM coverage; ${counts.uncertain} uncertain features excluded.")
        }
    }
}
