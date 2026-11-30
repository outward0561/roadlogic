package dev.roadlogic.app.junctions

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RouteProfile
import dev.roadlogic.app.routing.RouteScorer
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.routing.ValhallaRouteParser
import dev.roadlogic.app.routing.ValhallaRoutingEngine
import dev.roadlogic.app.speed.BundledRoadAttributesRepository
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class BundledJunctionAndroidTest {
    private lateinit var app: Context
    private lateinit var cache: File
    private val calls = AtomicInteger()
    private val preferences = RoutingPreferences()
    private val weekdayMorning = Instant.parse("2026-11-26T08:00:00Z").toEpochMilli()
    private val prefs get() = app.getSharedPreferences("junctions", Context.MODE_PRIVATE)

    @Before fun setUp() {
        app = InstrumentationRegistry.getInstrumentation().targetContext
        cache = File(app.cacheDir, "junction-replay").apply { mkdirs() }
        prefs.edit().clear().commit()
        calls.set(0)
    }

    @After fun cleanUp() {
        cache.deleteRecursively()
        prefs.edit().clear().commit()
    }

    @Test fun birminghamCandidatesAreRankedWithTheBundleDuringAnOverpassOutage() = runBlocking {
        val routes = recordedRoutes("birmingham")
        val standard = RouteScorer.rank(routes, preferences)
        val subject = JunctionRoutePlanner(repository(http = 502))
        val result = subject.recommend(routes, standard, JunctionSettings(), CrossTrafficSettings(), preferences,
            allowOnline = true, departureMillis = weekdayMorning)

        assertEquals(0, calls.get())
        assertNull(result.notice)
        assertNotNull(result.bundledDate)
        assertTrue(result.routes.any { (it.signalDelay?.junctionCount ?: 0) > 0 })
        assertTrue(result.routes.all { it.crossTraffic?.dataAvailable == true })
        val bestCount = result.routes.first().crossTraffic!!.junctionCount
        assertTrue(result.routes.all { it.crossTraffic!!.junctionCount == bestCount })
        assertTrue(result.routes.all { it.crossTraffic!!.detourFromStandardSeconds!! <= 360.000001 })
    }

    @Test fun fordbridgeChecksBothDeparturesAndOffersOnlyRoutesThatAvoidTheCrossings() = runBlocking {
        val origin = Coordinates(52.487004, -1.745348) // Hadfield Way at Anstey Croft
        val destination = Coordinates(52.27947, -1.58485) // Warwick Castle
        val departure = Instant.parse("2026-11-30T00:01:00Z").toEpochMilli()
        val standardResponse = recordedResponse("fordbridge-standard")
        val detourResponse = recordedResponse("fordbridge-through")
        val oppositeResponse = recordedResponse("fordbridge-opposite")
        val requestBodies = CopyOnWriteArrayList<JsonObject>()
        val router = ValhallaRoutingEngine(
            "https://valhalla1.openstreetmap.de",
            OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                val payload = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
                val body = JsonParser.parseString(payload).asJsonObject
                requestBodies += body
                val locations = body.getAsJsonArray("locations")
                val response = when {
                    locations[0].asJsonObject.has("heading") -> oppositeResponse
                    locations.size() > 2 -> detourResponse
                    else -> standardResponse
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body(response.toResponseBody()).build()
            }.build(),
            trafficLightAware = true,
        )
        val speedData = BundledRoadAttributesRepository(app, File(cache, "speed"))
        val candidates = speedData.estimateRoutes(router.calculate(origin, destination, preferences = preferences).routes)
        assertEquals(3, candidates.size)
        assertTrue(candidates.all { it.roadSpeedEstimate != null })
        val standard = RouteScorer.rank(candidates, preferences)
        val junctions = repository(http = 502)
        val before = junctions.analyseRoutes(candidates, true, atMillis = departure, allowOnline = false)
        val reportedTurns = setOf(283061619L, 613785L) // Cooks Lane and Chester Road
        assertTrue(before.assessments.values.all { assessment ->
            assessment.crossTraffic.passages.map { it.nodeId }.containsAll(reportedTurns)
        })

        val result = JunctionRoutePlanner(junctions).recommend(
            candidates, standard, JunctionSettings(), CrossTrafficSettings(), preferences,
            allowOnline = true, departureMillis = departure,
            exploreOppositeDeparture = true,
            findAlternative = { current, hint ->
                val route = router.calculateAlternative(origin, destination, current.profile, preferences, hint)
                route?.let { speedData.estimateRoutes(listOf(it)).single() }
            },
        )
        assertEquals(2, result.routes.size)
        for (route in result.routes) {
            assertTrue(route.id !in candidates.map { it.id })
            assertNotNull(route.roadSpeedEstimate)
            assertEquals(0, route.crossTraffic?.junctionCount)
            assertTrue(route.crossTraffic!!.detourFromStandardSeconds!! <= 360.0)
            assertTrue(route.maneuvers.any { it.isRoundabout })
        }
        val northbound = result.routes.single { it.maneuvers.first().instruction == "Drive northeast on Hadfield Way." }
        assertEquals(15, northbound.maneuvers[1].type)
        assertTrue(northbound.maneuvers[1].streetNames.contains("Cooks Lane"))
        assertTrue(result.routes.any { it.maneuvers.first().instruction == "Drive south on Hadfield Way." })
        assertEquals(0, calls.get())
        assertEquals(3, requestBodies.size)
        val reverseLocations = requestBodies[1].getAsJsonArray("locations")
        assertEquals(2, reverseLocations.size())
        val reverseStart = reverseLocations[0].asJsonObject
        assertEquals(203, reverseStart["heading"].asInt)
        assertEquals(origin.latitude, reverseStart["lat"].asDouble, 0.000001)
        assertEquals(origin.longitude, reverseStart["lon"].asDouble, 0.000001)
        val detourRequest = requestBodies.last()
        val exit = detourRequest.getAsJsonArray("locations")[1].asJsonObject
        assertEquals("through", exit["type"].asString)
        assertEquals(241, exit["heading"].asInt)
        assertEquals(-1.7452655, exit["lon"].asDouble, 0.000002)
        assertEquals(0, detourRequest["alternates"].asInt)
    }

    @Test fun englandWalesScotlandAndNorthernIrelandWorkWithNetworkDisabled() = runBlocking {
        val subject = repository(http = 502)
        for (fixture in listOf("birmingham", "cardiff", "glasgow-edinburgh", "belfast")) {
            val route = recordedRoutes(fixture).first()
            val result = subject.analyseRoutes(listOf(route), includeCrossTraffic = true, allowOnline = false)
            assertNotNull(fixture, result.bundledDate)
            val assessment = result.assessments.getValue(route.id)
            assertTrue(fixture, assessment.signals.passages.isNotEmpty())
            assertTrue(fixture, assessment.crossTraffic.dataAvailable)
        }
        assertEquals(0, calls.get())
    }

    @Test fun missingAndCorruptTilesFallBackSafelyWithoutTurningUnknownIntoZero() = runBlocking {
        val candidate = recordedRoutes("birmingham").first()
        for (missing in listOf(true, false)) {
            val pack = BundledJunctionData(app, cache) { name ->
                when {
                    !name.endsWith(".gzip") -> app.assets.open("uk-junctions/$name")
                    missing -> throw FileNotFoundException(name)
                    else -> ByteArrayInputStream(byteArrayOf(0, 1))
                }
            }
            val result = JunctionRoutePlanner(repository(http = 502, pack = pack)).recommend(
                listOf(candidate), listOf(candidate), JunctionSettings(), CrossTrafficSettings(), preferences, allowOnline = false,
            )
            assertEquals(listOf(candidate), result.routes)
            assertNotNull(result.notice)
            assertNull(result.bundledDate)
        }
        assertEquals(0, calls.get())
    }

    @Test fun uncoveredRouteStillHonoursRateLimitAndUsesTheStandardRoute() = runBlocking {
        val route = RoutePlan(
            "outside-uk", listOf(Coordinates(53.349, -6.270), Coordinates(53.349, -6.260)),
            emptyList(), 670.0, 250.0,
        )
        val subject = JunctionRoutePlanner(repository(http = 429))
        val result = subject.recommend(
            listOf(route), listOf(route), JunctionSettings(), CrossTrafficSettings(), preferences, allowOnline = true,
        )
        assertEquals(listOf(route), result.routes)
        assertNull(result.bundledDate)
        assertTrue(result.notice.orEmpty().contains("rate-limited"))
        assertEquals(1, calls.get())
        assertTrue(prefs.getLong("nextRouteJunctionQueryV2", 0) > System.currentTimeMillis() + 110_000)
    }

    @Test fun incompleteCrossTrafficCanStillUseSignalsAndReuseSavedTopology() = runBlocking {
        val route = RoutePlan(
            "signal-only", listOf(Coordinates(53.358, -6.270), Coordinates(53.358, -6.260)),
            emptyList(), 670.0, 250.0, usesStockValhallaSpeeds = true,
        )
        val osm = """
            {"elements":[
              {"type":"node","id":1,"lat":53.358,"lon":-6.270},
              {"type":"node","id":2,"lat":53.358,"lon":-6.265,"tags":{"highway":"traffic_signals"}},
              {"type":"node","id":3,"lat":53.358,"lon":-6.260},
              {"type":"way","id":4,"nodes":[1,2,3],"tags":{"highway":"residential"}}
            ]}
        """.trimIndent()
        val subject = JunctionRoutePlanner(repository(http = 200, body = osm))
        for (allowOnline in listOf(true, false)) {
            val result = subject.recommend(
                listOf(route), listOf(route), JunctionSettings(), CrossTrafficSettings(), preferences,
                allowOnline = allowOnline,
            )
            assertEquals(1, result.routes.single().signalDelay?.junctionCount)
            assertEquals(263.0, result.routes.single().estimatedDurationSeconds, 0.0)
            assertNull(result.routes.single().crossTraffic)
            assertTrue(result.notice.orEmpty().contains("road matching was incomplete"))
        }
        assertEquals(1, calls.get())
    }

    @Test fun turningBothPreferencesOffSkipsTheJunctionSource() = runBlocking {
        val pack = BundledJunctionData(app, cache) { throw AssertionError("Requested junction asset $it") }
        val route = recordedRoutes("birmingham").first()
        val result = JunctionRoutePlanner(repository(http = 502, pack = pack)).recommend(
            listOf(route), listOf(route), JunctionSettings(enabled = false), CrossTrafficSettings(enabled = false),
            preferences, allowOnline = true,
            exploreOppositeDeparture = true,
            findAlternative = { _, _ -> throw AssertionError("Requested an alternative with crossing avoidance off") },
        )
        assertEquals(listOf(route), result.routes)
        assertFalse(result.routes.any { it.crossTraffic != null || it.signalDelay != null })
        assertEquals(0, calls.get())
    }

    private fun recordedResponse(name: String): String {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        return assets.open("junction-routes/$name.json").bufferedReader().use { it.readText() }
    }

    private fun recordedRoutes(name: String): List<RoutePlan> =
        ValhallaRouteParser.parse(recordedResponse(name), RouteProfile.BALANCED)
            .routes.map { it.copy(usesStockValhallaSpeeds = true) }

    private fun repository(
        http: Int,
        pack: BundledJunctionData = BundledJunctionData(app, cache),
        body: String = "Fixture",
    ): OsmJunctionRepository =
        OsmJunctionRepository(app, OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).code(http).message("Fixture")
                .protocol(Protocol.HTTP_1_1).header("Retry-After", "120").body(body.toResponseBody()).build()
        }.build(), pack)
}
