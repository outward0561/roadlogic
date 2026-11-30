package dev.roadlogic.app.speed

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.roadlogic.app.junctions.BundledJunctionData
import dev.roadlogic.app.junctions.CrossTrafficSettings
import dev.roadlogic.app.junctions.JunctionRoutePlanner
import dev.roadlogic.app.junctions.JunctionSettings
import dev.roadlogic.app.junctions.OsmJunctionRepository
import dev.roadlogic.app.routing.RouteProfile
import dev.roadlogic.app.routing.RouteScorer
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.routing.ValhallaRouteParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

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

    @Test fun hadfieldWayToLondonSe1LoadsOnlyNearbyRoadsAndCompletesPlanning() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val routes = instrumentation.context.assets.open("junction-routes/hadfield-london-se1.json").bufferedReader().use {
            ValhallaRouteParser.parse(it.readText(), RouteProfile.BALANCED).routes
                .map { route -> route.copy(usesStockValhallaSpeeds = true) }
        }
        assertEquals(2, routes.size)
        assertTrue(routes.all { it.distanceMetres > 170_000 })

        val cache = File(context.cacheDir, "se1-route-test").apply { mkdirs() }
        try {
            val speed = BundledRoadAttributesRepository(context, File(cache, "speed"))
            val nearbySegments = requireNotNull(speed.load(routes)).segments.size
            assertTrue("SE1 routes retained $nearbySegments road segments", nearbySegments in 1..30_000)

            val withEstimates = speed.estimateRoutes(routes)
            for (route in withEstimates) {
                val estimate = requireNotNull(route.roadSpeedEstimate)
                assertEquals(route.points.lastIndex, estimate.segments.size)
                assertTrue("Speed limit coverage ${estimate.speedLimitCoverage}", estimate.speedLimitCoverage > 0.65)
                assertTrue(route.estimatedDurationSeconds.isFinite() && route.estimatedDurationSeconds > 0.0)
            }

            val preferences = RoutingPreferences()
            val standard = RouteScorer.rank(withEstimates, preferences)
            val junctions = OsmJunctionRepository(context, bundledJunctions = BundledJunctionData(context, File(cache, "junctions")))
            val result = JunctionRoutePlanner(junctions).recommend(
                withEstimates, standard, JunctionSettings(), CrossTrafficSettings(), preferences, allowOnline = false,
            )
            assertNotNull(result.bundledDate)
            assertNotNull(result.routes.first().roadSpeedEstimate)
            assertTrue(result.routes.first().crossTraffic?.dataAvailable == true)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test fun unreadableRoadDataKeepsTheValhallaCandidates() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val routes = instrumentation.context.assets.open("junction-routes/birmingham.json").bufferedReader().use {
            ValhallaRouteParser.parse(it.readText()).routes
        }
        val cache = File(context.cacheDir, "road-data-error-test").apply { mkdirs() }
        try {
            val repository = BundledRoadAttributesRepository(context, cache) { name ->
                if (name == "manifest.json") context.assets.open("uk-road-data/$name")
                else throw IOException("Road data tile unavailable")
            }
            val result = repository.estimateRoutes(routes)
            assertEquals(routes, result)
            assertTrue(result.all { it.estimatedDurationSeconds == it.durationSeconds })
        } finally {
            cache.deleteRecursively()
        }
    }
}
