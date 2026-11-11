package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ValhallaRouteParserTest {
    private val encodedShape = "obobcB~dkrBwQ_Xg^o}@"

    @Test fun decodesSixDigitGeometry() {
        assertEquals(
            listOf(Coordinates(52.4862, -1.8904), Coordinates(52.4865, -1.89), Coordinates(52.487, -1.889)),
            Polyline6.decode(encodedShape),
        )
    }

    @Test fun rejectsIncompleteGeometry() {
        assertThrows(IllegalArgumentException::class.java) { Polyline6.decode("abc") }
    }

    @Test fun parsesPrimaryAlternativeAndRoundaboutExit() {
        val response = """
            {
              "trip": {
                "summary": {"length": 0.2, "time": 60},
                "legs": [{"shape": "$encodedShape", "maneuvers": [
                  {"type": 1, "instruction": "Head north.", "begin_shape_index": 0, "length": 0.05},
                  {"type": 26, "instruction": "Enter the roundabout and take the third exit.", "begin_shape_index": 1, "length": 0.1, "roundabout_exit_count": 3},
                  {"type": 4, "instruction": "You have arrived.", "begin_shape_index": 2, "length": 0}
                ]}]
              },
              "alternates": [{"trip": {"summary": {"length": 0.3, "time": 75},
                "legs": [{"shape": "$encodedShape", "maneuvers": []}]}}]
            }
        """.trimIndent()
        val routes = ValhallaRouteParser.parse(response)
        assertEquals(2, routes.routes.size)
        assertEquals(200.0, routes.routes[0].distanceMetres, 0.001)
        assertEquals(3, routes.routes[0].maneuvers[1].roundaboutExitNumber)
        assertEquals(75.0, routes.routes[1].durationSeconds, 0.001)
    }

    @Test fun parsesRealValhallaResponseWithAlternatives() {
        val response = requireNotNull(javaClass.classLoader?.getResource("valhalla-andorra-route.json")).readText()
        val routes = ValhallaRouteParser.parse(response)
        assertEquals(3, routes.routes.size)
        assertEquals(2_219.0, routes.routes[0].distanceMetres, 0.001)
        assertEquals(18, routes.routes[0].maneuvers.size)
        assertEquals(2, routes.routes[0].maneuvers.first { it.type == 26 }.roundaboutExitNumber)
    }
}
