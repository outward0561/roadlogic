package dev.roadlogic.app.junctions

import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RouteThroughPoint
import dev.roadlogic.app.routing.RoutingPreferences
import java.time.Instant
import java.time.ZoneId
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

data class CrossTrafficSettings(
    val enabled: Boolean = true,
    val maximumExtraMinutes: Int = DEFAULT_MAX_EXTRA_MINUTES,
) {
    companion object {
        const val DEFAULT_MAX_EXTRA_MINUTES = 6
        const val MAX_EXTRA_MINUTES = 15
    }
}

enum class CrossTrafficManoeuvre { RIGHT_FROM_MINOR, STRAIGHT_ACROSS_BUSY_ROAD }
enum class TrafficVolumeKind { LIVE, HISTORICAL }

/** Optional directional flow supplied by the DfT historic provider or another configured source. */
data class CrossTrafficVolume(
    val forwardVehiclesPerHour: Double,
    val backwardVehiclesPerHour: Double,
    val observedAtMillis: Long,
    val kind: TrafficVolumeKind,
    val source: String,
    /** Date of the DfT survey sample; separate from when this app cached the record. */
    val surveyedAtMillis: Long? = null,
    /** Two-way junction scoring requires both directions unless OSM marks the road one-way. */
    val completeDirections: Boolean = true,
    val sampleCount: Int = 1,
) {
    init {
        require(forwardVehiclesPerHour.isFinite() && forwardVehiclesPerHour >= 0.0)
        require(backwardVehiclesPerHour.isFinite() && backwardVehiclesPerHour >= 0.0)
    }
}

fun interface CrossTrafficVolumeProvider {
    /** Return flow matched to this OSM way and the requested local departure time, if available. */
    fun volumeFor(wayId: Long, atMillis: Long): CrossTrafficVolume?
}

data class CrossTrafficPassage(
    val nodeId: Long,
    val manoeuvre: CrossTrafficManoeuvre,
    val mainRoadClass: String,
    val lanes: Int?,
    val routeFraction: Double,
    val expectedWaitSeconds: Double,
    /** Expected wait less the generic Valhalla turn-time allowance already in its route duration. */
    val additionalSeconds: Double,
    val trafficSource: String,
    val confidence: CrossTrafficConfidence,
    val leftTurnExit: RouteThroughPoint? = null,
)

enum class CrossTrafficConfidence { MAPPED_ROAD_TOPOLOGY, MAPPED_TOPOLOGY_WITH_FLOW_DATA }

data class CrossTrafficRouteAnalysis(
    val passages: List<CrossTrafficPassage>,
    val uncertainJunctions: Int = 0,
    val dataAvailable: Boolean = true,
    val detourFromStandardSeconds: Double? = null,
) {
    val junctionCount: Int get() = passages.size
    val expectedWaitSeconds: Double get() = passages.sumOf { it.expectedWaitSeconds }
    val additionalSeconds: Double get() = passages.sumOf { it.additionalSeconds }
    val preferenceCostSeconds: Double get() = passages.sumOf { 15.0 + it.expectedWaitSeconds } +
        uncertainJunctions * UNCERTAIN_TOPOLOGY_COST_SECONDS

    fun additionalSecondsRemaining(routeFraction: Double): Double =
        passages.sumOf { if (it.routeFraction > routeFraction) it.additionalSeconds else 0.0 }

    private companion object {
        const val UNCERTAIN_TOPOLOGY_COST_SECONDS = 45.0
    }
}

/**
 * Conservative gap estimate for unsignalised at-grade crossings. Defaults are relative road-class
 * estimates, not measured national flows. A provider's usable direction-specific flow takes precedence.
 */
