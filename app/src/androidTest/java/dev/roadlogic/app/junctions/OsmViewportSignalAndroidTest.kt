package dev.roadlogic.app.junctions

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class OsmViewportSignalAndroidTest {
    private lateinit var context: Context
    private var time = System.currentTimeMillis()
    private val visible = OsmMapBounds(51.491, -0.145, 51.529, -0.101)
    private val points = listOf(Coordinates(51.492, -0.144), Coordinates(51.512, -0.123), Coordinates(51.528, -0.102))
    private val xml get() = "<osm version=\"0.6\">" + points.mapIndexed { i, p ->
        "<node id=\"$i\" lat=\"${p.latitude}\" lon=\"${p.longitude}\"><tag k=\"highway\" v=\"traffic_signals\"/></node>"
    }.joinToString("") + "</osm>"
    private val prefs get() = context.getSharedPreferences("junctions", Context.MODE_PRIVATE)
    @Before fun setup() { context = InstrumentationRegistry.getInstrumentation().targetContext; cleanup(); time = System.currentTimeMillis() }
    @After fun cleanup() { prefs.edit().clear().commit(); File(context.filesDir, "junction-cache").deleteRecursively() }
    private fun client(reply: (Request) -> Response) = OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build()
    private fun reply(request: Request, body: String = xml, code: Int = 200) = Response.Builder()
        .request(request).protocol(Protocol.HTTP_1_1).code(code).message("Fixture").body(body.toResponseBody()).build()
    private fun loader(client: OkHttpClient, wait: suspend (Long) -> Unit = { time += it }) =
        OsmViewportSignalLoader(context, client, { time }, wait)

    @Test fun includesSignalsAcrossViewportNotJustCentreTile() = runBlocking {
        val subject = loader(client {
            assertEquals("ovp.dresel.systems", it.url.host)
            assertEquals(SignalArea.forBounds(visible).query, it.url.queryParameter("data"))
            reply(it)
        })
        assertEquals(points, subject.load(visible))
        assertTrue(subject.coverage.value!!.contains(visible))
        assertEquals(points, subject.signals.value)
        assertFalse(subject.loading.value)
    }
    @Test fun persistedAreaAndEmptyAreaAreReusableOffline() = runBlocking {
        loader(client { reply(it) }).load(visible)
        val offline = loader(client { throw AssertionError("Fresh viewport cache must avoid network") })
        assertEquals(points, offline.load(visible))
        cleanup()
        loader(client { reply(it, "<osm/>") }).load(visible)
        assertTrue(offline.load(visible).isEmpty())
    }
    @Test fun zoomingOutLoadsAdditionalSignals() = runBlocking {
        val calls = AtomicInteger()
        val subject = loader(client { calls.incrementAndGet(); reply(it) })
        subject.load(OsmMapBounds(51.511, -0.124, 51.514, -0.121))
        assertEquals(1, subject.signals.value.size)
        assertEquals(points, subject.load(visible))
        assertEquals(2, calls.get())
        assertEquals(3, subject.signals.value.size)
    }
    @Test fun overlappingAreaResultsAreDeduplicated() = runBlocking {
        val subject = loader(client { reply(it) })
        subject.load(visible)
        subject.load(visible.copy(east = -0.099))
        assertEquals(3, subject.signals.value.size)
    }
    @Test fun missingAreaFallsBackWithPartialCoverageLabel() = runBlocking {
        val subject = loader(client {
            if (it.url.host.contains("dresel")) throw UnknownHostException("fixture")
            reply(it)
        })
        subject.load(visible)
        assertTrue(subject.error.value!!.contains("Limited"))
        assertFalse(subject.coverage.value!!.contains(visible))
        assertEquals(1, subject.signals.value.size)
    }
    @Test fun rateLimitingDoesNotTriggerAnotherProvider() = runBlocking {
        val calls = AtomicInteger()
        val subject = loader(client { calls.incrementAndGet(); reply(it, "busy", 429).newBuilder().header("Retry-After", "120").build() })
        assertTrue(subject.load(visible).isEmpty())
        assertEquals(1, calls.get())
        assertEquals(time + 120_000, prefs.getLong("nextSignalAreaQuery", 0))
    }
    @Test fun staleAreaRemainsAvailableWhenOffline() = runBlocking {
        val subject = loader(client { reply(it) })
        subject.load(visible)
        time += OsmSignalLoader.FRESH_MS + 1000
        val offline = loader(client { throw UnknownHostException("fixture") })
        assertEquals(points, offline.load(visible))
        assertTrue(offline.error.value!!.contains("cached"))
    }
    @Test fun incompleteOverpassResponseIsNotCachedAsEmptyCoverage() = runBlocking {
        prefs.edit().putString("signalAreaEndpoint", "https://fixture.example/api").commit()
        val subject = loader(client { reply(it, "<osm><remark>runtime error: Query timed out</remark></osm>") })
        assertTrue(subject.load(visible).isEmpty())
        assertNull(subject.coverage.value)
        assertTrue(File(context.filesDir, "junction-cache").listFiles().orEmpty().none { it.name.startsWith("signal-area-") })
        assertTrue(subject.error.value!!.contains("incomplete"))
    }
    @Test fun cancelledWaitDoesNotStartNetworkOrOverwriteCoverage() = runBlocking {
        prefs.edit().putLong("nextSignalAreaQuery", time + 60_000).commit()
        val waiting = CompletableDeferred<Unit>()
        val subject = loader(client { throw AssertionError("Cancelled wait must not send request") }) { waiting.complete(Unit); awaitCancellation() }
        val job = launch { subject.load(visible) }
        withTimeout(5000) { waiting.await() }
        job.cancelAndJoin()
        assertFalse(subject.loading.value)
        assertNull(subject.coverage.value)
    }

    /** Opt-in only: one real bounded HTTPS query, never enabled for ordinary regression runs. */
    @Test fun liveAreaDownloadOnAndroid() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveOsm") == "true")
        // Fixed test area from a previous diagnostic; not an assumption about the user's location.
        val testArea = OsmMapBounds(52.39, -1.53, 52.42, -1.49)
        val subject = OsmViewportSignalLoader(context)
        val result = subject.load(testArea)
        assertNull(subject.error.value)
        assertTrue(subject.coverage.value!!.contains(testArea))
        assertTrue("Expected multiple mapped signals across the sample area", result.size > 1)
        println("LIVE_OSM_ANDROID: ${result.size} signal nodes, coverage ${subject.coverage.value}")
    }
}
