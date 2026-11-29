package dev.roadlogic.app.speed

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A Valhalla shape edge matched to an OSM vehicle way. Speeds are stored in m/s. */
data class MatchedRoadEdge(val wayId: Long?, val speedLimitMetresPerSecond: Double?)

data class MatchedCalmingFeature(
    val osmId: Long,
    val distanceAlongMetres: Double,
    val type: TrafficCalmingType,
)

enum class RoadDirection { FORWARD, BACKWARD }

enum class TrafficCalmingType(val osmValue: String, val crossingSpeedMph: Double) {
    BUMP("bump", 10.0),
    HUMP("hump", 10.0),
    CUSHION("cushion", 15.0),
    TABLE("table", 15.0),
    RUMBLE_STRIP("rumble_strip", 20.0);

    val crossingSpeedMetresPerSecond: Double get() = crossingSpeedMph * 0.44704

    companion object {
        fun fromOsm(value: String?): TrafficCalmingType? = entries.firstOrNull { it.osmValue == value?.trim()?.lowercase() }
    }
}

object SpeedLimitParser {
    private const val MPH_TO_METRES_PER_SECOND = 0.44704
    private const val KMH_TO_METRES_PER_SECOND = 1.0 / 3.6

    /** Parses OSM maxspeed values in the UK. Bare numeric values are mph under UK OSM convention. */
    fun metresPerSecond(tags: Map<String, String>, direction: RoadDirection): Double? {
        if (listOf("motorcar", "motor_vehicle", "vehicle", "access").any { key ->
                tags[key]?.trim()?.lowercase() in setOf("no", "private", "agricultural", "forestry")
            }) return null
        if (tags.keys.any { it.startsWith("maxspeed") && it.contains(":conditional") }) return null
        val directional = when (direction) {
            RoadDirection.FORWARD -> tags["maxspeed:forward"]
            RoadDirection.BACKWARD -> tags["maxspeed:backward"]
        }
        return parseValue(directional ?: tags["maxspeed"])
    }

    fun parseValue(value: String?): Double? {
        val raw = value?.trim()?.lowercase()?.replace(',', '.') ?: return null
        val legalDefaultMph = when (raw) {
            "gb:urban" -> 30.0
            "gb:nsl_single" -> 60.0
            "gb:nsl_dual", "gb:motorway" -> 70.0
            else -> null
        }
        if (legalDefaultMph != null) return legalDefaultMph * MPH_TO_METRES_PER_SECOND

        val match = Regex("^([0-9]+(?:\\.[0-9]+)?)\\s*(mph|mi/h|km/h|kmh|kph)?$").matchEntire(raw) ?: return null
        val amount = match.groupValues[1].toDoubleOrNull()?.takeIf { it > 0.0 && it <= 200.0 } ?: return null
        val unit = match.groupValues[2]
        val speed = when (unit) {
            "km/h", "kmh", "kph" -> amount * KMH_TO_METRES_PER_SECOND
            "mph", "mi/h", "" -> amount * MPH_TO_METRES_PER_SECOND
            else -> return null
        }
        return speed.takeIf { it.isFinite() && it in 0.5..70.0 }
    }
}

data class SpeedEtaConfig(
    val accelerationMetresPerSecondSquared: Double = 1.0,
    val decelerationMetresPerSecondSquared: Double = 1.5,
) {
    init {
        require(accelerationMetresPerSecondSquared.isFinite() && accelerationMetresPerSecondSquared > 0.0)
        require(decelerationMetresPerSecondSquared.isFinite() && decelerationMetresPerSecondSquared > 0.0)
    }
}

data class RoadSpeedTimeSegment(
    val startDistanceMetres: Double,
    val endDistanceMetres: Double,
    val baseSeconds: Double,
    val speedLimitMetresPerSecond: Double?,
    val wayId: Long?,
)

data class BumpSpeedImpact(
    val startDistanceMetres: Double,
    val endDistanceMetres: Double,
    val additionalSeconds: Double,
    val featureCount: Int,
)

data class RoadSpeedEstimate(
    val durationSeconds: Double,
    val baseDrivingSeconds: Double,
    val bumpDelaySeconds: Double,
    val mappedDistanceMetres: Double,
    val totalDistanceMetres: Double,
    val bumpCount: Int,
    val snapshotDate: String?,
    val segments: List<RoadSpeedTimeSegment>,
    val bumpImpacts: List<BumpSpeedImpact>,
) {
    val speedLimitCoverage: Double
        get() = if (totalDistanceMetres <= 0.0) 0.0 else (mappedDistanceMetres / totalDistanceMetres).coerceIn(0.0, 1.0)

    fun speedLimitAt(distanceAlongMetres: Double): Double? = segments.firstOrNull {
        distanceAlongMetres >= it.startDistanceMetres && distanceAlongMetres < it.endDistanceMetres && it.speedLimitMetresPerSecond != null
    }?.speedLimitMetresPerSecond

    /** Remaining base drive time plus the portion of each bump profile still ahead. */
    fun remainingSeconds(distanceAlongMetres: Double): Double {
        val position = distanceAlongMetres.coerceIn(0.0, totalDistanceMetres)
        val base = segments.sumOf { segment ->
            val remaining = (segment.endDistanceMetres - max(position, segment.startDistanceMetres)).coerceAtLeast(0.0)
            if (segment.endDistanceMetres <= segment.startDistanceMetres) 0.0
            else segment.baseSeconds * (remaining / (segment.endDistanceMetres - segment.startDistanceMetres)).coerceIn(0.0, 1.0)
        }
        val bumps = bumpImpacts.sumOf { impact ->
            val length = impact.endDistanceMetres - impact.startDistanceMetres
            if (length <= 0.0) {
                if (position <= impact.startDistanceMetres) impact.additionalSeconds else 0.0
            } else impact.additionalSeconds * ((impact.endDistanceMetres - position) / length).coerceIn(0.0, 1.0)
        }
        return (base + bumps).coerceAtLeast(0.0)
    }
}

