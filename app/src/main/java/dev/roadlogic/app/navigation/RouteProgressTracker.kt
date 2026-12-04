package dev.roadlogic.app.navigation

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RouteManeuver
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.lanes.ManeuverLaneGuidance
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

data class NavigationProgress(
    val distanceRemainingMetres: Double,
    val durationRemainingSeconds: Double,
    val estimatedArrivalMillis: Long,
    val nextManeuver: RouteManeuver?,
    val distanceToManeuverMetres: Double?,
    val followingJunctionDistanceMetres: Double?,
    val maneuverKey: String?,
    val offRoute: Boolean,
    val completed: Boolean,
    val projectedDistanceAlongMetres: Double = 0.0,
    val distanceFromRouteMetres: Double = Double.POSITIVE_INFINITY,
    val speedLimitMetresPerSecond: Double? = null,
    val positionUncertain: Boolean = false,
    val routeBearingDegrees: Double? = null,
    val laneGuidance: ManeuverLaneGuidance? = null,
    val laneDecisionDistanceMetres: Double? = null,
    val laneDecisionKey: String? = null,
    val activeLegIndex: Int = 0,
    val arrivedLegIndices: List<Int> = emptyList(),
    val distanceToNextStopMetres: Double? = null,
    val durationToNextStopSeconds: Double? = null,
    val nextStopArrivalMillis: Long? = null,
    val matchedPosition: Coordinates? = null,
    val confirmedDistanceAlongMetres: Double = 0.0,
)

class RouteProgressTracker(private var route: RoutePlan) {
    private val cumulative = DoubleArray(route.points.size)
    private var alongMetres = 0.0
    private var distantFixes = 0
    private var lastFixTimeMillis: Long? = null
    private var lastMatchedTimeMillis: Long? = null
    private var paceAnchorDistance = 0.0
    private var paceAnchorTimeMillis: Long? = null
    private val paceRatios = ArrayDeque<Double>()
    private var activeLegIndex = 0
    private val legEnds: List<Double>
        get() = route.legs.map { cumulative.getOrElse(it.endShapeIndex) { geometryLengthMetres } }
    val geometryLengthMetres: Double get() = cumulative.last()

    fun updateEstimate(updated: RoutePlan) {
        require(route.id == updated.id && route.points == updated.points)
        route = updated
    }

    init {
        for (index in 1 until route.points.size) {
            cumulative[index] = cumulative[index - 1] + distanceBetween(route.points[index - 1], route.points[index])
        }
        require(geometryLengthMetres > 0.0) { "Route geometry is empty" }
    }

    fun pointAt(distanceAlongMetres: Double): Coordinates {
        val clamped = distanceAlongMetres.coerceIn(0.0, geometryLengthMetres)
        val index = segmentAt(clamped)
        val start = route.points[index - 1]
        val end = route.points[index]
        val length = cumulative[index] - cumulative[index - 1]
        val fraction = if (length <= 0) 0.0 else (clamped - cumulative[index - 1]) / length
        return Coordinates(
            start.latitude + (end.latitude - start.latitude) * fraction,
            start.longitude + (end.longitude - start.longitude) * fraction,
        )
    }

