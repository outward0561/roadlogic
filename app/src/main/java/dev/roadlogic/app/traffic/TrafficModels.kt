package dev.roadlogic.app.traffic

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class TrafficDataConfidence { HIGH, MEDIUM, LOW }

/** A source record keeps its provenance and freshness alongside its road information. */
data class TrafficIncident(
    val id: String,
    val source: String,
    val roadIds: Set<String>,
    val category: String,
    val subCategory: String?,
    val severity: String?,
    val location: String?,
    val description: String,
    val updateText: String?,
    val direction: String?,
    val updatedAtMillis: Long?,
    val expiresAtMillis: Long,
    val confidence: TrafficDataConfidence,
    val hasClosure: Boolean,
    val geometryPaths: List<List<Coordinates>>,
    val geometryIsArea: Boolean,
    val licence: String,
)

data class TrafficFetchResult(
    val source: String,
    val fetchedAtMillis: Long,
    val requestedRoadIds: Set<String>,
    val queriedRoadIds: Set<String>,
    val incidents: List<TrafficIncident>,
    val successful: Boolean,
    val statusMessage: String,
)

data class MatchedTrafficIncident(
    val incident: TrafficIncident,
    val distanceToRouteMetres: Double,
    val confidence: TrafficDataConfidence,
) {
    val confirmedClosure: Boolean
        get() = incident.hasClosure && confidence != TrafficDataConfidence.LOW && incident.confidence != TrafficDataConfidence.LOW
}

data class RouteTrafficState(
    val source: String,
    val fetchedAtMillis: Long,
    val successful: Boolean,
    val statusMessage: String,
    val matchesByRouteId: Map<String, List<MatchedTrafficIncident>>,
)

interface TrafficIncidentProvider {
    val source: String
    suspend fun fetch(roadIds: Set<String>): TrafficFetchResult
}

/** Matches only when both a road identifier and route geometry support the association. */
object RouteTrafficMatcher {
    private const val MAX_DISPLAY_DISTANCE_METRES = 200.0
    private const val HIGH_CONFIDENCE_DISTANCE_METRES = 30.0
    private const val MEDIUM_CONFIDENCE_DISTANCE_METRES = 100.0

    fun match(route: RoutePlan, incidents: List<TrafficIncident>): List<MatchedTrafficIncident> {
        val routeRoadIds = RoadIdentifierExtractor.fromNames(route.maneuvers.flatMap { it.streetNames })
        if (routeRoadIds.isEmpty() || route.points.size < 2) return emptyList()
        val sampledRoute = sampleRoute(route.points)
        return incidents.mapNotNull { incident ->
            if (incident.roadIds.intersect(routeRoadIds).isEmpty() || incident.geometryPaths.isEmpty()) return@mapNotNull null
            val distance = distanceToGeometry(sampledRoute, incident.geometryPaths, incident.geometryIsArea)
            if (!distance.isFinite() || distance > MAX_DISPLAY_DISTANCE_METRES) return@mapNotNull null
            val confidence = when {
                distance <= HIGH_CONFIDENCE_DISTANCE_METRES && incident.confidence == TrafficDataConfidence.HIGH -> TrafficDataConfidence.HIGH
                distance <= MEDIUM_CONFIDENCE_DISTANCE_METRES && incident.confidence != TrafficDataConfidence.LOW -> TrafficDataConfidence.MEDIUM
                else -> TrafficDataConfidence.LOW
            }
            MatchedTrafficIncident(incident, distance, confidence)
        }.sortedWith(compareBy<MatchedTrafficIncident> { if (it.confirmedClosure) 0 else 1 }.thenBy { it.distanceToRouteMetres })
    }

    fun hasConfirmedClosure(matches: List<MatchedTrafficIncident>): Boolean = matches.any { it.confirmedClosure }

