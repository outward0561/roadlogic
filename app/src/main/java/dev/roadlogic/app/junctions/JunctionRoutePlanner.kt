package dev.roadlogic.app.junctions

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RouteDeparture
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RouteSearchHint
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.routing.hasEarlyDoubleBack
import dev.roadlogic.app.navigation.distanceBetween
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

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
        exploreOppositeDeparture: Boolean = false,
        junctionHorizonMetres: Double? = null,
        findAlternative: (suspend (RoutePlan, RouteSearchHint) -> RoutePlan?)? = null,
        learnedWait: (SignalApproach, Long) -> Double? = { _, _ -> null },
    ): JunctionRouteRecommendation {
        val eligible = when {
            // A small local deviation can look like a duplicate and can exceed the ordinary
            // routing mode's allowance. Compare it after measuring its realistic crossing wait.
            crossTraffic.enabled -> candidates.filter {
                it.realisticDurationSeconds.isFinite() && it.realisticDurationSeconds > 0.0 && !it.hasConfirmedClosure
            }
            junction.enabled -> JunctionSelector.eligibleRoutes(candidates, junction, preferences)
            else -> return JunctionRouteRecommendation(standard)
        }
        // Always analyse the route already chosen by the ordinary router/scorer. It is the
        // reference ETA for the hard detour cap and must not disappear just because another
        // candidate is faster or the pool was filtered by a separate junction preference.
        val analysisRoutes = (listOfNotNull(standard.firstOrNull()) + eligible).distinctBy { it.points }
        if (analysisRoutes.isEmpty()) return JunctionRouteRecommendation(standard)

        val data = try {
            analyse(analysisRoutes, crossTraffic.enabled, departureMillis, allowOnline, junctionHorizonMetres)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: JunctionDataUnavailable) {
            val signalCandidates = if (junction.enabled && crossTraffic.enabled) {
                JunctionSelector.eligibleRoutes(candidates, junction, preferences)
            } else emptyList()
            val signals = if (signalCandidates.isEmpty()) null else try {
                analyse(signalCandidates, false, departureMillis, allowOnline, junctionHorizonMetres)
            } catch (_: JunctionDataUnavailable) {
                null
            }
            if (signals != null) {
                return JunctionRouteRecommendation(
                    JunctionSelector.rank(signalCandidates, signals.assessments.mapValues { it.value.signals },
                        junction, standard, preferences, departureMillis, learnedWait).take(1),
                    notice = "Busy-road crossing preference unavailable because ${failure.reason}. Signal estimates are available.",
                    bundledDate = signals.bundledDate,
                )
            }
            val description = when {
                junction.enabled && crossTraffic.enabled -> "Junction preferences"
                crossTraffic.enabled -> "Busy-road crossing preference"
                else -> "Traffic-light preference"
            }
            val fallback = if (crossTraffic.enabled) standard.take(1) else standard
            return JunctionRouteRecommendation(fallback, "$description unavailable because ${failure.reason}.")
        }

        val signals = data.assessments.mapValues { it.value.signals }.toMutableMap()
        val signalRanked = JunctionSelector.rank(
            analysisRoutes, signals, junction, standard, preferences, departureMillis, learnedWait,
        )
        if (!crossTraffic.enabled) return JunctionRouteRecommendation(signalRanked, bundledDate = data.bundledDate)

        val crossings = data.assessments.mapValues { it.value.crossTraffic }.toMutableMap()
        val annotated = (if (junction.enabled) {
            JunctionSelector.annotateRoutes(analysisRoutes, signals, junction, departureMillis, learnedWait) ?: analysisRoutes
        } else analysisRoutes).toMutableList()
        fun rankCrossings() = CrossTrafficSelector.rank(
            annotated,
            crossings,
            crossTraffic,
            signalRanked,
            preferences,
            roundaboutsByRoute = signals.mapValues { it.value.roundabouts },
            preferRoundabouts = junction.preferRoundabouts,
        )
        var ranked = rankCrossings()
        val baselineId = signalRanked.firstOrNull()?.id
        val baselineVerified = baselineId != null && crossings[baselineId]?.dataAvailable == true
        val incompleteAlternative = analysisRoutes.any { crossings[it.id]?.dataAvailable != true }
        val initialChoice = ranked.firstOrNull()
        if (baselineVerified && findAlternative != null && initialChoice != null) {
            val initialDeparture = RouteDeparture.from(initialChoice)
            val attempts = if (allowOnline) 2 else 1
            val hints = buildList {
                if (allowOnline && exploreOppositeDeparture && initialDeparture != null) {
                    val opposite = initialDeparture.opposite()
                    if (annotated.none { RouteDeparture.from(it)?.let(opposite::matches) == true }) {
                        add(RouteSearchHint.Departure(opposite))
                    }
                }
                val approaches = initialChoice.crossTraffic?.passages.orEmpty().mapNotNull { it.avoidApproach }.distinct()
                approaches.filter { distanceBetween(initialChoice.points.first(), it) > 25 }
                    .take(attempts - size).forEach { add(RouteSearchHint.AvoidApproach(it)) }
            }
            for (hint in hints) {
                // A clear route in the other direction can still leave a useful choice to find
                // in the original direction.
                if (hint is RouteSearchHint.AvoidApproach && ranked.any {
                        it.crossTraffic?.junctionCount == 0 &&
                            (initialDeparture == null || RouteDeparture.from(it)?.let(initialDeparture::matches) == true)
                    }) break
                val detour = try {
                    withTimeout(DETOUR_TIMEOUT_MS) { findAlternative(initialChoice, hint) }
                } catch (_: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    break // Avoid making another request to a failed or rate-limited router.
                } ?: continue
                if (detour.hasConfirmedClosure || annotated.any { it.points == detour.points || it.id == detour.id } ||
                    detour.hasEarlyDoubleBack()) continue
                if (hint is RouteSearchHint.Departure &&
                    RouteDeparture.from(detour)?.let(hint.direction::matches) != true) continue
                val assessment = try {
                    // A detour must be checkable with local data. Don't trigger an extra Overpass
                    // download or make the app depend on an unrelated network service.
                    analyse(listOf(detour), true, departureMillis, false, junctionHorizonMetres)
                        .assessments.getValue(detour.id)
                } catch (_: JunctionDataUnavailable) {
                    continue
                }
                if (!assessment.crossTraffic.dataAvailable) continue
                if (hint is RouteSearchHint.AvoidApproach &&
                    assessment.crossTraffic.junctionCount >= (initialChoice.crossTraffic?.junctionCount ?: 0)) continue
                signals[detour.id] = assessment.signals
                crossings[detour.id] = assessment.crossTraffic
                val withSignals = if (junction.enabled) {
                    JunctionSelector.annotateRoutes(listOf(detour), signals, junction, departureMillis, learnedWait)?.singleOrNull()
                        ?: detour
                } else detour
                annotated += withSignals
                ranked = rankCrossings()
            }
        }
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

    private suspend fun analyse(
        routes: List<RoutePlan>,
        includeCrossTraffic: Boolean,
        departureMillis: Long,
        allowOnline: Boolean,
        horizon: Double?,
    ): RouteJunctionResult {
        if (horizon == null) return repository.analyseRoutes(routes, includeCrossTraffic, departureMillis, allowOnline = allowOnline)
        val slices = routes.associate { it.id to it.junctionSlice(horizon) }
        val report = repository.analyseRoutes(
            slices.values.map { it.first }, includeCrossTraffic, departureMillis, allowOnline = false,
        )
        return report.copy(assessments = report.assessments.mapValues { (id, value) ->
            val (_, fraction) = slices.getValue(id)
            RouteJunctionAnalysis(
                signals = value.signals.copy(passages = value.signals.passages.map {
                    it.copy(routeFraction = it.routeFraction * fraction)
                }),
                crossTraffic = value.crossTraffic.copy(passages = value.crossTraffic.passages.map {
                    it.copy(routeFraction = it.routeFraction * fraction)
                }),
            )
        })
    }

    /** Keep full-route ETA for comparison while loading only junctions near the start. */
    private fun RoutePlan.junctionSlice(limit: Double): Pair<RoutePlan, Double> {
        var length = 0.0
        val prefix = mutableListOf(points.first())
        for (index in 1..points.lastIndex) {
            val start = points[index - 1]
            val end = points[index]
            val segmentLength = distanceBetween(start, end)
            if (length + segmentLength <= limit) prefix += end
            else if (length < limit) {
                val ratio = (limit - length) / segmentLength
                prefix += Coordinates(
                    start.latitude + (end.latitude - start.latitude) * ratio,
                    start.longitude + (end.longitude - start.longitude) * ratio,
                )
            }
            length += segmentLength
        }
        if (length <= limit) return this to 1.0
        val fraction = limit / length
        return copy(
            points = prefix,
            distanceMetres = limit,
            durationSeconds = drivingDurationSeconds * fraction,
            maneuvers = maneuvers.filter { it.beginShapeIndex < prefix.lastIndex }.map {
                it.copy(endShapeIndex = it.endShapeIndex.coerceAtMost(prefix.lastIndex))
            },
            roadSpeedEstimate = null,
            signalDelay = null,
            crossTraffic = null,
        ) to fraction
    }

    private companion object {
        const val DETOUR_TIMEOUT_MS = 7_000L
    }
}

/** Keep route numbers and the driver's choice stable when junction results arrive in the preview. */
internal fun reconcileRoutePreview(
    displayed: List<RoutePlan>,
    ranked: List<RoutePlan>,
    chosenRouteId: String?,
    onlyRanked: Boolean = false,
): List<RoutePlan> {
    if (chosenRouteId == null || displayed.none { it.id == chosenRouteId }) return ranked
    val byId = ranked.associateBy { it.id }
    if (onlyRanked && chosenRouteId !in byId) return ranked
    val displayedIds = displayed.mapTo(hashSetOf()) { it.id }
    return displayed.mapNotNull { byId[it.id] ?: it.takeUnless { onlyRanked } } + ranked.filter { it.id !in displayedIds }
}
