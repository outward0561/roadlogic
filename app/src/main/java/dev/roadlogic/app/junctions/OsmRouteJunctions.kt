package dev.roadlogic.app.junctions

import com.google.gson.JsonObject
import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import kotlin.math.cos
import kotlin.math.hypot

/** Matches signals to the route via a mapped vehicle approach, in travel order. */
internal class OsmRouteJunctions(elements: Iterable<JsonObject>) {
    private data class Node(val id: Long, val point: Coordinates, val tags: JsonObject?)
    private data class Way(val nodes: List<Long>, val roundabout: Boolean)
    private data class Approach(val way: Way, val index: Int)
    private data class Match(val node: Node, val metresAlong: Double, val pedestrianCrossing: Boolean)

    private val nodes = elements.filter { it["type"].asString == "node" }.associate { item ->
        val id = item["id"].asLong
        id to Node(id, Coordinates(item["lat"].asDouble, item["lon"].asDouble), item.getAsJsonObject("tags"))
    }
    private val ways = elements.filter { it["type"].asString == "way" }.mapNotNull { item ->
        val tags = item.getAsJsonObject("tags")
        if (tags?.get("highway")?.asString !in VEHICLE_HIGHWAYS) return@mapNotNull null
        Way(item.getAsJsonArray("nodes").map { it.asLong }, tags?.get("junction")?.asString == "roundabout")
    }
    private val junctions = nodes.values.filter { isSignal(it) || it.tag("highway") == "mini_roundabout" }
    private val junctionIds = junctions.mapTo(hashSetOf()) { it.id }
    private val connectedWays = buildMap<Long, MutableList<Approach>> {
        for (way in ways) for ((index, id) in way.nodes.withIndex()) {
            if (id in junctionIds) getOrPut(id) { mutableListOf() }.add(Approach(way, index))
        }
    }

    fun analyse(route: RoutePlan): JunctionAnalysis {
        val line = RouteLine(route.points)
        val confirmed = mutableListOf<Match>()
        var uncertain = 0
        var miniRoundabouts = 0
        for (node in junctions) {
            val atNode = line.project(node.point) ?: continue
            if (atNode < MATCH_METRES || atNode > line.length - MATCH_METRES) continue
            val vehicle = node.tag("traffic_signals:vehicle")
            val appliesToVehicles = (vehicle == null || vehicle == "yes") &&
                node.tag("traffic_signals") !in NON_CONTROLLING_SIGNALS
            val direction = node.tag("traffic_signals:direction")
            val approaches = connectedWays[node.id].orEmpty()
            fun approachesFrom(step: Int) = approaches.any { (way, index) ->
                matchesApproach(line, atNode, way, index, step)
            }
            val incoming = when (direction) {
                null, "both" -> approachesFrom(-1) || approachesFrom(1)
                "forward" -> approachesFrom(-1)
                "backward" -> approachesFrom(1)
                else -> false
            }
            if (isSignal(node)) {
                if (appliesToVehicles && incoming) {
                    confirmed += Match(node, atNode, node.tag("crossing") == "traffic_signals" ||
                        node.tag("highway") == "crossing")
                } else if (appliesToVehicles) {
                    val oppositeDirection = when (direction) {
                        "forward" -> approachesFrom(1)
                        "backward" -> approachesFrom(-1)
                        else -> false
                    }
                    if (!oppositeDirection) uncertain++
                }
            } else if (incoming) {
                miniRoundabouts++
            }
        }

        val groups = mutableListOf<Match>()
        for (signal in confirmed.sortedBy { it.metresAlong }) {
            // Collapse adjacent heads only when joined on a mapped way through the junction.
            // Crossing signals stay separate. The first head bounds the group size.
            val group = groups.lastOrNull()
            if (group == null || signal.metresAlong - group.metresAlong > 30 ||
                signal.pedestrianCrossing || group.pedestrianCrossing ||
                !directlyConnected(group.node.id, signal.node.id)) {
                groups += signal
            }
        }

        val unsignalisedCircles = ways.count { way ->
            way.roundabout && way.nodes.size >= 4 && way.nodes.first() == way.nodes.last() &&
                way.nodes.none { id -> nodes[id]?.let(::isSignal) == true } &&
                way.nodes.zipWithNext().any { (first, second) ->
                    followsRingEdge(line, first, second)
                }
        }
        return JunctionAnalysis(groups.size, miniRoundabouts + unsignalisedCircles, uncertain)
    }

