package dev.roadlogic.app.junctions

import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RoutingPreferences
import kotlin.math.roundToInt

data class JunctionSettings(
    val enabled: Boolean = true,
    val preferRoundabouts: Boolean = true,
    val extraMinutes: Int = MAX_EXTRA_MINUTES,
    val defaultWaitSeconds: Int = DEFAULT_WAIT_SECONDS,
    val useStockValhallaSpeeds: Boolean = false,
    val learnWaits: Boolean = false,
    val avoidCrossTraffic: Boolean = true,
    val crossTrafficMaximumExtraMinutes: Int = CrossTrafficSettings.DEFAULT_MAX_EXTRA_MINUTES,
) {
    companion object {
        // E(wait) = P(red) × E(wait | red). Both inputs are modelling assumptions.
        const val AVERAGE_RED_WAIT_SECONDS = 27
        const val PROBABILITY_OF_RED = 5.0 / 9.0
        val DEFAULT_WAIT_SECONDS = (AVERAGE_RED_WAIT_SECONDS * PROBABILITY_OF_RED).roundToInt()
        const val MAX_WAIT_SECONDS = 90
        const val MAX_EXTRA_MINUTES = 5
    }
}

data class SignalApproach(val nodeId: Long, val wayId: Long, val forward: Boolean)
data class MappedSignal(val approach: SignalApproach?, val routeFraction: Double, val valhallaSignalNodes: Int)
data class JunctionAnalysis(val passages: List<MappedSignal>, val roundabouts: Int, val uncertain: Int = 0)

data class SignalWaitEstimate(
    val signal: MappedSignal,
    val expectedSeconds: Double,
    val extraSeconds: Double,
    val learned: Boolean,
)

data class RouteSignalDelay(
    val waits: List<SignalWaitEstimate>,
    val uncertainJunctions: Int,
) {
    val junctionCount get() = waits.size
    val expectedSeconds = waits.sumOf { it.expectedSeconds }
    val additionalSeconds = waits.sumOf { it.extraSeconds }

    fun additionalSecondsRemaining(routeFraction: Double): Double =
        waits.sumOf { if (it.signal.routeFraction > routeFraction) it.extraSeconds else 0.0 }
}

object JunctionSelector {
    // Verified in Valhalla 3.9.x's OSRMCarTurnDuration. Other transition costs remain in the ETA.
    private const val VALHALLA_SIGNAL_SECONDS = 2.0

    fun eligibleRoutes(
        routes: List<RoutePlan>,
        settings: JunctionSettings,
        preferences: RoutingPreferences = RoutingPreferences(),
    ): List<RoutePlan> = routesWithinTimeLimit(
        routes,
        settings.extraMinutes.coerceIn(0, JunctionSettings.MAX_EXTRA_MINUTES),
        preferences,
    )

    /** Candidate pool can include a second preference's allowance; ranking still applies its own cap. */
    fun routesForAnalysis(
        routes: List<RoutePlan>,
        maximumAdditionalMinutes: Int,
        preferences: RoutingPreferences = RoutingPreferences(),
    ): List<RoutePlan> = routesWithinTimeLimit(
        routes,
        maximumAdditionalMinutes.coerceIn(
            0,
            JunctionSettings.MAX_EXTRA_MINUTES + CrossTrafficSettings.MAX_EXTRA_MINUTES,
        ),
        preferences,
    )

    private fun routesWithinTimeLimit(
        routes: List<RoutePlan>,
        maximumAdditionalMinutes: Int,
        preferences: RoutingPreferences,
    ): List<RoutePlan> {
        val valid = routes.filter { it.realisticDurationSeconds.isFinite() && it.realisticDurationSeconds > 0 && !it.hasConfirmedClosure }
        val preferred = valid.filter {
            (!preferences.avoidTolls || !it.hasToll) && (!preferences.avoidFerries || !it.hasFerry)
        }.ifEmpty { valid }
        val fastest = preferred.minOfOrNull { it.realisticDurationSeconds } ?: return emptyList()
        return preferred.filter {
            it.realisticDurationSeconds - fastest <= maximumAdditionalMinutes * 60
        }.sortedBy { it.realisticDurationSeconds }.distinctBy { it.points }
    }

