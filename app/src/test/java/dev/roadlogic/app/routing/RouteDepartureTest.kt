package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteDepartureTest {
    private val start = Coordinates(52.0, -1.0)

    @Test fun reversedDepartureUsesTheSameSnapAndAcceptsTheOtherDirectionOnTheSameRoad() {
        val north = departure(start, Coordinates(52.0001, -1.0))
        val south = departure(start, Coordinates(51.9999, -1.0))
        val reverse = north.opposite()
        assertEquals(start, reverse.point)
        assertEquals(180, reverse.headingDegrees)
        assertTrue(reverse.matches(south))
        assertFalse(reverse.matches(north))
    }

    @Test fun rejectsAReturnedRouteStartingOnAParallelRoadOrDifferentStreet() {
        val reference = departure(start, Coordinates(52.0001, -1.0)).opposite()
        val parallel = departure(Coordinates(52.0, -1.00008), Coordinates(51.9999, -1.00008))
        val differentStreet = departure(start, Coordinates(51.9999, -1.0), "Another Street")
        assertFalse(reference.matches(parallel))
        assertFalse(reference.matches(differentStreet))
    }

    @Test fun aTurnJustAfterTheStartIsTooCloseToDetermineTheDepartureFromTheShape() {
        val endOfDeparture = Coordinates(52.00001, -1.0)
        val route = RoutePlan(
            "close-turn", listOf(start, endOfDeparture, Coordinates(52.00001, -0.999)),
            listOf(
                RouteManeuver(1, "Drive north.", 0, 1.0, null),
                RouteManeuver(9, "Turn right.", 1, 68.0, null),
            ),
            69.0, 20.0,
        )
        assertNull(RouteDeparture.from(route))
    }

    private fun departure(from: Coordinates, to: Coordinates, street: String = "Hadfield Way") =
        requireNotNull(RouteDeparture.from(RoutePlan(
            street, listOf(from, to), listOf(RouteManeuver(1, "Drive.", 0, 11.0, null, streetNames = listOf(street))),
            11.0, 5.0,
        )))
}