internal class CrossTrafficWaitModel(
    private val volumeProvider: CrossTrafficVolumeProvider? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
) {
    data class Estimate(val waitSeconds: Double, val source: String, val hasMeasuredFlow: Boolean)

    fun estimate(
        wayId: Long,
        roadClass: String,
        lanes: Int?,
        atMillis: Long,
        gapSeconds: Double,
        oneWay: Boolean,
    ): Estimate {
        val volume = usableVolume(wayId, atMillis)
        val local = Instant.ofEpochMilli(atMillis).atZone(zone)
        val directional = if (volume != null) {
            if (oneWay) max(volume.forwardVehiclesPerHour, volume.backwardVehiclesPerHour) to 0.0
            else volume.forwardVehiclesPerHour to volume.backwardVehiclesPerHour
        } else {
            val flow = defaultFlowPerDirection(roadClass, lanes) * timeOfWeekFactor(local)
            if (oneWay) flow to 0.0 else flow to flow
        }
        val lambda = (directional.first + directional.second) / 3_600.0
        val wait = expectedWaitForGap(lambda, gapSeconds).coerceIn(0.0, MAX_WAIT_SECONDS)
        return Estimate(
            waitSeconds = wait,
            source = volume?.source ?: "road class, lane count and local time estimate",
            hasMeasuredFlow = volume != null,
        )
    }

    fun isBusy(
        wayId: Long,
        roadClass: String,
        lanes: Int?,
        atMillis: Long,
        oneWay: Boolean,
    ): Boolean {
        val local = Instant.ofEpochMilli(atMillis).atZone(zone)
        val observation = usableVolume(wayId, atMillis)
        val flow = if (observation != null) {
            observation.forwardVehiclesPerHour + if (oneWay) 0.0 else observation.backwardVehiclesPerHour
        } else {
            defaultFlowPerDirection(roadClass, lanes) * (if (oneWay) 1.0 else 2.0) * timeOfWeekFactor(local)
        }
        return when (roadClass) {
            // These are strategic roads by mapped class, including at quiet hours. Time of day
            // and measured flow still change the expected wait below; they should not make a
            // secondary road cease to count as a main road solely because it is late at night.
            "motorway", "trunk", "primary", "secondary" -> true
            "tertiary" -> flow >= 900.0 || (lanes ?: 0) >= 4
            // Quiet residential streets stay out of scope unless a real flow source reports
            // unusually high traffic. OSM road class alone never labels them busy.
            "residential", "unclassified", "living_street" -> observation != null && flow >= 1_200.0
            else -> false
        }
    }

    private fun usableVolume(wayId: Long, atMillis: Long): CrossTrafficVolume? =
        volumeProvider?.volumeFor(wayId, atMillis)?.takeIf { candidate ->
            val sampleTime = candidate.surveyedAtMillis ?: candidate.observedAtMillis
            val inDateRange = when (candidate.kind) {
                TrafficVolumeKind.LIVE -> atMillis - candidate.observedAtMillis in 0..LIVE_MAX_AGE_MILLIS
                // Historic observations remain useful across app restarts and cache ages, but a
                // survey older than five years is excluded. The retrieval timestamp is not a
                // substitute for the date the traffic was measured.
                TrafficVolumeKind.HISTORICAL -> atMillis - sampleTime in 0..HISTORICAL_MAX_AGE_MILLIS
            }
            inDateRange && candidate.completeDirections &&
                candidate.forwardVehiclesPerHour <= MAX_FLOW_PER_DIRECTION &&
                candidate.backwardVehiclesPerHour <= MAX_FLOW_PER_DIRECTION
        }

    private fun defaultFlowPerDirection(roadClass: String, lanes: Int?): Double {
        val base = when (roadClass) {
            "trunk" -> 900.0
            "primary" -> 720.0
            "secondary" -> 520.0
            "tertiary" -> 300.0
            else -> 120.0
        }
        val totalLanes = (lanes ?: 2).coerceIn(1, 6)
        val laneFactor = when {
            totalLanes <= 2 -> 1.0
            totalLanes == 3 -> 1.2
            else -> min(2.2, totalLanes / 2.0)
        }
        return base * laneFactor
    }

    private fun timeOfWeekFactor(local: java.time.ZonedDateTime): Double {
        val hour = local.hour + local.minute / 60.0
        val weekday = local.dayOfWeek.value <= 5
        if (!weekday) return if (hour in 10.0..16.0) 0.9 else 0.65
        return when {
            hour >= 22.0 || hour < 6.0 -> 0.45
            hour in 7.0..9.5 || hour in 15.5..18.5 -> 1.4
            else -> 0.85
        }
    }

    private fun expectedWaitForGap(arrivalRatePerSecond: Double, gapSeconds: Double): Double {
        if (arrivalRatePerSecond <= 0.0) return 0.0
        val exponent = (arrivalRatePerSecond * gapSeconds).coerceAtMost(60.0)
        // For Poisson arrivals, this is the mean time until an inter-arrival gap reaches `gap`.
        return (exp(exponent) - 1.0) / arrivalRatePerSecond - gapSeconds
    }

    private companion object {
        const val MAX_WAIT_SECONDS = 180.0
        const val MAX_FLOW_PER_DIRECTION = 8_000.0
        const val LIVE_MAX_AGE_MILLIS = 15 * 60 * 1_000L
        const val HISTORICAL_MAX_AGE_MILLIS = 5L * 366 * 24 * 60 * 60 * 1_000
    }
}

