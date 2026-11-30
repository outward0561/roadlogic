package dev.roadlogic.app.junctions

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import com.google.gson.JsonParseException
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/** Small route-following Overpass regions avoid loading every major road in a large route bbox. */
internal object OsmRouteQuery {
    private const val CHUNK_LENGTH_METRES = 1_800.0
    private const val CORRIDOR_PADDING_METRES = 140.0
    private const val CACHE_GRID_DEGREES = 0.001
    private const val METRES_PER_DEGREE = 111_195.0
    private const val REGIONAL_OVERPASS_ENDPOINT = "https://ovp.dresel.systems/api/interpreter"
    private const val SECONDARY_OVERPASS_ENDPOINT = "https://overpass-api.de/api/interpreter"
    private const val MIN_QUERY_INTERVAL_MS = 5_000L
    private const val UNSPECIFIED_RATE_LIMIT_MS = 60_000L
    private const val VEHICLE_HIGHWAYS = "motorway|trunk|primary|secondary|tertiary|unclassified|" +
        "motorway_link|trunk_link|primary_link|secondary_link|tertiary_link|service|living_street|road|track"
    private const val NON_VEHICLE_HIGHWAYS = "footway|pedestrian|cycleway|steps|path|bridleway"
    private const val CORRIDOR_MERGE_AREA_RATIO = 1.25

    internal data class Bounds(val south: Double, val west: Double, val north: Double, val east: Double) {
        fun overpassBox(): String = listOf(south, west, north, east)
            .joinToString(",") { String.format(Locale.US, "%.3f", it) }

        fun contains(point: Coordinates): Boolean =
            point.latitude in south..north && point.longitude in west..east
    }

    fun corridorBounds(
        routes: List<RoutePlan>,
        chunkLengthMetres: Double = CHUNK_LENGTH_METRES,
        paddingMetres: Double = CORRIDOR_PADDING_METRES,
        gridDegrees: Double = CACHE_GRID_DEGREES,
    ): List<Bounds> = routes
        .flatMap { route ->
            compactAdjacentBounds(
                routePointBounds(route.points, chunkLengthMetres, paddingMetres, gridDegrees),
                maximumSpanMetres = 2 * (chunkLengthMetres + paddingMetres),
            )
        }
        .distinct()
        .sortedWith(compareBy<Bounds> { it.south }.thenBy { it.west }.thenBy { it.north }.thenBy { it.east })

    fun buildQuery(boxes: List<Bounds>, includeCrossTraffic: Boolean): String {
        require(boxes.isNotEmpty()) { "At least one route corridor is required" }
        val junctionNodes = boxes.joinToString("") { box ->
            val area = box.overpassBox()
            "node[highway=traffic_signals]($area);node[crossing=traffic_signals]($area);node[highway=mini_roundabout]($area);"
        }
        val circles = boxes.joinToString("") { box -> "way[junction=roundabout](${box.overpassBox()});" }
        val query = StringBuilder("[out:json][timeout:25];($junctionNodes)->.junctions;")
            .append("way(bn.junctions)[highway~\"^($VEHICLE_HIGHWAYS)$\"]->.approaches;")
            // Keep pedestrian/cyclist classification for mapped signal crossings without pulling
            // non-vehicle ways connected to every busy-road vertex in the route corridor.
            .append("way(bn.junctions)[highway~\"^($NON_VEHICLE_HIGHWAYS)$\"]->.non_vehicle_approaches;")
            .append("($circles)->.circles;")

        if (includeCrossTraffic) {
            val busyWays = boxes.joinToString("") { box ->
                "way[highway~\"^(trunk|primary|secondary|tertiary)$\"](${box.overpassBox()});"
            }
            val busyNodesInCorridor = boxes.joinToString("") { box -> "node(w.busy)(${box.overpassBox()});" }
            query.append("($busyWays)->.busy;")
                // Keep topology work close to the path. Do not fetch all crossroads belonging to a
                // long arterial just because one part of it is near this route.
                .append("($busyNodesInCorridor)->.busy_nodes;")
                .append("way(bn.busy_nodes)[highway~\"^($VEHICLE_HIGHWAYS)$\"]->.crossing_roads;")
        }

        query.append("(.junctions;.approaches;.non_vehicle_approaches;.circles;")
        if (includeCrossTraffic) query.append(".busy;.busy_nodes;.crossing_roads;node(w.busy);")
        // Way bodies still contain their complete node-ID lists, but coordinate records are
        // limited to the route corridor except for busy roads: complete busy-road geometry keeps
        // historical count matching sound, while local crossing-road geometry is enough for arm
        // direction and avoids transferring remote geometry from every connected residential road.
        for (box in boxes) {
            val area = box.overpassBox()
            query.append("node(w.approaches)($area);node(w.non_vehicle_approaches)($area);node(w.circles)($area);")
            if (includeCrossTraffic) query.append("node(w.crossing_roads)($area);")
        }
        query.append(");out body;")
        return query.toString()
    }

