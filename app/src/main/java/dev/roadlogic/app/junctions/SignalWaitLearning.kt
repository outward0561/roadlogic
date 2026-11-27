package dev.roadlogic.app.junctions

import java.time.Instant
import java.time.ZoneId

/** A direction-specific crossing observation. This is inferred stopped time near the signal. */
internal data class SignalWaitObservation(val approach: SignalApproach, val arrivedMillis: Long, val stoppedSeconds: Double)

internal data class SignalWaitBucket(val approach: SignalApproach, val weekday: Int, val threeHourBlock: Int) {
    val storageKey get() = "${approach.nodeId}/${approach.wayId}/${approach.forward}/$weekday/$threeHourBlock"

    companion object {
        fun from(approach: SignalApproach, atMillis: Long, zone: ZoneId): SignalWaitBucket {
            val local = Instant.ofEpochMilli(atMillis).atZone(zone)
            return SignalWaitBucket(approach, local.dayOfWeek.value, local.hour / 3)
        }
    }
}

internal data class SignalWaitStats(val samples: Int, val meanSeconds: Double, val updatedMillis: Long) {
    fun add(observation: SignalWaitObservation): SignalWaitStats {
        val count = (samples + 1).coerceAtMost(50)
        val mean = meanSeconds + (observation.stoppedSeconds - meanSeconds) / count
        return SignalWaitStats(count, mean, observation.arrivedMillis)
    }

    fun estimate(defaultSeconds: Int, nowMillis: Long): Double? {
        if (samples < 8 || nowMillis - updatedMillis !in 0..MAX_AGE_MILLIS) return null
        // Retain a small prior to keep a few unusual crossings from swinging the estimate.
        return (meanSeconds * samples + defaultSeconds * 4) / (samples + 4)
    }

    companion object {
        const val MAX_AGE_MILLIS = 90L * 24 * 60 * 60 * 1000
    }
}

/** Counts stopped and uninterrupted crossings using continuous, accurate progress on a real route. */
internal class SignalWaitRecorder {
    private data class Target(val approach: SignalApproach, val metresAlong: Double)
    private data class Crossing(
        val arrivedMillis: Long,
        var lastFixMillis: Long,
        var lastDistance: Double,
        var wasStopped: Boolean,
        var stoppedMillis: Long = 0,
    )

    private var targets = emptyList<Target>()
    private var index = 0
    private var crossing: Crossing? = null

    fun start(waits: List<SignalWaitEstimate>, geometryLengthMetres: Double) {
        val distances = waits.map { it.signal.routeFraction * geometryLengthMetres }
        targets = waits.mapIndexedNotNull { i, wait ->
            val at = distances[i]
            val approach = wait.signal.approach ?: return@mapIndexedNotNull null
            // Overlapping observation zones cannot identify which junction caused the stop.
            if (at < 55 || at > geometryLengthMetres - 20 ||
                at - (distances.getOrNull(i - 1) ?: Double.NEGATIVE_INFINITY) < 75 ||
                (distances.getOrNull(i + 1) ?: Double.POSITIVE_INFINITY) - at < 75) null
            else Target(approach, at)
        }
        index = 0
        crossing = null
    }

    fun discardCrossing() {
        crossing = null
    }

    fun update(
        travelledMetres: Double,
        matchErrorMetres: Double,
        accuracyMetres: Float,
        speed: Float?,
        fixTimeMillis: Long?,
        wallTimeMillis: Long,
    ): SignalWaitObservation? {
        if (!travelledMetres.isFinite() || matchErrorMetres !in 0.0..10.0 ||
            accuracyMetres !in 0f..12f || speed == null || speed !in 0f..45f || fixTimeMillis == null) {
            discardCrossing()
            return null
        }
        while (index < targets.size && crossing == null && travelledMetres > targets[index].metresAlong + 20) index++
        val target = targets.getOrNull(index) ?: return null
        val distance = travelledMetres - target.metresAlong
        val active = crossing
        val stopped = speed <= 1.0f && distance in -45.0..5.0
        if (active == null) {
            if (distance in -55.0..-35.0 && speed > 2f) {
                crossing = Crossing(wallTimeMillis, fixTimeMillis, distance, stopped)
            }
            return null
        }

        val elapsed = fixTimeMillis - active.lastFixMillis
        val change = distance - active.lastDistance
        if (elapsed !in 1..6_000 || change < -8 || change > 12 + 45.0 * elapsed / 1_000) {
            discardCrossing()
            return null
        }
        if (active.wasStopped && stopped) active.stoppedMillis += elapsed
        active.lastFixMillis = fixTimeMillis
        active.lastDistance = distance
        active.wasStopped = stopped
        if (active.stoppedMillis > 120_000) {
            discardCrossing()
            return null
        }
        if (distance >= 20 && speed > 2f) {
            index++
            discardCrossing()
            return SignalWaitObservation(target.approach, active.arrivedMillis, active.stoppedMillis / 1_000.0)
        }
        if (distance > 45) discardCrossing()
        return null
    }
}
