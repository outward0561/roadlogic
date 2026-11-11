package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test

/** Runs only when a local Valhalla instance with the Andorra test extract is available. */
class ValhallaLiveTest {
    @Test fun calculatesRealRouteAndAlternatives() {
        val server = System.getenv("ROADLOGIC_TEST_VALHALLA_URL")
        assumeNotNull(server)
        val routes = runBlocking {
            ValhallaRoutingEngine(server!!).calculate(
                Coordinates(42.5063, 1.5218),
                Coordinates(42.5087, 1.5410),
            )
        }
        assertTrue(routes.routes.isNotEmpty())
        val profiles = routes.routes.map { it.profile }.toSet()
        assertTrue("Valhalla auto profile returned no candidate", RouteProfile.FASTEST in profiles)
        assertTrue("Valhalla Balanced profile returned no candidate", RouteProfile.BALANCED in profiles)
        assertTrue("Valhalla Main Roads profile returned no candidate", RouteProfile.MAIN_ROADS in profiles)
        assertTrue("Valhalla auto_shorter profile returned no candidate", RouteProfile.SHORTEST in profiles)
        assertTrue(routes.routes[0].points.size > 2)
        assertTrue(routes.routes[0].maneuvers.any { it.isRoundabout && it.roundaboutExitNumber != null })
    }
}
