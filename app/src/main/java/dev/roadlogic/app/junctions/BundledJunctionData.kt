package dev.roadlogic.app.junctions

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.Reader
import java.security.MessageDigest
import java.time.Instant
import java.util.zip.GZIPInputStream
import kotlin.math.ceil
import kotlin.math.floor

/** Read the route's local geometry from the UK OSM snapshot shipped with the APK. */
internal class BundledJunctionData(
    context: Context,
    private val cache: File = File(context.cacheDir, "bundled-junctions"),
    private val openAsset: (String) -> InputStream = { context.assets.open("uk-junctions/$it") },
) {
    data class Dataset(val graph: OsmRouteJunctions, val date: String)

    // Called serially from the repository's analysis mutex.
    private val manifest by lazy { openAsset("manifest.json").bufferedReader().use(JunctionPackManifest::parse) }
    private val verified = mutableSetOf<String>()

    suspend fun load(
        routes: List<RoutePlan>,
        corridor: List<OsmRouteQuery.Bounds>,
        includeCrossTraffic: Boolean,
    ): Dataset? {
        try {
            if (routes.any { !manifest.covers(it.points) }) return null
            require(corridor.isNotEmpty())
            val nodes = mutableMapOf<Long, OsmRouteJunctions.Node>()
            val ways = mutableMapOf<Long, OsmRouteJunctions.Way>()
            for ((name, boxes) in boxesByTile(corridor)) {
                currentCoroutineContext().ensureActive()
                // The manifest lists all non-empty tiles. A listed tile that cannot be opened
                // is an error, even if other tiles on the route were read successfully.
                val info = manifest.tiles[name] ?: continue
                val file = materialise(name, info)
                SQLiteDatabase.openDatabase(file.path, null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
                    check(db.version == JunctionPackManifest.VERSION)
                    readGraph(db, boxes, includeCrossTraffic, nodes, ways)
                }
                file.setLastModified(System.currentTimeMillis())
                pruneCopies(file)
            }
            return Dataset(OsmRouteJunctions(nodes, ways.values, completeMappedCoverage = true), manifest.date)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (unavailable: JunctionDataUnavailable) {
            throw unavailable
        } catch (failure: Exception) {
            throw JunctionDataUnavailable("the bundled junction data could not be read", failure)
        }
    }

    private fun boxesByTile(corridor: List<OsmRouteQuery.Bounds>): Map<String, List<OsmRouteQuery.Bounds>> =
        buildMap<String, MutableList<OsmRouteQuery.Bounds>> {
            // A box can touch more than one tile and may straddle a coordinate rounding boundary.
            for (box in corridor) {
                for (lat in tile(lower(box.south))..tile(upper(box.north))) {
                    for (lon in tile(lower(box.west))..tile(upper(box.east))) {
                        getOrPut("${lat}_$lon") { mutableListOf() }.add(box)
                    }
                }
            }
        }

    private suspend fun readGraph(
        db: SQLiteDatabase,
        boxes: List<OsmRouteQuery.Bounds>,
        includeCrossTraffic: Boolean,
        nodes: MutableMap<Long, OsmRouteJunctions.Node>,
        ways: MutableMap<Long, OsmRouteJunctions.Way>,
    ) {
        val anchorIds = linkedSetOf<Long>()
        val signalFilter = if (includeCrossTraffic) "" else " AND signal = 1"
        for (box in boxes) {
            currentCoroutineContext().ensureActive()
            db.rawQuery("SELECT id, complete FROM anchor WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?$signalFilter",
                arrayOf(lower(box.south).toString(), upper(box.north).toString(),
                    lower(box.west).toString(), upper(box.east).toString())).use { rows ->
                while (rows.moveToNext()) {
                    if (rows.getInt(1) != 1) throw JunctionDataUnavailable("some mapped junction geometry is incomplete")
                    anchorIds += rows.getLong(0)
                }
            }
        }
        val wayIds = linkedSetOf<Long>()
        db.readIds("SELECT DISTINCT way_id FROM link WHERE anchor_id IN", anchorIds) { row ->
            val id = row.getLong(0)
            if (id !in ways) wayIds += id
        }
        val nodeIds = anchorIds.filterTo(linkedSetOf()) { it !in nodes }
        db.readIds("SELECT id, refs, tags FROM way WHERE id IN", wayIds) { row ->
            val id = row.getLong(0)
            val refs = row.getString(1).split(',').map(String::toLong)
            val tags = JsonParser.parseString(row.getString(2)).asJsonObject
            ways[id] = OsmRouteJunctions.Way(id, refs, tags)
            refs.filterTo(nodeIds) { it !in nodes }
        }
        db.readIds("SELECT id, lat, lon, tags FROM node WHERE id IN", nodeIds) { row ->
            val id = row.getLong(0)
            val point = Coordinates(row.getInt(1) / SCALE, row.getInt(2) / SCALE)
            val tags = row.getString(3).takeUnless { it == "{}" }?.let { JsonParser.parseString(it).asJsonObject }
            nodes[id] = OsmRouteJunctions.Node(id, point, tags)
        }
        check(anchorIds.all { it in nodes } && wayIds.all { it in ways })
    }

    private suspend fun SQLiteDatabase.readIds(prefix: String, ids: Collection<Long>, process: (Cursor) -> Unit) {
        for (group in ids.chunked(400)) {
            currentCoroutineContext().ensureActive()
            val placeholders = group.joinToString(",") { "?" }
            rawQuery("$prefix ($placeholders)", group.map(Long::toString).toTypedArray()).use { rows ->
                while (rows.moveToNext()) process(rows)
            }
        }
    }

    private suspend fun materialise(name: String, info: JunctionPackManifest.Tile): File {
        cache.mkdirs()
        val file = File(cache, "$name-${info.sha256}.sqlite")
        if (file.isFile && file.length() == info.bytes) {
            if (file.name in verified || file.inputStream().use { sha256(it) } == info.sha256) {
                verified += file.name
                return file
            }
        }
        verified -= file.name
        val temporary = File.createTempFile("junction-", ".tmp", cache)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            GZIPInputStream(openAsset("$name.sqlite.gzip")).use { input ->
                temporary.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        check(total <= info.bytes)
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                    check(total == info.bytes && digest.digest().toHex() == info.sha256)
                }
            }
            check(temporary.renameTo(file))
            verified += file.name
            return file
        } finally {
            temporary.delete()
        }
    }

    private fun pruneCopies(current: File) {
        val files = cache.listFiles { file -> file.extension == "sqlite" }.orEmpty()
        var remainingBytes = files.sumOf { it.length() }
        if (remainingBytes <= MAX_CACHE_BYTES) return
        for (file in files.sortedBy { it.lastModified() }) {
            if (file == current) continue
            val size = file.length()
            if (file.delete()) {
                verified -= file.name
                remainingBytes -= size
            }
            if (remainingBytes <= MAX_CACHE_BYTES) break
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
        const val MAX_CACHE_BYTES = 128L * 1024 * 1024
        fun lower(value: Double) = floor(value * SCALE).toInt()
        fun upper(value: Double) = ceil(value * SCALE).toInt()
        fun tile(value: Int) = Math.floorDiv(value, TILE_E7)
    }
}

