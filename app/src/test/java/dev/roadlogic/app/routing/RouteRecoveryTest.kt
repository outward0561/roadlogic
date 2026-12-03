package dev.roadlogic.app.routing

import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class RouteRecoveryTest {
    private val start = Coordinates(52.4862, -1.8904)
    private val finish = Coordinates(52.487, -1.889)

    @Test fun recoveryRequestsOneProfileWithGpsCourseAndLanes() = runBlocking {
        val requests = mutableListOf<com.google.gson.JsonObject>()
        val engine = fixtureEngine { requests += it }
        val routes = engine.recover(start, finish, RouteProfile.BALANCED, RoutingPreferences(), 39.0, alternatives = true)
        assertEquals(1, routes.routes.size)
        val body = requests.single()
        assertTrue(body["turn_lanes"].asBoolean)
        assertEquals(1, body["alternates"].asInt)
        val locations = body.getAsJsonArray("locations")
        assertEquals(2, locations.size())
        assertEquals(39.0, locations[0].asJsonObject["heading"].asDouble, 0.001)
        assertFalse(body.has("exclude_locations"))
    }

    @Test fun approachAvoidanceExcludesTheRoadWithoutForcingAThroughPoint() = runBlocking {
        val point = Coordinates(52.4865, -1.89)
        val engine = fixtureEngine { body ->
            assertEquals(2, body.getAsJsonArray("locations").size())
            val avoid = body.getAsJsonArray("exclude_locations").single().asJsonObject
            assertEquals(point.latitude, avoid["lat"].asDouble, 0.000001)
            assertEquals(point.longitude, avoid["lon"].asDouble, 0.000001)
        }
        assertNotNull(engine.calculateAlternative(start, finish, RouteProfile.BALANCED, RoutingPreferences(),
            RouteSearchHint.AvoidApproach(point)))
    }

    @Test fun geometryDetectsAnOutAndBackWithoutAnExplicitUTurnInstruction() {
        val junction = Coordinates(52.4862, -1.8898)
        val west = Coordinates(52.4862, -1.8915)
        val curl = Coordinates(52.48626, -1.89153)
        val loop = RoutePlan("loop", listOf(start, junction, west, curl, west, junction, finish), emptyList(), 380.0, 60.0)
        val bypass = loop.copy(points = listOf(start, west, Coordinates(52.4874, -1.8915), finish))
        assertTrue(loop.hasEarlyDoubleBack())
        assertFalse(bypass.hasEarlyDoubleBack())
        assertFalse(bypass.leavesInDirection(90.0))
        assertTrue(bypass.leavesInDirection(270.0))
    }

    @Test fun retriesBackOffAfterFailuresAndSuccessfulRecoveryClearsTheDelay() {
        val retry = RecoveryRetry()
        assertTrue(retry.ready(1_000))
        retry.failed(1_000)
        assertFalse(retry.ready(2_999))
        assertTrue(retry.ready(3_000))
        retry.failed(3_000, rateLimitMillis = 30_000)
        assertFalse(retry.ready(32_999))
        retry.reset()
        assertTrue(retry.ready(4_000))
    }

    private fun fixtureEngine(inspect: (com.google.gson.JsonObject) -> Unit): ValhallaRoutingEngine {
        val response = """{"trip":{"summary":{"length":0.2,"time":60},
            "legs":[{"shape":"obobcB~dkrBwQ_Xg^o}@","maneuvers":[]}]}}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val payload = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
            inspect(JsonParser.parseString(payload).asJsonObject)
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(response.toResponseBody()).build()
        }.build()
        return ValhallaRoutingEngine("https://router.example", client)
    }
}
