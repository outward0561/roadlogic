package dev.roadlogic.app.junctions

import android.content.Context
import android.util.AtomicFile
import com.google.gson.JsonParser
import dev.roadlogic.app.BuildConfig
import dev.roadlogic.app.Coordinates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt
import java.util.concurrent.TimeUnit

/** A road shape from the bounded OSM route query, used only to match DfT survey locations. */
internal data class TrafficRoadway(
    val wayId: Long,
    val ref: String?,
    val oneWay: Boolean,
    val coordinates: List<Coordinates>,
)

data class DftCountPoint(
    val id: Long,
    val roadName: String,
    val latitude: Double,
    val longitude: Double,
    val year: Int,
)

data class DftRawCount(
    val countPointId: Long,
    val direction: String,
    val date: LocalDate,
    val hour: Int,
    val motorVehicles: Double,
)

data class DftMatchedRoad(
    val wayId: Long,
    val forwardBearingDegrees: Double,
    val oneWay: Boolean,
    val countPoint: DftCountPoint,
    val distanceMetres: Double,
)

/** Parsers are public within the module so API and archive handling can be tested with fixtures. */
object DftDataParser {
    fun countPoints(zipBytes: ByteArray): List<DftCountPoint> {
        val entry = ZipInputStream(ByteArrayInputStream(zipBytes)).use { zip ->
            var csv: ByteArray? = null
            while (true) {
                val next = zip.nextEntry ?: break
                if (next.name.endsWith(".csv", ignoreCase = true)) {
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8 * 1024)
                    var total = 0
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_COUNT_POINT_CSV_BYTES) { "DfT count-point CSV exceeded the size limit" }
                        output.write(buffer, 0, count)
                    }
                    csv = output.toByteArray()
                    break
                }
            }
            csv ?: throw IllegalArgumentException("DfT count-point archive had no CSV file")
        }
        val lines = entry.toString(Charsets.UTF_8).lineSequence().iterator()
        if (!lines.hasNext()) return emptyList()
        val headers = parseCsvLine(lines.next()).mapIndexed { index, name -> name.trim().trim('\uFEFF').lowercase(Locale.UK) to index }.toMap()
        fun column(row: List<String>, key: String): String? = headers[key]?.let(row::getOrNull)?.trim()?.takeIf(String::isNotEmpty)
        val points = mutableListOf<DftCountPoint>()
        while (lines.hasNext()) {
            val row = parseCsvLine(lines.next())
            val point = runCatching {
                DftCountPoint(
                    id = column(row, "count_point_id")?.toLong() ?: return@runCatching null,
                    roadName = column(row, "road_name") ?: return@runCatching null,
                    latitude = column(row, "latitude")?.toDouble() ?: return@runCatching null,
                    longitude = column(row, "longitude")?.toDouble() ?: return@runCatching null,
                    year = column(row, "year")?.toIntOrNull() ?: 0,
                )
            }.getOrNull()
            if (point != null && point.latitude in -90.0..90.0 && point.longitude in -180.0..180.0) points += point
        }
        return points.distinctBy { it.id }
    }

    fun rawCounts(json: String): List<DftRawCount> {
        val root = JsonParser.parseString(json).asJsonObject
        require(!root.has("errors") && root.getAsJsonArray("data") != null) { "Invalid DfT raw-count response" }
        val lastPage = root.get("last_page")?.asInt ?: 1
        require(lastPage <= MAX_RAW_COUNT_PAGES) { "DfT response exceeded the bounded page limit" }
        return root.getAsJsonArray("data").mapNotNull { value ->
            runCatching {
                val row = value.asJsonObject
                DftRawCount(
                    countPointId = row.get("count_point_id").asLong,
                    direction = row.get("direction_of_travel").asString.uppercase(Locale.UK),
                    date = LocalDate.parse(row.get("count_date").asString),
                    hour = row.get("hour").asInt,
                    motorVehicles = row.get("all_motor_vehicles").asDouble,
                ).takeIf { it.hour in 0..23 && it.motorVehicles.isFinite() && it.motorVehicles >= 0.0 }
            }.getOrNull()
        }
    }

    private fun parseCsvLine(line: String): List<String> {
        val cells = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var index = 0
        while (index < line.length) {
            val character = line[index]
            when {
                character == '"' && quoted && index + 1 < line.length && line[index + 1] == '"' -> {
                    cell.append('"'); index++
                }
                character == '"' -> quoted = !quoted
                character == ',' && !quoted -> { cells += cell.toString(); cell.setLength(0) }
                else -> cell.append(character)
            }
            index++
        }
        cells += cell.toString()
        return cells
    }

    private const val MAX_RAW_COUNT_PAGES = 4
    private const val MAX_COUNT_POINT_CSV_BYTES = 64 * 1024 * 1024
}