internal class JunctionPackManifest private constructor(
    val date: String,
    val tiles: Map<String, Tile>,
    private val polygons: List<List<List<Coordinates>>>,
) {
    data class Tile(val bytes: Long, val sha256: String)

    fun covers(points: List<Coordinates>): Boolean = points.size >= 2 && polygons.any { rings ->
        val outer = rings.first()
        val holes = rings.drop(1)
        points.all { point -> contains(outer, point) && holes.none { contains(it, point) } } &&
            (0 until points.lastIndex).none { index ->
                val start = points[index]
                val end = points[index + 1]
                rings.any { ring ->
                    (0 until ring.lastIndex).any { intersects(start, end, ring[it], ring[it + 1]) }
                }
            }
    }

    private fun contains(ring: List<Coordinates>, point: Coordinates): Boolean {
        var inside = false
        for (index in 0 until ring.lastIndex) {
            val a = ring[index]
            val b = ring[index + 1]
            if ((a.latitude > point.latitude) == (b.latitude > point.latitude)) continue
            val x = a.longitude + (b.longitude - a.longitude) *
                (point.latitude - a.latitude) / (b.latitude - a.latitude)
            if (point.longitude < x) inside = !inside
        }
        return inside
    }

    private fun intersects(a: Coordinates, b: Coordinates, c: Coordinates, d: Coordinates): Boolean {
        if (maxOf(a.latitude, b.latitude) < minOf(c.latitude, d.latitude) ||
            maxOf(c.latitude, d.latitude) < minOf(a.latitude, b.latitude) ||
            maxOf(a.longitude, b.longitude) < minOf(c.longitude, d.longitude) ||
            maxOf(c.longitude, d.longitude) < minOf(a.longitude, b.longitude)) return false
        return direction(a, b, c) * direction(a, b, d) <= 0.0 &&
            direction(c, d, a) * direction(c, d, b) <= 0.0
    }

    private fun direction(a: Coordinates, b: Coordinates, c: Coordinates): Double =
        (b.longitude - a.longitude) * (c.latitude - a.latitude) -
            (b.latitude - a.latitude) * (c.longitude - a.longitude)

    companion object {
        const val VERSION = 1
        private const val MAX_TILE_BYTES = 32L * 1024 * 1024
        private val idPattern = Regex("-?\\d{1,3}_-?\\d{1,3}")
        private val digestPattern = Regex("[0-9a-f]{64}")

        fun parse(reader: Reader): JunctionPackManifest {
            val root = JsonParser.parseReader(reader).asJsonObject
            require(root["schemaVersion"].asInt == VERSION && root["licence"].asString == "ODbL-1.0")
            val date = Instant.parse(root["snapshot"].asString).toString().substringBefore('T')
            val boundary = root.getAsJsonObject("coverage")
            val coordinates = boundary.getAsJsonArray("coordinates")
            val polygons = when (boundary["type"].asString) {
                "Polygon" -> listOf(rings(coordinates))
                "MultiPolygon" -> coordinates.map { rings(it.asJsonArray) }
                else -> error("Invalid junction data boundary")
            }
            val tiles = root.getAsJsonObject("tiles").entrySet().associate { (name, value) ->
                val tile = value.asJsonObject
                val bytes = tile["bytes"].asLong
                val checksum = tile["sha256"].asString
                require(idPattern.matches(name) && bytes in 1..MAX_TILE_BYTES && digestPattern.matches(checksum))
                name to Tile(bytes, checksum)
            }
            require(tiles.isNotEmpty() && polygons.isNotEmpty())
            return JunctionPackManifest(date, tiles, polygons)
        }

        private fun rings(element: JsonArray): List<List<Coordinates>> = element.map { ring ->
            ring.asJsonArray.map { pair ->
                Coordinates(pair.asJsonArray[1].asDouble, pair.asJsonArray[0].asDouble)
            }.also { require(it.size >= 4 && it.first() == it.last()) }
        }.also { require(it.isNotEmpty()) }
    }
}
