package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.lanes.LaneConfidence
import dev.roadlogic.app.lanes.LaneDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ValhallaRouteParserTest {
    private val encodedShape = "obobcB~dkrBwQ_Xg^o}@"

    @Test fun readsValhallaBitMasksAndNumericActiveDirections() {
        val payload = """
            {"trip":{"summary":{"length":0.2,"time":60},"legs":[{
              "shape":"$encodedShape","maneuvers":[
                {"type":26,"instruction":"Take the third exit.","begin_shape_index":1,"length":0.1,
                 "roundabout_exit_count":3,"lanes":[{"directions":10},{"directions":2},{"directions":64}]},
                {"type":10,"instruction":"Turn right.","begin_shape_index":2,"length":0,
                 "lanes":[{"directions":2},{"directions":66,"valid":64},{"directions":64,"active":64}]}
              ]}]}}
        """.trimIndent()
        val maneuvers = ValhallaRouteParser.parse(payload).routes.single().maneuvers
        val roundabout = maneuvers.first().laneGuidance!!
        assertEquals(LaneConfidence.MEDIUM, roundabout.confidence)
        assertEquals(listOf(LaneDirection.LEFT, LaneDirection.STRAIGHT), roundabout.lanes.first().directions)
        assertEquals(emptySet<Int>(), roundabout.recommendedLaneIndices)
        val rightTurn = maneuvers.last().laneGuidance!!
        assertEquals(LaneConfidence.HIGH, rightTurn.confidence)
        assertEquals(true, rightTurn.lanes[1].valid)
        assertEquals(setOf(2), rightTurn.recommendedLaneIndices)
        assertEquals("Use the right lane.", rightTurn.laneAdvice())
    }

    @Test fun decodesSixDigitGeometry() {
        assertEquals(
            listOf(Coordinates(52.4862, -1.8904), Coordinates(52.4865, -1.89), Coordinates(52.487, -1.889)),
            Polyline6.decode(encodedShape),
        )
    }

    @Test fun parsesSeveralTripLegsAndOffsetsManeuversIntoSharedGeometry() {
        val first = listOf(Coordinates(52.0, -1.0), Coordinates(52.001, -1.0))
        val second = listOf(first.last(), Coordinates(52.001, -0.999))
        val response = """
            {"trip":{"summary":{"length":0.2,"time":120},"legs":[
              {"summary":{"length":0.06,"time":40},"shape":"${Polyline6.encode(first)}","maneuvers":[
                {"type":1,"instruction":"Reach stop one.","begin_shape_index":0,"end_shape_index":1,"length":0.06}]},
              {"summary":{"length":0.14,"time":80},"shape":"${Polyline6.encode(second)}","maneuvers":[
                {"type":1,"instruction":"Continue to stop two.","begin_shape_index":0,"end_shape_index":1,"length":0.14}]}
            ]}}
        """.trimIndent()

        val route = ValhallaRouteParser.parse(response).routes.single()

        assertEquals(listOf(first[0], first[1], second[1]), route.points)
        assertEquals(2, route.legs.size)
        assertEquals(0, route.legs[0].startShapeIndex)
        assertEquals(1, route.legs[0].endShapeIndex)
        assertEquals(1, route.legs[1].startShapeIndex)
        assertEquals(2, route.legs[1].endShapeIndex)
        assertEquals(40.0, route.legs[0].durationSeconds, 0.0)
        assertEquals(80.0, route.legs[1].durationSeconds, 0.0)
        assertEquals(listOf(0, 1), route.maneuvers.map { it.beginShapeIndex })
    }

    @Test fun matchesTraceRouteLaneDataToTheExactRouteGeometry() {
        val route = ValhallaRouteParser.parse("""
            {"trip":{"summary":{"length":0.2,"time":60},"legs":[{"shape":"$encodedShape","maneuvers":[]}]}}
        """.trimIndent()).routes.single()
        val trace = """
            {"matchings":[{"geometry":"$encodedShape","legs":[{"steps":[{"intersections":[
              {"geometry_index":1,"lanes":[
                {"indications":["left"],"valid":false,"active":false},
                {"indications":["straight"],"valid":true,"active":true}
              ]}
            ]}]}]}]}
        """.trimIndent()

        val decisions = ValhallaLaneParser.parse(route, trace)

        assertEquals(1, decisions.size)
        assertEquals(LaneConfidence.HIGH, decisions.single().guidance.confidence)
        assertEquals(setOf(1), decisions.single().guidance.recommendedLaneIndices)
        assertTrue(decisions.single().distanceAlongMetres > 0.0)
    }

    @Test fun rejectsIncompleteGeometry() {
        assertThrows(IllegalArgumentException::class.java) { Polyline6.decode("abc") }
    }

    @Test fun parsesPrimaryAlternativeAndRoundaboutExit() {
        val response = """
            {
              "trip": {
                "summary": {"length": 0.2, "time": 60, "cost": 75, "has_highway": true, "has_toll": true, "has_ferry": false},
                "legs": [{"shape": "$encodedShape", "maneuvers": [
                  {"type": 1, "instruction": "Head north.", "begin_shape_index": 0, "end_shape_index": 2, "time": 9.72, "length": 0.05},
                  {"type": 26, "instruction": "Enter the roundabout and take the third exit.", "begin_shape_index": 1, "length": 0.1, "roundabout_exit_count": 3,
                   "verbal_pre_transition_instruction": "At the roundabout, use the third exit onto the A42.",
                   "verbal_succinct_transition_instruction": "Take the third exit.",
                   "lanes": [
                     {"directions": ["left"], "valid": false, "active": false},
                     {"directions": ["straight", "slight right"], "valid": true, "active": true, "destination": "A42"}
                   ]},
                  {"type": 4, "instruction": "You have arrived.", "begin_shape_index": 2, "length": 0}
                ]}]
              },
              "alternates": [{"trip": {"summary": {"length": 0.3, "time": 75},
                "legs": [{"shape": "$encodedShape", "maneuvers": []}]}}]
            }
        """.trimIndent()
        val routes = ValhallaRouteParser.parse(response, RouteProfile.BALANCED)
        assertEquals(2, routes.routes.size)
        assertEquals(200.0, routes.routes[0].distanceMetres, 0.001)
        assertEquals(3, routes.routes[0].maneuvers[1].roundaboutExitNumber)
        assertEquals("At the roundabout, use the third exit onto the A42.", routes.routes[0].maneuvers[1].spokenInstruction)
        assertEquals("Take the third exit.", routes.routes[0].maneuvers[1].succinctSpokenInstruction)
        assertEquals(2, routes.routes[0].maneuvers[0].endShapeIndex)
        assertEquals(9.72, routes.routes[0].maneuvers[0].durationSeconds!!, 0.001)
        val lanes = routes.routes[0].maneuvers[1].laneGuidance!!
        assertEquals(2, lanes.lanes.size)
        assertEquals(dev.roadlogic.app.lanes.LaneConfidence.HIGH, lanes.confidence)
        assertEquals(setOf(1), lanes.recommendedLaneIndices)
        assertEquals("A42", lanes.lanes[1].destination)
        assertEquals(RouteProfile.BALANCED, routes.routes[0].profile)
        assertEquals(75.0, routes.routes[0].routerCost!!, 0.0)
        assertTrue(routes.routes[0].hasHighway)
        assertTrue(routes.routes[0].hasToll)
        assertFalse(routes.routes[0].hasFerry)
        assertEquals(75.0, routes.routes[1].durationSeconds, 0.001)
    }

    @Test fun parsesRealValhallaResponseWithAlternatives() {
        val response = requireNotNull(javaClass.classLoader?.getResource("valhalla-andorra-route.json")).readText()
        val routes = ValhallaRouteParser.parse(response)
        assertEquals(3, routes.routes.size)
        assertEquals(2_219.0, routes.routes[0].distanceMetres, 0.001)
        assertEquals(18, routes.routes[0].maneuvers.size)
        assertEquals(2, routes.routes[0].maneuvers.first { it.type == 26 }.roundaboutExitNumber)
        assertTrue(routes.routes[0].maneuvers.none { it.laneGuidance != null })
    }
}