object RoadSpeedEtaCalculator {
    private const val DEFAULT_FALLBACK_SPEED_METRES_PER_SECOND = 13.4112 // 30 mph only when no maneuver time exists.

    fun estimate(
        route: RoutePlan,
        matchedEdges: List<MatchedRoadEdge>,
        calmingFeatures: List<MatchedCalmingFeature>,
        snapshotDate: String? = null,
        config: SpeedEtaConfig = SpeedEtaConfig(),
    ): RoadSpeedEstimate {
        require(route.points.size >= 2)
        require(matchedEdges.size == route.points.lastIndex) { "One map-match result is required per route shape edge" }
        val cumulative = cumulativeDistances(route.points)
        val totalDistance = cumulative.last()
        require(totalDistance > 0.0)

        val segments = matchedEdges.mapIndexed { index, matched ->
            val start = cumulative[index]
            val end = cumulative[index + 1]
            val length = end - start
            val fallback = fallbackSeconds(route, index, cumulative, length)
            val speed = matched.speedLimitMetresPerSecond?.takeIf { it.isFinite() && it in 0.5..70.0 }
            val seconds = if (speed != null) length / speed else fallback
            RoadSpeedTimeSegment(start, end, seconds.coerceAtLeast(0.0), speed, matched.wayId)
        }
        val baseSeconds = segments.sumOf { it.baseSeconds }
        val mappedDistance = segments.filter { it.speedLimitMetresPerSecond != null }
            .sumOf { it.endDistanceMetres - it.startDistanceMetres }
        val events = calmingFeatures
            .filter { it.distanceAlongMetres.isFinite() && it.distanceAlongMetres in 0.0..totalDistance }
            .distinctBy { it.osmId }
            .sortedBy { it.distanceAlongMetres }
        val speedProfile = SpeedProfile(cumulative, segments, config)
        val impacts = speedProfile.bumpImpacts(events)
        val bumpDelay = impacts.sumOf { it.additionalSeconds }.coerceAtLeast(0.0)
        return RoadSpeedEstimate(
            durationSeconds = baseSeconds + bumpDelay,
            baseDrivingSeconds = baseSeconds,
            bumpDelaySeconds = bumpDelay,
            mappedDistanceMetres = mappedDistance.coerceIn(0.0, totalDistance),
            totalDistanceMetres = totalDistance,
            bumpCount = events.size,
            snapshotDate = snapshotDate,
            segments = segments,
            bumpImpacts = impacts,
        )
    }

    private fun fallbackSeconds(route: RoutePlan, edge: Int, cumulative: DoubleArray, edgeLength: Double): Double {
        if (edgeLength <= 0.0) return 0.0
        val maneuver = route.maneuvers.firstOrNull {
            it.durationSeconds?.let { seconds -> seconds.isFinite() && seconds > 0.0 } == true &&
                edge >= it.beginShapeIndex && edge < it.endShapeIndex
        }
        if (maneuver != null) {
            val start = maneuver.beginShapeIndex.coerceIn(0, cumulative.lastIndex)
            val end = maneuver.endShapeIndex.coerceIn(start, cumulative.lastIndex)
            val span = (cumulative[end] - cumulative[start]).coerceAtLeast(edgeLength)
            return maneuver.durationSeconds!! * edgeLength / span
        }
        val total = cumulative.last().coerceAtLeast(edgeLength)
        val valhallaSeconds = route.durationSeconds.takeIf { it.isFinite() && it > 0.0 }
            ?: (total / DEFAULT_FALLBACK_SPEED_METRES_PER_SECOND)
        return valhallaSeconds * edgeLength / total
    }

    private fun cumulativeDistances(points: List<Coordinates>): DoubleArray {
        val result = DoubleArray(points.size)
        for (index in 1 until points.size) result[index] = result[index - 1] + distanceMetres(points[index - 1], points[index])
        return result
    }

