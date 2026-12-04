package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates

/** Decodes Valhalla's six-decimal-place encoded route geometry. */
object Polyline6 {
    fun encode(points: List<Coordinates>): String {
        require(points.size >= 2)
        val encoded = StringBuilder()
        var latitude = 0L
        var longitude = 0L
        points.forEach { point ->
            val nextLatitude = kotlin.math.round(point.latitude * 1_000_000).toLong()
            val nextLongitude = kotlin.math.round(point.longitude * 1_000_000).toLong()
            appendSignedDelta(encoded, nextLatitude - latitude)
            appendSignedDelta(encoded, nextLongitude - longitude)
            latitude = nextLatitude
            longitude = nextLongitude
        }
        return encoded.toString()
    }

    fun decode(encoded: String): List<Coordinates> {
        var position = 0
        var latitude = 0L
        var longitude = 0L
        val points = mutableListOf<Coordinates>()

        fun nextDelta(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(position < encoded.length && shift <= 60) { "Malformed encoded route" }
                val value = encoded[position++].code - 63
                require(value in 0..63) { "Malformed encoded route" }
                result = result or ((value and 0x1f).toLong() shl shift)
                if (value < 0x20) break
                shift += 5
            }
            return if (result and 1L == 1L) (result shr 1).inv() else result shr 1
        }

        while (position < encoded.length) {
            latitude += nextDelta()
            longitude += nextDelta()
            points += Coordinates(latitude / 1_000_000.0, longitude / 1_000_000.0)
        }
        require(points.size >= 2) { "Route contains fewer than two points" }
        return points
    }

    private fun appendSignedDelta(output: StringBuilder, delta: Long) {
        var value = if (delta < 0) (delta shl 1).inv() else delta shl 1
        while (value >= 0x20) {
            output.append(((0x20L or (value and 0x1fL)) + 63L).toInt().toChar())
            value = value shr 5
        }
        output.append((value + 63L).toInt().toChar())
    }
}