    fun rank(
        routes: List<RoutePlan>,
        analyses: Map<String, JunctionAnalysis>,
        settings: JunctionSettings,
        standard: List<RoutePlan> = routes,
        preferences: RoutingPreferences = RoutingPreferences(),
        departureMillis: Long = System.currentTimeMillis(),
        learnedWait: (SignalApproach, Long) -> Double? = { _, _ -> null },
    ): List<RoutePlan> {
        if (!settings.enabled) return standard
        val eligible = eligibleRoutes(routes, settings, preferences)
        if (eligible.isEmpty() || eligible.any { it.id !in analyses }) return standard
        val adjusted = annotateRoutes(eligible, analyses, settings, departureMillis, learnedWait) ?: return standard

        val ranked = adjusted.sortedWith(
            compareBy<RoutePlan> { it.estimatedDurationSeconds }
                .thenByDescending { if (settings.preferRoundabouts) analyses.getValue(it.id).roundabouts else 0 }
                .thenBy { it.realisticDurationSeconds },
        )
        val baseline = adjusted.firstOrNull { it.points == standard.firstOrNull()?.points } ?: adjusted.first()
        val usesModel = baseline.usesStockValhallaSpeeds
        val fallback = settings.defaultWaitSeconds.coerceIn(0, JunctionSettings.MAX_WAIT_SECONDS).toDouble()
        // Treat unmatched signals as potential waits when deciding to switch away from the standard route.
        val chosen = if (!usesModel) baseline else ranked.firstOrNull { candidate ->
            val extraUncertain = candidate.signalDelay!!.uncertainJunctions * fallback
            candidate.id == baseline.id ||
                candidate.estimatedDurationSeconds + extraUncertain < baseline.estimatedDurationSeconds ||
                (extraUncertain == 0.0 && candidate.estimatedDurationSeconds == baseline.estimatedDurationSeconds &&
                    settings.preferRoundabouts &&
                    analyses.getValue(candidate.id).roundabouts > analyses.getValue(baseline.id).roundabouts)
        } ?: baseline

        return (listOf(chosen) + ranked.filter { it.id != chosen.id }).map { route ->
            route.copy(selectionReason = when {
                !usesModel -> "Signal wait shown separately. This router supplies the journey time."
                eligible.size == 1 -> "No other route met your journey time and road preferences."
                route.id != chosen.id && route.id == baseline.id -> "Standard route."
                route.id != chosen.id -> "Alternative route."
                route.id != baseline.id -> "Recommended after comparing estimated journey times with signal delays."
                else -> "No alternative had a reliably lower estimate."
            })
        }
    }

    /** Attach signal-wait estimates without applying this preference's detour limit or ranking. */
    fun annotateRoutes(
        routes: List<RoutePlan>,
        analyses: Map<String, JunctionAnalysis>,
        settings: JunctionSettings,
        departureMillis: Long = System.currentTimeMillis(),
        learnedWait: (SignalApproach, Long) -> Double? = { _, _ -> null },
    ): List<RoutePlan>? {
        if (routes.any { it.id !in analyses }) return null
        val fallback = settings.defaultWaitSeconds.coerceIn(0, JunctionSettings.MAX_WAIT_SECONDS).toDouble()
        return routes.map { route ->
            val junctions = analyses.getValue(route.id)
            var extraSoFar = 0.0
            val waits = junctions.passages.sortedBy { it.routeFraction }.map { signal ->
                val arrival = departureMillis + ((route.realisticDurationSeconds * signal.routeFraction + extraSoFar) * 1000).toLong()
                val learned = if (settings.learnWaits) signal.approach?.let { learnedWait(it, arrival) } else null
                val expected = learned ?: fallback
                val extra = if (route.usesStockValhallaSpeeds) {
                    (expected - VALHALLA_SIGNAL_SECONDS * signal.valhallaSignalNodes).coerceAtLeast(0.0)
                } else 0.0
                extraSoFar += extra
                SignalWaitEstimate(signal, expected, extra, learned != null)
            }
            route.copy(signalDelay = RouteSignalDelay(waits, junctions.uncertain))
        }
    }
}
