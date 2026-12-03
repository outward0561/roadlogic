package dev.roadlogic.app.navigation

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.LocationFix
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot

internal const val METRES_PER_DEGREE = 111_195.0

internal fun distanceBetween(first: Coordinates, second: Coordinates): Double =
    METRES_PER_DEGREE * hypot(second.latitude - first.latitude, eastDegrees(first, second))

internal fun bearingBetween(first: Coordinates, second: Coordinates): Double? {
    val east = eastDegrees(first, second)
    val north = second.latitude - first.latitude
    if (east == 0.0 && north == 0.0) return null
    return (Math.toDegrees(atan2(east, north)) + 360.0) % 360.0
}

internal fun bearingDifference(first: Double, second: Double): Double =
    kotlin.math.abs((first - second + 540.0) % 360.0 - 180.0)

private fun eastDegrees(first: Coordinates, second: Coordinates): Double =
    ((second.longitude - first.longitude + 540) % 360 - 180) * cos(Math.toRadians((first.latitude + second.latitude) / 2))

internal fun LocationFix.isFresh(now: Long): Boolean =
    elapsedRealtimeMillis?.let { now - it in 0..6_000 } == true

/** Observed course for matching and routing. A stopped car has no new course. */
internal class TravelCourse {
    private var reference: LocationFix? = null
    var lastHeading: Double? = null
        private set

    fun reset() {
        reference = null
        lastHeading = null
    }

    fun update(fix: LocationFix, now: Long): Double? {
        if (!fix.isFresh(now) || fix.accuracyMetres !in 0f..25f) return null
        val past = reference
        val time = requireNotNull(fix.elapsedRealtimeMillis)
        val age = past?.elapsedRealtimeMillis?.let { time - it }
        val speed = fix.speedMetresPerSecond?.takeIf {
            it in 0f..65f && (fix.speedAccuracyMetresPerSecond ?: 0f) in 0f..4f
        }
        val gpsCourse = fix.bearingDegrees?.takeIf {
            it in 0f..360f && (speed ?: 0f) >= 2.5f && (fix.bearingAccuracyDegrees ?: 0f) in 0f..30f
        }?.toDouble()?.rem(360.0)
        val distance = past?.let { distanceBetween(it.coordinates, fix.coordinates) } ?: 0.0
        val threshold = maxOf(8.0, fix.accuracyMetres + (past?.accuracyMetres ?: 0f).toDouble())
        val derived = if (past != null && age != null && age in 500..5_000 &&
            (speed == null || speed >= 2f) && distance >= threshold && distance * 1_000 / age in 2.5..65.0) {
            bearingBetween(past.coordinates, fix.coordinates)
        } else null
        if (past == null || age != null && age > 5_000 || distance >= threshold) reference = fix
        return (gpsCourse ?: derived).also { if (it != null) lastHeading = it }
    }
}
