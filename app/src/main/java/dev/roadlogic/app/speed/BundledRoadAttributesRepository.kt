package dev.roadlogic.app.speed

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.junctions.JunctionPackManifest
import dev.roadlogic.app.junctions.OsmRouteQuery
import dev.roadlogic.app.routing.RoutePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.math.ceil
import kotlin.math.floor

data class OsmSpeedSegment(
    val wayId: Long,
    val sequence: Int,
    val start: Coordinates,
    val end: Coordinates,
)

data class OsmCalmingFeature(
    val osmId: Long,
    val point: Coordinates,
    val type: TrafficCalmingType,
    val vehicleWayIds: Set<Long>,
)

data class BundledRoadAttributes(
    val snapshotDate: String,
    val roadTags: Map<Long, Map<String, String>>,
    val segments: List<OsmSpeedSegment>,
    val calmingFeatures: List<OsmCalmingFeature>,
    val coverage: List<RouteCoveragePolygon>,
) {
    fun covers(route: RoutePlan): Boolean = route.points.size >= 2 && coverage.any { polygon ->
        route.points.all { polygon.contains(it) } && (0 until route.points.lastIndex).none { index ->
            polygon.crossesBoundary(route.points[index], route.points[index + 1])
        }
    }
}

data class RouteCoveragePolygon(val rings: List<List<Coordinates>>) {
    fun contains(point: Coordinates): Boolean {
        val outer = rings.firstOrNull() ?: return false
        return inRing(outer, point) && rings.drop(1).none { inRing(it, point) }
    }

    fun crossesBoundary(start: Coordinates, end: Coordinates): Boolean = rings.any { ring ->
        (0 until ring.lastIndex).any { edgesIntersect(start, end, ring[it], ring[it + 1]) }
    }

    private fun inRing(ring: List<Coordinates>, point: Coordinates): Boolean {
        var inside = false
        for (index in 0 until ring.lastIndex) {
            val a = ring[index]
            val b = ring[index + 1]
            if ((a.latitude > point.latitude) == (b.latitude > point.latitude)) continue
            val crossingLon = a.longitude + (b.longitude - a.longitude) *
                (point.latitude - a.latitude) / (b.latitude - a.latitude)
            if (point.longitude < crossingLon) inside = !inside
        }
        return inside
    }

    private fun edgesIntersect(a: Coordinates, b: Coordinates, c: Coordinates, d: Coordinates): Boolean {
        if (maxOf(a.latitude, b.latitude) < minOf(c.latitude, d.latitude) ||
            maxOf(c.latitude, d.latitude) < minOf(a.latitude, b.latitude) ||
            maxOf(a.longitude, b.longitude) < minOf(c.longitude, d.longitude) ||
            maxOf(c.longitude, d.longitude) < minOf(a.longitude, b.longitude)) return false
        return orient(a, b, c) * orient(a, b, d) <= 0.0 && orient(c, d, a) * orient(c, d, b) <= 0.0
    }

    private fun orient(a: Coordinates, b: Coordinates, c: Coordinates) =
        (b.longitude - a.longitude) * (c.latitude - a.latitude) -
            (b.latitude - a.latitude) * (c.longitude - a.longitude)
}

