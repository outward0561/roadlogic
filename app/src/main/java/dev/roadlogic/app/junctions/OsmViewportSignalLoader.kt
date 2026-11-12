package dev.roadlogic.app.junctions

import android.content.Context
import android.util.AtomicFile
import dev.roadlogic.app.Coordinates
import com.google.gson.Gson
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
    private data class SavedArea(
        val key: String,
        val timestampMillis: Long,
        val bounds: OsmMapBounds,
        val signals: List<Coordinates>,
    )
    private data class SavedSnapshot(val areas: List<SavedArea>)
    private data class RememberedArea(val timestampMillis: Long, val bounds: OsmMapBounds, val signals: List<Coordinates>)
    private val snapshotFile = File(cache, "visible-signals-v1.json")
    private val restoreMutex = Mutex()
    private var restored = false
    private val remembered = linkedMapOf<String, RememberedArea>()

    /** Restore the last map's markers before fetching a new viewport. */
    suspend fun restoreSavedSignals() = withContext(Dispatchers.IO) {
        restoreMutex.withLock {
            if (restored) return@withLock
            try {
                if (snapshotFile.exists() && snapshotFile.length() <= MAX_SNAPSHOT_BYTES) {
                    val snapshot = AtomicFile(snapshotFile).openRead().use {
                        Gson().fromJson(it.reader(Charsets.UTF_8), SavedSnapshot::class.java)
                    }
                    snapshot?.areas.orEmpty().takeLast(MAX_REMEMBERED_AREAS).forEach { saved ->
                        val age = (now() - saved.timestampMillis).coerceAtLeast(0)
                        if (age <= OsmSignalLoader.MAX_CACHE_MS && saved.signals.size <= MAX_SIGNALS_PER_AREA) {
                            val valid = saved.signals.mapNotNull { point ->
                                runCatching { Coordinates(point.latitude, point.longitude) }.getOrNull()
                            }.filter { point ->
                                point.latitude in saved.bounds.south..saved.bounds.north &&
                                    point.longitude in saved.bounds.west..saved.bounds.east
                            }.distinct()
                            remembered[saved.key] = RememberedArea(saved.timestampMillis, saved.bounds, valid)
                        }
                    }
                    val latest = remembered.values.lastOrNull()
                    mutableSignals.value = remembered.values.flatMap { it.signals }.distinct()
                    mutableCoverage.value = latest?.bounds
                }
            } catch (_: Exception) {
                // A damaged snapshot must never prevent normal map use or fresh downloads.
                remembered.clear()
                mutableSignals.value = emptyList()
                mutableCoverage.value = null
            } finally {
                restored = true
            }
        }
    }

    suspend fun load(visible: OsmMapBounds): List<Coordinates> = withContext(Dispatchers.IO) {
        restoreSavedSignals()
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
                    publish("tile:${tile.south},${tile.west}", OsmMapBounds(tile.south, tile.west, tile.north, tile.east), fallback, now())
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
        remembered.entries.removeAll { now() - it.value.timestampMillis > OsmSignalLoader.MAX_CACHE_MS }
        remembered.remove(key)
        remembered[key] = RememberedArea(timestamp, bounds, points.take(MAX_SIGNALS_PER_AREA))
        while (remembered.size > MAX_REMEMBERED_AREAS) remembered.remove(remembered.keys.first())
        mutableSignals.value = remembered.values.flatMap { it.signals }.distinct()
        mutableCoverage.value = bounds
        persistSnapshot()
    }

    private fun persistSnapshot() {
        runCatching {
            val entries = remembered.map { (key, area) ->
                SavedArea(key, area.timestampMillis, area.bounds, area.signals)
            }
            val bytes = Gson().toJson(SavedSnapshot(entries)).toByteArray(Charsets.UTF_8)
            if (bytes.size > MAX_SNAPSHOT_BYTES) return
            val atomic = AtomicFile(snapshotFile)
            val output = atomic.startWrite()
            try {
                output.write(bytes)
                atomic.finishWrite(output)
            } catch (failure: Exception) {
                atomic.failWrite(output)
                throw failure
            }
        }
    }
    companion object {
        const val INTERVAL_MS = 15_000L
        private const val MAX_REMEMBERED_AREAS = 8
        private const val MAX_SIGNALS_PER_AREA = 4000
        private const val MAX_SNAPSHOT_BYTES = 8_000_000
    }
}
