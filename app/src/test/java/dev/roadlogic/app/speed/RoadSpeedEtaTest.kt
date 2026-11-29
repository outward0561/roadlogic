package dev.roadlogic.app.speed

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RouteManeuver
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RoutingMode
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.routing.RouteScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadSpeedEtaTest {
    @Test fun parsesUKSpeedValuesAndDoesNotApplyConditionalLimitsUnconditionally() {
        assertEquals(30 * 0.44704, SpeedLimitParser.parseValue("30")!!, 1e-6)
        assertEquals(50 / 3.6, SpeedLimitParser.parseValue("50 km/h")!!, 1e-6)
        assertEquals(60 * 0.44704, SpeedLimitParser.parseValue("GB:nsl_single")!!, 1e-6)
        assertEquals(70 * 0.44704, SpeedLimitParser.parseValue("GB:motorway")!!, 1e-6)
        assertNull(SpeedLimitParser.parseValue("30 mph @ (Mo-Fr 07:00-09:00)"))
        assertNull(SpeedLimitParser.metresPerSecond(mapOf("maxspeed" to "30", "maxspeed:conditional" to "20"), RoadDirection.FORWARD))
        assertEquals(20 * 0.44704, SpeedLimitParser.metresPerSecond(
            mapOf("maxspeed" to "30", "maxspeed:forward" to "20", "maxspeed:backward" to "40"),
            RoadDirection.FORWARD,
        )!!, 1e-6)
        assertEquals(40 * 0.44704, SpeedLimitParser.metresPerSecond(
            mapOf("maxspeed" to "30", "maxspeed:forward" to "20", "maxspeed:backward" to "40"),
            RoadDirection.BACKWARD,
        )!!, 1e-6)
    }

    @Test fun usesPostedLimitAndValhallaManeuverTimesForUnmappedSegments() {
        val route = route(
            points = listOf(Coordinates(0.0, 0.0), Coordinates(0.0, 0.001), Coordinates(0.0, 0.002)),
            duration = 100.0,
            maneuvers = listOf(
                RouteManeuver(1, "First", 0, 111.0, null, endShapeIndex = 1, durationSeconds = 40.0),
                RouteManeuver(1, "Second", 1, 111.0, null, endShapeIndex = 2, durationSeconds = 60.0),
            ),
        )
        val estimate = RoadSpeedEtaCalculator.estimate(
            route,
            matchedEdges = listOf(MatchedRoadEdge(7, 20 * 0.44704), MatchedRoadEdge(null, null)),
            calmingFeatures = emptyList(),
        )
        assertEquals(20 * 0.44704, estimate.speedLimitAt(10.0)!!, 1e-6)
        assertEquals(60.0 + 111.195 / (20 * 0.44704), estimate.durationSeconds, 0.1)
        assertTrue(estimate.speedLimitCoverage in 0.49..0.51)
    }

    @Test fun trafficCalmingAddsAccelerationAndBrakingTimeAndGroupsCloseFeatures() {
        val points = listOf(Coordinates(0.0, 0.0), Coordinates(0.0, 0.01))
        val route = route(points, duration = 100.0)
        val length = 1_111.95
        val mapped = listOf(MatchedRoadEdge(1, 30 * 0.44704))
        val single = RoadSpeedEtaCalculator.estimate(
            route, mapped, listOf(MatchedCalmingFeature(101, length / 2, TrafficCalmingType.BUMP)),
        )
        assertTrue(single.bumpDelaySeconds > 0.0)
        assertEquals(1, single.bumpCount)
        assertEquals(single.durationSeconds, single.remainingSeconds(0.0), 0.001)
        assertTrue(single.remainingSeconds(length * 0.75) < single.durationSeconds)

        val close = RoadSpeedEtaCalculator.estimate(
            route, mapped,
            listOf(
                MatchedCalmingFeature(102, length / 2, TrafficCalmingType.BUMP),
                MatchedCalmingFeature(103, length / 2 + 5.0, TrafficCalmingType.HUMP),
            ),
        )
        val far = RoadSpeedEtaCalculator.estimate(
            route, mapped,
            listOf(
                MatchedCalmingFeature(104, length / 4, TrafficCalmingType.BUMP),
                MatchedCalmingFeature(105, length * 0.75, TrafficCalmingType.BUMP),
            ),
        )
        assertEquals(1, close.bumpImpacts.size)
        assertEquals(2, far.bumpImpacts.size)
        assertEquals(2, close.bumpCount)
    }

    @Test fun matcherHonoursDirectionAndAssociatesCalmingFeaturesWithVehicleWay() {
        val start = Coordinates(52.0, -1.0)
        val end = Coordinates(52.0, -0.99)
        val segment = OsmSpeedSegment(42, 0, start, end)
        val feature = OsmCalmingFeature(9, Coordinates(52.0, -0.995), TrafficCalmingType.TABLE, setOf(42))
        val data = BundledRoadAttributes(
            "2026-01-01",
            mapOf(42L to mapOf("maxspeed" to "30", "maxspeed:forward" to "20", "maxspeed:backward" to "40")),
            listOf(segment), listOf(feature), emptyList(),
        )
        val eastbound = RoadSpeedMatcher.match(route(listOf(start, end), 100.0), data)
        assertEquals(20 * 0.44704, eastbound.edges.single().speedLimitMetresPerSecond!!, 1e-6)
        assertEquals(1, eastbound.calmingFeatures.size)
        val westbound = RoadSpeedMatcher.match(route(listOf(end, start), 100.0), data)
        assertEquals(40 * 0.44704, westbound.edges.single().speedLimitMetresPerSecond!!, 1e-6)
    }

    @Test fun conditionalAndRestrictedRoadTagsDoNotYieldUsableLimits() {
        assertNotNull(TrafficCalmingType.fromOsm("bump"))
        assertNull(TrafficCalmingType.fromOsm("chicane"))
        assertNull(SpeedLimitParser.metresPerSecond(
            mapOf("maxspeed" to "30", "motor_vehicle" to "no"), RoadDirection.FORWARD,
        ))
    }

    @Test fun routeRankingUsesTheModeledRoadSpeedDuration() {
        val slowLimitRoute = route(
            listOf(Coordinates(0.0, 0.0), Coordinates(0.0, 0.01)), duration = 60.0,
        ).copy(id = "slow-limit")
        val alternate = route(
            listOf(Coordinates(0.001, 0.0), Coordinates(0.001, 0.01)), duration = 120.0,
        ).copy(id = "alternate")
        val modeled = RoadSpeedEtaCalculator.estimate(
            slowLimitRoute, listOf(MatchedRoadEdge(42, 2.0)), emptyList(),
        )
        val routes = RouteScorer.rank(
            listOf(slowLimitRoute.copy(roadSpeedEstimate = modeled), alternate),
            RoutingPreferences(mode = RoutingMode.FASTEST),
        )
        assertEquals("alternate", routes.first().id)
        assertTrue(slowLimitRoute.copy(roadSpeedEstimate = modeled).realisticDurationSeconds > alternate.durationSeconds)
    }

    private fun route(
        points: List<Coordinates>,
        duration: Double,
        maneuvers: List<RouteManeuver> = emptyList(),
    ) = RoutePlan("test", points, maneuvers, 1_111.95, duration)
}
