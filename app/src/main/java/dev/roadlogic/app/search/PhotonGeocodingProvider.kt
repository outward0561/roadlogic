package dev.roadlogic.app.search

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Forward geocoding against a self-hosted Photon instance. Searches are not location-biased. */
class PhotonGeocodingProvider(
    private val serverUrl: String,
    private val client: OkHttpClient = defaultClient,
) : GeocodingProvider {
    override suspend fun search(query: String): List<GeocodingResult> {
        val normalizedQuery = query.trim()
        require(normalizedQuery.length >= MIN_QUERY_LENGTH) { "Enter at least two characters to search." }
        val request = Request.Builder().url(searchUrl(serverUrl, normalizedQuery)).get().build()
        val call = client.newCall(request)

        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    continuation.resumeIfActive(Result.failure(e))
                }

                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val result = runCatching {
                        response.use {
                            if (!it.isSuccessful) throw IOException("Photon search failed (HTTP ${it.code}).")
                            val body = it.body?.string() ?: throw IOException("Photon returned an empty response.")
                            PhotonGeoJsonParser.parse(body)
                        }
                    }
                    continuation.resumeIfActive(result)
                }
            })
        }
    }

    companion object {
        const val MIN_QUERY_LENGTH = 2
        const val RESULT_LIMIT = 5

        private val defaultClient = OkHttpClient.Builder()
            .callTimeout(12, TimeUnit.SECONDS)
            .build()

        internal fun searchUrl(serverUrl: String, query: String): HttpUrl {
            val base = serverUrl.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Enter a valid Photon server URL.")
            return base.newBuilder()
                .addPathSegment("api")
                .addQueryParameter("q", query)
                .addQueryParameter("countrycode", "gb")
                .addQueryParameter("lang", "en")
                .addQueryParameter("limit", RESULT_LIMIT.toString())
                .build()
        }
    }
}

private fun CancellableContinuation<List<GeocodingResult>>.resumeIfActive(result: Result<List<GeocodingResult>>) {
    if (isActive) resumeWith(result)
}

object PhotonGeoJsonParser {
    fun parse(json: String): List<GeocodingResult> {
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return emptyList()
        val features = root.get("features")?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return features.mapNotNull(::parseFeature)
            .distinctBy { listOf(it.title.lowercase(), it.coordinates.latitude, it.coordinates.longitude) }
            .take(PhotonGeocodingProvider.RESULT_LIMIT)
    }

    private fun parseFeature(feature: JsonElement): GeocodingResult? = runCatching {
        val objectValue = feature.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val properties = objectValue.get("properties")?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val coordinateValues = objectValue.getAsJsonObject("geometry")
            ?.get("coordinates")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        if (coordinateValues.size() < 2) return null
        val longitude = coordinateValues[0].asDouble
        val latitude = coordinateValues[1].asDouble
        val coordinates = Coordinates(latitude, longitude)

        val name = properties.string("name")
        val street = listOfNotNull(properties.string("housenumber"), properties.string("street"))
            .joinToString(" ")
        val postcode = properties.string("postcode")
        val town = properties.string("city") ?: properties.string("district") ?: properties.string("county")
        val locality = listOfNotNull(postcode, town).joinToString(" ")
        val title = name ?: street.takeIf(String::isNotBlank) ?: locality.takeIf(String::isNotBlank) ?: properties.string("country")
            ?: return null
        val subtitle = listOfNotNull(street.takeIf(String::isNotBlank), postcode, town, properties.string("state"), properties.string("country"))
            .filter { it.isNotBlank() && !title.equals(it, ignoreCase = true) }
            .distinct()
            .joinToString(", ")
            .ifBlank { null }
        GeocodingResult(title, subtitle, coordinates)
    }.getOrNull()

    private fun JsonObject.string(key: String): String? = get(key)
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString
        ?.trim()
        ?.takeIf(String::isNotEmpty)
}
