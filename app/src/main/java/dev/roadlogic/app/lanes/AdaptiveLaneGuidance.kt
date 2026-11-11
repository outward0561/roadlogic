package dev.roadlogic.app.lanes

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class JunctionComplexity { SIMPLE, NORMAL, COMPLEX }
enum class LaneWarningStage { HIDDEN, EARLY_PREVIEW, PREPARATION, FINAL }

data class LaneGuidancePreferences(
    val enabled: Boolean = true,
    val preparationTimeSeconds: Double = 60.0,
    val alwaysShowUpcoming: Boolean = false,
    val complexityAdjustmentEnabled: Boolean = true,
    val diagramScale: Double = 1.0,
)

data class SpeedEstimate(
    val metresPerSecond: Double,
    val accelerationMetresPerSecondSquared: Double,
)

data class AdaptiveLaneGuidanceState(
    val stage: LaneWarningStage,
    val showLanes: Boolean,
    val estimatedTimeToDecisionSeconds: Double,
    val estimatedDistanceToDecisionMetres: Double,
    val speed: SpeedEstimate,
    val complexity: JunctionComplexity,
    val diagramScale: Double = 1.0,
    val timingIsEstimate: Boolean = true,
)

/** Smooths noisy GPS speed while retaining short-term acceleration/deceleration. */
class GpsSpeedEstimator {
    private data class Sample(val timeMillis: Long, val rawSpeed: Double)
    private val samples = ArrayDeque<Sample>()
    private var smoothedSpeed = 0.0
    private var hasSpeed = false

    fun update(
        speedMetresPerSecond: Float?,
        accuracyMetres: Float,
        timeMillis: Long,
        speedAccuracyMetresPerSecond: Float? = null,
    ): SpeedEstimate {
        val raw = speedMetresPerSecond?.toDouble()?.takeIf {
            it.isFinite() && it in 0.0..55.0 && accuracyMetres.isFinite() && accuracyMetres in 0f..60f &&
                (speedAccuracyMetresPerSecond == null || (speedAccuracyMetresPerSecond.isFinite() && speedAccuracyMetresPerSecond in 0f..5f))
        }
        if (raw != null && (samples.lastOrNull()?.timeMillis ?: Long.MIN_VALUE) < timeMillis) {
            val previous = samples.lastOrNull()
            val elapsed = previous?.let { ((timeMillis - it.timeMillis) / 1_000.0).coerceAtLeast(0.1) } ?: 1.0
            // Ignore a single implausible jump; a later consistent measurement can still move the filter.
            val isSpike = previous != null && abs(raw - previous.rawSpeed) > 18.0 && elapsed <= 1.5
            if (!isSpike) {
                samples.addLast(Sample(timeMillis, raw))
                while (samples.size > 5) samples.removeFirst()
                smoothedSpeed = if (!hasSpeed) raw else smoothedSpeed + 0.42 * (raw - smoothedSpeed)
                hasSpeed = true
            }
        }
        val oldest = samples.firstOrNull()
        val newest = samples.lastOrNull()
        val elapsedSeconds = if (oldest != null && newest != null) ((newest.timeMillis - oldest.timeMillis) / 1_000.0).coerceAtLeast(1.0) else 1.0
        val acceleration = if (oldest != null && newest != null && samples.size >= 2) {
            ((newest.rawSpeed - oldest.rawSpeed) / elapsedSeconds).coerceIn(-2.5, 2.5)
        } else 0.0
        return SpeedEstimate(smoothedSpeed, acceleration)
    }

    fun reset() {
        samples.clear()
        smoothedSpeed = 0.0
        hasSpeed = false
    }
}

object LaneDecisionTiming {
    private const val SIMPLE_LEAD_METRES = 40.0
    private const val NORMAL_LEAD_METRES = 120.0
    private const val COMPLEX_LEAD_METRES = 300.0
    private const val MOTORWAY_SPLIT_LEAD_METRES = 500.0
    private const val MIN_PREDICTED_SPEED_MPS = 1.2

    fun complexity(
        laneCount: Int,
        isRoundabout: Boolean,
        followingJunctionDistanceMetres: Double?,
        motorwaySplit: Boolean = false,
    ): JunctionComplexity = when {
        motorwaySplit || laneCount >= 4 || (followingJunctionDistanceMetres != null && followingJunctionDistanceMetres <= 450.0) -> JunctionComplexity.COMPLEX
        isRoundabout || laneCount >= 2 || (followingJunctionDistanceMetres != null && followingJunctionDistanceMetres <= 900.0) -> JunctionComplexity.NORMAL
        else -> JunctionComplexity.SIMPLE
    }

    fun preparationSeconds(complexity: JunctionComplexity, preferences: LaneGuidancePreferences): Double {
        val base = preferences.preparationTimeSeconds.coerceIn(20.0, 180.0)
        if (!preferences.complexityAdjustmentEnabled) return base
        return when (complexity) {
            JunctionComplexity.SIMPLE -> (base - 15.0).coerceAtLeast(20.0)
            JunctionComplexity.NORMAL -> base
            JunctionComplexity.COMPLEX -> (base + 30.0).coerceAtMost(210.0)
        }
    }