/** Strongly prefers lower crossing risk, but never selects an alternative beyond the real-time cap. */
object CrossTrafficSelector {
    private const val MINIMUM_RISK_IMPROVEMENT_SECONDS = 15.0
    private const val ROUNDABOUT_PREFERENCE_SECONDS = 5.0

    fun rank(
        routes: List<RoutePlan>,
        analyses: Map<String, CrossTrafficRouteAnalysis>,
        settings: CrossTrafficSettings,
        standard: List<RoutePlan> = routes,
        preferences: RoutingPreferences = RoutingPreferences(),
        roundaboutsByRoute: Map<String, Int> = emptyMap(),
        preferRoundabouts: Boolean = false,
    ): List<RoutePlan> {
        if (routes.isEmpty()) return routes
        if (!settings.enabled) return standard

        val annotated = routes.map { route ->
            val analysis = analyses[route.id]
            // Partial junction matches are useful for diagnostics, but cannot make a route look
            // safer than it is or add a partial wait to its displayed ETA.
            val usableAnalysis = analysis?.takeIf { it.dataAvailable } ?: CrossTrafficRouteAnalysis(
                passages = emptyList(),
                uncertainJunctions = analysis?.uncertainJunctions ?: 0,
                dataAvailable = false,
            )
            route.copy(crossTraffic = usableAnalysis)
        }
        val allValid = annotated.filter {
            it.realisticDurationSeconds.isFinite() && it.realisticDurationSeconds > 0.0 && !it.hasConfirmedClosure
        }
        val requestedBaselineId = standard.firstOrNull()?.id ?: routes.first().id
        val baselineIsVerified = allValid.any {
            it.id == requestedBaselineId && it.crossTraffic?.dataAvailable == true
        }
        if (!baselineIsVerified) return standard.mapIndexed { index, route ->
            val verified = analyses[route.id]?.takeIf { it.dataAvailable }
            route.copy(
                crossTraffic = verified,
                selectionReason = when {
                    index == 0 -> "Standard route kept; cross-traffic matching could not verify it."
                    verified == null -> "Cross-traffic matching incomplete; not used for automatic selection."
                    else -> "Alternative route; the standard route could not be verified for automatic reranking."
                },
            )
        }

        // Compare only routes with complete-enough matching. An incomplete alternative is never
        // assigned zero risk and cannot disable analysis of the verified alternatives.
        val valid = allValid.filter { it.crossTraffic?.dataAvailable == true }
        if (valid.isEmpty()) return standard
        val preferred = valid.filter { route ->
            (!preferences.avoidTolls || !route.hasToll) && (!preferences.avoidFerries || !route.hasFerry)
        }.ifEmpty { valid }
        val baseline = preferred.firstOrNull { it.id == requestedBaselineId }
            ?: preferred.minByOrNull(::realisticDuration)
            ?: return standard
        val maximum = settings.maximumExtraMinutes.coerceIn(0, CrossTrafficSettings.MAX_EXTRA_MINUTES) * 60.0
        val baselineTime = realisticDuration(baseline)
        val withinLimit = preferred.filter { realisticDuration(it) - baselineTime <= maximum + 1e-6 }
        val riskOrder = compareBy<RoutePlan> { it.crossTraffic!!.junctionCount }
            .thenBy { preferenceScore(it, roundaboutsByRoute, preferRoundabouts) }
            .thenByDescending { if (preferRoundabouts) roundaboutsByRoute[it.id] ?: 0 else 0 }
            .thenBy(::realisticDuration)
            .thenBy { it.distanceMetres }
        val leastRisk = withinLimit.filter { baseline.hasToll || !it.hasToll }.minWithOrNull(riskOrder) ?: baseline
        val baselineRisk = preferenceScore(baseline, roundaboutsByRoute, preferRoundabouts)
        val leastRiskScore = preferenceScore(leastRisk, roundaboutsByRoute, preferRoundabouts)
        val roundaboutPreferenceBreaksTie = preferRoundabouts &&
            (roundaboutsByRoute[leastRisk.id] ?: 0) > (roundaboutsByRoute[baseline.id] ?: 0) &&
            baselineRisk - leastRiskScore >= -1e-6
        val selected = if (baseline.id != leastRisk.id &&
            (leastRisk.crossTraffic!!.junctionCount < baseline.crossTraffic!!.junctionCount ||
                baselineRisk - leastRiskScore >= MINIMUM_RISK_IMPROVEMENT_SECONDS || roundaboutPreferenceBreaksTie)
        ) {
            leastRisk
        } else baseline

        val verifiedRoutes = listOf(selected) + withinLimit.filter { it.id != selected.id }.sortedWith(riskOrder)
        val unverifiedRoutes = allValid.filter { route ->
            route.crossTraffic?.dataAvailable != true && route.id != selected.id &&
                realisticDuration(route) - baselineTime <= maximum + 1e-6
        }.map { route ->
            route.copy(selectionReason = "Cross-traffic matching incomplete; not used for automatic selection.")
        }
        return (verifiedRoutes + unverifiedRoutes).map { route ->
            val analysis = route.crossTraffic?.copy(detourFromStandardSeconds = realisticDuration(route) - baselineTime)
            val avoidedCrossings = (baseline.crossTraffic?.junctionCount ?: 0) - (route.crossTraffic?.junctionCount ?: 0)
            val addedRoundabouts = (roundaboutsByRoute[route.id] ?: 0) - (roundaboutsByRoute[baseline.id] ?: 0)
            route.copy(selectionReason = when {
                route.selectionReason.startsWith("Cross-traffic matching incomplete") -> route.selectionReason
                route.id == selected.id && route.id == baseline.id && (analysis?.junctionCount ?: 0) > 0 ->
                    "Standard route kept. No checked route reduced crossing risk within your ${settings.maximumExtraMinutes}-minute limit."
                route.id == selected.id && route.id != baseline.id && avoidedCrossings > 0 ->
                    "Recommended to avoid $avoidedCrossings mapped busy-road crossing${if (avoidedCrossings == 1) "" else "s"} within the ${settings.maximumExtraMinutes}-minute detour limit${if (addedRoundabouts > 0) ", using an unsignalised roundabout" else ""}."
                route.id == selected.id && route.id != baseline.id && addedRoundabouts > 0 ->
                    "Recommended with $addedRoundabouts more mapped unsignalised roundabout${if (addedRoundabouts == 1) "" else "s"}, within the ${settings.maximumExtraMinutes}-minute detour limit."
                route.id == selected.id && route.id != baseline.id -> "Recommended to reduce estimated busy-road crossing risk within the ${settings.maximumExtraMinutes}-minute detour limit."
                route.id == baseline.id -> "Standard route."
                else -> "Alternative with ${analysis?.junctionCount ?: 0} mapped busy-road crossing${if (analysis?.junctionCount == 1) "" else "s"}."
            }, crossTraffic = analysis)
        }
    }

    private fun realisticDuration(route: RoutePlan): Double = route.realisticDurationSeconds

    private fun preferenceScore(
        route: RoutePlan,
        roundaboutsByRoute: Map<String, Int>,
        preferRoundabouts: Boolean,
    ): Double = (route.crossTraffic?.preferenceCostSeconds ?: Double.POSITIVE_INFINITY) -
        if (preferRoundabouts) (roundaboutsByRoute[route.id] ?: 0).coerceAtLeast(0) * ROUNDABOUT_PREFERENCE_SECONDS else 0.0
}