    private fun directlyConnected(first: Long, second: Long): Boolean =
        connectedWays[first].orEmpty().any { (way, index) ->
            way.nodes.getOrNull(index - 1) == second || way.nodes.getOrNull(index + 1) == second
        }

    private fun matchesApproach(line: RouteLine, atNode: Double, way: Way, index: Int, step: Int): Boolean {
        var point = nodes[way.nodes[index]]?.point ?: return false
        var distance = 0.0
        var nextIndex = index + step
        while (nextIndex in way.nodes.indices && distance < APPROACH_METRES) {
            val next = nodes[way.nodes[nextIndex]]?.point ?: break
            val length = metres(point, next)
            if (distance + length >= APPROACH_METRES) {
                point = interpolate(point, next, (APPROACH_METRES - distance) / length)
                distance = APPROACH_METRES
                break
            }
            point = next
            distance += length
            nextIndex += step
        }
        if (distance < 12.0) return false
        val expected = atNode - distance
        return line.project(point, expected - 9, minOf(expected + 9, atNode - 8)) != null
    }

    private fun followsRingEdge(line: RouteLine, first: Long, second: Long): Boolean {
        val a = nodes[first]?.point ?: return false
        val b = nodes[second]?.point ?: return false
        val length = metres(a, b)
        if (length < 8.0) return false
        val start = line.project(a) ?: return false
        val end = line.project(b, start + length - 6, start + length + 6) ?: return false
        return line.project(interpolate(a, b, 0.5), start, end) != null
    }

    private fun Node.tag(key: String): String? = tags?.get(key)?.asString

    private fun isSignal(node: Node): Boolean =
        node.tag("highway") == "traffic_signals" || node.tag("crossing") == "traffic_signals"

    private class RouteLine(points: List<Coordinates>) {
        private data class Segment(val start: Coordinates, val end: Coordinates, val length: Double, val offset: Double)
        private val segments = buildList {
            var offset = 0.0
            for (index in 0 until points.lastIndex) {
                val start = points[index]
                val end = points[index + 1]
                val length = metres(start, end)
                if (length > 0) add(Segment(start, end, length, offset))
                offset += length
            }
        }
        val length = segments.lastOrNull()?.let { it.offset + it.length } ?: 0.0

        fun project(point: Coordinates, earliest: Double = 0.0, latest: Double = length): Double? {
            var closest = MATCH_METRES * MATCH_METRES
            var result: Double? = null
            val lngScale = cos(Math.toRadians(point.latitude)) * DEGREES_TO_METRES
            for ((a, b, length, offset) in segments) {
                if (offset > latest) break
                if (offset + length < earliest) continue
                if (point.latitude < minOf(a.latitude, b.latitude) - LATITUDE_TOLERANCE ||
                    point.latitude > maxOf(a.latitude, b.latitude) + LATITUDE_TOLERANCE) continue
                val x = (b.longitude - a.longitude) * lngScale
                val y = (b.latitude - a.latitude) * DEGREES_TO_METRES
                val px = (point.longitude - a.longitude) * lngScale
                val py = (point.latitude - a.latitude) * DEGREES_TO_METRES
                val fraction = ((px * x + py * y) / (x * x + y * y)).coerceIn(0.0, 1.0)
                val along = offset + fraction * length
                if (along < earliest || along > latest) continue
                val dx = px - fraction * x
                val dy = py - fraction * y
                val squared = dx * dx + dy * dy
                if (squared < closest) {
                    closest = squared
                    result = along
                }
            }
            return result
        }
    }

    private companion object {
        const val DEGREES_TO_METRES = 111_195.0
        const val MATCH_METRES = 6.0
        const val LATITUDE_TOLERANCE = MATCH_METRES / DEGREES_TO_METRES
        const val APPROACH_METRES = 20.0
        val VEHICLE_HIGHWAYS = setOf(
            "motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential",
            "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link",
            "service", "living_street", "road", "track",
        )
        val NON_CONTROLLING_SIGNALS = setOf("blinker", "warning", "pedestrian", "cyclist")

        fun metres(a: Coordinates, b: Coordinates): Double = DEGREES_TO_METRES * hypot(
            (b.longitude - a.longitude) * cos(Math.toRadians((a.latitude + b.latitude) / 2)),
            b.latitude - a.latitude,
        )

        fun interpolate(a: Coordinates, b: Coordinates, fraction: Double) = Coordinates(
            a.latitude + (b.latitude - a.latitude) * fraction,
            a.longitude + (b.longitude - a.longitude) * fraction,
        )
    }
}
