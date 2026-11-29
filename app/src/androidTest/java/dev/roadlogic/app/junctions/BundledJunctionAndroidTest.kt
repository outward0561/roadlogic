package dev.roadlogic.app.junctions

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RouteProfile
import dev.roadlogic.app.routing.RouteScorer
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.routing.ValhallaRouteParser
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
        assertTrue(result.routes.first().id != standard.first().id)
        assertTrue(result.routes.first().crossTraffic!!.detourFromStandardSeconds!! <= 360.000001)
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
        )
        assertEquals(listOf(route), result.routes)
        assertFalse(result.routes.any { it.crossTraffic != null || it.signalDelay != null })
        assertEquals(0, calls.get())
    }

    private fun recordedRoutes(name: String): List<RoutePlan> {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        return assets.open("junction-routes/$name.json").bufferedReader().use { reader ->
            ValhallaRouteParser.parse(reader.readText(), RouteProfile.BALANCED)
                .routes.map { it.copy(usesStockValhallaSpeeds = true) }
        }
    }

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
