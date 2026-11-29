package dev.roadlogic.app.speed

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.roadlogic.app.routing.RouteProfile
import dev.roadlogic.app.routing.ValhallaRouteParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class BundledRoadAttributesAndroidTest {
    @Test fun birminghamRouteLoadsBundledRoadsAndAppliesMappedLimitsOffline() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val routeAssets = InstrumentationRegistry.getInstrumentation().context.assets
        val routes = routeAssets.open("junction-routes/birmingham.json").bufferedReader().use { reader ->
            ValhallaRouteParser.parse(reader.readText(), RouteProfile.BALANCED).routes
        }
        val cache = File(context.cacheDir, "road-data-test").apply { mkdirs() }
        try {
            val data = BundledRoadAttributesRepository(context, cache).load(routes)
            assertNotNull(data)
            data!!
            assertEquals("2026-11-28", data.snapshotDate)
            assertTrue(routes.all(data::covers))
            assertFalse(data.segments.isEmpty())
            val route = routes.first()
            val matches = RoadSpeedMatcher.match(route, data)
            val estimate = RoadSpeedEtaCalculator.estimate(
                route, matches.edges, matches.calmingFeatures, data.snapshotDate,
            )
            assertTrue(estimate.durationSeconds > 0.0)
            assertEquals(route.points.lastIndex, matches.edges.size)
            assertTrue(estimate.speedLimitCoverage > 0.0)
            assertTrue(estimate.bumpCount >= 0)
        } finally {
            cache.deleteRecursively()
        }
    }
}