    /** Merge consecutive, nearly collinear route chunks while limiting added area. */
    internal fun compactAdjacentBounds(
        bounds: List<Bounds>,
        maximumSpanMetres: Double = 2 * (CHUNK_LENGTH_METRES + CORRIDOR_PADDING_METRES),
    ): List<Bounds> {
        if (bounds.size < 2) return bounds
        val result = mutableListOf<Bounds>()
        for (next in bounds) {
            val previous = result.lastOrNull()
            if (previous == null) {
                result += next
                continue
            }
            val union = Bounds(
                south = minOf(previous.south, next.south),
                west = minOf(previous.west, next.west),
                north = maxOf(previous.north, next.north),
                east = maxOf(previous.east, next.east),
            )
            val individualArea = approximateArea(previous) + approximateArea(next)
            val connected = previous.south <= next.north && next.south <= previous.north &&
                previous.west <= next.east && next.west <= previous.east
            // A succession of small expansions can otherwise merge an entire long diagonal route.
            if (connected && approximateArea(union) <= individualArea * CORRIDOR_MERGE_AREA_RATIO &&
                distanceMetres(Coordinates(union.south, union.west), Coordinates(union.north, union.east)) <= maximumSpanMetres) {
                result[result.lastIndex] = union
            } else {
                result += next
            }
        }
        return result
    }

    private fun approximateArea(bounds: Bounds): Double =
        (bounds.north - bounds.south) * (bounds.east - bounds.west) *
            kotlin.math.cos(Math.toRadians((bounds.north + bounds.south) / 2.0)).coerceAtLeast(0.01)

    fun queryEndpoints(configuredEndpoint: String, boxes: List<Bounds>): List<String> =
        if (configuredEndpoint == REGIONAL_OVERPASS_ENDPOINT && boxes.all {
                it.south >= 49.0 && it.north <= 61.0 && it.west >= -11.0 && it.east <= 2.0
            }) {
            listOf(REGIONAL_OVERPASS_ENDPOINT, SECONDARY_OVERPASS_ENDPOINT)
        } else listOf(configuredEndpoint)

    fun buildRequest(endpoint: String, query: String, userAgent: String): Request {
        val url = endpoint.toHttpUrl()
        require(url.isHttps) { "Overpass endpoints must use HTTPS" }
        return Request.Builder()
            .url(url)
            .post(FormBody.Builder().add("data", query).build())
            .header("User-Agent", userAgent)
            .build()
    }

    fun mayTryFallback(failure: Exception): Boolean = when (failure) {
        is OsmSignalHttpClient.HttpFailure -> failure.code in 500..599
        is IOException, is JsonParseException, is IllegalArgumentException, is IllegalStateException -> true
        else -> false
    }