    private fun sampleRoute(points: List<Coordinates>): List<Coordinates> {
        val result = mutableListOf(points.first())
        var totalLength = 0.0
        for (index in 0 until points.lastIndex) totalLength += distance(points[index], points[index + 1])
        val spacingMetres = max(35.0, totalLength / 799.0)
        var accumulated = 0.0
        for (index in 0 until points.lastIndex) {
            val a = points[index]
            val b = points[index + 1]
            val length = distance(a, b)
            if (length <= 0.01) continue
            val steps = max(1, (length / spacingMetres).toInt())
            for (step in 1..steps) {
                val fraction = step.toDouble() / steps
                val point = Coordinates(
                    a.latitude + (b.latitude - a.latitude) * fraction,
                    a.longitude + (b.longitude - a.longitude) * fraction,
                )
                accumulated += length / steps
                if (accumulated >= spacingMetres || index == points.lastIndex - 1 && step == steps) {
                    result += point
                    accumulated = 0.0
                }
                if (result.size >= 800) return result
            }
        }
        if (result.last() != points.last()) result += points.last()
        return result
    }

    private fun distanceToGeometry(route: List<Coordinates>, paths: List<List<Coordinates>>, area: Boolean): Double {
        var best = Double.POSITIVE_INFINITY
        for (point in route) {
            val polygonContainmentCount = if (area) paths.count { path -> path.size >= 3 && pointInPolygon(point, path) } else 0
            if (polygonContainmentCount % 2 == 1) return 0.0
            for (path in paths) {
                if (path.size == 1) best = min(best, distance(point, path.first()))
                else for (index in 0 until path.lastIndex) best = min(best, pointToSegmentDistance(point, path[index], path[index + 1]))
                if (best <= 1.0) return best
            }
        }
        return best
    }

    private fun pointInPolygon(point: Coordinates, polygon: List<Coordinates>): Boolean {
        var inside = false
        var previous = polygon.lastIndex
        for (index in polygon.indices) {
            val currentPoint = polygon[index]
            val previousPoint = polygon[previous]
            val crosses = (currentPoint.latitude > point.latitude) != (previousPoint.latitude > point.latitude) &&
                point.longitude < (previousPoint.longitude - currentPoint.longitude) *
                (point.latitude - currentPoint.latitude) / (previousPoint.latitude - currentPoint.latitude) + currentPoint.longitude
            if (crosses) inside = !inside
            previous = index
        }
        return inside
    }

    private fun pointToSegmentDistance(point: Coordinates, start: Coordinates, end: Coordinates): Double {
        val cosLat = cos(Math.toRadians(point.latitude))
        val ax = (start.longitude - point.longitude) * 111_320.0 * cosLat
        val ay = (start.latitude - point.latitude) * 111_132.0
        val bx = (end.longitude - point.longitude) * 111_320.0 * cosLat
        val by = (end.latitude - point.latitude) * 111_132.0
        val dx = bx - ax
        val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        val fraction = if (lengthSquared == 0.0) 0.0 else ((-ax * dx - ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
        return sqrt((ax + fraction * dx).let { it * it } + (ay + fraction * dy).let { it * it })
    }

    private fun distance(a: Coordinates, b: Coordinates): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
            cos(lat1) * cos(lat2) * kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
        return 2.0 * 6_371_000.0 * kotlin.math.asin(sqrt(min(1.0, h)))
    }
}

object RoadIdentifierExtractor {
    private val roadPattern = Regex("(?i)(?<![A-Z0-9])([MAB])\\s*(\\d{1,4})([A-Z]?)(?![A-Z0-9])")

    fun fromNames(names: List<String>): Set<String> = names.flatMap { name ->
        roadPattern.findAll(name).map { match ->
            "${match.groupValues[1]}${match.groupValues[2]}${match.groupValues[3]}".uppercase(Locale.UK)
        }
    }.toSet()

    fun normalize(id: String): String = id.trim().replace(Regex("\\s+"), "").uppercase(Locale.UK)
}