/** Reads road attributes near the candidate routes from the verified SQLite tiles. */
internal class BundledRoadAttributesRepository(
    context: Context,
    private val cache: File = File(context.cacheDir, "bundled-road-attributes"),
    private val openAsset: (String) -> InputStream = { context.assets.open("uk-road-data/$it") },
) {
    private val manifest by lazy { openAsset("manifest.json").bufferedReader().use(JunctionPackManifest::parse) }
    private val verified = mutableSetOf<String>()
    private val loadMutex = Mutex()

    suspend fun estimateRoutes(routes: List<RoutePlan>): List<RoutePlan> = withContext(Dispatchers.IO) {
        // Keep only one set of road segments and one matching index on the heap at a time.
        loadMutex.withLock {
            val roadData = loadTiles(routes) ?: return@withLock routes
            try {
                withContext(Dispatchers.Default) {
                    val scoringContext = currentCoroutineContext()
                    val matcher = RoadSpeedMatcher.matcher(roadData) { scoringContext.ensureActive() }
                    routes.map { route ->
                        ensureActive()
                        if (!roadData.covers(route)) route else {
                            val matches = matcher.match(route)
                            route.copy(roadSpeedEstimate = RoadSpeedEtaCalculator.estimate(
                                route, matches.edges, matches.calmingFeatures, roadData.snapshotDate,
                            ))
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalStateException) {
                // A road data budget or consistency check failed. Use the router's estimate.
                routes
            }
        }
    }

    suspend fun load(routes: List<RoutePlan>): BundledRoadAttributes? = withContext(Dispatchers.IO) {
        loadMutex.withLock { loadTiles(routes) }
    }

    private suspend fun loadTiles(routes: List<RoutePlan>): BundledRoadAttributes? {
        return try {
            require(routes.isNotEmpty())
            val data = manifest
            val covered = routes.filter { data.covers(it.points) }
            if (covered.isEmpty()) return null
            val requiredTiles = boxesByTile(OsmRouteQuery.corridorBounds(
                covered, chunkLengthMetres = 300.0, paddingMetres = 55.0, gridDegrees = 0.0001,
            ))
            val tags = mutableMapOf<Long, Map<String, String>>()
            val segments = linkedMapOf<Pair<Long, Int>, OsmSpeedSegment>()
            val features = mutableMapOf<Long, MutableFeature>()
            for ((name, boxes) in requiredTiles) {
                currentCoroutineContext().ensureActive()
                val info = data.tiles[name] ?: continue
                val file = materialise(name, info)
                SQLiteDatabase.openDatabase(
                    file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { db ->
                    check(db.version == JunctionPackManifest.VERSION)
                    readTile(db, boxes, tags, segments, features)
                }
                file.setLastModified(System.currentTimeMillis())
                pruneCache(file)
            }
            if (segments.isEmpty()) return null
            BundledRoadAttributes(
                snapshotDate = data.date,
                roadTags = tags,
                segments = segments.values.toList(),
                calmingFeatures = features.values.map { OsmCalmingFeature(it.id, it.point, it.type, it.wayIds) },
                coverage = data.polygons.map(::RouteCoveragePolygon),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun readTile(
        db: SQLiteDatabase,
        boxes: List<RoadBounds>,
        tags: MutableMap<Long, Map<String, String>>,
        segments: MutableMap<Pair<Long, Int>, OsmSpeedSegment>,
        features: MutableMap<Long, MutableFeature>,
    ) {
        val context = currentCoroutineContext()
        val south = boxes.minOf { it.south }.toString()
        val north = boxes.maxOf { it.north }.toString()
        val west = boxes.minOf { it.west }.toString()
        val east = boxes.maxOf { it.east }.toString()
        val missingWayIds = linkedSetOf<Long>()
        // The first filter is an inexpensive rectangle check in SQLite. The individual boxes
        // keep bends and distinct alternatives from loading the entire area between them.
        db.rawQuery(
            "SELECT way_id, seq, a_lat, a_lon, b_lat, b_lon FROM segment " +
                "WHERE MIN(a_lat, b_lat) <= CAST(? AS INTEGER) AND MAX(a_lat, b_lat) >= CAST(? AS INTEGER) " +
                "AND MIN(a_lon, b_lon) <= CAST(? AS INTEGER) AND MAX(a_lon, b_lon) >= CAST(? AS INTEGER)",
            arrayOf(north, south, east, west),
        ).use { rows ->
            while (rows.moveToNext()) {
                context.ensureActive()
                val aLat = rows.getInt(2)
                val aLon = rows.getInt(3)
                val bLat = rows.getInt(4)
                val bLon = rows.getInt(5)
                if (boxes.none { it.intersects(minOf(aLat, bLat), maxOf(aLat, bLat), minOf(aLon, bLon), maxOf(aLon, bLon)) }) continue
                val wayId = rows.getLong(0)
                val sequence = rows.getInt(1)
                segments.getOrPut(wayId to sequence) {
                    check(segments.size < MAX_SEGMENTS) { "Road segment budget exceeded" }
                    OsmSpeedSegment(wayId, sequence, Coordinates(aLat / SCALE, aLon / SCALE), Coordinates(bLat / SCALE, bLon / SCALE))
                }
                if (wayId !in tags) missingWayIds += wayId
            }
        }
        for (group in missingWayIds.chunked(400)) {
            context.ensureActive()
            val placeholders = group.joinToString(",") { "?" }
            db.rawQuery("SELECT id, tags FROM way WHERE id IN ($placeholders)", group.map(Long::toString).toTypedArray())
                .use { rows ->
                    while (rows.moveToNext()) tags[rows.getLong(0)] = parseTags(rows.getString(1))
                }
        }
        check(missingWayIds.all { it in tags }) { "Missing bundled road tags" }

        db.rawQuery(
            "SELECT f.id, f.lat, f.lon, f.kind, fw.way_id FROM feature f " +
                "JOIN feature_way fw ON f.id = fw.osm_id WHERE f.lat BETWEEN ? AND ? AND f.lon BETWEEN ? AND ?",
            arrayOf(south, north, west, east),
        ).use { rows ->
            while (rows.moveToNext()) {
                context.ensureActive()
                val lat = rows.getInt(1)
                val lon = rows.getInt(2)
                if (boxes.none { it.intersects(lat, lat, lon, lon) }) continue
                val type = TrafficCalmingType.fromOsm(rows.getString(3)) ?: continue
                val id = rows.getLong(0)
                val feature = features.getOrPut(id) {
                    check(features.size < MAX_FEATURES) { "Traffic calming budget exceeded" }
                    MutableFeature(id, Coordinates(lat / SCALE, lon / SCALE), type)
                }
                feature.wayIds += rows.getLong(4)
            }
        }
    }

    private data class RoadBounds(val south: Int, val north: Int, val west: Int, val east: Int) {
        fun intersects(minLat: Int, maxLat: Int, minLon: Int, maxLon: Int): Boolean =
            minLat <= north && maxLat >= south && minLon <= east && maxLon >= west
    }

    private fun boxesByTile(corridor: List<OsmRouteQuery.Bounds>): Map<String, List<RoadBounds>> =
        buildMap<String, MutableList<RoadBounds>> {
            for (area in corridor) {
                val bounds = RoadBounds(lower(area.south), upper(area.north), lower(area.west), upper(area.east))
                for (lat in tile(bounds.south)..tile(bounds.north)) {
                    for (lon in tile(bounds.west)..tile(bounds.east)) {
                        getOrPut("${lat}_$lon") { mutableListOf() }.add(bounds)
                    }
                }
            }
        }

    private data class MutableFeature(
        val id: Long,
        val point: Coordinates,
        val type: TrafficCalmingType,
        val wayIds: MutableSet<Long> = linkedSetOf(),
    )

    private fun parseTags(json: String): Map<String, String> = JsonParser.parseString(json).asJsonObject.entrySet()
        .associate { it.key to it.value.asString }

    private suspend fun materialise(name: String, info: JunctionPackManifest.Tile): File {
        cache.mkdirs()
        val destination = File(cache, "$name-${info.sha256}.sqlite")
        if (destination.isFile && destination.length() == info.bytes &&
            (destination.name in verified || destination.inputStream().use { sha256(it) } == info.sha256)) {
            verified += destination.name
            return destination
        }
        verified -= destination.name
        val temporary = File(cache, "${destination.name}.tmp")
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            openAsset("$name.sqlite.gzip").use { asset ->
                DigestInputStream(GZIPInputStream(asset), digest).use { input ->
                    temporary.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            check(temporary.length() == info.bytes && digest.digest().toHex() == info.sha256) {
                "Bundled road-data checksum mismatch"
            }
            check(temporary.renameTo(destination)) { "Could not cache bundled road data" }
            verified += destination.name
            return destination
        } finally {
            temporary.delete()
        }
    }

    private fun pruneCache(keep: File) {
        val files = cache.listFiles()?.filter { it.isFile && it != keep }?.sortedBy { it.lastModified() }.orEmpty()
        var bytes = keep.length() + files.sumOf { it.length() }
        for (file in files) {
            if (bytes <= MAX_CACHE_BYTES) break
            if (file.delete()) {
                verified -= file.name
                bytes -= file.length()
            }
        }
    }

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private companion object {
        const val SCALE = 10_000_000.0
        const val TILE_E7 = 2_500_000
        const val MAX_SEGMENTS = 48_000
        const val MAX_FEATURES = 12_000
        const val MAX_CACHE_BYTES = 192L * 1024 * 1024
        fun lower(value: Double) = floor(value * SCALE).toInt()
        fun upper(value: Double) = ceil(value * SCALE).toInt()
        fun tile(value: Int) = Math.floorDiv(value, TILE_E7)
    }
}