    /**
     * RoadLogic's old one-minute preflight cooldown was applied even to timeouts and also
     * survived app updates. Keep only a short local spacing for ordinary attempts; a longer
     * delay is used only when Overpass actually returns HTTP 429.
     */
    fun nextQueryAllowedAt(nowMillis: Long, failure: Exception? = null): Long {
        val delayMillis = when (failure) {
            is OsmSignalHttpClient.HttpFailure -> if (failure.code == 429) {
                maxOf(MIN_QUERY_INTERVAL_MS, failure.retryAfterMillis ?: UNSPECIFIED_RATE_LIMIT_MS)
            } else MIN_QUERY_INTERVAL_MS
            else -> MIN_QUERY_INTERVAL_MS
        }
        return nowMillis + delayMillis
    }

    fun queryCooldownSeconds(nextAllowedAtMillis: Long, nowMillis: Long): Long =
        ((nextAllowedAtMillis - nowMillis).coerceAtLeast(0L) + 999L) / 1_000L

    private fun routePointBounds(
        points: List<Coordinates>,
        chunkLengthMetres: Double,
        paddingMetres: Double,
        gridDegrees: Double,
    ): List<Bounds> {
        if (points.size < 2) return emptyList()
        val result = mutableListOf<Bounds>()
        var chunk = mutableListOf(points.first())
        var chunkLength = 0.0

        fun flush() {
            if (chunk.size >= 2) result += boundsFor(chunk, paddingMetres, gridDegrees)
        }

        for ((start, end) in points.zipWithNext()) {
            var cursor = start
            while (true) {
                val remainingSegment = distanceMetres(cursor, end)
                if (remainingSegment <= 1e-6) {
                    if (chunk.lastOrNull() != end) chunk += end
                    break
                }
                val capacity = chunkLengthMetres - chunkLength
                if (remainingSegment <= capacity + 1e-6) {
                    if (chunk.lastOrNull() != end) chunk += end
                    chunkLength += remainingSegment
                    if (chunkLength >= chunkLengthMetres - 1e-6) {
                        flush()
                        chunk = mutableListOf(end)
                        chunkLength = 0.0
                    }
                    break
                }
                val fraction = (capacity / remainingSegment).coerceIn(0.0, 1.0)
                val split = Coordinates(
                    cursor.latitude + (end.latitude - cursor.latitude) * fraction,
                    cursor.longitude + (end.longitude - cursor.longitude) * fraction,
                )
                chunk += split
                flush()
                chunk = mutableListOf(split)
                chunkLength = 0.0
                cursor = split
            }
        }
        flush()
        return result
    }

    private fun boundsFor(points: List<Coordinates>, paddingMetres: Double, gridDegrees: Double): Bounds {
        require(points.all { it.latitude.isFinite() && it.longitude.isFinite() })
        val south = points.minOf { it.latitude }
        val north = points.maxOf { it.latitude }
        val west = points.minOf { it.longitude }
        val east = points.maxOf { it.longitude }
        val middleLatitude = Math.toRadians((south + north) / 2.0)
        val latitudePadding = paddingMetres / METRES_PER_DEGREE
        val longitudePadding = paddingMetres /
            (METRES_PER_DEGREE * cos(middleLatitude).coerceAtLeast(0.01))
        fun floorGrid(value: Double) = floor(value / gridDegrees) * gridDegrees
        fun ceilGrid(value: Double) = ceil(value / gridDegrees) * gridDegrees
        return Bounds(
            south = floorGrid((south - latitudePadding).coerceAtLeast(-90.0)).coerceAtLeast(-90.0),
            west = floorGrid((west - longitudePadding).coerceAtLeast(-180.0)).coerceAtLeast(-180.0),
            north = ceilGrid((north + latitudePadding).coerceAtMost(90.0)).coerceAtMost(90.0),
            east = ceilGrid((east + longitudePadding).coerceAtMost(180.0)).coerceAtMost(180.0),
        )
    }

    private fun distanceMetres(first: Coordinates, second: Coordinates): Double {
        val latitude = Math.toRadians((first.latitude + second.latitude) / 2.0)
        return METRES_PER_DEGREE * hypot(
            (second.longitude - first.longitude) * cos(latitude),
            second.latitude - first.latitude,
        )
    }
}