    fun update(
        position: Coordinates,
        accuracyMetres: Float = 10f,
        nowMillis: Long = System.currentTimeMillis(),
        headingDegrees: Double? = null,
        fixTimeMillis: Long? = null,
        fresh: Boolean = true,
    ): NavigationProgress {
        lastArrivedLegIndices = emptyList()
        val elapsed = fixTimeMillis?.let { at -> lastMatchedTimeMillis?.let { (at - it) / 1_000.0 } }
        val searchAhead = if (elapsed == null) 400.0 else (120 + elapsed * 42).coerceIn(120.0, 1_500.0)
        val start = if (fixTimeMillis == null) 1 else segmentAt(alongMetres - 35.0)
        val end = if (fixTimeMillis == null) cumulative.lastIndex else segmentAt(alongMetres + searchAhead)
        val nearest = nearestPosition(position, start, end)
        val usableFix = fresh && accuracyMetres in 0f..50f
        val routeHeading = forwardBearing(nearest.distanceAlongMetres)
        val difference = headingDegrees?.let { heading -> routeHeading?.let { bearingDifference(heading, it) } }
        val diverging = difference != null && accuracyMetres <= 18f &&
            ((difference > 65 && nearest.distanceFromRouteMetres > max(7.0, accuracyMetres.toDouble())) ||
                (difference > 130 && nearest.distanceAlongMetres < alongMetres - 12))
        val away = nearest.distanceFromRouteMetres > max(18.0, 1.65 * accuracyMetres) || diverging
        if (usableFix && (fixTimeMillis == null || fixTimeMillis > (lastFixTimeMillis ?: Long.MIN_VALUE))) {
            lastFixTimeMillis = fixTimeMillis
            if (away) {
                distantFixes = (distantFixes + 1).coerceAtMost(2)
            } else {
                distantFixes = 0
                val previousAlong = alongMetres
                alongMetres = max(alongMetres, nearest.distanceAlongMetres)
                val newlyArrived = mutableListOf<Int>()
                while (activeLegIndex < legEnds.lastIndex && alongMetres >= legEnds[activeLegIndex] - 8.0) {
                    newlyArrived += activeLegIndex
                    activeLegIndex++
                }
                if (newlyArrived.isNotEmpty()) lastArrivedLegIndices = newlyArrived
                else lastArrivedLegIndices = emptyList()
                recordPace(previousAlong, fixTimeMillis)
                lastMatchedTimeMillis = fixTimeMillis
            }
        }
        val uncertain = !usableFix || away || distantFixes > 0
        val remaining = (geometryLengthMetres - alongMetres).coerceAtLeast(0.0)
        val fraction = alongMetres / geometryLengthMetres
        val drivingRemaining = (route.roadSpeedEstimate?.remainingSeconds(alongMetres)
            ?: route.durationSeconds * remaining / geometryLengthMetres
            ) * paceMultiplier()
        val duration = drivingRemaining +
            (route.signalDelay?.additionalSecondsRemaining(fraction) ?: 0.0) +
            (if (route.usesStockValhallaSpeeds) route.crossTraffic?.additionalSecondsRemaining(fraction) ?: 0.0 else 0.0)
        val nextIndex = route.maneuvers.indexOfFirst { maneuver ->
            cumulative[maneuver.beginShapeIndex] >= alongMetres - 3.0
        }
        val next = route.maneuvers.getOrNull(nextIndex)
        val distanceToNext = next?.let { (cumulative[it.beginShapeIndex] - alongMetres).coerceAtLeast(0.0) }
        val followingDistance = if (nextIndex >= 0) {
            route.maneuvers.getOrNull(nextIndex + 1)?.let {
                (cumulative[it.beginShapeIndex] - alongMetres).coerceAtLeast(0.0)
            }
        } else null
        val laneDecision = route.laneDecisions.firstOrNull { it.distanceAlongMetres >= alongMetres - 8.0 }
        val nextLaneGuidance = laneDecision?.guidance ?: next?.laneGuidance
        val distanceToLaneDecision = laneDecision?.let { (it.distanceAlongMetres - alongMetres).coerceAtLeast(0.0) }
            ?: distanceToNext
        val currentLegEnd = legEnds.getOrNull(activeLegIndex) ?: geometryLengthMetres
        val distanceToNextStop = (currentLegEnd - alongMetres).coerceAtLeast(0.0)
        val currentLeg = route.legs.getOrNull(activeLegIndex)
        val currentLegStart = currentLeg?.let { cumulative.getOrElse(it.startShapeIndex) { 0.0 } } ?: 0.0
        val durationToNextStop = durationToNextStop(alongMetres, currentLegStart, currentLegEnd, currentLeg)
        val arrivedNow = lastArrivedLegIndices
        val isComplete = !uncertain && remaining < 15.0 && distanceBetween(position, route.points.last()) < 25.0
        return NavigationProgress(
            distanceRemainingMetres = remaining,
            durationRemainingSeconds = duration,
            estimatedArrivalMillis = nowMillis + (duration * 1_000).toLong(),
            nextManeuver = next,
            distanceToManeuverMetres = distanceToNext,
            followingJunctionDistanceMetres = followingDistance,
            maneuverKey = next?.let { "${route.id}:${it.beginShapeIndex}:${it.type}" },
            offRoute = distantFixes >= 2,
            completed = isComplete,
            projectedDistanceAlongMetres = nearest.distanceAlongMetres,
            distanceFromRouteMetres = nearest.distanceFromRouteMetres,
            speedLimitMetresPerSecond = route.roadSpeedEstimate?.speedLimitAt(alongMetres).takeUnless { uncertain },
            positionUncertain = uncertain,
            routeBearingDegrees = forwardBearing(alongMetres),
            laneGuidance = nextLaneGuidance,
            laneDecisionDistanceMetres = distanceToLaneDecision,
            laneDecisionKey = laneDecision?.let { "${route.id}:lane:${it.distanceAlongMetres}" }
                ?: next?.let { "${route.id}:maneuver:${it.beginShapeIndex}" },
            activeLegIndex = activeLegIndex,
            arrivedLegIndices = arrivedNow,
            distanceToNextStopMetres = distanceToNextStop,
            durationToNextStopSeconds = durationToNextStop,
            nextStopArrivalMillis = nowMillis + (durationToNextStop * 1_000).toLong(),
            matchedPosition = pointAt(alongMetres),
            confirmedDistanceAlongMetres = alongMetres,
        )
    }

    private var lastArrivedLegIndices: List<Int> = emptyList()