    private fun distanceMetres(a: Coordinates, b: Coordinates): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2.0 * 6_371_000.0 * kotlin.math.asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    private class SpeedProfile(
        private val cumulative: DoubleArray,
        private val segments: List<RoadSpeedTimeSegment>,
        private val config: SpeedEtaConfig,
    ) {
        fun bumpImpacts(events: List<MatchedCalmingFeature>): List<BumpSpeedImpact> {
            if (events.isEmpty()) return emptyList()
            val groups = mutableListOf<MutableList<MatchedCalmingFeature>>()
            for (event in events) {
                val current = groups.lastOrNull()
                if (current == null || !shouldShareProfile(current.last(), event)) groups += mutableListOf(event)
                else current += event
            }
            return groups.mapNotNull(::impactFor)
        }

        private fun shouldShareProfile(previous: MatchedCalmingFeature, next: MatchedCalmingFeature): Boolean {
            val previousSpeed = baseSpeedAt(previous.distanceAlongMetres)
            val nextSpeed = baseSpeedAt(next.distanceAlongMetres)
            val accelDistance = max(0.0, previousSpeed.pow(2) - previous.type.crossingSpeedMetresPerSecond.pow(2)) /
                (2.0 * config.accelerationMetresPerSecondSquared)
            val brakeDistance = max(0.0, nextSpeed.pow(2) - next.type.crossingSpeedMetresPerSecond.pow(2)) /
                (2.0 * config.decelerationMetresPerSecondSquared)
            return next.distanceAlongMetres - previous.distanceAlongMetres <= accelDistance + brakeDistance
        }

        private fun impactFor(events: List<MatchedCalmingFeature>): BumpSpeedImpact? {
            val first = events.first()
            val last = events.last()
            val firstSpeed = baseSpeedAt(first.distanceAlongMetres)
            val lastSpeed = baseSpeedAt(last.distanceAlongMetres)
            val brakeDistance = max(0.0, firstSpeed.pow(2) - first.type.crossingSpeedMetresPerSecond.pow(2)) /
                (2.0 * config.decelerationMetresPerSecondSquared)
            val accelerateDistance = max(0.0, lastSpeed.pow(2) - last.type.crossingSpeedMetresPerSecond.pow(2)) /
                (2.0 * config.accelerationMetresPerSecondSquared)
            val start = (first.distanceAlongMetres - brakeDistance).coerceAtLeast(0.0)
            val end = (last.distanceAlongMetres + accelerateDistance).coerceAtMost(cumulative.last())
            if (end <= start) return null
            val points = buildList {
                add(start)
                cumulative.filterTo(this) { it > start && it < end }
                events.map { it.distanceAlongMetres }.filterTo(this) { it > start && it < end }
                add(end)
            }.distinct().sorted()
            if (points.size < 2) return null
            val baseSpeeds = points.map(::baseSpeedAt)
            val unconstrained = travelTime(points, cappedSpeeds(points, baseSpeeds, emptyList()))
            val constrained = travelTime(points, cappedSpeeds(points, baseSpeeds, events))
            val extra = (constrained - unconstrained).coerceAtLeast(0.0)
            return BumpSpeedImpact(start, end, extra, events.size)
        }

        private fun cappedSpeeds(
            points: List<Double>,
            base: List<Double>,
            events: List<MatchedCalmingFeature>,
        ): DoubleArray {
            val limits = DoubleArray(points.size) { base[it] }
            for (event in events) {
                val index = points.binarySearch(event.distanceAlongMetres).takeIf { it >= 0 } ?: continue
                limits[index] = min(limits[index], event.type.crossingSpeedMetresPerSecond)
            }
            val result = limits.copyOf()
            for (index in 1 until result.size) {
                val distance = points[index] - points[index - 1]
                result[index] = min(result[index], sqrt(result[index - 1].pow(2) + 2.0 * config.accelerationMetresPerSecondSquared * distance))
            }
            for (index in result.lastIndex - 1 downTo 0) {
                val distance = points[index + 1] - points[index]
                result[index] = min(result[index], sqrt(result[index + 1].pow(2) + 2.0 * config.decelerationMetresPerSecondSquared * distance))
            }
            return result
        }

        private fun travelTime(points: List<Double>, speeds: DoubleArray): Double = (0 until points.lastIndex).sumOf { index ->
            val distance = points[index + 1] - points[index]
            val meanEndpointSpeed = speeds[index] + speeds[index + 1]
            if (distance <= 0.0 || meanEndpointSpeed <= 0.0) 0.0 else 2.0 * distance / meanEndpointSpeed
        }

        private fun baseSpeedAt(distance: Double): Double {
            val edge = segments.indexOfFirst { distance >= it.startDistanceMetres && distance < it.endDistanceMetres }
                .let { if (it >= 0) it else segments.lastIndex }
            val segment = segments[edge]
            if (segment.speedLimitMetresPerSecond != null) return segment.speedLimitMetresPerSecond
            val length = segment.endDistanceMetres - segment.startDistanceMetres
            return if (segment.baseSeconds > 0.0 && length > 0.0) {
                (length / segment.baseSeconds).coerceIn(0.5, 70.0)
            } else DEFAULT_FALLBACK_SPEED_METRES_PER_SECOND
        }
    }
}
