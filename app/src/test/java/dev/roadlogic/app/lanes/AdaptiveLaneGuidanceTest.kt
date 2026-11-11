package dev.roadlogic.app.lanes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class AdaptiveLaneGuidanceTest {
    @Test fun preparationDistanceScalesWithMeasuredSpeed() {
        val speedsMph = listOf(10.0, 30.0, 50.0, 70.0)
        val distances = speedsMph.map { LaneDecisionTiming.warningDistanceMetres(it * 0.44704, 60.0) }
        assertEquals(listOf(0.17, 0.5, 0.83, 1.17), distances.map { (it / 1_609.344 * 100).roundToInt() / 100.0 })

        speedsMph.forEachIndexed { index, mph ->
            val controller = AdaptiveLaneGuidanceController()
            val speed = (mph * 0.44704).toFloat()
            val state = controller.update(
                maneuverKey = "route:m$index",
                distanceToManeuverMetres = distances[index] * 0.99 + 120.0,
                followingJunctionDistanceMetres = null,
                measuredSpeedMetresPerSecond = speed,
                accuracyMetres = 5f,
                laneCount = 2,
                isRoundabout = false,
                motorwaySplit = false,
                hasUsableLaneData = true,
                preferences = LaneGuidancePreferences(preparationTimeSeconds = 60.0),
                timeMillis = 1_000,
            )
            assertEquals(JunctionComplexity.NORMAL, state.complexity)
            assertEquals(LaneWarningStage.PREPARATION, state.stage)
        }
    }

    @Test fun accelerationMovesThePredictedDecisionTimeEarlier() {
        val controller = AdaptiveLaneGuidanceController()
        val base = input("route:m1", distance = 1_400.0, speed = 10f)
        val first = controller.update(timeMillis = 1_000, input = base)
        val accelerating = controller.update(timeMillis = 2_000, input = base.copy(speed = 20f))
        assertTrue(accelerating.estimatedTimeToDecisionSeconds < first.estimatedTimeToDecisionSeconds)
        assertTrue(accelerating.speed.accelerationMetresPerSecondSquared > 0.0)
    }

    @Test fun decelerationAndStopStartDoNotHideAnAlreadyShownDiagram() {
        val controller = AdaptiveLaneGuidanceController()
        val base = input("route:m1", distance = 1_000.0, speed = 20f)
        val initial = controller.update(timeMillis = 1_000, input = base)
        val slower = controller.update(timeMillis = 2_000, input = base.copy(speed = 1f))
        val stopped = controller.update(timeMillis = 3_000, input = base.copy(speed = 0f))
        assertEquals(LaneWarningStage.PREPARATION, initial.stage)
        assertEquals(initial.stage, slower.stage)
        assertEquals(initial.stage, stopped.stage)
    }

    @Test fun congestionAfterPreviewKeepsTheLaneWarningStable() {
        val controller = AdaptiveLaneGuidanceController()
        val base = input("route:m1", distance = 2_300.0, speed = 25f)
        val beforeQueue = controller.update(timeMillis = 1_000, input = base)
        val queue = controller.update(timeMillis = 2_000, input = base.copy(speed = 2f))
        assertTrue(beforeQueue.showLanes)
        assertEquals(beforeQueue.stage, queue.stage)
    }

    @Test fun closelySpacedJunctionsIncreasePreparationTime() {
        val state = AdaptiveLaneGuidanceController().update(
            timeMillis = 1_000,
            input = input("route:m1", distance = 2_000.0, speed = 20f).copy(followingDistance = 300.0),
        )
        assertEquals(JunctionComplexity.COMPLEX, state.complexity)
        assertEquals(LaneWarningStage.PREPARATION, state.stage)
        assertEquals(90.0, LaneDecisionTiming.preparationSeconds(state.complexity, LaneGuidancePreferences()), 0.0)
        assertEquals(60.0, LaneDecisionTiming.preparationSeconds(
            state.complexity,
            LaneGuidancePreferences(complexityAdjustmentEnabled = false),
        ), 0.0)
    }

    @Test fun missingLaneDataUsesNoLaneDiagram() {
        val state = AdaptiveLaneGuidanceController().update(
            timeMillis = 1_000,
            input = input("route:m1", distance = 100.0, speed = 5f).copy(hasLanes = false),
        )
        assertEquals(LaneWarningStage.HIDDEN, state.stage)
        assertFalse(state.showLanes)
    }

    @Test fun lowAccuracySpeedIsIgnored() {
        val estimator = GpsSpeedEstimator()
        val state = estimator.update(30f, 90f, 1_000)
        val inaccurateSpeed = estimator.update(20f, 5f, 2_000, speedAccuracyMetresPerSecond = 6f)
        assertEquals(0.0, state.metresPerSecond, 0.0)
        assertEquals(0.0, state.accelerationMetresPerSecondSquared, 0.0)
        assertEquals(0.0, inaccurateSpeed.metresPerSecond, 0.0)
    }

    @Test fun changingRouteNearJunctionResetsTheWarningStage() {
        val controller = AdaptiveLaneGuidanceController()
        val near = input("route-a:m1", distance = 200.0, speed = 10f)
        val final = controller.update(timeMillis = 1_000, input = near)
        val farOnNewRoute = controller.update(timeMillis = 2_000, input = near.copy(key = "route-b:m1", distance = 4_000.0))
        assertEquals(LaneWarningStage.FINAL, final.stage)
        assertEquals(LaneWarningStage.HIDDEN, farOnNewRoute.stage)
    }

    @Test fun alwaysShowAndDisabledSettingsAreRespected() {
        val controller = AdaptiveLaneGuidanceController()
        val base = input("route:m1", distance = 10_000.0, speed = 10f)
        val preview = controller.update(
            timeMillis = 1_000,
            input = base.copy(preferences = LaneGuidancePreferences(alwaysShowUpcoming = true)),
        )
        assertEquals(LaneWarningStage.EARLY_PREVIEW, preview.stage)
        val disabled = controller.update(
            timeMillis = 2_000,
            input = base.copy(key = "route:m2", preferences = LaneGuidancePreferences(enabled = false)),
        )
        assertFalse(disabled.showLanes)
    }

    private data class Input(
        val key: String,
        val distance: Double,
        val speed: Float,
        val followingDistance: Double? = null,
        val hasLanes: Boolean = true,
        val preferences: LaneGuidancePreferences = LaneGuidancePreferences(),
    )

    private fun input(key: String, distance: Double, speed: Float) = Input(key, distance, speed)

    private fun AdaptiveLaneGuidanceController.update(timeMillis: Long, input: Input) = update(
        maneuverKey = input.key,
        distanceToManeuverMetres = input.distance,
        followingJunctionDistanceMetres = input.followingDistance,
        measuredSpeedMetresPerSecond = input.speed,
        accuracyMetres = 5f,
        laneCount = 2,
        isRoundabout = false,
        motorwaySplit = false,
        hasUsableLaneData = input.hasLanes,
        preferences = input.preferences,
        timeMillis = timeMillis,
    )
}
