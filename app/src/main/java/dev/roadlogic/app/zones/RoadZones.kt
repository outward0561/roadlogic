package dev.roadlogic.app.zones

import android.content.Context
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

enum class RoadZoneKind(val label: String) {
    CONGESTION_CHARGE("Congestion charging zone"),
    CLEAN_AIR("Clean Air Zone"),
    ULEZ("Ultra Low Emission Zone"),
    LEZ("Low Emission Zone"),
    ZEZ("Zero Emission Zone"),
}

data class RoadZoneRing(val points: List<Coordinates>)
data class RoadZonePolygon(val rings: List<RoadZoneRing>) {
    val south = rings.firstOrNull()?.points?.minOfOrNull { it.latitude } ?: Double.POSITIVE_INFINITY
    val west = rings.firstOrNull()?.points?.minOfOrNull { it.longitude } ?: Double.POSITIVE_INFINITY
    val north = rings.firstOrNull()?.points?.maxOfOrNull { it.latitude } ?: Double.NEGATIVE_INFINITY
    val east = rings.firstOrNull()?.points?.maxOfOrNull { it.longitude } ?: Double.NEGATIVE_INFINITY
}

data class RoadZone(
    val id: String,
    val name: String,
    val kind: RoadZoneKind,
    val source: String,
    val licence: String,
    val updatedAt: String,
    val polygons: List<RoadZonePolygon>,
)

data class RoadZoneWarning(val zoneId: String, val name: String, val kind: RoadZoneKind)

data class RoadZoneData(val geoJson: String, val zones: List<RoadZone>) {
    companion object {
        fun parse(geoJson: String): RoadZoneData {
            val root = JsonParser.parseString(geoJson).asJsonObject
            require(root.get("type")?.asString == "FeatureCollection") { "Invalid road-zone GeoJSON" }
            val zones = root.getAsJsonArray("features").mapNotNull { featureElement ->
                runCatching { parseFeature(featureElement.asJsonObject) }.getOrNull()
            }
            return RoadZoneData(geoJson, zones)
        }

        private fun parseFeature(feature: JsonObject): RoadZone? {
            val properties = feature.getAsJsonObject("properties") ?: return null
            val geometry = feature.getAsJsonObject("geometry") ?: return null
            val kind = RoadZoneKind.entries.firstOrNull { it.name.equals(properties.get("kind")?.asString, ignoreCase = true) }
                ?: return null
            val polygons = when (geometry.get("type")?.asString) {
                "Polygon" -> listOf(parsePolygon(geometry.getAsJsonArray("coordinates")))
                "MultiPolygon" -> geometry.getAsJsonArray("coordinates").map { parsePolygon(it.asJsonArray) }
                else -> emptyList()
            }.filter { it.rings.any { ring -> ring.points.size >= 4 } }
            if (polygons.isEmpty()) return null
            return RoadZone(
                id = properties.get("id")?.asString ?: return null,
                name = properties.get("name")?.asString ?: return null,
                kind = kind,
                source = properties.get("source")?.asString.orEmpty(),
                licence = properties.get("licence")?.asString.orEmpty(),
                updatedAt = properties.get("updated_at")?.asString.orEmpty(),
                polygons = polygons,
            )
        }

        private fun parsePolygon(rings: com.google.gson.JsonArray) = RoadZonePolygon(rings.mapNotNull { ringElement ->
            runCatching { RoadZoneRing(ringElement.asJsonArray.mapNotNull(::parseCoordinate)) }.getOrNull()
        })

        private fun parseCoordinate(element: JsonElement): Coordinates? = runCatching {
            val pair = element.asJsonArray
            Coordinates(pair[1].asDouble, pair[0].asDouble)
        }.getOrNull()
    }
}

/** Loads the bundled boundary set; route checks and map rendering remain available without data service access. */
class RoadZoneRepository(private val context: Context) {
    suspend fun loadBundled(): RoadZoneData = withContext(Dispatchers.IO) {
        val json = context.assets.open(ASSET_NAME).bufferedReader(Charsets.UTF_8).use { it.readText() }
        RoadZoneData.parse(json)
    }

