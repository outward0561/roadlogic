package dev.roadlogic.app.search

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.CountDownLatch

class PhotonGeocodingProviderTest {
    private lateinit var server: HttpServer
    private lateinit var executor: java.util.concurrent.ExecutorService
    private val statusCode = AtomicInteger(200)
    private val body = AtomicReference<String>()
    private val requestMethod = AtomicReference<String>()
    private val requestPath = AtomicReference<String>()
    private val requestReceived = CountDownLatch(1)
    private val responseGate = AtomicReference<CountDownLatch?>()

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        executor = Executors.newSingleThreadExecutor()
        server.executor = executor
        server.createContext("/api") { exchange ->
            requestReceived.countDown()
            responseGate.get()?.await(5, TimeUnit.SECONDS)
            requestMethod.set(exchange.requestMethod)
            requestPath.set(exchange.requestURI.rawPath + "?" + exchange.requestURI.rawQuery.orEmpty())
            val response = body.get().toByteArray(StandardCharsets.UTF_8)
            exchange.sendResponseHeaders(statusCode.get(), response.size.toLong())
            exchange.responseBody.use { it.write(response) }
        }
        server.start()
    }

    @After
    fun stopServer() {
        server.stop(0)
        executor.shutdownNow()
    }

    @Test
    fun sendsEnglishUkSearchWithoutLocationBiasAndParsesResponse() = runBlocking {
        body.set("""{"features":[{"geometry":{"coordinates":[-1.5,52.5]},"properties":{"name":"Coventry","country":"United Kingdom"}}]}""")
        val results = PhotonGeocodingProvider(serverUrl()).search("Coventry")
        val request = requestPath.get() ?: error("Photon request was not received")
        val queryParameters = request.substringAfter('?').split('&').associate { entry ->
            val (key, value) = entry.split('=', limit = 2)
            URLDecoder.decode(key, StandardCharsets.UTF_8) to URLDecoder.decode(value, StandardCharsets.UTF_8)
        }

        assertEquals("GET", requestMethod.get())
        assertTrue(request.startsWith("/api?"))
        assertEquals("Coventry", queryParameters["q"])
        assertEquals("gb", queryParameters["countrycode"])
        assertEquals("en", queryParameters["lang"])
        assertEquals("5", queryParameters["limit"])
        assertFalse(queryParameters.containsKey("lat"))
        assertFalse(queryParameters.containsKey("lon"))
        assertEquals("Coventry", results.single().title)
    }

    @Test
    fun failsClearlyOnServerError() {
        statusCode.set(503)
        body.set("unavailable")

        val exception = assertThrows(IOException::class.java) {
            runBlocking { PhotonGeocodingProvider(serverUrl()).search("Coventry") }
        }

        assertTrue(exception.message.orEmpty().contains("503"))
    }

    @Test
    fun rejectsQueriesShorterThanTwoCharacters() {
        val exception = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { PhotonGeocodingProvider(serverUrl()).search(" ") }
        }

        assertTrue(exception.message.orEmpty().contains("two characters"))
    }

    @Test
    fun cancellingSearchCancelsTheInFlightRequest() = runBlocking {
        responseGate.set(CountDownLatch(1))
        val job = launch { PhotonGeocodingProvider(serverUrl()).search("Coventry") }

        val requestStarted = withContext(Dispatchers.IO) { requestReceived.await(2, TimeUnit.SECONDS) }
        assertTrue("The request should reach the local test server", requestStarted)
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
    }

    private fun serverUrl() = "http://127.0.0.1:${server.address.port}/"
}
