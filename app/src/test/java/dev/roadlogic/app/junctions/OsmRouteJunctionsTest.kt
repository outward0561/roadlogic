package dev.roadlogic.app.junctions

import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OsmRouteJunctionsTest {
    private val west = Coordinates(52.0, -1.0006)
    private val centre = Coordinates(52.0, -1.0)
    private val east = Coordinates(52.0, -0.9994)
    private fun route(vararg points: Coordinates) = RoutePlan("route", points.toList(), emptyList(), 80.0, 20.0)
    private fun topology(tags: String, highway: String = "secondary") = OsmRouteJunctions(
        JsonParser.parseString("""
            [
              {"type":"node","id":1,"lat":52.0,"lon":-1.0006},
              {"type":"node","id":2,"lat":52.0,"lon":-1.0,"tags":$tags},
              {"type":"node","id":3,"lat":52.0,"lon":-0.9994},
              {"type":"way","id":10,"nodes":[1,2,3],"tags":{"highway":"$highway"}}
            ]
        """.trimIndent()).asJsonArray.map { it.asJsonObject },
    )

    @Test fun signalOnOneMappedRoadCountsWithoutThreeIntersectingWays() {
        val data = topology("""{"highway":"traffic_signals"}""")
        val signals = data.analyse(route(west, centre, east)).passages
        assertEquals(SignalApproach(2, 10, true), signals.single().approach)
        assertEquals(0.5, signals.single().routeFraction, 0.001)
    }

    @Test fun directionalSignalsOnlyCountOnApplicableApproach() {
        val data = topology("""{"highway":"traffic_signals","traffic_signals:direction":"forward"}""")
        assertEquals(1, data.analyse(route(west, east)).passages.size)
        assertEquals(JunctionAnalysis(emptyList(), 0), data.analyse(route(east, west)))
    }

    @Test fun pedestrianCrossingOnlyCountsAlongConnectedVehicleRoad() {
        val tags = """{"highway":"crossing","crossing":"traffic_signals"}"""
        assertEquals(0, topology(tags).analyse(route(west, east)).passages.single().valhallaSignalNodes)
        assertEquals(JunctionAnalysis(emptyList(), 0), topology(tags, "footway").analyse(route(west, east)))
    }

    @Test fun nearbyNodeOnUnrelatedRoadRemainsUncertain() {
        val data = topology("""{"highway":"traffic_signals"}""")
        val crossingRoute = route(Coordinates(51.9995, -1.0), Coordinates(52.0005, -1.0))
        assertEquals(JunctionAnalysis(emptyList(), 0, 1), data.analyse(crossingRoute))
    }

    @Test fun twoSignalHeadsOnSameJunctionCountAsOneWaitEvenWithIntermediateNode() {
        val data = OsmRouteJunctions(JsonParser.parseString("""
            [
              {"type":"node","id":1,"lat":52.0,"lon":-1.0006},
              {"type":"node","id":2,"lat":52.0,"lon":-1.0,"tags":{"highway":"traffic_signals"}},
              {"type":"node","id":3,"lat":52.0,"lon":-0.99992},
              {"type":"node","id":4,"lat":52.0,"lon":-0.99985,"tags":{"highway":"traffic_signals"}},
              {"type":"node","id":5,"lat":52.0,"lon":-0.9994},
              {"type":"way","id":10,"nodes":[1,2,3,4,5],"tags":{"highway":"secondary"}}
            ]
        """.trimIndent()).asJsonArray.map { it.asJsonObject })
        assertEquals(2, data.analyse(route(west, east)).passages.single().valhallaSignalNodes)
    }

    @Test fun explicitPedestrianSignalIsNotAWaitOnTheVehicleRoute() {
        val data = topology("""{"highway":"traffic_signals","traffic_signals:vehicle":"no"}""")
        assertTrue(data.analyse(route(west, east)).passages.isEmpty())
        assertEquals(0, data.analyse(route(west, east)).uncertain)
    }
}
