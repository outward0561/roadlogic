package dev.roadlogic.app.junctions

import android.content.Context
import android.util.AtomicFile
import com.google.gson.JsonParser
import dev.roadlogic.app.routing.RoutePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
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
        val box = "${bounds.south},${bounds.west},${bounds.north},${bounds.east}"
        val dataset = analysisMutex.withLock { loadDataset(endpoint, box, includeCrossTraffic) }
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

    private suspend fun loadDataset(endpoint: String, box: String, includeCrossTraffic: Boolean): OsmRouteJunctions {
        val version = if (includeCrossTraffic) "v3-cross" else "v2"
        val file = File(cache, "route-junctions-$version-${box.hashCode()}-${endpoint.hashCode()}.json")
        val age = System.currentTimeMillis() - file.lastModified()
        val cached = if (file.isFile && age < OsmSignalLoader.MAX_CACHE_MS && file.length() <= OsmSignalLoader.MAX_BYTES) {
            runCatching { parse(AtomicFile(file).openRead().use { it.readBytes() }) }.getOrNull()
        } else null
        if (cached != null && age < OsmSignalLoader.FRESH_MS) return cached
        val now = System.currentTimeMillis()
        if (now < prefs.getLong("nextRouteJunctionQuery", 0)) {
            return cached ?: throw JunctionDataUnavailable("the junction service is cooling down")
        }
        prefs.edit().putLong("nextRouteJunctionQuery", now + QUERY_INTERVAL_MS).apply()

        // Fetch only junctions, ways connected to them, and those ways' constituent nodes.
        val query = "[out:json][timeout:15];" +
            "(node[highway=traffic_signals]($box);node[crossing=traffic_signals]($box);" +
            "node[highway=mini_roundabout]($box);)->.junctions;" +
            "way(bn.junctions)[highway]->.approaches;" +
            "way[junction=roundabout]($box)->.circles;" +
            if (includeCrossTraffic) {
                "way[highway~\"^(trunk|primary|secondary|tertiary)$\"]($box)->.busy;" +
                    "node(w.busy)->.busy_nodes;" +
                    "way(bn.busy_nodes)[highway]->.crossing_roads;" +
                    "(.junctions;.approaches;.circles;.busy;.crossing_roads;" +
                    "node(w.approaches);node(w.circles);node(w.busy);node(w.crossing_roads););out body;"
            } else {
                "(.junctions;.approaches;.circles;node(w.approaches);node(w.circles););out body;"
            }
        try {
            val url = endpoint.toHttpUrl().newBuilder().addQueryParameter("data", query).build()
            require(url.isHttps)
            val request = Request.Builder().url(url)
                .header("User-Agent", "RoadLogic/0.1.3 (https://github.com/outward0561/roadlogic)")
                .build()
            val payload = http.download(request)
            val dataset = parse(payload)
            currentCoroutineContext().ensureActive()
            // A disk failure need not discard otherwise valid data for the current calculation.
            runCatching {
                val atomic = AtomicFile(file)
                val output = atomic.startWrite()
                try {
                    output.write(payload)
                    atomic.finishWrite(output)
                } catch (failure: Exception) {
                    atomic.failWrite(output)
                    throw failure
                }
                cache.listFiles { entry -> entry.name.startsWith("route-junctions-") && entry.extension == "json" }
                    ?.sortedByDescending { it.lastModified() }?.drop(16)?.forEach { it.delete() }
            }
            return dataset
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is OsmSignalHttpClient.HttpFailure && failure.retryAfterMillis != null) {
                prefs.edit().putLong(
                    "nextRouteJunctionQuery", System.currentTimeMillis() + maxOf(QUERY_INTERVAL_MS, failure.retryAfterMillis),
                ).apply()
            }
            return cached ?: throw JunctionDataUnavailable("OpenStreetMap junction data could not be loaded")
        }
    }

    private fun parse(bytes: ByteArray): OsmRouteJunctions {
        val root = JsonParser.parseString(bytes.toString(Charsets.UTF_8)).asJsonObject
        require(!root.has("remark")) { "Incomplete OSM junction response" }
        return OsmRouteJunctions(root.getAsJsonArray("elements").map { it.asJsonObject })
    }

    private companion object {
        const val QUERY_INTERVAL_MS = 60_000L
        const val DFT_LOOKUP_BUDGET_MS = 15_000L
        val client = OkHttpClient.Builder().callTimeout(22, TimeUnit.SECONDS).build()
    }
}

data class RouteJunctionAnalysis(
    val signals: JunctionAnalysis,
    val crossTraffic: CrossTrafficRouteAnalysis,
)

internal class JunctionDataUnavailable(val reason: String) : Exception(reason)
