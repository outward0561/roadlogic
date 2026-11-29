package dev.roadlogic.app.junctions

import android.content.Context
import android.util.AtomicFile
import com.google.gson.JsonParser
import com.google.gson.JsonParseException
import dev.roadlogic.app.routing.RoutePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.floor

class OsmJunctionRepository(context: Context) {
    private val mapSignals = OsmViewportSignalLoader(context)
    val signals = mapSignals.signals
    val loading = mapSignals.loading
    val error = mapSignals.error
    val coverage = mapSignals.coverage
    private val cache = File(context.filesDir, "junction-cache").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("junctions", Context.MODE_PRIVATE)
    private val http = OsmSignalHttpClient(client, System::currentTimeMillis)
    private val analysisMutex = Mutex()
    private val historicalTraffic = DftHistoricalTrafficRepository(context)

    suspend fun restoreSavedSignals() = mapSignals.restoreSavedSignals()

    suspend fun loadVisibleSignals(visible: OsmMapBounds) = mapSignals.load(visible)

    suspend fun analyse(routes: List<RoutePlan>): Map<String, JunctionAnalysis> =
        analyseRoutes(routes, includeCrossTraffic = false).mapValues { it.value.signals }

    suspend fun analyseRoutes(
        routes: List<RoutePlan>,
        includeCrossTraffic: Boolean,
        atMillis: Long = System.currentTimeMillis(),
        volumeProvider: CrossTrafficVolumeProvider? = null,
    ): Map<String, RouteJunctionAnalysis> = withContext(Dispatchers.IO) {
        require(routes.isNotEmpty())
        val points = routes.flatMap { it.points }
        val bounds = OsmMapBounds(
            south = (floor(points.minOf { it.latitude } * 100) / 100 - 0.01).coerceAtLeast(-90.0),
            west = (floor(points.minOf { it.longitude } * 100) / 100 - 0.01).coerceAtLeast(-180.0),
            north = (ceil(points.maxOf { it.latitude } * 100) / 100 + 0.01).coerceAtMost(90.0),
            east = (ceil(points.maxOf { it.longitude } * 100) / 100 + 0.01).coerceAtMost(180.0),
        )
        val height = bounds.north - bounds.south
        val width = bounds.east - bounds.west
        if (height > 0.5 || width > 0.5 || height * width > 0.12) {
            throw JunctionDataUnavailable("the route spans too large an area")
        }
        val endpoint = prefs.getString("endpoint", null) ?: bounds.defaultOverpassEndpoint()
        val corridorBoxes = OsmRouteQuery.corridorBounds(routes)
        if (corridorBoxes.isEmpty() || corridorBoxes.size > MAX_CORRIDOR_BOXES) {
            throw JunctionDataUnavailable("the route geometry could not be bounded for an OSM query")
        }
        val queryKey = corridorBoxes.joinToString(";") { it.overpassBox() }
        val dataset = analysisMutex.withLock { loadDataset(endpoint, corridorBoxes, queryKey, includeCrossTraffic) }
        val resolvedVolumeProvider = if (!includeCrossTraffic || volumeProvider != null) volumeProvider else try {
            withTimeoutOrNull(DFT_LOOKUP_BUDGET_MS) { historicalTraffic.providerFor(dataset.trafficRoadways()) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The OSM route data is sufficient for baseline routing. DfT is an optional signal
            // for the cross-traffic model and must never block navigation when unavailable.
            null
        }
        routes.associate { route ->
            currentCoroutineContext().ensureActive()
            route.id to RouteJunctionAnalysis(
                signals = dataset.analyse(route),
                crossTraffic = if (includeCrossTraffic) dataset.analyseCrossTraffic(route, atMillis, resolvedVolumeProvider)
                    else CrossTrafficRouteAnalysis(emptyList(), dataAvailable = false),
            )
        }
    }

    private suspend fun loadDataset(
        endpoint: String,
        corridorBoxes: List<OsmRouteQuery.Bounds>,
        queryKey: String,
        includeCrossTraffic: Boolean,
    ): OsmRouteJunctions {
        val version = if (includeCrossTraffic) "v4-cross-corridor" else "v4-corridor"
        val file = File(cache, "route-junctions-$version-${queryKey.hashCode()}-${endpoint.hashCode()}.json")
        val age = System.currentTimeMillis() - file.lastModified()
        val cached = if (file.isFile && age < OsmSignalLoader.MAX_CACHE_MS && file.length() <= MAX_ROUTE_BYTES) {
            runCatching { parse(AtomicFile(file).openRead().use { it.readBytes() }) }.getOrNull()
        } else null
        if (cached != null && age < OsmSignalLoader.FRESH_MS) return cached
        val now = System.currentTimeMillis()
        // Use a new key so upgrades do not inherit the old blanket 60-second local cooldown.
        // Fresh route data is already returned above, so this only spaces distinct queries.
        val nextAllowedAt = prefs.getLong(ROUTE_QUERY_NEXT_ALLOWED_KEY, 0)
        if (now < nextAllowedAt) {
            val retrySeconds = OsmRouteQuery.queryCooldownSeconds(nextAllowedAt, now)
            return cached ?: throw JunctionDataUnavailable(
                "junction data is temporarily throttled; retry in about $retrySeconds seconds",
            )
        }

        val query = OsmRouteQuery.buildQuery(corridorBoxes, includeCrossTraffic)
        var failure: Exception? = null
        val endpoints = OsmRouteQuery.queryEndpoints(endpoint, corridorBoxes)
        for (queryEndpoint in endpoints) {
            try {
                val request = OsmRouteQuery.buildRequest(
                    queryEndpoint,
                    query,
                    "RoadLogic/0.1.9 (https://github.com/outward0561/roadlogic)",
                )
                // Space requests by start time. A slow or timed-out query has already occupied
                // the service for longer than this interval and must not block the signal-only
                // fallback that follows cross-traffic failure.
                prefs.edit().putLong(
                    ROUTE_QUERY_NEXT_ALLOWED_KEY,
                    OsmRouteQuery.nextQueryAllowedAt(System.currentTimeMillis()),
                ).apply()
                val payload = http.download(request, MAX_ROUTE_BYTES)
                val dataset = parse(payload)
                currentCoroutineContext().ensureActive()
                // A disk failure need not discard otherwise valid data for the current calculation.
                runCatching {
                    val atomic = AtomicFile(file)
                    val output = atomic.startWrite()
                    try {
                        output.write(payload)
                        atomic.finishWrite(output)
                    } catch (writeFailure: Exception) {
                        atomic.failWrite(output)
                        throw writeFailure
                    }
                    cache.listFiles { entry -> entry.name.startsWith("route-junctions-") && entry.extension == "json" }
                        ?.sortedByDescending { it.lastModified() }?.drop(16)?.forEach { it.delete() }
                }
                return dataset
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (requestFailure: Exception) {
                // Honor a server Retry-After only for actual rate limiting. For other failures,
                // keep the start-time spacing recorded above; a long timeout has already elapsed.
                if (requestFailure is OsmSignalHttpClient.HttpFailure && requestFailure.code == 429) {
                    prefs.edit().putLong(
                        ROUTE_QUERY_NEXT_ALLOWED_KEY,
                        OsmRouteQuery.nextQueryAllowedAt(System.currentTimeMillis(), requestFailure),
                    ).apply()
                }
                failure = requestFailure
                val hasFallback = queryEndpoint != endpoints.last()
                if (!hasFallback || !OsmRouteQuery.mayTryFallback(requestFailure)) break
            }
        }
        if (cached != null) return cached
        val finalFailure = failure ?: IOException("No OSM junction endpoint was available")
        val reason = when (finalFailure) {
            is InterruptedIOException -> "the OpenStreetMap junction query timed out"
            is OsmSignalHttpClient.HttpFailure -> if (finalFailure.code == 429) {
                "the OpenStreetMap junction service rate-limited this request"
            } else "the OpenStreetMap junction service returned HTTP ${finalFailure.code}"
            is java.net.UnknownHostException -> "the OpenStreetMap junction service could not be reached"
            is JsonParseException, is IllegalArgumentException, is IllegalStateException -> "the OpenStreetMap junction response was incomplete"
            else -> "the OpenStreetMap junction service is unavailable"
        }
        throw JunctionDataUnavailable(reason)
    }

    private companion object {
        const val ROUTE_QUERY_NEXT_ALLOWED_KEY = "nextRouteJunctionQueryV2"
        const val DFT_LOOKUP_BUDGET_MS = 15_000L
        const val MAX_ROUTE_BYTES = 16_000_000L
        const val MAX_CORRIDOR_BOXES = 512
        val client = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()
    }

    private fun parse(bytes: ByteArray): OsmRouteJunctions {
        val root = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
        require(!root.has("remark")) { "Incomplete OSM junction response" }
        return OsmRouteJunctions(root.getAsJsonArray("elements").map { it.asJsonObject })
    }

}

data class RouteJunctionAnalysis(
    val signals: JunctionAnalysis,
    val crossTraffic: CrossTrafficRouteAnalysis,
)

internal class JunctionDataUnavailable(val reason: String) : Exception(reason)
