package dev.roadlogic.app.junctions

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import dev.roadlogic.app.junctions.OsmSignalLoader.Companion.MAX_BYTES
import dev.roadlogic.app.junctions.OsmSignalLoader.Companion.MAX_BACKOFF_MS

/** Shared cancellable, size-bounded HTTPS transport for OSM data sources. */
internal class OsmSignalHttpClient(private val client: OkHttpClient, private val now: () -> Long) {
    suspend fun download(request: Request, maximumBytes: Long = MAX_BYTES): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (!it.isSuccessful) throw HttpFailure(it.code, retryAfter(it.header("Retry-After")))
                        val body = it.body ?: throw IOException("OpenStreetMap returned an empty response")
                        if (body.contentLength() > maximumBytes) throw IOException("OpenStreetMap response is too large")
                        body.byteStream().use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                if (!continuation.isActive) throw IOException("Cancelled")
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > maximumBytes) throw IOException("OpenStreetMap response is too large")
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

    class HttpFailure(val code: Int, val retryAfterMillis: Long?) :
        IOException("OpenStreetMap returned HTTP $code")

}