object DftCountPointMatcher {
    const val MAX_MATCH_DISTANCE_METRES = 250.0
    const val MAX_POINTS_PER_ROUTE = 12

    internal fun match(roads: List<TrafficRoadway>, points: List<DftCountPoint>): List<DftMatchedRoad> {
        val pointsByRef = points.groupBy { roadReferences(it.roadName).firstOrNull() ?: return@groupBy "" }
        val candidates = roads.mapNotNull { road ->
            if (road.coordinates.size < 2) return@mapNotNull null
            val refs = roadReferences(road.ref.orEmpty())
            if (refs.isEmpty()) return@mapNotNull null
            val nearest = refs.asSequence().flatMap { pointsByRef[it].orEmpty().asSequence() }.distinctBy { it.id }
                .map { point -> point to distanceAndBearing(point, road.coordinates) }
                .filter { it.second.first <= MAX_MATCH_DISTANCE_METRES }
                .minByOrNull { it.second.first } ?: return@mapNotNull null
            DftMatchedRoad(road.wayId, nearest.second.second, road.oneWay, nearest.first, nearest.second.first)
        }
        val permittedPoints = candidates.map { it.countPoint.id }.distinct().take(MAX_POINTS_PER_ROUTE).toSet()
        return candidates.filter { it.countPoint.id in permittedPoints }
    }

    internal fun roadReferences(value: String): Set<String> = Regex("(?i)\\b([mab]\\s*\\d+[a-z]?)\\b")
        .findAll(value)
        .map { it.groupValues[1].replace(" ", "").uppercase(Locale.UK) }
        .toSet()

    private fun distanceAndBearing(point: DftCountPoint, line: List<Coordinates>): Pair<Double, Double> {
        val location = Coordinates(point.latitude, point.longitude)
        return line.zipWithNext().map { (start, end) ->
            val latitude = Math.toRadians((start.latitude + end.latitude) / 2.0)
            val east = (end.longitude - start.longitude) * cos(latitude)
            val north = end.latitude - start.latitude
            val bearing = (Math.toDegrees(kotlin.math.atan2(east, north)) + 360.0) % 360.0
            pointToSegmentMetres(location, start, end) to bearing
        }.minByOrNull { it.first } ?: (Double.POSITIVE_INFINITY to 0.0)
    }

