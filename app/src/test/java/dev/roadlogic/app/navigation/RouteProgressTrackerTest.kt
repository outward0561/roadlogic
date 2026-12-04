package dev.roadlogic.app.navigation

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.junctions.MappedSignal
import dev.roadlogic.app.junctions.RouteSignalDelay
import dev.roadlogic.app.junctions.CrossTrafficConfidence
import dev.roadlogic.app.junctions.CrossTrafficManoeuvre
import dev.roadlogic.app.junctions.CrossTrafficPassage
import dev.roadlogic.app.junctions.CrossTrafficRouteAnalysis
import dev.roadlogic.app.junctions.SignalWaitEstimate
import dev.roadlogic.app.routing.RouteManeuver
import dev.roadlogic.app.routing.RouteLeg
import dev.roadlogic.app.routing.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteProgressTrackerTest {
    private val route = RoutePlan(
        id = "synthetic-route",
        points = listOf(Coordinates(52.4862, -1.8904), Coordinates(52.4865, -1.89), Coordinates(52.487, -1.889)),
        maneuvers = listOf(
            RouteManeuver(1, "Start", 0, 50.0, null),
            RouteManeuver(26, "Roundabout", 1, 100.0, 3),
            RouteManeuver(4, "Arrive", 2, 0.0, null),
        ),
        distanceMetres = 180.0,
        durationSeconds = 60.0,
    )

    @Test fun advancesProgressAndManeuver() {
        val tracker = RouteProgressTracker(route)
        val start = tracker.update(route.points.first(), nowMillis = 1_000)
        val middle = tracker.update(route.points[1], nowMillis = 2_000)
        assertTrue(middle.distanceRemainingMetres < start.distanceRemainingMetres)
        assertEquals(26, middle.nextManeuver?.type)
        assertEquals("synthetic-route:1:26", middle.maneuverKey)
        assertTrue(middle.followingJunctionDistanceMetres!! > 0.0)
        assertTrue(middle.estimatedArrivalMillis > 2_000)
        assertTrue(tracker.update(route.points.last()).completed)
    }

    @Test fun requiresTwoDistinctAccurateOffRouteFixes() {
        val tracker = RouteProgressTracker(route)
        val far = Coordinates(52.49, -1.90)
        assertFalse(tracker.update(far, 5f, fixTimeMillis = 1_000).offRoute)
        assertFalse(tracker.update(far, 5f, fixTimeMillis = 1_000).offRoute)
        assertFalse(tracker.update(far, 5f, fixTimeMillis = 1_500, fresh = false).offRoute)
        assertTrue(tracker.update(far, 5f, fixTimeMillis = 2_000).offRoute)
        assertFalse(tracker.update(route.points.first(), 5f, fixTimeMillis = 3_000).offRoute)
    }

    @Test fun continuingPastATurnTriggersRecoveryWhileStillCloseToTheRoute() {
        val geometry = listOf(Coordinates(52.0, -1.0), Coordinates(52.001, -1.0), Coordinates(52.001, -0.998))
        val tracker = RouteProgressTracker(route.copy(points = geometry))
        tracker.update(Coordinates(52.00095, -1.0), 4f, headingDegrees = 0.0, fixTimeMillis = 1_000)
        val first = tracker.update(Coordinates(52.00108, -1.0), 4f, headingDegrees = 0.0, fixTimeMillis = 2_000)
        val second = tracker.update(Coordinates(52.00114, -1.0), 4f, headingDegrees = 0.0, fixTimeMillis = 3_000)
        assertTrue(first.positionUncertain)
        assertFalse(first.offRoute)
        assertTrue(second.distanceFromRouteMetres < 18)
        assertTrue(second.offRoute)
        assertEquals(first.distanceRemainingMetres, second.distanceRemainingMetres, 0.1)
    }

    @Test fun anAccurateFixCanFollowThePlannedTurnWithoutARecovery() {
        val geometry = listOf(Coordinates(52.0, -1.0), Coordinates(52.001, -1.0), Coordinates(52.001, -0.998))
        val tracker = RouteProgressTracker(route.copy(points = geometry))
        tracker.update(Coordinates(52.00095, -1.0), 4f, headingDegrees = 0.0, fixTimeMillis = 1_000)
        val turning = tracker.update(Coordinates(52.001, -0.99992), 4f, headingDegrees = 90.0, fixTimeMillis = 2_000)
        assertFalse(turning.positionUncertain)
        assertFalse(turning.offRoute)
    }

    @Test fun interpolatesPositionAlongGeometry() {
        val tracker = RouteProgressTracker(route)
        assertEquals(route.points.first(), tracker.pointAt(0.0))
        assertEquals(route.points.last(), tracker.pointAt(tracker.geometryLengthMetres))
    }

    @Test fun advancesToNextStopWhenTheVehiclePassesTheLegEndpoint() {
        val points = listOf(
            Coordinates(52.0, -1.0),
            Coordinates(52.001, -1.0),
            Coordinates(52.001, -0.999),
        )
        val multiStopRoute = route.copy(
            id = "two-stop-route",
            points = points,
            maneuvers = emptyList(),
            distanceMetres = 220.0,
            durationSeconds = 120.0,
            legs = listOf(
                RouteLeg(0, 0, 1, 110.0, 40.0, points[1]),
                RouteLeg(1, 1, 2, 110.0, 80.0, points[2]),
            ),
        )
        val tracker = RouteProgressTracker(multiStopRoute)

        tracker.update(points[0], 5f, fixTimeMillis = 1_000)
        val atFirstStop = tracker.update(points[1], 5f, fixTimeMillis = 2_000)

        assertEquals(1, atFirstStop.activeLegIndex)
        assertEquals(listOf(0), atFirstStop.arrivedLegIndices)
        assertTrue(atFirstStop.distanceToNextStopMetres!! in 60.0..80.0)
        assertEquals(80.0, atFirstStop.durationToNextStopSeconds!!, 0.1)

        val atFinalStop = tracker.update(points[2], 5f, fixTimeMillis = 3_000)
        assertTrue(atFinalStop.completed)
        assertTrue(atFinalStop.arrivedLegIndices.isEmpty())
    }
    @Test fun poorGpsCannotAdvanceOrDeclareArrival() {
        val tracker = RouteProgressTracker(route)
        val initial = tracker.update(route.points.first(), 5f)
        val noisy = tracker.update(route.points.last(), 200f)
        assertEquals(initial.distanceRemainingMetres, noisy.distanceRemainingMetres, 0.01)
        assertFalse(noisy.completed)
        repeat(4) { assertFalse(tracker.update(Coordinates(52.49, -1.90), Float.NaN).offRoute) }
    }

    @Test fun leavingDestinationDoesNotKeepReportingArrival() {
        val tracker = RouteProgressTracker(route)
        assertTrue(tracker.update(route.points.last(), 5f).completed)
        assertFalse(tracker.update(Coordinates(52.49, -1.90), 5f).completed)
    }

    @Test fun goodFixResumesProgressAfterGpsLoss() {
        val tracker = RouteProgressTracker(route)
        tracker.update(route.points.first(), 5f)
        tracker.update(route.points.last(), 150f)
        assertTrue(tracker.update(route.points.last(), 5f).completed)
    }
    @Test fun remainingEtaIncludesOnlyUpcomingSignalDelays() {
        val estimate = RouteSignalDelay(listOf(SignalWaitEstimate(MappedSignal(null, 0.5, 1), 15.0, 13.0, false)), 0)
        val tracker = RouteProgressTracker(route.copy(signalDelay = estimate))
        val before = tracker.update(tracker.pointAt(tracker.geometryLengthMetres * 0.25))
        val after = tracker.update(tracker.pointAt(tracker.geometryLengthMetres * 0.75))
        assertEquals(58.0, before.durationRemainingSeconds, 0.05)
        assertEquals(15.0, after.durationRemainingSeconds, 0.05)
    }

    @Test fun remainingEtaIncludesOnlyUpcomingCrossTrafficWaits() {
        val estimate = CrossTrafficRouteAnalysis(
            listOf(CrossTrafficPassage(
                nodeId = 42,
                manoeuvre = CrossTrafficManoeuvre.RIGHT_FROM_MINOR,
                mainRoadClass = "primary",
                lanes = 2,
                routeFraction = 0.5,
                expectedWaitSeconds = 40.0,
                additionalSeconds = 32.5,
                trafficSource = "fixture",
                confidence = CrossTrafficConfidence.MAPPED_ROAD_TOPOLOGY,
            )),
        )
        val tracker = RouteProgressTracker(route.copy(usesStockValhallaSpeeds = true, crossTraffic = estimate))
        val before = tracker.update(tracker.pointAt(tracker.geometryLengthMetres * 0.25))
        val after = tracker.update(tracker.pointAt(tracker.geometryLengthMetres * 0.75))
        assertEquals(77.5, before.durationRemainingSeconds, 0.05)
        assertEquals(15.0, after.durationRemainingSeconds, 0.05)
    }

}
