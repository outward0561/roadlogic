package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TripRouteComposerTest {
    private val start = Coordinates(52.0, -1.0)
    private val stop = Coordinates(52.001, -1.0)
    private val end = Coordinates(52.001, -0.999)

    @Test fun composesOrderedStopsWithoutDuplicatingSharedBoundaries() {
        val first = route("first", listOf(start, stop), 10.0)
        val second = route("second", listOf(stop, end), 20.0)

        val trip = TripRouteComposer.compose(listOf(listOf(first), listOf(second))).single()

        assertEquals(listOf(start, stop, end), trip.points)
        assertEquals(30.0, trip.durationSeconds, 0.0)
        assertEquals(2, trip.legs.size)
        assertEquals(0, trip.legs[0].startShapeIndex)
        assertEquals(1, trip.legs[0].endShapeIndex)
        assertEquals(1, trip.legs[1].startShapeIndex)
        assertEquals(2, trip.legs[1].endShapeIndex)
    }

    @Test fun returnsSeveralWholeTripAlternativesAndRanksByTotalDuration() {
        val first = route("first", listOf(start, stop), 10.0)
        val firstAlt = route("first-alt", listOf(start, Coordinates(52.0005, -1.001), stop), 15.0)
        val second = route("second", listOf(stop, end), 20.0)
        val secondAlt = route("second-alt", listOf(stop, Coordinates(52.002, -0.999), end), 5.0)

        val trips = TripRouteComposer.compose(listOf(listOf(first, firstAlt), listOf(second, secondAlt)))

        assertEquals(4, trips.size)
        assertEquals(15.0, trips.first().durationSeconds, 0.0)
        assertTrue(trips.zipWithNext().all { (left, right) -> left.durationSeconds <= right.durationSeconds })
        assertTrue(trips.map { it.points }.distinct().size > 1)
    }

    private fun route(id: String, points: List<Coordinates>, duration: Double) = RoutePlan(
        id = id,
        points = points,
        maneuvers = emptyList(),
        distanceMetres = duration * 2.0,
        durationSeconds = duration,
    )
}
