package dev.roadlogic.app.traffic

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import java.util.concurrent.TimeUnit

/** TfL Unified API provides London road disruption and closure records, not live speed observations. */
class TflTrafficProvider(
    private val client: OkHttpClient = defaultClient,
    private val baseUrl: String = API_BASE,
    private val clockMillis: () -> Long = System::currentTimeMillis,
) : TrafficIncidentProvider {
    override val source: String = SOURCE_NAME

    @Volatile private var roadDirectoryCache: Pair<Long, Set<String>>? = null
    @Volatile private var disruptionCache: Pair<String, TrafficFetchResult>? = null

    override suspend fun fetch(roadIds: Set<String>): TrafficFetchResult = withContext(Dispatchers.IO) {
        val fetchedAt = clockMillis()
        val requested = roadIds.map(RoadIdentifierExtractor::normalize).filter(String::isNotBlank).toSet()
        if (requested.isEmpty()) {
            return@withContext TrafficFetchResult(source, fetchedAt, requested, emptySet(), emptyList(), true, "No major road identifiers were found in the route.")
        }
        val cacheKey = requested.sorted().joinToString(",")
        disruptionCache?.takeIf {
            it.first == cacheKey && fetchedAt - it.second.fetchedAtMillis in 0 until DISRUPTION_CACHE_MILLIS
        }?.let {
            return@withContext it.second
        }

        val supported = supportedRoadIds(fetchedAt)
        val queried = requested.intersect(supported)
        if (queried.isEmpty()) {
            val unsupported = TrafficFetchResult(
                source, fetchedAt, requested, emptySet(), emptyList(), true,
                "TfL disruption coverage does not include the major roads on this route.",
            )
            disruptionCache = cacheKey to unsupported
            return@withContext unsupported
        }

        val url = "$baseUrl/Road/${queried.sorted().joinToString(",")}/Disruption?stripContent=false"
        val responseBody = get(url)
        val incidents = parseIncidents(responseBody, queried, fetchedAt)
        val status = if (incidents.isEmpty()) "No active TfL disruption reports were returned for covered roads." else
            "${incidents.size} active TfL disruption report${if (incidents.size == 1) "" else "s"} received."
        TrafficFetchResult(source, fetchedAt, requested, queried, incidents, true, status).also {
            disruptionCache = cacheKey to it
        }
    }

    private suspend fun supportedRoadIds(nowMillis: Long): Set<String> {
        roadDirectoryCache?.takeIf { nowMillis - it.first < DIRECTORY_CACHE_MILLIS }?.let { return it.second }
        val body = get("$baseUrl/Road")
        val ids = JsonParser.parseString(body).asJsonArray.mapNotNull { item ->
            item.asJsonObject.get("id")?.takeUnless { it.isJsonNull }?.asString?.let(RoadIdentifierExtractor::normalize)
        }.toSet()
        roadDirectoryCache = nowMillis to ids
        return ids
    }

    private suspend fun get(url: String): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("Accept", "application/json").get().build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException("TfL road reports unavailable (HTTP ${response.code}).")
            body
        }
    }

    internal fun parseIncidents(json: String, queriedRoadIds: Set<String>, fetchedAtMillis: Long): List<TrafficIncident> {
        val rows = JsonParser.parseString(json).asJsonArray
        return rows.mapNotNull { row -> parseIncident(row.asJsonObject, queriedRoadIds, fetchedAtMillis) }
            .distinctBy { it.id }
    }

    private fun parseIncident(row: JsonObject, queriedRoadIds: Set<String>, fetchedAtMillis: Long): TrafficIncident? {
        val status = row.text("status")
        if (status != null && !status.equals("Active", ignoreCase = true)) return null
        val updated = parseTimestamp(row.text("currentUpdateDateTime") ?: row.text("lastModifiedTime"))
        val end = parseTimestamp(row.text("endDateTime"))
        val expires = minOf(
            end ?: Long.MAX_VALUE,
            updated?.plus(MAX_RECORD_AGE_MILLIS) ?: (fetchedAtMillis + UNKNOWN_TIMESTAMP_AGE_MILLIS),
            fetchedAtMillis + MAX_RECORD_AGE_MILLIS,
        )
        if (expires <= fetchedAtMillis) return null
        val start = parseTimestamp(row.text("startDateTime"))
        if (start != null && start > fetchedAtMillis) return null

        val age = updated?.let { fetchedAtMillis - it }
        val confidence = when {
            age == null -> TrafficDataConfidence.LOW
            age < 0 -> TrafficDataConfidence.LOW
            age <= HIGH_CONFIDENCE_AGE_MILLIS -> TrafficDataConfidence.HIGH
            age <= MEDIUM_CONFIDENCE_AGE_MILLIS -> TrafficDataConfidence.MEDIUM
            else -> TrafficDataConfidence.LOW
        }
        val corridorIds = row.getAsJsonArray("corridorIds")?.mapNotNull { it.stringOrNull() }
            ?.map(RoadIdentifierExtractor::normalize)?.toSet().orEmpty()
        val associatedRoadIds = if (corridorIds.isNotEmpty()) corridorIds else queriedRoadIds
        val streetRows = row.getAsJsonArray("streets")
        val streetClosure = streetRows?.any { item ->
            item.asJsonObject.text("closure")?.let { closure ->
                val value = closure.lowercase(Locale.UK)
                value.contains("closed") || value.contains("closure")
            } == true
        } == true
        val closureFlag = row.get("hasClosures")?.takeUnless { it.isJsonNull }?.asBoolean == true
        val direction = streetRows?.mapNotNull { it.asJsonObject.text("directions") }?.distinct()?.joinToString(", ")?.takeIf(String::isNotBlank)
        val geometryObject = row.getAsJsonObject("geometry") ?: row.getAsJsonObject("geography")
        val pointGeometry = row.text("point")?.let(::parsePointGeometry)
        val parsedGeometry = geometryObject?.let(::parseGeometry)
            ?: pointGeometry
            ?: return null
        val comment = row.text("comments")?.trim().orEmpty()
        val update = row.text("currentUpdate")?.trim()?.takeIf(String::isNotBlank)
        val description = comment.ifBlank { update.orEmpty() }.ifBlank { "TfL disruption report" }

        return TrafficIncident(
            id = row.text("id") ?: "tfl-${row.hashCode()}",
            source = SOURCE_NAME,
            roadIds = associatedRoadIds,
            category = row.text("category")?.takeIf(String::isNotBlank) ?: "Disruption",
            subCategory = row.text("subCategory")?.takeIf(String::isNotBlank),
            severity = row.text("severity")?.takeIf(String::isNotBlank),
            location = row.text("location")?.takeIf(String::isNotBlank),
            description = description,
            updateText = update,
            direction = direction,
            updatedAtMillis = updated,
            expiresAtMillis = expires,
            confidence = confidence,
            hasClosure = closureFlag || streetClosure,
            geometryPaths = parsedGeometry.first,
            geometryIsArea = parsedGeometry.second,
            licence = LICENCE,
        )
    }

    private fun parseGeometry(geometry: JsonObject): Pair<List<List<Coordinates>>, Boolean>? {
        val type = geometry.text("type") ?: return null
        val coordinates = geometry.get("coordinates") ?: return null
        val paths = coordinatePaths(coordinates)
        if (paths.isEmpty()) return null
        return paths to (type.equals("Polygon", true) || type.equals("MultiPolygon", true))
    }

    private fun parsePointGeometry(value: String): Pair<List<List<Coordinates>>, Boolean>? = runCatching {
        val array = JsonParser.parseString(value).asJsonArray
        val coordinate = coordinatePair(array) ?: return null
        listOf(listOf(coordinate)) to false
    }.getOrNull()

    private fun coordinatePaths(element: JsonElement): List<List<Coordinates>> {
        if (!element.isJsonArray) return emptyList()
        val array = element.asJsonArray
        if (coordinatePair(array) != null) return listOfNotNull(listOfNotNull(coordinatePair(array)).takeIf { it.isNotEmpty() })
        if (array.size() == 0) return emptyList()
        if (array.all { it.isJsonArray && coordinatePair(it.asJsonArray) != null }) {
            val path = array.mapNotNull { coordinatePair(it.asJsonArray) }
            return if (path.isEmpty()) emptyList() else listOf(path)
        }
        return array.flatMap(::coordinatePaths)
    }

    private fun coordinatePair(array: JsonArray): Coordinates? {
        if (array.size() < 2 || !array[0].isJsonPrimitive || !array[1].isJsonPrimitive) return null
        val longitude = array[0].asDouble
        val latitude = array[1].asDouble
        return runCatching { Coordinates(latitude, longitude) }.getOrNull()
    }

    private fun parseTimestamp(value: String?): Long? {
        if (value.isNullOrBlank()) return null
        return runCatching { Instant.parse(value).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun JsonObject.text(key: String): String? = get(key)?.stringOrNull()
    private fun JsonElement.stringOrNull(): String? = takeUnless { it.isJsonNull }?.let { value ->
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) null else value.asString
    }

    companion object {
        const val SOURCE_NAME = "TfL Unified API"
        const val API_BASE = "https://api.tfl.gov.uk"
        const val LICENCE = "Open Government Licence v3.0"
        const val LICENCE_URL = "https://www.nationalarchives.gov.uk/doc/open-government-licence/version/3/"
        private const val DIRECTORY_CACHE_MILLIS = 24 * 60 * 60 * 1_000L
        private const val DISRUPTION_CACHE_MILLIS = 2 * 60 * 1_000L
        private const val MAX_RECORD_AGE_MILLIS = 6 * 60 * 60 * 1_000L
        private const val UNKNOWN_TIMESTAMP_AGE_MILLIS = 60 * 60 * 1_000L
        private const val HIGH_CONFIDENCE_AGE_MILLIS = 15 * 60 * 1_000L
        private const val MEDIUM_CONFIDENCE_AGE_MILLIS = 2 * 60 * 60 * 1_000L
        private val defaultClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
