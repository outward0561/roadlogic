package dev.roadlogic.app.search

import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Chooses one service per query; failures never trigger an automatic Photon request cascade. */
class OnlineSearchProvider(private val photonUrl: String, private val geoapifyKey: String = "") : GeocodingProvider {
    override suspend fun search(query: String): List<GeocodingResult> {
        if (isPostcode(query)) {
            val url = "https://api.postcodes.io/postcodes/" + query.filterNot(Char::isWhitespace)
            return PostcodeParser.parse(fetch(url))
        }
        if (geoapifyKey.isNotBlank()) {
            val url = "https://api.geoapify.com/v1/geocode/autocomplete".toHttpUrl().newBuilder()
                .addQueryParameter("text", query).addQueryParameter("filter", "countrycode:gb")
                .addQueryParameter("limit", "5").addQueryParameter("apiKey", geoapifyKey).build()
            return GeoapifyParser.parse(fetch(url.toString()))
        }
        return PhotonGeocodingProvider(photonUrl).search(query).distinctBy { it.coordinates }
    }
    private suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(url).build()).execute().use {
            if (!it.isSuccessful) throw IOException("Search unavailable (HTTP ${it.code})")
            it.body?.string() ?: throw IOException("Empty search response")
        }
    }
    companion object {
        private val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).build()
        fun isPostcode(query: String) = Regex("(?i)^[A-Z]{1,2}[0-9][A-Z0-9]?\\s*[0-9][A-Z]{2}$").matches(query.trim())
    }
}
object PostcodeParser {
    fun parse(json: String): List<GeocodingResult> = runCatching {
        val result = JsonParser.parseString(json).asJsonObject.getAsJsonObject("result")
        listOf(GeocodingResult(result["postcode"].asString, "UK postcode", Coordinates(result["latitude"].asDouble, result["longitude"].asDouble)))
    }.getOrDefault(emptyList())
}
object GeoapifyParser {
    fun parse(json: String): List<GeocodingResult> = runCatching {
        JsonParser.parseString(json).asJsonObject.getAsJsonArray("features").mapNotNull { feature ->
            runCatching {
                val p = feature.asJsonObject.getAsJsonObject("properties")
                GeocodingResult(p["formatted"].asString, null, Coordinates(p["lat"].asDouble, p["lon"].asDouble))
            }.getOrNull()
        }.distinctBy { it.coordinates }
    }.getOrDefault(emptyList())
}
