package dev.roadlogic.app.routing

import org.junit.Assert.assertTrue
import org.junit.Test

class CoventryRouteTest {
    @Test fun parsesPublicValhallaRouteForReportedCoventryJourney() {
        val json = javaClass.classLoader!!.getResource("valhalla-coventry-route.json")!!.readText()
        val route = ValhallaRouteParser.parse(json).routes.first()
        assertTrue(route.points.size > 2)
        assertTrue(route.distanceMetres > 0)
        assertTrue(route.durationSeconds > 0)
        assertTrue(route.maneuvers.isNotEmpty())
    }
}
