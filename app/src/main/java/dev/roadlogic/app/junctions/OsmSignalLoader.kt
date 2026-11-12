package dev.roadlogic.app.junctions

import android.content.Context
import android.util.AtomicFile
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.floor

internal data class SignalTile(val south: Double, val west: Double) {
    val north get() = south + 0.005
    val east get() = west + 0.005
    val key get() = "$south,$west,$north,$east"
    val fileName get() = "signals-${key.hashCode()}.xml"
    fun contains(point: Coordinates) = point.latitude in south..north && point.longitude in west..east

    companion object {
        fun forBounds(bounds: OsmMapBounds): SignalTile = SignalTile(
            (floor((bounds.south + bounds.north) / 2 * 200) / 200).coerceIn(-90.0, 89.995),
            (floor((bounds.west + bounds.east) / 2 * 200) / 200).coerceIn(-180.0, 179.995),
        )
    }
}

/** Independently cached map overlay; never changes route scoring or requires a route. */
internal class OsmSignalLoader(
    context: Context,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build(),
    private val now: () -> Long = System::currentTimeMillis,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    private val cache = File(context.filesDir, "junction-cache").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("junctions", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val mutableSignals = MutableStateFlow<List<Coordinates>>(emptyList())
    val signals = mutableSignals.asStateFlow()
    private val mutableLoading = MutableStateFlow(false)
    val loading = mutableLoading.asStateFlow()
    private val mutableError = MutableStateFlow<String?>(null)
    val error = mutableError.asStateFlow()
    // Retain neighbouring downloaded tiles when panning, with a bounded memory footprint.
    private val loaded = linkedMapOf<String, Pair<Long, List<Coordinates>>>()

    suspend fun load(visible: OsmMapBounds): List<Coordinates> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val tile = SignalTile.forBounds(visible)
            val file = File(cache, tile.fileName)
            mutableLoading.value = true
            mutableError.value = null
            try {
                val cached = readCache(file)?.filter(tile::contains)
                if (cached != null) publish(tile, cached, file.lastModified())
                if (cached != null && age(file) < FRESH_MS) return@withLock cached

                // Separate from the Overpass route-analysis budget. Waiting is cancellable;
                // the latest viewport gets its turn automatically, without another map gesture.
                val wait = (prefs.getLong("nextMapQuery", 0) - now()).coerceIn(0, MAX_BACKOFF_MS)
                if (wait > 0) {
                    mutableError.value = "Waiting for the map service limit; download will resume automatically"
                    pause(wait)
                }
                currentCoroutineContext().ensureActive()
                mutableError.value = null
                prefs.edit().putLong("nextMapQuery", now() + REQUEST_INTERVAL_MS).apply()
                val endpoint = prefs.getString("mapEndpoint", "https://api.openstreetmap.org/api/0.6/map")!!
                val request = Request.Builder()
                    .url("$endpoint?bbox=${tile.west},${tile.south},${tile.east},${tile.north}")
                    .header("User-Agent", "RoadLogic/0.1 (https://github.com/outward0561/roadlogic)")
                    .build()
                val payload = download(request)
                currentCoroutineContext().ensureActive()
                val points = OsmSignalParser.parse(payload).filter(tile::contains)
                currentCoroutineContext().ensureActive()
                val atomic = AtomicFile(file)
                val output = atomic.startWrite()
                try {
                    output.write(payload)
                    atomic.finishWrite(output)
                } catch (failure: Exception) {
                    atomic.failWrite(output)
                    throw failure
                }
                file.setLastModified(now())
                publish(tile, points, now())
                points
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                if (failure is SignalHttpException && failure.retryAfterMillis != null) {
                    prefs.edit().putLong("nextMapQuery", now() + maxOf(REQUEST_INTERVAL_MS, failure.retryAfterMillis)).apply()
                }
                mutableError.value = when (failure) {
                    is InterruptedIOException -> "Map signal download timed out"
                    is java.net.UnknownHostException -> "Cannot reach OpenStreetMap; check your connection"
                    else -> failure.message ?: "Map signal download failed"
                }
                loaded.values.flatMap { it.second }.distinct()
            } finally {
                mutableLoading.value = false
            }
        }
    }

    private fun age(file: File) = (now() - file.lastModified()).coerceAtLeast(0)
    private fun readCache(file: File): List<Coordinates>? {
        if (!file.exists() || age(file) > MAX_CACHE_MS) return null
        return try {
            require(file.length() <= MAX_BYTES)
            AtomicFile(file).openRead().use { OsmSignalParser.parse(it.readBytes()) }
        } catch (_: Exception) {
            // An invalid/old cache must not prevent a fresh download.
            null
        }
    }

    private fun publish(tile: SignalTile, points: List<Coordinates>, timestamp: Long) {
        loaded.entries.removeAll { now() - it.value.first > MAX_CACHE_MS }
        loaded.remove(tile.key)
        loaded[tile.key] = timestamp to points
        while (loaded.size > 12) loaded.remove(loaded.keys.first())
        mutableSignals.value = loaded.values.flatMap { it.second }.distinct()
    }

    private suspend fun download(request: Request): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (!it.isSuccessful) throw SignalHttpException(it.code, retryAfter(it.header("Retry-After")))
                        val body = it.body ?: throw IOException("OpenStreetMap returned an empty response")
                        if (body.contentLength() > MAX_BYTES) throw IOException("OpenStreetMap map tile is too large")
                        body.byteStream().use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                if (!continuation.isActive) throw IOException("Cancelled")
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > MAX_BYTES) throw IOException("OpenStreetMap map tile is too large")
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        }
                    }
                    if (continuation.isActive) continuation.resume(bytes)
                } catch (failure: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        })
    }

    private fun retryAfter(value: String?): Long? {
        if (value == null) return null
        val seconds = value.toLongOrNull()?.coerceIn(0, MAX_BACKOFF_MS / 1000)
        return if (seconds != null) seconds * 1000 else runCatching {
            (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now())
                .coerceIn(0, MAX_BACKOFF_MS)
        }.getOrNull()
    }

    private class SignalHttpException(code: Int, val retryAfterMillis: Long?) :
        IOException("OpenStreetMap returned HTTP $code")

    companion object {
        const val REQUEST_INTERVAL_MS = 60_000L
        const val FRESH_MS = 7 * 86_400_000L
        const val MAX_CACHE_MS = 30 * 86_400_000L
        const val MAX_BACKOFF_MS = 3_600_000L
        const val MAX_BYTES = 8_000_000L
    }
}