    private fun recordPace(previousAlong: Double, fixTimeMillis: Long?) {
        val time = fixTimeMillis ?: return
        if (paceAnchorTimeMillis == null) {
            paceAnchorTimeMillis = time
            paceAnchorDistance = alongMetres
            return
        }
        val distance = alongMetres - paceAnchorDistance
        val elapsed = (time - requireNotNull(paceAnchorTimeMillis)) / 1_000.0
        if (distance >= 120.0 && elapsed in 8.0..180.0) {
            val expected = durationBetween(paceAnchorDistance, alongMetres)
            if (expected > 0.0) {
                paceRatios.addLast((elapsed / expected).coerceIn(0.55, 2.5))
                while (paceRatios.size > 6) paceRatios.removeFirst()
            }
            paceAnchorTimeMillis = time
            paceAnchorDistance = alongMetres
        } else if (elapsed > 180.0 || alongMetres < previousAlong) {
            paceAnchorTimeMillis = time
            paceAnchorDistance = alongMetres
        }
    }

    private fun paceMultiplier(): Double = paceRatios.takeIf { it.isNotEmpty() }?.average()?.coerceIn(0.65, 1.8) ?: 1.0

    private fun durationBetween(startDistance: Double, endDistance: Double): Double {
        val start = startDistance.coerceIn(0.0, geometryLengthMetres)
        val end = endDistance.coerceIn(start, geometryLengthMetres)
        val estimate = route.roadSpeedEstimate
        if (estimate == null) return route.durationSeconds * (end - start) / geometryLengthMetres
        val estimated = estimate.segments.sumOf { segment ->
            val overlap = (minOf(segment.endDistanceMetres, end) - maxOf(segment.startDistanceMetres, start)).coerceAtLeast(0.0)
            val length = segment.endDistanceMetres - segment.startDistanceMetres
            if (length <= 0.0) 0.0 else segment.baseSeconds * overlap / length
        }
        return estimated.takeIf { it > 0.0 || end <= start }
            ?: route.durationSeconds * (end - start) / geometryLengthMetres
    }

    private fun durationToNextStop(
        along: Double,
        legStart: Double,
        legEnd: Double,
        leg: dev.roadlogic.app.routing.RouteLeg?,
    ): Double {
        val end = legEnd.coerceIn(0.0, geometryLengthMetres)
        val start = along.coerceIn(legStart.coerceIn(0.0, end), end)
        val roadSeconds = if (route.roadSpeedEstimate != null) {
            durationBetween(start, end)
        } else if (leg != null && legEnd > legStart) {
            leg.durationSeconds * (end - start) / (legEnd - legStart)
        } else {
            durationBetween(start, end)
        }
        return roadSeconds * paceMultiplier() + delayBetween(start, end)
    }

    private fun delayBetween(startDistance: Double, endDistance: Double): Double {
        val startFraction = startDistance / geometryLengthMetres
        val endFraction = endDistance / geometryLengthMetres
        val signal = route.signalDelay?.let {
            (it.additionalSecondsRemaining(startFraction) - it.additionalSecondsRemaining(endFraction)).coerceAtLeast(0.0)
        } ?: 0.0
        val crossing = if (route.usesStockValhallaSpeeds) {
            route.crossTraffic?.let {
                (it.additionalSecondsRemaining(startFraction) - it.additionalSecondsRemaining(endFraction)).coerceAtLeast(0.0)
            } ?: 0.0
        } else 0.0
        return signal + crossing
    }

    private fun segmentAt(distance: Double): Int {
        val index = cumulative.binarySearch(distance.coerceIn(0.0, geometryLengthMetres))
        return (if (index >= 0) index else -index - 1).coerceIn(1, cumulative.lastIndex)
    }

    private fun forwardBearing(distance: Double): Double? =
        bearingBetween(pointAt(distance - if (distance >= geometryLengthMetres - 12) 12.0 else 0.0), pointAt(distance + 15.0))

    private fun nearestPosition(position: Coordinates, start: Int, end: Int): Nearest {
        var best = Nearest(Double.POSITIVE_INFINITY, 0.0)
        val latitudeScale = METRES_PER_DEGREE
        val longitudeScale = latitudeScale * cos(position.latitude * PI / 180.0)
        for (index in start..end) {
            val a = route.points[index - 1]
            val b = route.points[index]
            val segmentX = (b.longitude - a.longitude) * longitudeScale
            val segmentY = (b.latitude - a.latitude) * latitudeScale
            val pointX = (position.longitude - a.longitude) * longitudeScale
            val pointY = (position.latitude - a.latitude) * latitudeScale
            val denominator = segmentX * segmentX + segmentY * segmentY
            val fraction = if (denominator == 0.0) 0.0 else ((pointX * segmentX + pointY * segmentY) / denominator).coerceIn(0.0, 1.0)
            val error = hypot(pointX - segmentX * fraction, pointY - segmentY * fraction)
            if (error < best.distanceFromRouteMetres) {
                best = Nearest(error, cumulative[index - 1] + (cumulative[index] - cumulative[index - 1]) * fraction)
            }
        }
        return best
    }

    private data class Nearest(val distanceFromRouteMetres: Double, val distanceAlongMetres: Double)
}
