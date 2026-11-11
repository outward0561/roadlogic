package dev.roadlogic.app.routing

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.roadlogic.app.BuildConfig
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.concurrent.TimeUnit

class ValhallaRoutingEngine(private val baseUrl: String, private val client: OkHttpClient = defaultClient) : RoutingEngine {
    init {
        val uri = URI(baseUrl)
        require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null) { "Invalid routing server URL" }
        require(uri.scheme == "https" || (BuildConfig.DEBUG && uri.scheme == "http")) { "Routing server must use HTTPS" }
    }

    override suspend fun calculate(origin: Coordinates, destination: Coordinates, alternatives: Int): RouteBundle = withContext(Dispatchers.IO) {
        val locations = JsonArray().apply {
            add(JsonObject().apply { addProperty("lat", origin.latitude); addProperty("lon", origin.longitude) })
            add(JsonObject().apply { addProperty("lat", destination.latitude); addProperty("lon", destination.longitude) })
        }
        val body = JsonObject().apply {
            add("locations", locations)
            addProperty("costing", "auto")
            addProperty("alternates", alternatives.coerceIn(0, 3))
            add("directions_options", JsonObject().apply {
                addProperty("units", "kilometers")
                addProperty("language", "en-GB")
            })
        }.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/route").post(body).build()
        client.newCall(request).execute().use { response ->
            val payload = response.body?.string() ?: throw IllegalStateException("Routing server returned an empty response")
            if (!response.isSuccessful) throw IllegalStateException("Routing server error ${response.code}")
            ValhallaRouteParser.parse(payload)
        }
    }

    companion object {
        private val defaultClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

object ValhallaRouteParser {
    fun parse(json: String): RouteBundle {
        val root = JsonParser.parseString(json).asJsonObject
        val trips = mutableListOf(root.requireObject("trip"))
        root.getAsJsonArray("alternates")?.forEach { alternate ->
            val container = alternate.asJsonObject
            trips += (container.getAsJsonObject("trip") ?: container)
        }
        return RouteBundle(trips.mapIndexed { index, trip -> parseTrip(trip, index) })
    }

    private fun parseTrip(trip: JsonObject, index: Int): RoutePlan {
        val legs = trip.getAsJsonArray("legs") ?: error("Route has no legs")
        require(legs.size() == 1) { "Only single-leg routes are supported" }
        val leg = legs[0].asJsonObject
        val points = Polyline6.decode(leg.requireString("shape"))
        val summary = trip.requireObject("summary")
        val maneuvers = leg.getAsJsonArray("maneuvers")?.map { item ->
            val maneuver = item.asJsonObject
            RouteManeuver(
                type = maneuver.requireInt("type"),
                instruction = maneuver.requireString("instruction"),
                beginShapeIndex = maneuver.requireInt("begin_shape_index").also { require(it in points.indices) },
                distanceMetres = maneuver.requireDouble("length") * 1_000.0,
                roundaboutExitNumber = maneuver.get("roundabout_exit_count")?.takeUnless { it.isJsonNull }?.asInt?.takeIf { it > 0 },
            )
        } ?: emptyList()
        return RoutePlan(
            id = "valhalla-$index-${leg.requireString("shape").hashCode()}",
            points = points,
            maneuvers = maneuvers,
            distanceMetres = summary.requireDouble("length") * 1_000.0,
            durationSeconds = summary.requireDouble("time"),
        ).also { require(it.distanceMetres >= 0 && it.durationSeconds >= 0) }
    }

    private fun JsonObject.requireObject(key: String): JsonObject = getAsJsonObject(key) ?: error("Missing $key")
    private fun JsonObject.requireString(key: String): String = get(key)?.takeUnless { it.isJsonNull }?.asString ?: error("Missing $key")
    private fun JsonObject.requireInt(key: String): Int = get(key)?.takeUnless { it.isJsonNull }?.asInt ?: error("Missing $key")
    private fun JsonObject.requireDouble(key: String): Double = get(key)?.takeUnless { it.isJsonNull }?.asDouble ?: error("Missing $key")
}
