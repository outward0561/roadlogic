package dev.roadlogic.app.junctions

import android.content.Context
import android.util.AtomicFile
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** Sparse visible-area queries; the existing tiny map tile is a labelled fallback only. */
internal class OsmViewportSignalLoader(
    context: Context,
    client: OkHttpClient = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build(),
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val tileLoader: OsmSignalLoader = OsmSignalLoader(context, client, now, pause),
) {
    private val http = OsmSignalHttpClient(client, now)
    private val cache = File(context.filesDir, "junction-cache").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("junctions", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val mutableSignals = MutableStateFlow<List<Coordinates>>(emptyList())
    val signals = mutableSignals.asStateFlow()
    private val mutableLoading = MutableStateFlow(false)
    val loading = mutableLoading.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    private val mutableCoverage = MutableStateFlow<OsmMapBounds?>(null)
    val coverage = mutableCoverage.asStateFlow()
    private val remembered = linkedMapOf<String, Pair<Long, List<Coordinates>>>()

    suspend fun load(visible: OsmMapBounds): List<Coordinates> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val area = SignalArea.forBounds(visible)
            val endpoint = prefs.getString("signalAreaEndpoint", null) ?: area.defaultEndpoint
            val cacheKey = "${area.key}-${endpoint.hashCode()}"
            val file = File(cache, "signal-area-v1-$cacheKey.xml")
            mutableLoading.value = true
            mutableError.value = null
            var cached: List<Coordinates>? = null
            try {
                cached = readCache(file)?.filter {
                    it.latitude in area.bounds.south..area.bounds.north && it.longitude in area.bounds.west..area.bounds.east
                }
                currentCoroutineContext().ensureActive()
                if (cached != null) publish(cacheKey, area.bounds, cached, file.lastModified())
                if (cached != null && age(file) < OsmSignalLoader.FRESH_MS) return@withLock cached

                val wait = (prefs.getLong("nextSignalAreaQuery", 0) - now())
                    .coerceIn(0, OsmSignalLoader.MAX_BACKOFF_MS)
                if (wait > 0) {
                    mutableError.value = "Waiting for the signal service limit; download resumes automatically"
                    pause(wait)
                }
                currentCoroutineContext().ensureActive()
                mutableError.value = null
                prefs.edit().putLong("nextSignalAreaQuery", now() + INTERVAL_MS).apply()
                val request = Request.Builder()
                    .url(endpoint.toHttpUrl().newBuilder().addQueryParameter("data", area.query).build())
                    .header("User-Agent", "RoadLogic/0.1 (https://github.com/outward0561/roadlogic)")
                    .build()
                val bytes = http.download(request)
                val points = OsmSignalParser.parse(bytes).filter {
                    it.latitude in area.bounds.south..area.bounds.north && it.longitude in area.bounds.west..area.bounds.east
                }
                require(points.size <= 4000) { "Signal query too large; zoom in" }
                currentCoroutineContext().ensureActive()
                val atomic = AtomicFile(file)
                val output = atomic.startWrite()
                try { output.write(bytes); atomic.finishWrite(output) }
                catch (failure: Exception) { atomic.failWrite(output); throw failure }
                file.setLastModified(now())
                publish(cacheKey, area.bounds, points, now())
                // Bound disk use as well as in-memory markers. No national data downloads.
                cache.listFiles { f -> f.name.startsWith("signal-area-v1-") && f.name.endsWith(".xml") }
                    ?.sortedByDescending { it.lastModified() }?.drop(32)?.forEach { it.delete() }
                points
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure is OsmSignalHttpClient.HttpFailure && failure.retryAfterMillis != null) {
                    prefs.edit().putLong("nextSignalAreaQuery", now() + maxOf(INTERVAL_MS, failure.retryAfterMillis)).apply()
                }
                val reason = when (failure) {
                    is java.net.UnknownHostException -> "Signal service address lookup failed"
                    is java.io.InterruptedIOException -> "Signal area download timed out"
                    else -> failure.message ?: "Signal area unavailable"
                }
                if (cached != null) {
                    mutableError.value = "$reason; showing cached signals"
                    return@withLock cached
                }
                // Do not send a second request elsewhere in response to a rate-limit rejection,
                // or send custom-provider coordinates to a different provider unexpectedly.
                if ((failure is OsmSignalHttpClient.HttpFailure && failure.code == 429) ||
                    prefs.contains("signalAreaEndpoint")) {
                    mutableError.value = reason
                    return@withLock emptyList()
                }
                mutableError.value = "$reason; trying limited map coverage"
                val fallback = tileLoader.load(visible)
                currentCoroutineContext().ensureActive()
                if (fallback.isNotEmpty()) {
                    val tile = SignalTile.forBounds(visible)
                    // This remains explicitly partial and never populates the area cache.
                    mutableSignals.value = (mutableSignals.value + fallback).distinct()
                    mutableCoverage.value = OsmMapBounds(tile.south, tile.west, tile.north, tile.east)
                    mutableError.value = "Limited signal coverage; wider-area service unavailable"
                } else mutableError.value = tileLoader.error.value ?: "$reason; no signals in the fallback tile"
                fallback
            } finally { mutableLoading.value = false }
        }
    }

    private fun age(file: File) = (now() - file.lastModified()).coerceAtLeast(0)
    private fun readCache(file: File): List<Coordinates>? {
        if (!file.exists() || age(file) > OsmSignalLoader.MAX_CACHE_MS || file.length() > OsmSignalLoader.MAX_BYTES) return null
        return runCatching { AtomicFile(file).openRead().use { OsmSignalParser.parse(it.readBytes()) } }.getOrNull()
    }
    private fun publish(key: String, bounds: OsmMapBounds, points: List<Coordinates>, timestamp: Long) {
        remembered.entries.removeAll { now() - it.value.first > OsmSignalLoader.MAX_CACHE_MS }
        remembered.remove(key)
        remembered[key] = timestamp to points
        while (remembered.size > 8) remembered.remove(remembered.keys.first())
        mutableSignals.value = remembered.values.flatMap { it.second }.distinct()
        mutableCoverage.value = bounds
    }
    companion object { const val INTERVAL_MS = 15_000L }
}
