package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Direction on the route at its snapped start. */
internal data class RouteDeparture(
    val point: Coordinates,
    val headingDegrees: Int,
    val streetNames: Set<String>,
) {
    fun opposite() = copy(headingDegrees = (headingDegrees + 180) % 360)

    fun matches(other: RouteDeparture): Boolean {
        val headingDifference = abs((headingDegrees - other.headingDegrees + 540) % 360 - 180)
        return headingDifference <= HEADING_TOLERANCE &&
            metresBetween(point, other.point) <= MAXIMUM_SNAP_SHIFT_METRES &&
            (streetNames.isEmpty() || other.streetNames.isEmpty() || streetNames.any { it in other.streetNames })
    }

    companion object {
        const val HEADING_TOLERANCE = 45
        private const val METRES_PER_DEGREE = 111_195.0
        private const val MINIMUM_HEADING_DISTANCE_METRES = 5.0
        private const val MAXIMUM_SNAP_SHIFT_METRES = 2.0

        fun from(route: RoutePlan): RouteDeparture? {
            val start = route.points.firstOrNull() ?: return null
            val endOfDeparture = route.maneuvers.firstOrNull { it.beginShapeIndex > 0 }
                ?.beginShapeIndex?.coerceAtMost(route.points.lastIndex) ?: route.points.lastIndex
            val ahead = (1..endOfDeparture).asSequence().map { route.points[it] }
                .firstOrNull { metresBetween(start, it) >= MINIMUM_HEADING_DISTANCE_METRES } ?: return null
            val heading = Math.toDegrees(atan2(eastDegrees(start, ahead), ahead.latitude - start.latitude))
            val names = route.maneuvers.firstOrNull { it.beginShapeIndex == 0 }?.streetNames.orEmpty()
                .mapNotNull { it.trim().lowercase().takeIf(String::isNotEmpty) }.toSet()
            return RouteDeparture(start, Math.floorMod(heading.roundToInt(), 360), names)
        }

        private fun eastDegrees(start: Coordinates, end: Coordinates): Double =
            (end.longitude - start.longitude) * cos(Math.toRadians((start.latitude + end.latitude) / 2))

        private fun metresBetween(start: Coordinates, end: Coordinates): Double =
            METRES_PER_DEGREE * hypot(eastDegrees(start, end), end.latitude - start.latitude)
    }
}

internal sealed interface RouteSearchHint {
    data class Departure(val direction: RouteDeparture) : RouteSearchHint
    data class Through(val points: List<RouteThroughPoint>) : RouteSearchHint
}