    fun estimatedDecisionLeadMetres(complexity: JunctionComplexity, motorwaySplit: Boolean = false): Double =
        if (motorwaySplit) MOTORWAY_SPLIT_LEAD_METRES else when (complexity) {
            JunctionComplexity.SIMPLE -> SIMPLE_LEAD_METRES
            JunctionComplexity.NORMAL -> NORMAL_LEAD_METRES
            JunctionComplexity.COMPLEX -> COMPLEX_LEAD_METRES
        }

    /** Constant-speed illustration used by settings previews and deterministic tests. */
    fun warningDistanceMetres(speedMetresPerSecond: Double, preparationSeconds: Double): Double =
        speedMetresPerSecond.coerceAtLeast(0.0) * preparationSeconds.coerceAtLeast(0.0)

    fun estimatedTimeToDecisionSeconds(
        distanceMetres: Double,
        speed: SpeedEstimate,
        accelerationHorizonSeconds: Double = 8.0,
    ): Double {
        var remaining = distanceMetres.coerceAtLeast(0.0)
        if (remaining == 0.0) return 0.0
        var velocity = speed.metresPerSecond.coerceIn(0.0, 55.0)
        val acceleration = speed.accelerationMetresPerSecondSquared.coerceIn(-2.5, 2.5)
        val stepSeconds = 0.5
        val steps = (accelerationHorizonSeconds.coerceIn(0.0, 20.0) / stepSeconds).toInt()
        var elapsed = 0.0
        repeat(steps) {
            val nextVelocity = (velocity + acceleration * stepSeconds).coerceAtLeast(MIN_PREDICTED_SPEED_MPS)
            val travelled = (velocity + nextVelocity) * 0.5 * stepSeconds
            if (travelled >= remaining) return elapsed + stepSeconds * (remaining / travelled)
            remaining -= travelled
            velocity = nextVelocity
            elapsed += stepSeconds
        }
        return elapsed + remaining / max(velocity, MIN_PREDICTED_SPEED_MPS)
    }
}

/** Holds a displayed lane warning stable for one manoeuvre, even if GPS speed jitters. */
class AdaptiveLaneGuidanceController {
    private val speedEstimator = GpsSpeedEstimator()
    private var currentManeuverKey: String? = null
    private var stage = LaneWarningStage.HIDDEN

    fun update(
        maneuverKey: String?,
        distanceToManeuverMetres: Double?,
        followingJunctionDistanceMetres: Double?,
        measuredSpeedMetresPerSecond: Float?,
        accuracyMetres: Float,
        laneCount: Int,
        isRoundabout: Boolean,
        motorwaySplit: Boolean,
        hasUsableLaneData: Boolean,
        preferences: LaneGuidancePreferences,
        timeMillis: Long,
        speedAccuracyMetresPerSecond: Float? = null,
    ): AdaptiveLaneGuidanceState {
        val speed = speedEstimator.update(measuredSpeedMetresPerSecond, accuracyMetres, timeMillis, speedAccuracyMetresPerSecond)
        val complexity = LaneDecisionTiming.complexity(laneCount, isRoundabout, followingJunctionDistanceMetres, motorwaySplit)
        val leadDistance = LaneDecisionTiming.estimatedDecisionLeadMetres(complexity, motorwaySplit)
        val decisionDistance = ((distanceToManeuverMetres ?: Double.POSITIVE_INFINITY) - leadDistance).coerceAtLeast(0.0)
        val timeToDecision = LaneDecisionTiming.estimatedTimeToDecisionSeconds(decisionDistance, speed)

        if (maneuverKey != currentManeuverKey) {
            currentManeuverKey = maneuverKey
            stage = LaneWarningStage.HIDDEN
        }
        if (maneuverKey == null || !preferences.enabled || !hasUsableLaneData) {
            stage = LaneWarningStage.HIDDEN
        } else {
            val preparation = LaneDecisionTiming.preparationSeconds(complexity, preferences)
            val targetStage = when {
                timeToDecision <= 15.0 -> LaneWarningStage.FINAL
                timeToDecision <= preparation -> LaneWarningStage.PREPARATION
                timeToDecision <= preparation * 1.5 || preferences.alwaysShowUpcoming -> LaneWarningStage.EARLY_PREVIEW
                else -> LaneWarningStage.HIDDEN
            }
            // Never hide or downgrade a diagram for this manoeuvre after it has appeared.
            if (targetStage.ordinal > stage.ordinal) stage = targetStage
        }
        return AdaptiveLaneGuidanceState(
            stage = stage,
            showLanes = stage != LaneWarningStage.HIDDEN && preferences.enabled && hasUsableLaneData,
            estimatedTimeToDecisionSeconds = timeToDecision,
            estimatedDistanceToDecisionMetres = decisionDistance,
            speed = speed,
            complexity = complexity,
            diagramScale = preferences.diagramScale.coerceIn(0.75, 1.5),
        )
    }

    fun reset() {
        currentManeuverKey = null
        stage = LaneWarningStage.HIDDEN
        speedEstimator.reset()
    }
}
