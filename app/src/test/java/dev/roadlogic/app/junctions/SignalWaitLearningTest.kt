package dev.roadlogic.app.junctions

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SignalWaitLearningTest {
    private val approach = SignalApproach(12, 20, true)
    private val start = Instant.parse("2026-11-23T08:00:00Z").toEpochMilli()

    @Test fun weekdayTimeAndDirectionAreSeparate() {
        val zone = ZoneId.of("Europe/London")
        val bucket = SignalWaitBucket.from(approach, start, zone)
        assertEquals(1, bucket.weekday)
        assertEquals(2, bucket.threeHourBlock)
        assertNotEquals(bucket, SignalWaitBucket.from(approach.copy(forward = false), start, zone))
        assertNotEquals(bucket, SignalWaitBucket.from(approach, start + 3 * 3_600_000L, zone))
        assertNotEquals(bucket, SignalWaitBucket.from(approach, start + 86_400_000L, zone))
    }

    @Test fun uninterruptedTripsContributeZeroAndSparseOrOldHistoryFallsBack() {
        var stats = SignalWaitStats(0, 0.0, 0)
        repeat(7) { stats = stats.add(SignalWaitObservation(approach, start, 30.0)) }
        assertNull(stats.estimate(15, start))
        stats = stats.add(SignalWaitObservation(approach, start, 0.0))
        assertEquals(22.5, stats.estimate(15, start)!!, 0.001)
        assertNull(stats.estimate(15, start + SignalWaitStats.MAX_AGE_MILLIS + 1))
    }

    @Test fun recorderMeasuresStoppedIntervalsAndRejectsInterruptedCrossings() {
        val wait = SignalWaitEstimate(MappedSignal(approach, 0.5, 1), 15.0, 13.0, false)
        val recorder = SignalWaitRecorder()
        fun fix(t: Long, position: Double, speed: Float, error: Double = 2.0) =
            recorder.update(position, error, 4f, speed, t, start + t)

        recorder.start(listOf(wait), 200.0)
        assertNull(fix(1_000, 55.0, 8f))
        assertNull(fix(4_000, 87.0, 0f))
        assertNull(fix(8_000, 87.0, 0f))
        assertNull(fix(11_000, 107.0, 7f))
        val crossing = fix(13_000, 122.0, 8f)!!
        assertEquals(approach, crossing.approach)
        assertEquals(4.0, crossing.stoppedSeconds, 0.0)

        recorder.start(listOf(wait), 200.0)
        assertNull(fix(1_000, 55.0, 8f))
        assertNull(fix(4_000, 87.0, 0f, error = 35.0))
        assertNull(fix(8_000, 122.0, 8f))
    }
}
