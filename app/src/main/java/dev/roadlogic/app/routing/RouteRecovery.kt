package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.navigation.bearingBetween
import dev.roadlogic.app.navigation.bearingDifference
import dev.roadlogic.app.navigation.distanceBetween

/** Recognise a u-turn or an early out-and-back along the same road, including via a roundabout. */
internal fun RoutePlan.hasEarlyDoubleBack(): Boolean {
    val turnarounds = maneuvers.filter { it.type == 12 || it.type == 13 }.mapTo(hashSetOf()) { it.beginShapeIndex }
    data class Sample(val point: Coordinates, val bearing: Double, val distance: Double)
    val driven = mutableListOf<Sample>()
    var distance = 0.0
    var sampleAt = 0.0
    var opposingSamples = 0
    for (index in 1 until points.size) {
        if (distance > 1_500) break
        if (index - 1 in turnarounds && distance <= 750) return true
        val first = points[index - 1]
        val second = points[index]
        val bearing = bearingBetween(first, second) ?: continue
        val end = distance + distanceBetween(first, second)
        while (sampleAt <= minOf(end, 1_500.0)) {
            val fraction = (sampleAt - distance) / (end - distance)
            val point = Coordinates(
                first.latitude + (second.latitude - first.latitude) * fraction,
                first.longitude + (second.longitude - first.longitude) * fraction,
            )
            val overlaps = driven.any {
                it.distance <= 750 && sampleAt - it.distance >= 42 &&
                    bearingDifference(bearing, it.bearing) >= 145 && distanceBetween(point, it.point) <= 11
            }
            opposingSamples = if (overlaps) opposingSamples + 1 else 0
            if (opposingSamples >= 2) return true
            driven += Sample(point, bearing, sampleAt)
            sampleAt += 15
        }
        distance = end
    }
    return false
}

internal fun RoutePlan.leavesInDirection(heading: Double?): Boolean {
    val departure = RouteDeparture.from(this)
    return heading == null || departure == null || bearingDifference(heading, departure.headingDegrees.toDouble()) <= 60.0
}

internal class RecoveryRetry {
    private var nextAttemptAt = 0L
    private var failures = 0

    fun ready(now: Long) = now >= nextAttemptAt

    fun failed(now: Long, rateLimitMillis: Long? = null) {
        failures = (failures + 1).coerceAtMost(3)
        nextAttemptAt = now + (rateLimitMillis ?: (2_000L shl (failures - 1)))
    }

    fun reset() {
        failures = 0
        nextAttemptAt = 0
    }
}