    private fun pointToSegmentMetres(point: Coordinates, a: Coordinates, b: Coordinates): Double {
        val latitudeScale = 111_195.0
        val longitudeScale = latitudeScale * cos(Math.toRadians(point.latitude))
        val bx = (b.longitude - a.longitude) * longitudeScale
        val by = (b.latitude - a.latitude) * latitudeScale
        val px = (point.longitude - a.longitude) * longitudeScale
        val py = (point.latitude - a.latitude) * latitudeScale
        val fraction = ((px * bx + py * by) / (bx * bx + by * by).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
        return sqrt((px - fraction * bx).let { it * it } + (py - fraction * by).let { it * it })
    }
}

object DftTrafficEstimator {
    fun estimate(
        records: List<DftRawCount>,
        bearingDegrees: Double,
        oneWay: Boolean,
        atMillis: Long,
        zone: ZoneId = ZoneId.of("Europe/London"),
    ): CrossTrafficVolume? {
        val local = Instant.ofEpochMilli(atMillis).atZone(zone)
        val cutoff = local.toLocalDate().minusYears(MAX_SURVEY_AGE_YEARS.toLong())
        val sameHour = records.filter { it.hour == local.hour && !it.date.isBefore(cutoff) && !it.date.isAfter(local.toLocalDate()) }
        if (sameHour.isEmpty()) return null
        val sameDay = sameHour.filter { it.date.dayOfWeek == local.dayOfWeek }
        val weekdayProxy = sameDay.isEmpty() && local.dayOfWeek.value <= 5
        val chosen = when {
            sameDay.isNotEmpty() -> sameDay
            weekdayProxy -> sameHour.filter { it.date.dayOfWeek.value <= 5 }
            else -> emptyList()
        }
        if (chosen.isEmpty()) return null

        val forward = mutableListOf<Double>()
        val backward = mutableListOf<Double>()
        chosen.forEach { record ->
            val directionBearing = cardinalBearing(record.direction) ?: return@forEach
            val delta = abs(shortestAngleDifference(directionBearing, bearingDegrees))
            when {
                delta < 89.9 -> forward += record.motorVehicles
                delta > 90.1 -> backward += record.motorVehicles
            }
        }
        if (forward.isEmpty() || (!oneWay && backward.isEmpty())) return null
        val used = chosen.filter { record ->
            val delta = abs(shortestAngleDifference(cardinalBearing(record.direction) ?: return@filter false, bearingDegrees))
            delta < 89.9 || delta > 90.1
        }
        val surveyedAt = used.maxOfOrNull { it.date.toEpochMilli() } ?: return null
        return CrossTrafficVolume(
            forwardVehiclesPerHour = forward.averageOrZero(),
            backwardVehiclesPerHour = if (oneWay) backward.averageOrZero() else backward.averageOrZero(),
            observedAtMillis = System.currentTimeMillis(),
            kind = TrafficVolumeKind.HISTORICAL,
            source = if (weekdayProxy) "DfT raw survey, weekday proxy" else "DfT raw survey, matching weekday/hour",
            surveyedAtMillis = surveyedAt,
            completeDirections = oneWay || (forward.isNotEmpty() && backward.isNotEmpty()),
            sampleCount = used.size,
        )
    }

    private fun List<Double>.averageOrZero() = if (isEmpty()) 0.0 else average()

    private fun cardinalBearing(direction: String): Double? = when (direction) {
        "N" -> 0.0
        "E" -> 90.0
        "S" -> 180.0
        "W" -> 270.0
        else -> null
    }

    private fun shortestAngleDifference(first: Double, second: Double): Double = ((first - second + 540.0) % 360.0) - 180.0

    private fun LocalDate.toEpochMilli() = atStartOfDay(ZoneId.of("Europe/London")).toInstant().toEpochMilli()

    private const val MAX_SURVEY_AGE_YEARS = 5
}

/** Bounded, keyless DfT download and raw-count lookup with durable private cache and offline fallback. */
class DftHistoricalTrafficRepository(context: Context) {
    private val cacheDir = File(context.filesDir, "dft-traffic").apply { mkdirs() }
    private val indexMutex = Mutex()
    private val httpMutex = Semaphore(2)
    private data class CountPointIndex(val points: List<DftCountPoint>, val loadedAtMillis: Long)
    @Volatile private var countPointIndex: CountPointIndex? = null
    private val indexFile = File(cacheDir, "count-points.zip")
    private val http = OsmSignalHttpClient(
        OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build(), System::currentTimeMillis,
    )

    internal suspend fun providerFor(
        roads: List<TrafficRoadway>,
        allowNetwork: Boolean,
    ): CrossTrafficVolumeProvider = withContext(Dispatchers.IO) {
        if (roads.isEmpty()) return@withContext CrossTrafficVolumeProvider { _, _ -> null }
        val matches = DftCountPointMatcher.match(roads, loadCountPointIndex(allowNetwork))
        val ids = matches.map { it.countPoint.id }.distinct()
        val snapshots = if (allowNetwork) {
            coroutineScope {
                ids.associateWith { id -> async { loadRawCounts(id) } }.mapValues { it.value.await() }
            }
        } else {
            ids.associateWith { id -> readRawCounts(File(cacheDir, "raw-counts-$id.json")).orEmpty() }
        }
        val matchingByWay = matches.associateBy { it.wayId }
        CrossTrafficVolumeProvider { wayId, atMillis ->
            val match = matchingByWay[wayId] ?: return@CrossTrafficVolumeProvider null
            DftTrafficEstimator.estimate(snapshots[match.countPoint.id].orEmpty(), match.forwardBearingDegrees, match.oneWay, atMillis)
        }
    }

