package dev.roadlogic.app.routing

import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ValhallaSignalEtaRequestTest {
    @Test fun publicServerUsesBaseSpeedsWhenSignalModelIsEnabled() = runBlocking {
        val route = calculate("https://valhalla1.openstreetmap.de", enabled = true, useBaseSpeeds = true)
        assertTrue(route.usesStockValhallaSpeeds)
    }

    @Test fun customServerRetainsItsSpeedSourcesUntilOptIn() = runBlocking {
        val route = calculate("https://router.example", enabled = true, useBaseSpeeds = false)
        assertFalse(route.usesStockValhallaSpeeds)
    }

    @Test fun disabledSignalModelRetainsStandardSpeedSources() = runBlocking {
        val route = calculate("https://valhalla1.openstreetmap.de", enabled = false, useBaseSpeeds = false)
        assertFalse(route.usesStockValhallaSpeeds)
    }

    private suspend fun calculate(endpoint: String, enabled: Boolean, useBaseSpeeds: Boolean): RoutePlan {
        val fixture = javaClass.classLoader!!.getResource("valhalla-coventry-route.json")!!.readText()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val payload = Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
            val parsed = JsonParser.parseString(payload).asJsonObject
            val costing = parsed["costing"].asString
            val options = parsed.getAsJsonObject("costing_options")?.getAsJsonObject(costing)
            if (useBaseSpeeds) assertEquals(0, options!!.getAsJsonArray("speed_types").size())
            else assertNull(options?.get("speed_types"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body(fixture.toResponseBody("application/json".toMediaType())).build()
        }.build()

        return ValhallaRoutingEngine(endpoint, client, trafficLightAware = enabled)
            .calculate(Coordinates(52.4, -1.5), Coordinates(52.43, -1.49)).routes.first()
    }
}
