package dev.roadlogic.app.speed

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.junctions.JunctionPackManifest
import dev.roadlogic.app.routing.RoutePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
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

/** Loads only offline OSM tiles touched by candidate routes, verifying every extracted SQLite file. */
internal class BundledRoadAttributesRepository(
    context: Context,
    private val cache: File = File(context.cacheDir, "bundled-road-attributes"),
    private val openAsset: (String) -> InputStream = { context.assets.open("uk-road-data/$it") },
) {
    private val manifest by lazy { openAsset("manifest.json").bufferedReader().use(JunctionPackManifest::parse) }
    private val verified = mutableSetOf<String>()
    private val cacheLock = Any()
    private val loadMutex = Mutex()
    private var cachedTileNames: Set<String>? = null
    private var cachedDataset: BundledRoadAttributes? = null

    suspend fun estimateRoutes(routes: List<RoutePlan>): List<RoutePlan> {
        val roadData = load(routes) ?: return routes
        return withContext(Dispatchers.Default) {
            val matcher = RoadSpeedMatcher.matcher(roadData)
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
    }

    suspend fun load(routes: List<RoutePlan>): BundledRoadAttributes? = withContext(Dispatchers.IO) {
        loadMutex.lock()
        try {
            loadTiles(routes)
        } finally {
            loadMutex.unlock()
        }
    }

    private suspend fun loadTiles(routes: List<RoutePlan>): BundledRoadAttributes? {
        return try {
            require(routes.isNotEmpty())
            val data = manifest
            val requiredTiles = routes.flatMap { tileNamesFor(it.points) }.toSortedSet()
            val cached = synchronized(cacheLock) {
                if (cachedTileNames == requiredTiles) cachedDataset else null
            }
            if (cached != null) return cached
            val tags = mutableMapOf<Long, Map<String, String>>()
            val segments = linkedMapOf<Pair<Long, Int>, OsmSpeedSegment>()
            val features = mutableMapOf<Long, MutableFeature>()
            for (name in requiredTiles) {
                currentCoroutineContext().ensureActive()
                val info = data.tiles[name] ?: continue
                val file = materialise(name, info)
                SQLiteDatabase.openDatabase(
                    file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ).use { db ->
                    check(db.version == JunctionPackManifest.VERSION)
                    db.rawQuery("SELECT id, tags FROM way", null).use { rows ->
                        while (rows.moveToNext()) {
                            val id = rows.getLong(0)
                            if (id !in tags) tags[id] = parseTags(rows.getString(1))
                        }
                    }
                    db.rawQuery("SELECT way_id, seq, a_lat, a_lon, b_lat, b_lon FROM segment", null).use { rows ->
                        while (rows.moveToNext()) {
                            val wayId = rows.getLong(0)
                            val sequence = rows.getInt(1)
                            segments.putIfAbsent(
                                wayId to sequence,
                                OsmSpeedSegment(
                                    wayId, sequence,
                                    Coordinates(rows.getInt(2) / SCALE, rows.getInt(3) / SCALE),
                                    Coordinates(rows.getInt(4) / SCALE, rows.getInt(5) / SCALE),
                                ),
                            )
                        }
                    }
                    db.rawQuery(
                        "SELECT f.id, f.lat, f.lon, f.kind, fw.way_id FROM feature f " +
                            "JOIN feature_way fw ON f.id = fw.osm_id", null,
                    ).use { rows ->
                        while (rows.moveToNext()) {
                            val id = rows.getLong(0)
                            val type = TrafficCalmingType.fromOsm(rows.getString(3)) ?: continue
                            val feature = features.getOrPut(id) {
                                MutableFeature(
                                    id,
                                    Coordinates(rows.getInt(1) / SCALE, rows.getInt(2) / SCALE),
                                    type,
                                )
                            }
                            feature.wayIds += rows.getLong(4)
                        }
                    }
                }
                file.setLastModified(System.currentTimeMillis())
                pruneCache(file)
            }
            val dataset = BundledRoadAttributes(
                snapshotDate = data.date,
                roadTags = tags,
                segments = segments.values.toList(),
                calmingFeatures = features.values.map { OsmCalmingFeature(it.id, it.point, it.type, it.wayIds) },
                coverage = data.polygons.map(::RouteCoveragePolygon),
            )
            synchronized(cacheLock) {
                cachedTileNames = requiredTiles
                cachedDataset = dataset
            }
            dataset
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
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
        var bytes = files.sumOf { it.length() }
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

    private fun tileNamesFor(points: List<Coordinates>): Set<String> {
        if (points.size < 2) return emptySet()
        val result = linkedSetOf<String>()
        val marginLat = MARGIN_METRES / 111_000.0
        for (index in 0 until points.lastIndex) {
            val a = points[index]
            val b = points[index + 1]
            val marginLon = MARGIN_METRES / (111_000.0 * kotlin.math.cos(Math.toRadians((a.latitude + b.latitude) / 2)))
            val minLat = minOf(a.latitude, b.latitude) - marginLat
            val maxLat = maxOf(a.latitude, b.latitude) + marginLat
            val minLon = minOf(a.longitude, b.longitude) - marginLon
            val maxLon = maxOf(a.longitude, b.longitude) + marginLon
            for (lat in floor(minLat * 4).toInt()..floor(maxLat * 4).toInt()) {
                for (lon in floor(minLon * 4).toInt()..floor(maxLon * 4).toInt()) result += "${lat}_${lon}"
            }
        }
        return result
    }

    private companion object {
        const val SCALE = 10_000_000.0
        const val MARGIN_METRES = 55.0
        const val MAX_CACHE_BYTES = 192L * 1024 * 1024
    }
}
