package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import org.junit.Assert.assertEquals
import org.junit.Test

class Polyline6Test {
    @Test fun encodedRouteGeometryRoundTripsAtValhallasSixDigitPrecision() {
        val points = listOf(
            Coordinates(52.4862, -1.8904),
            Coordinates(52.4865, -1.89),
            Coordinates(52.487, -1.889),
        )
        assertEquals(points, Polyline6.decode(Polyline6.encode(points)))
    }
}
