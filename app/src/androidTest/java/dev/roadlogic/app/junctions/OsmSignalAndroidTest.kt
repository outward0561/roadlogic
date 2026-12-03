package dev.roadlogic.app.junctions

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.MediaType.Companion.toMediaType
import okio.Buffer
import okio.BufferedSource
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.xml.parsers.SAXParserFactory

/** Runs on Android, where the old JVM-only SAX feature fails. No public API calls. */
@RunWith(AndroidJUnit4::class)
class OsmSignalAndroidTest {
    private lateinit var context: Context
    private var time = System.currentTimeMillis()
    private val bounds = OsmMapBounds(51.5001, -0.125, 51.5049, -0.121)
    private val point = Coordinates(51.502, -0.123)
    private val xml = """<?xml version="1.0" encoding="UTF-8"?>
        <osm version="0.6" generator="deterministic-test">
          <node id="1" lat="51.502" lon="-0.123"><tag k="highway" v="traffic_signals"/></node>
        </osm>"""
    private val prefs get() = context.getSharedPreferences("junctions", Context.MODE_PRIVATE)
    private val file get() = File(context.filesDir, "junction-cache/" + SignalTile.forBounds(bounds).fileName)

    @Before fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        cleanup()
        time = System.currentTimeMillis()
    }

    @After fun cleanup() {
        prefs.edit().clear().commit()
        File(context.filesDir, "junction-cache").deleteRecursively()
    }

    private fun client(reply: (Request) -> Response): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { reply(it.request()) }.build()

    private fun response(request: Request, text: String = xml, code: Int = 200, retry: String? = null): Response {
        val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(code).message("Fixture").body(text.toResponseBody("application/xml".toMediaType()))
        if (retry != null) builder.header("Retry-After", retry)
        return builder.build()
    }

    private fun loader(client: OkHttpClient, pause: suspend (Long) -> Unit = { time += it }) =
        OsmSignalLoader(context, client, { time }, pause)

    @Test fun oldSaxSettingIsUnsupportedOnAndroid() {
        assertThrows(Exception::class.java) {
            SAXParserFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }.newSAXParser()
        }
    }

    @Test fun androidParserRecognisesNodesAndDoesNotLeakWayTags() {
        val document = """<osm version="0.6">
          <node id="1" lat="51.502" lon="-0.123"><tag k="highway" v="traffic_signals"/></node>
          <node id="1" lat="51.502" lon="-0.123"><tag k="highway" v="traffic_signals"/></node>
          <node id="2" lat="51.503" lon="-0.122"/>
          <way id="3"><tag k="highway" v="traffic_signals"/></way>
          <node id="4" lat="NaN" lon="-0.123"><tag k="highway" v="traffic_signals"/></node>
          <node id="5" lat="51.504" lon="-0.124"><tag k="name" v="A &amp; B"/></node>
        </osm>"""
        assertEquals(listOf(point), OsmSignalParser.parse(document.toByteArray()))
    }

    @Test fun declarationsAndExternalEntitiesAreRejected() {
        assertThrows(Exception::class.java) {
            OsmSignalParser.parse("""<!DOCTYPE osm [<!ENTITY x SYSTEM "file:///does-not-exist">]><osm>&x;</osm>""".toByteArray())
        }
    }

    @Test fun malformedAndNonOsmResponsesAreRejected() {
        for (document in listOf("", "<osm><node", "<html>Busy</html>")) {
            assertThrows(Exception::class.java) { OsmSignalParser.parse(document.toByteArray()) }
        }
    }

    @Test fun downloadPublishesAndPersistsThenWorksOffline() = runBlocking {
        val calls = AtomicInteger()
        val online = loader(client {
            calls.incrementAndGet()
            assertTrue(it.url.queryParameter("bbox")!!.startsWith("-0.125,51.5,"))
            assertTrue(it.header("User-Agent")!!.contains("RoadLogic"))
            response(it)
        })
        assertEquals(listOf(point), online.load(bounds))
        assertEquals(listOf(point), online.signals.value)
        assertTrue(file.length() > 0)
        val offline = loader(client { throw AssertionError("Fresh cache must not use network") })
        assertEquals(listOf(point), offline.load(bounds))
        assertEquals(1, calls.get())
        assertNull(offline.error.value)
        assertFalse(offline.loading.value)
    }

    @Test fun validEmptyTileIsCachedWithoutRepeatedRequests() = runBlocking {
        val calls = AtomicInteger()
        val subject = loader(client { calls.incrementAndGet(); response(it, "<osm version=\"0.6\"/>") })
        assertTrue(subject.load(bounds).isEmpty())
        assertTrue(subject.load(bounds).isEmpty())
        assertEquals(1, calls.get())
        assertNull(subject.error.value)
    }

    @Test fun corruptCacheIsReplaced() = runBlocking {
        file.parentFile!!.mkdirs()
        file.writeText("<html>error</html>")
        val subject = loader(client { response(it) })
        assertEquals(listOf(point), subject.load(bounds))
        assertEquals(listOf(point), OsmSignalParser.parse(file.readBytes()))
    }

    @Test fun staleCacheSurvivesTimeoutAndExpiryIsEnforced() = runBlocking {
        file.parentFile!!.mkdirs()
        file.writeText(xml)
        file.setLastModified(time - OsmSignalLoader.FRESH_MS - 1000)
        val subject = loader(client { throw SocketTimeoutException("fixture timeout") })
        assertEquals(listOf(point), subject.load(bounds))
        assertEquals(listOf(point), subject.signals.value)
        assertTrue(subject.error.value!!.contains("timed out"))
        assertFalse(subject.loading.value)
        file.setLastModified(time - OsmSignalLoader.MAX_CACHE_MS - 1000)
        val expired = loader(client { throw SocketTimeoutException("fixture timeout") })
        assertTrue(expired.load(bounds).isEmpty())
        assertTrue(expired.signals.value.isEmpty())
    }

    @Test fun rateLimitWaitResumesAutomaticallyWithoutAnotherMapGesture() = runBlocking {
        prefs.edit().putLong("nextMapQuery", time + 60_000).commit()
        var waited = 0L
        val subject = loader(client { response(it) }) { duration -> waited += duration; time += duration }
        assertEquals(listOf(point), subject.load(bounds))
        assertEquals(60_000L, waited)
        assertNull(subject.error.value)
    }

    @Test fun routeAnalysisBudgetCannotBlockMapSignals() = runBlocking {
        prefs.edit().putLong("lastQuery", time).commit()
        val subject = loader(client { response(it) }) { throw AssertionError("Overpass budget must be independent") }
        assertEquals(listOf(point), subject.load(bounds))
    }

    @Test fun rateLimitedResponseRespectsRetryAfter() = runBlocking {
        val calls = AtomicInteger()
        val subject = loader(client {
            if (calls.incrementAndGet() == 1) response(it, "busy", 429, "120") else response(it)
        })
        assertTrue(subject.load(bounds).isEmpty())
        assertTrue(subject.error.value!!.contains("429"))
        assertEquals(time + 120_000, prefs.getLong("nextMapQuery", 0))
        assertEquals(listOf(point), subject.load(bounds))
        assertEquals(2, calls.get())
    }

    @Test fun failedHttpResponseDoesNotPoisonCache() = runBlocking {
        val subject = loader(client { response(it, "<html>busy</html>", 503) })
        assertTrue(subject.load(bounds).isEmpty())
        assertFalse(file.exists())
        assertTrue(subject.error.value!!.contains("503"))
    }

    @Test fun chunkedResponseIsSizeLimited() = runBlocking {
        val subject = OsmSignalHttpClient(client {
            response(it).newBuilder().body(object : ResponseBody() {
                private val buffer = Buffer().writeUtf8(xml)
                override fun contentType() = "application/xml".toMediaType()
                override fun contentLength() = -1L
                override fun source(): BufferedSource = buffer
            }).build()
        }, { time })
        val request = Request.Builder().url("https://api.openstreetmap.org/api/0.6/map").build()
        val failure = runCatching { subject.download(request, maximumBytes = 32) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals("OpenStreetMap response is too large", failure?.message)
    }

    @Test fun cancelledOldAreaCannotOverwriteNewArea() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val newBounds = OsmMapBounds(51.5101, -0.125, 51.5149, -0.121)
        val newPoint = Coordinates(51.512, -0.123)
        val subject = loader(client {
            if (calls.incrementAndGet() == 1) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                response(it)
            } else response(it, xml.replace("51.502", "51.512"))
        })
        val old = launch { subject.load(bounds) }
        withTimeout(5000) { while (entered.count > 0) delay(10) }
        old.cancelAndJoin()
        release.countDown()
        assertEquals(listOf(newPoint), subject.load(newBounds))
        assertEquals(listOf(newPoint), subject.signals.value)
        assertFalse(file.exists())
        assertNull(subject.error.value)
    }
    @Test fun dnsFailureUsesOfficialAliasOnce() = runBlocking {
        val hosts = java.util.Collections.synchronizedList(mutableListOf<String>())
        val subject = loader(client {
            hosts.add(it.url.host)
            if (it.url.host == "api.openstreetmap.org") throw java.net.UnknownHostException("fixture")
            response(it)
        })
        assertEquals(listOf(point), subject.load(bounds))
        assertEquals(listOf("api.openstreetmap.org", "www.openstreetmap.org"), hosts.toList())
        assertNull(subject.error.value)
    }
    @Test fun bothHostnamesUnavailableReportsDnsFailure() = runBlocking {
        val calls = AtomicInteger()
        val subject = loader(client { calls.incrementAndGet(); throw java.net.UnknownHostException("fixture") })
        assertTrue(subject.load(bounds).isEmpty())
        assertEquals(2, calls.get())
        assertTrue(subject.error.value!!.contains("address lookup"))
    }
    @Test fun customMapProviderDoesNotLeakCoordinatesToOfficialAlias() = runBlocking {
        prefs.edit().putString("mapEndpoint", "https://fixture.example/map").commit()
        val calls = AtomicInteger()
        val subject = loader(client { calls.incrementAndGet(); throw java.net.UnknownHostException("fixture") })
        subject.load(bounds)
        assertEquals(1, calls.get())
    }
    @Test fun httpRejectionDoesNotTriggerAliasRequest() = runBlocking {
        val calls = AtomicInteger()
        val subject = loader(client { calls.incrementAndGet(); response(it, "busy", 429) })
        subject.load(bounds)
        assertEquals(1, calls.get())
    }

}