    private suspend fun loadCountPointIndex(allowNetwork: Boolean): List<DftCountPoint> {
        if (!allowNetwork) {
            countPointIndex?.let { return it.points }
            if (!indexMutex.tryLock()) return emptyList()
            try {
                return cachedIndex()?.points.orEmpty()
            } finally {
                indexMutex.unlock()
            }
        }
        return indexMutex.withLock {
            val cached = cachedIndex()
            if (cached != null && System.currentTimeMillis() - cached.loadedAtMillis < INDEX_REFRESH_MS) {
                return@withLock cached.points
            }
            try {
                val downloaded = download(COUNT_POINTS_URL, MAX_INDEX_BYTES)
                val parsed = DftDataParser.countPoints(downloaded)
                writeAtomic(indexFile, downloaded)
                countPointIndex = CountPointIndex(parsed, indexFile.lastModified())
                parsed
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                cached?.points.orEmpty()
            }
        }
    }

    private fun cachedIndex(): CountPointIndex? {
        countPointIndex?.let { return it }
        if (!indexFile.isFile || indexFile.length() !in 1..MAX_INDEX_BYTES) return null
        return runCatching {
            CountPointIndex(DftDataParser.countPoints(indexFile.readBytes()), indexFile.lastModified())
        }.getOrNull()?.also { countPointIndex = it }
    }

    private suspend fun loadRawCounts(countPointId: Long): List<DftRawCount> {
        val file = File(cacheDir, "raw-counts-$countPointId.json")
        if (System.currentTimeMillis() - file.lastModified() < RAW_REFRESH_MS) {
            readRawCounts(file)?.let { return it }
        }
        return try {
            httpMutex.withPermit {
                val url = "$RAW_COUNTS_URL?".toHttpUrl().newBuilder()
                    .addQueryParameter("filter[count_point_id]", countPointId.toString())
                    .addQueryParameter("page[size]", RAW_PAGE_SIZE.toString())
                    .build()
                val bytes = download(url.toString(), MAX_RAW_BYTES)
                val parsed = DftDataParser.rawCounts(bytes.toString(Charsets.UTF_8))
                writeAtomic(file, bytes)
                parsed
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            readRawCounts(file).orEmpty()
        }
    }

    private fun readRawCounts(file: File): List<DftRawCount>? {
        if (!file.isFile || file.length() !in 1..MAX_RAW_BYTES) return null
        return runCatching { DftDataParser.rawCounts(file.readText()) }.getOrNull()
    }

    private suspend fun download(url: String, maximumBytes: Long): ByteArray =
        http.download(
            Request.Builder().url(url)
                .header("User-Agent", "RoadLogic/${BuildConfig.VERSION_NAME} (https://github.com/outward0561/roadlogic)")
                .build(),
            maximumBytes,
        )

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(bytes); atomic.finishWrite(stream) }
        catch (failure: Exception) { atomic.failWrite(stream); throw failure }
    }

    private companion object {
        const val COUNT_POINTS_URL = "https://storage.googleapis.com/dft-statistics/road-traffic/downloads/data-gov-uk/count_points.zip"
        const val RAW_COUNTS_URL = "https://roadtraffic.dft.gov.uk/api/raw-counts"
        const val INDEX_REFRESH_MS = 90L * 24 * 60 * 60 * 1_000
        const val RAW_REFRESH_MS = 90L * 24 * 60 * 60 * 1_000
        const val MAX_INDEX_BYTES = 24L * 1024 * 1024
        const val MAX_RAW_BYTES = 4L * 1024 * 1024
        const val RAW_PAGE_SIZE = 1_000
    }
}
