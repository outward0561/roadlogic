package dev.roadlogic.app.junctions

import kotlin.math.ceil
import kotlin.math.floor

/** Stable cache cells enclosing the viewport, capped at 0.08 degrees per axis. */
internal data class SignalArea(val south: Int, val west: Int, val north: Int, val east: Int) {
    val bounds get() = OsmMapBounds(south / 100.0, west / 100.0, north / 100.0, east / 100.0)
    val key get() = "${south}_${west}_${north}_${east}"
    val query get() = "[out:xml][timeout:12];node[highway=traffic_signals](${south / 100.0},${west / 100.0},${north / 100.0},${east / 100.0});out body;"
    val defaultEndpoint get() = bounds.defaultOverpassEndpoint()

    companion object {
        fun forBounds(visible: OsmMapBounds): SignalArea {
            require(listOf(visible.south, visible.west, visible.north, visible.east).all { it.isFinite() })
            require(visible.south <= visible.north && visible.west <= visible.east)
            fun span(low: Double, high: Double, limit: Int): Pair<Int, Int> {
                val start = floor(low.coerceIn(-limit / 100.0, limit / 100.0) * 100).toInt()
                val end = ceil(high.coerceIn(-limit / 100.0, limit / 100.0) * 100).toInt()
                if (end - start <= 8 && end > start) return start to end
                val centre = floor((low + high) * 50).toInt().coerceIn(-limit + 4, limit - 4)
                return centre - 4 to centre + 4
            }
            val (s, n) = span(visible.south, visible.north, 9000)
            val (w, e) = span(visible.west, visible.east, 18000)
            return SignalArea(s, w, n, e)
        }
    }
}

fun OsmMapBounds.contains(other: OsmMapBounds): Boolean =
    south <= other.south && north >= other.north && west <= other.west && east >= other.east


// Only use the regional provider where its Europe coverage is unambiguous.
internal fun OsmMapBounds.defaultOverpassEndpoint(): String =
    if (south >= 49.0 && north <= 61.0 && west >= -11.0 && east <= 2.0)
        "https://ovp.dresel.systems/api/interpreter"
    else "https://overpass-api.de/api/interpreter"
