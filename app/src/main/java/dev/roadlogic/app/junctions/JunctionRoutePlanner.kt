package dev.roadlogic.app.junctions

import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RoutingPreferences
import kotlinx.coroutines.CancellationException

internal data class JunctionRouteRecommendation(
    val routes: List<RoutePlan>,
    val notice: String? = null,
    val bundledDate: String? = null,
    val trafficRoadways: List<TrafficRoadway> = emptyList(),
)

internal class JunctionRoutePlanner(private val repository: OsmJunctionRepository) {
    suspend fun recommend(
        candidates: List<RoutePlan>,
        standard: List<RoutePlan>,
        junction: JunctionSettings,
        crossTraffic: CrossTrafficSettings,
        preferences: RoutingPreferences,
        allowOnline: Boolean,
        departureMillis: Long = System.currentTimeMillis(),
        learnedWait: (SignalApproach, Long) -> Double? = { _, _ -> null },
    ): JunctionRouteRecommendation {
        val eligible = when {
            junction.enabled && crossTraffic.enabled -> JunctionSelector.routesForAnalysis(
                candidates,
                junction.extraMinutes.coerceIn(0, JunctionSettings.MAX_EXTRA_MINUTES) + crossTraffic.maximumExtraMinutes,
                preferences,
            )
            junction.enabled -> JunctionSelector.eligibleRoutes(candidates, junction, preferences)
            crossTraffic.enabled -> standard
            else -> return JunctionRouteRecommendation(standard)
        }
        // Always analyse the route already chosen by the ordinary router/scorer. It is the
        // reference ETA for the hard detour cap and must not disappear just because another
        // candidate is faster or the pool was filtered by a separate junction preference.
        val analysisRoutes = (eligible + listOfNotNull(standard.firstOrNull()))
            .distinctBy { it.id }
        if (analysisRoutes.isEmpty()) return JunctionRouteRecommendation(standard)

        val data = try {
            repository.analyseRoutes(analysisRoutes, crossTraffic.enabled, atMillis = departureMillis, allowOnline = allowOnline)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: JunctionDataUnavailable) {
            val signalCandidates = if (junction.enabled && crossTraffic.enabled) {
                JunctionSelector.eligibleRoutes(candidates, junction, preferences)
            } else emptyList()
            val signals = if (signalCandidates.isEmpty()) null else try {
                repository.analyseRoutes(signalCandidates, includeCrossTraffic = false, allowOnline = allowOnline)
            } catch (_: JunctionDataUnavailable) {
                null
            }
            if (signals != null) {
                return JunctionRouteRecommendation(
                    JunctionSelector.rank(signalCandidates, signals.assessments.mapValues { it.value.signals },
                        junction, standard, preferences, departureMillis, learnedWait),
                    notice = "Busy-road crossing preference unavailable because ${failure.reason}. Signal estimates are available.",
                    bundledDate = signals.bundledDate,
                )
            }
            val description = when {
                junction.enabled && crossTraffic.enabled -> "Junction preferences"
                crossTraffic.enabled -> "Busy-road crossing preference"
                else -> "Traffic-light preference"
            }
            return JunctionRouteRecommendation(standard, "$description unavailable because ${failure.reason}.")
        }

        val signals = data.assessments.mapValues { it.value.signals }
        val signalRanked = JunctionSelector.rank(
            analysisRoutes, signals, junction, standard, preferences, departureMillis, learnedWait,
        )
        if (!crossTraffic.enabled) return JunctionRouteRecommendation(signalRanked, bundledDate = data.bundledDate)

        val crossings = data.assessments.mapValues { it.value.crossTraffic }
        val annotated = if (junction.enabled) {
            JunctionSelector.annotateRoutes(analysisRoutes, signals, junction, departureMillis, learnedWait) ?: analysisRoutes
        } else analysisRoutes
        val ranked = CrossTrafficSelector.rank(
            annotated,
            crossings,
            crossTraffic,
            signalRanked,
            preferences,
            roundaboutsByRoute = signals.mapValues { it.value.roundabouts },
            preferRoundabouts = junction.preferRoundabouts,
        )
        val baselineId = signalRanked.firstOrNull()?.id
        val baselineVerified = baselineId != null && crossings[baselineId]?.dataAvailable == true
        val incompleteAlternative = analysisRoutes.any { crossings[it.id]?.dataAvailable != true }
        val notice = when {
            !baselineVerified -> "Busy-road crossing avoidance could not verify the standard route because road matching was incomplete, so it was kept."
            incompleteAlternative -> "Some alternatives could not be checked for busy-road crossings and were excluded from automatic selection."
            else -> null
        }
        return JunctionRouteRecommendation(
            ranked,
            notice,
            bundledDate = data.bundledDate,
            trafficRoadways = data.trafficRoadways,
        )
    }
}

/** Keep route numbers and the driver's choice stable when junction results arrive in the preview. */
internal fun reconcileRoutePreview(
    displayed: List<RoutePlan>,
    ranked: List<RoutePlan>,
    chosenRouteId: String?,
): List<RoutePlan> {
    if (chosenRouteId == null || displayed.none { it.id == chosenRouteId }) return ranked
    val byId = ranked.associateBy { it.id }
    return displayed.map { byId[it.id] ?: it }
}
