package dev.roadlogic.app.routing

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.roadlogic.app.BuildConfig
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.lanes.LaneConfidence
import dev.roadlogic.app.lanes.LaneDirection
import dev.roadlogic.app.lanes.LaneRecommendation
import dev.roadlogic.app.lanes.ManeuverLaneGuidance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class ValhallaRoutingEngine(
    private val baseUrl: String,
    private val client: OkHttpClient = defaultClient,
    private val trafficLightAware: Boolean = false,
    private val useStockValhallaSpeeds: Boolean = false,
) : RoutingEngine {
    private val usesPublicRouter = URI(baseUrl).host.equals("valhalla1.openstreetmap.de", ignoreCase = true)
    private val staticSignalBaseline = trafficLightAware && (usesPublicRouter || useStockValhallaSpeeds)

    init {
        val uri = URI(baseUrl)
        require(uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null) { "Invalid routing server URL" }
        require(uri.scheme == "https" || (BuildConfig.DEBUG && uri.scheme == "http")) { "Routing server must use HTTPS" }
    }

    override suspend fun calculate(
        origin: Coordinates,
        destination: Coordinates,
        alternatives: Int,
        preferences: RoutingPreferences,
    ): RouteBundle = withContext(Dispatchers.IO) {
        val profiles = if (usesPublicRouter) listOf(RouteProfile.BALANCED) else profiles(preferences)
        val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val candidates = coroutineScope {
            profiles.map { profile ->
                async {
                    try {
                        requestRoute(origin, destination, profile, alternatives.coerceIn(0, 2), preferences)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        failures.add(failure.message ?: "Network error")
                        null // A server may not support every alternate costing profile.
                    }
                }
            }.awaitAll().filterNotNull().flatMap { it.routes }
        }
        if (candidates.isEmpty()) throw IllegalStateException("Routing failed: ${failures.firstOrNull() ?: "No route returned"}. Check internet access and the routing endpoint in Settings.")
        RouteBundle(candidates)
    }

    private suspend fun requestRoute(
        origin: Coordinates,
        destination: Coordinates,
        profile: RouteProfile,
        alternatives: Int,
        preferences: RoutingPreferences,
        hint: RouteSearchHint? = null,
        heading: Double? = null,
    ): RouteBundle {
        val locations = JsonArray().apply {
            val departure = (hint as? RouteSearchHint.Departure)?.direction
            val start = departure?.point ?: origin
            add(JsonObject().apply {
                addProperty("lat", start.latitude)
                addProperty("lon", start.longitude)
                if (departure != null) {
                    addProperty("heading", departure.headingDegrees)
                    addProperty("heading_tolerance", RouteDeparture.HEADING_TOLERANCE)
                    addProperty("radius", 5)
                    addProperty("search_cutoff", 12)
                    addProperty("node_snap_tolerance", 0)
                } else if (heading != null) {
                    addProperty("heading", Math.floorMod(heading.roundToInt(), 360))
                    addProperty("heading_tolerance", 55)
                    addProperty("radius", 30)
                    addProperty("search_cutoff", 50)
                }
            })
            add(JsonObject().apply { addProperty("lat", destination.latitude); addProperty("lon", destination.longitude) })
        }
        val profileSpec = profileSpec(profile, preferences)
        val costingOptions = profileSpec.options.apply {
            if (preferences.avoidTolls) addProperty("use_tolls", 0.0)
            if (preferences.avoidFerries) addProperty("use_ferry", 0.0)
            // Empty speed_types selects the underlying road speeds without traffic flow overlays.
            if (staticSignalBaseline) add("speed_types", JsonArray())
        }
        val body = JsonObject().apply {
            add("locations", locations)
            addProperty("costing", profileSpec.costing)
            addProperty("alternates", alternatives)
            addProperty("turn_lanes", true)
            if (hint is RouteSearchHint.AvoidApproach) {
                add("exclude_locations", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("lat", hint.point.latitude)
                        addProperty("lon", hint.point.longitude)
                        addProperty("radius", 4)
                        addProperty("search_cutoff", 8)
                        addProperty("node_snap_tolerance", 0)
                    })
                })
            }
            if (costingOptions.size() > 0) {
                add("costing_options", JsonObject().apply { add(profileSpec.costing, costingOptions) })
            }
            add("directions_options", JsonObject().apply {
                addProperty("units", "kilometers")
                addProperty("language", "en-GB")
            })
        }.toString().toRequestBody("application/json".toMediaType())
        val request = Request.Builder().url("${baseUrl.trimEnd('/')}/route").post(body)
            .header("User-Agent", "RoadLogic/${BuildConfig.VERSION_NAME}")
            .build()
        if (usesPublicRouter) publicRouterSpacing.withLock {
            lastPublicRequestNanos?.let { last ->
                val sinceLastMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - last)
                val waitMillis = 1_000L - sinceLastMillis
                if (waitMillis > 0) delay(waitMillis)
            }
            lastPublicRequestNanos = System.nanoTime()
        }
        val parsed = ValhallaRouteParser.parse(routePayload(request), profile)
        return parsed.copy(routes = parsed.routes.map { it.copy(usesStockValhallaSpeeds = staticSignalBaseline) })
    }

    internal suspend fun calculateAlternative(
        origin: Coordinates,
        destination: Coordinates,
        profile: RouteProfile,
        preferences: RoutingPreferences,
        hint: RouteSearchHint,
        heading: Double? = null,
    ): RoutePlan? = withContext(Dispatchers.IO) {
        try {
            requestRoute(origin, destination, profile, 0, preferences, hint, heading).routes.first()
        } catch (failure: RouteHttpFailure) {
            // A start heading or through point may have no driveable path.
            if (failure.code == 400) null else throw failure
        }
    }

    internal suspend fun recover(
        origin: Coordinates,
        destination: Coordinates,
        profile: RouteProfile,
        preferences: RoutingPreferences,
        heading: Double?,
        alternatives: Boolean,
    ): RouteBundle = withContext(Dispatchers.IO) {
        val count = if (alternatives) 1 else 0
        // A server can reject a heading-constrained snap. Verify the actual departure of
        // the fallback candidates too, so GPS recovery won't tell the driver to turn back.
        val result = try {
            requestRoute(origin, destination, profile, count, preferences, heading = heading)
        } catch (failure: RouteHttpFailure) {
            if (heading == null || failure.code != 400) throw failure
            requestRoute(origin, destination, profile, count, preferences)
        }
        val routes = result.routes.filter { it.leavesInDirection(heading) }
        if (routes.isEmpty()) throw IOException("Waiting for a route in your direction of travel.")
        RouteBundle(routes)
    }

    private suspend fun routePayload(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onResponse(call: Call, response: Response) {
                val payload = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw RouteHttpFailure(
                            it.code,
                            it.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 600),
                        )
                        it.body?.string() ?: throw IOException("Routing server returned an empty response")
                    }
                }
                if (continuation.isActive) continuation.resumeWith(payload)
            }

            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }
        })
    }

    private data class CostingProfile(val costing: String, val options: JsonObject)

    private fun profileSpec(profile: RouteProfile, preferences: RoutingPreferences): CostingProfile {
        val options = JsonObject()
        val costing = when (profile) {
            RouteProfile.FASTEST -> "auto"
            RouteProfile.BALANCED -> "auto"
            RouteProfile.MAIN_ROADS -> "auto"
            RouteProfile.SHORTEST -> "auto_shorter"
            RouteProfile.CUSTOM -> "auto"
        }
        when (profile) {
            RouteProfile.FASTEST, RouteProfile.SHORTEST -> Unit
            RouteProfile.BALANCED -> {
                if (preferences.discourageLivingStreets) options.addProperty("use_living_streets", 0.0)
                options.addProperty("use_tracks", 0.0)
                options.addProperty("use_highways", 0.65)
            }
            RouteProfile.MAIN_ROADS -> {
                options.addProperty("use_living_streets", 0.0)
                options.addProperty("use_tracks", 0.0)
                options.addProperty("use_highways", 1.0)
            }
            RouteProfile.CUSTOM -> {
                if (preferences.discourageLivingStreets) options.addProperty("use_living_streets", 0.0)
                options.addProperty("use_tracks", 0.0)
                options.addProperty("use_highways", (0.45 + preferences.customMinorRoadPenaltySeconds / 1_000.0).coerceIn(0.0, 1.0))
            }
        }
        return CostingProfile(costing, options)
    }

    private fun profiles(preferences: RoutingPreferences): List<RouteProfile> = when (preferences.mode) {
        RoutingMode.FASTEST -> listOf(RouteProfile.FASTEST, RouteProfile.BALANCED, RouteProfile.MAIN_ROADS, RouteProfile.SHORTEST)
        RoutingMode.BALANCED -> listOf(RouteProfile.FASTEST, RouteProfile.BALANCED, RouteProfile.MAIN_ROADS, RouteProfile.SHORTEST)
        RoutingMode.MAIN_ROADS_PREFERRED -> listOf(RouteProfile.MAIN_ROADS, RouteProfile.BALANCED, RouteProfile.FASTEST, RouteProfile.SHORTEST)
        RoutingMode.SHORTEST -> listOf(RouteProfile.SHORTEST, RouteProfile.FASTEST, RouteProfile.BALANCED, RouteProfile.MAIN_ROADS)
        RoutingMode.CUSTOM -> listOf(RouteProfile.CUSTOM, RouteProfile.BALANCED, RouteProfile.FASTEST, RouteProfile.MAIN_ROADS, RouteProfile.SHORTEST)
    }

    companion object {
        private val publicRouterSpacing = Mutex()
        private var lastPublicRequestNanos: Long? = null
        private val defaultClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

internal class RouteHttpFailure(val code: Int, val retryAfterSeconds: Long?) : IOException("Routing server error $code")

object ValhallaRouteParser {
    fun parse(json: String, profile: RouteProfile = RouteProfile.FASTEST): RouteBundle {
        val root = JsonParser.parseString(json).asJsonObject
        val trips = mutableListOf(root.requireObject("trip"))
        root.getAsJsonArray("alternates")?.forEach { alternate ->
            val container = alternate.asJsonObject
            trips += (container.getAsJsonObject("trip") ?: container)
        }
        return RouteBundle(trips.mapIndexed { index, trip -> parseTrip(trip, index, profile) })
    }

    private fun parseTrip(trip: JsonObject, index: Int, profile: RouteProfile): RoutePlan {
        val legs = trip.getAsJsonArray("legs") ?: error("Route has no legs")
        require(legs.size() == 1) { "Only single-leg routes are supported" }
        val leg = legs[0].asJsonObject
        val shape = leg.requireString("shape")
        val points = Polyline6.decode(shape)
        val summary = trip.requireObject("summary")
        val maneuvers = leg.getAsJsonArray("maneuvers")?.map { item ->
            val maneuver = item.asJsonObject
            RouteManeuver(
                type = maneuver.requireInt("type"),
                instruction = maneuver.requireString("instruction"),
                beginShapeIndex = maneuver.requireInt("begin_shape_index").also { require(it in points.indices) },
                distanceMetres = maneuver.requireDouble("length") * 1_000.0,
                roundaboutExitNumber = maneuver.get("roundabout_exit_count")?.takeUnless { it.isJsonNull }?.asInt?.takeIf { it > 0 },
                laneGuidance = parseLaneGuidance(maneuver),
                streetNames = maneuver.getAsJsonArray("street_names")?.mapNotNull { it.takeUnless { name -> name.isJsonNull }?.asString } ?: emptyList(),
                endShapeIndex = maneuver.get("end_shape_index")?.takeUnless { it.isJsonNull }?.asInt
                    ?.also { require(it in points.indices && it >= maneuver.requireInt("begin_shape_index")) }
                    ?: maneuver.requireInt("begin_shape_index"),
                durationSeconds = maneuver.doubleOrNull("time")?.takeIf { it.isFinite() && it >= 0.0 },
                spokenInstruction = maneuver.textOrNull("verbal_pre_transition_instruction"),
                succinctSpokenInstruction = maneuver.textOrNull("verbal_succinct_transition_instruction"),
            )
        } ?: emptyList()
        return RoutePlan(
            id = "valhalla-$profile-$index-${shape.hashCode()}",
            points = points,
            maneuvers = maneuvers,
            distanceMetres = summary.requireDouble("length") * 1_000.0,
            durationSeconds = summary.requireDouble("time"),
            profile = profile,
            hasHighway = summary.booleanOrFalse("has_highway"),
            hasToll = summary.booleanOrFalse("has_toll"),
            hasFerry = summary.booleanOrFalse("has_ferry"),
            routerCost = summary.doubleOrNull("cost"),
        ).also { require(it.distanceMetres >= 0 && it.durationSeconds >= 0) }
    }

    private fun JsonObject.requireObject(key: String): JsonObject = getAsJsonObject(key) ?: error("Missing $key")
    private fun JsonObject.requireString(key: String): String = get(key)?.takeUnless { it.isJsonNull }?.asString ?: error("Missing $key")
    private fun JsonObject.requireInt(key: String): Int = get(key)?.takeUnless { it.isJsonNull }?.asInt ?: error("Missing $key")
    private fun JsonObject.requireDouble(key: String): Double = get(key)?.takeUnless { it.isJsonNull }?.asDouble ?: error("Missing $key")
    private fun JsonObject.booleanOrFalse(key: String): Boolean = get(key)?.takeUnless { it.isJsonNull }?.asBoolean ?: false
    private fun JsonObject.doubleOrNull(key: String): Double? = get(key)?.takeUnless { it.isJsonNull }?.asDouble

    private fun parseLaneGuidance(maneuver: JsonObject): ManeuverLaneGuidance? {
        val laneJson = maneuver.getAsJsonArray("lanes") ?: return null
        if (laneJson.size() == 0) return null
        val lanes = laneJson.map { item ->
            val lane = item.asJsonObject
            val markings = lane.get("directions")
            val directions = when {
                markings?.isJsonArray == true -> markings.asJsonArray.mapNotNull { direction ->
                    direction.takeIf { it.isJsonPrimitive }?.asString?.let(LaneDirection::parse)
                }
                markings?.isJsonPrimitive == true -> markings.asString.toIntOrNull()
                    ?.let(LaneDirection::fromValhallaMask).orEmpty()
                else -> emptyList()
            }.ifEmpty { listOf(LaneDirection.UNKNOWN) }
            val active = lane.booleanOrDirectionMask("active")
            LaneRecommendation(
                directions = directions,
                valid = lane.booleanOrDirectionMask("valid") ?: active?.takeIf { it },
                active = active,
                destination = lane.textOrNull("destination") ?: lane.textOrNull("destinations"),
            )
        }
        val confidence = when {
            lanes.any { it.active == true && it.valid == true } -> LaneConfidence.HIGH
            lanes.any { it.valid != null || it.directions.any { direction -> direction != LaneDirection.UNKNOWN } } -> LaneConfidence.MEDIUM
            else -> LaneConfidence.LOW
        }
        return ManeuverLaneGuidance(lanes, confidence)
    }

    private fun JsonObject.booleanOrDirectionMask(key: String): Boolean? {
        val value = get(key)?.takeIf { it.isJsonPrimitive } ?: return null
        val primitive = value.asJsonPrimitive
        if (primitive.isBoolean) return primitive.asBoolean
        if (primitive.isNumber) return primitive.asString.toIntOrNull()?.let { LaneDirection.fromValhallaMask(it).isNotEmpty() }
        return primitive.asString.toBooleanStrictOrNull()
    }

    private fun JsonObject.textOrNull(key: String): String? {
        val value = get(key)?.takeUnless { it.isJsonNull } ?: return null
        if (value.isJsonArray) return value.asJsonArray.mapNotNull { it.takeUnless { item -> item.isJsonNull }?.asString }.joinToString(" · ").takeIf { it.isNotBlank() }
        return value.asString.takeIf { it.isNotBlank() }
    }
}