    companion object {
        const val ASSET_NAME = "road_zones.geojson"
    }
}

object RoadZoneMatcher {
    private const val SAMPLE_SPACING_METRES = 20.0
    private const val BOUNDARY_TOLERANCE_METRES = 0.5

    private enum class PointRelation { OUTSIDE, INSIDE, BOUNDARY }

    /** A warning requires a route sample inside a zone polygon; touching its border alone is ignored. */
    fun warningsForRoute(route: RoutePlan, data: RoadZoneData): List<RoadZoneWarning> {
        if (route.points.size < 2) return emptyList()
        val samples = sampleRoute(route.points)
        if (samples.isEmpty()) return emptyList()
        return data.zones.mapNotNull { zone ->
            val intersects = zone.polygons.any { polygon ->
                val pointsInBounds = samples.asSequence().filter { point ->
                    point.latitude in polygon.south..polygon.north && point.longitude in polygon.west..polygon.east
                }
                pointsInBounds.any { point -> insidePolygon(point, polygon) }
            }
            if (intersects) RoadZoneWarning(zone.id, zone.name, zone.kind) else null
        }.distinctBy { it.zoneId }
    }

    private fun sampleRoute(points: List<Coordinates>): List<Coordinates> = buildList {
        add(points.first())
        points.zipWithNext().forEach { (start, end) ->
            val distance = distanceMetres(start, end)
            val steps = max(1, ceil(distance / SAMPLE_SPACING_METRES).toInt())
            for (step in 1..steps) {
                val fraction = step.toDouble() / steps
                add(Coordinates(
                    start.latitude + (end.latitude - start.latitude) * fraction,
                    start.longitude + (end.longitude - start.longitude) * fraction,
                ))
            }
        }
    }

    private fun insidePolygon(point: Coordinates, polygon: RoadZonePolygon): Boolean {
        val rings = polygon.rings
        return rings.isNotEmpty() && relationToRing(point, rings.first().points) == PointRelation.INSIDE &&
            rings.drop(1).none { hole -> relationToRing(point, hole.points) != PointRelation.OUTSIDE }
    }

    private fun relationToRing(point: Coordinates, ring: List<Coordinates>): PointRelation {
        if (ring.size < 4) return PointRelation.OUTSIDE
        if (ring.zipWithNext().any { (start, end) -> pointToSegmentMetres(point, start, end) <= BOUNDARY_TOLERANCE_METRES }) {
            return PointRelation.BOUNDARY
        }
        var inside = false
        var previous = ring.last()
        for (current in ring) {
            val crosses = (current.latitude > point.latitude) != (previous.latitude > point.latitude) &&
                point.longitude < (previous.longitude - current.longitude) *
                (point.latitude - current.latitude) / (previous.latitude - current.latitude) + current.longitude
            if (crosses) inside = !inside
            previous = current
        }
        return if (inside) PointRelation.INSIDE else PointRelation.OUTSIDE
    }

    private fun pointToSegmentMetres(point: Coordinates, start: Coordinates, end: Coordinates): Double {
        val latitude = Math.toRadians(point.latitude)
        val xScale = 111_195.0 * cos(latitude)
        val yScale = 111_195.0
        val dx = (end.longitude - start.longitude) * xScale
        val dy = (end.latitude - start.latitude) * yScale
        val px = (point.longitude - start.longitude) * xScale
        val py = (point.latitude - start.latitude) * yScale
        val fraction = ((px * dx + py * dy) / (dx * dx + dy * dy).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
        return hypot(px - fraction * dx, py - fraction * dy)
    }

    private fun distanceMetres(first: Coordinates, second: Coordinates): Double {
        val latitude = Math.toRadians((first.latitude + second.latitude) / 2.0)
        return 111_195.0 * hypot((second.longitude - first.longitude) * cos(latitude), second.latitude - first.latitude)
    }
}
