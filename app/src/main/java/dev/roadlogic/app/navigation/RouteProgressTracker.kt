package dev.roadlogic.app.navigation

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RouteManeuver
import dev.roadlogic.app.routing.RoutePlan
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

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
)

class RouteProgressTracker(private val route: RoutePlan) {
    private val cumulative = DoubleArray(route.points.size)
    private var alongMetres = 0.0
    private var distantFixes = 0
    val geometryLengthMetres: Double get() = cumulative.last()

    init {
        for (index in 1 until route.points.size) {
            cumulative[index] = cumulative[index - 1] + distanceMetres(route.points[index - 1], route.points[index])
        }
        require(geometryLengthMetres > 0.0) { "Route geometry is empty" }
    }

    fun pointAt(distanceAlongMetres: Double): Coordinates {
        val clamped = distanceAlongMetres.coerceIn(0.0, geometryLengthMetres)
        val index = (1 until cumulative.size).firstOrNull { cumulative[it] >= clamped } ?: cumulative.lastIndex
        val start = route.points[index - 1]
        val end = route.points[index]
        val length = cumulative[index] - cumulative[index - 1]
        val fraction = if (length <= 0) 0.0 else (clamped - cumulative[index - 1]) / length
        return Coordinates(
            start.latitude + (end.latitude - start.latitude) * fraction,
            start.longitude + (end.longitude - start.longitude) * fraction,
        )
    }

    fun update(position: Coordinates, accuracyMetres: Float = 10f, nowMillis: Long = System.currentTimeMillis()): NavigationProgress {
        val nearest = nearestPosition(position)
        val usableFix = accuracyMetres.isFinite() && accuracyMetres in 0f..50f
        val threshold = max(50.0, 2.0 * accuracyMetres.coerceAtLeast(0f))
        if (!usableFix) {
            distantFixes = 0
        } else if (nearest.distanceFromRouteMetres > threshold) distantFixes++ else {
            distantFixes = 0
            alongMetres = max(alongMetres, nearest.distanceAlongMetres)
        }
        val remaining = (geometryLengthMetres - alongMetres).coerceAtLeast(0.0)
        val fraction = alongMetres / geometryLengthMetres
        val drivingRemaining = route.roadSpeedEstimate?.remainingSeconds(alongMetres)
            ?: route.durationSeconds * remaining / geometryLengthMetres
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
        return NavigationProgress(
            distanceRemainingMetres = remaining,
            durationRemainingSeconds = duration,
            estimatedArrivalMillis = nowMillis + (duration * 1_000).toLong(),
            nextManeuver = next,
            distanceToManeuverMetres = distanceToNext,
            followingJunctionDistanceMetres = followingDistance,
            maneuverKey = next?.let { "${route.id}:${it.beginShapeIndex}:${it.type}" },
            offRoute = distantFixes >= 3,
            completed = usableFix && remaining < 15.0 && distanceMetres(position, route.points.last()) < 25.0,
            projectedDistanceAlongMetres = nearest.distanceAlongMetres,
            distanceFromRouteMetres = nearest.distanceFromRouteMetres,
            speedLimitMetresPerSecond = route.roadSpeedEstimate?.speedLimitAt(alongMetres),
        )
    }

    private fun nearestPosition(position: Coordinates): Nearest {
        var best = Nearest(Double.POSITIVE_INFINITY, 0.0)
        for (index in 1 until route.points.size) {
            val a = route.points[index - 1]
            val b = route.points[index]
            val latitudeScale = 111_195.0
            val longitudeScale = latitudeScale * cos(position.latitude * PI / 180.0)
            val segmentX = (b.longitude - a.longitude) * longitudeScale
            val segmentY = (b.latitude - a.latitude) * latitudeScale
            val pointX = (position.longitude - a.longitude) * longitudeScale
            val pointY = (position.latitude - a.latitude) * latitudeScale
            val denominator = segmentX * segmentX + segmentY * segmentY
            val fraction = if (denominator == 0.0) 0.0 else ((pointX * segmentX + pointY * segmentY) / denominator).coerceIn(0.0, 1.0)
            val error = sqrt((pointX - segmentX * fraction).pow(2) + (pointY - segmentY * fraction).pow(2))
            if (error < best.distanceFromRouteMetres) {
                best = Nearest(error, cumulative[index - 1] + (cumulative[index] - cumulative[index - 1]) * fraction)
            }
        }
        return best
    }

    private data class Nearest(val distanceFromRouteMetres: Double, val distanceAlongMetres: Double)
}

private fun distanceMetres(a: Coordinates, b: Coordinates): Double {
    val latitudeDelta = (b.latitude - a.latitude) * PI / 180.0
    val longitudeDelta = (b.longitude - a.longitude) * PI / 180.0
    val latitudeA = a.latitude * PI / 180.0
    val latitudeB = b.latitude * PI / 180.0
    val haversine = sin(latitudeDelta / 2).pow(2) + cos(latitudeA) * cos(latitudeB) * sin(longitudeDelta / 2).pow(2)
    return 2 * 6_371_000.0 * kotlin.math.asin(sqrt(min(1.0, haversine)))
}
