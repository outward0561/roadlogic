package dev.roadlogic.app.speed

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.routing.RoutePlan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Map matches Valhalla geometry to bundled OSM road segments without using proximity alone. */
object RoadSpeedMatcher {
    private const val MATCH_RADIUS_METRES = 32.0
    private const val CALMING_MATCH_RADIUS_METRES = 16.0
    private const val GRID_CELLS_PER_DEGREE = 1_000.0
    private const val HEADING_COSINE_MIN = 0.35
    private const val METRES_PER_DEGREE = 111_320.0
    private const val MAX_INDEX_REFERENCES = 300_000L

    data class Result(val edges: List<MatchedRoadEdge>, val calmingFeatures: List<MatchedCalmingFeature>)

    fun match(route: RoutePlan, data: BundledRoadAttributes): Result = matcher(data).match(route)

    fun matcher(data: BundledRoadAttributes, checkActive: () -> Unit = {}): Matcher = Matcher(data, checkActive)

    class Matcher internal constructor(
        private val data: BundledRoadAttributes,
        private val checkActive: () -> Unit,
    ) {
        private val index = SegmentIndex(data.segments, checkActive)

        fun match(route: RoutePlan): Result {
            if (route.points.size < 2) return Result(emptyList(), emptyList())
            val cumulative = cumulativeDistances(route.points)
            val matched = ArrayList<MatchedRoadEdge>(route.points.lastIndex)
            val routeEdgesByWay = mutableMapOf<Long, MutableList<Int>>()

            for (edgeIndex in 0 until route.points.lastIndex) {
                checkActive()
                val start = route.points[edgeIndex]
                val end = route.points[edgeIndex + 1]
                val direction = vector(start, end)
                if (magnitude(direction) < 1.0) {
                    matched += MatchedRoadEdge(null, null)
                    continue
                }
                val midpoint = interpolate(start, end, 0.5)
                val candidate = index.nearest(midpoint, direction, data.roadTags)
                if (candidate == null) {
                    matched += MatchedRoadEdge(null, null)
                    continue
                }
                val wayId = candidate.segment.wayId
                val tags = data.roadTags[wayId].orEmpty()
                routeEdgesByWay.getOrPut(wayId) { mutableListOf() } += edgeIndex
                val roadDirection = if (candidate.followsOsmWay) RoadDirection.FORWARD else RoadDirection.BACKWARD
                matched += MatchedRoadEdge(wayId, SpeedLimitParser.metresPerSecond(tags, roadDirection))
            }

            val calming = data.calmingFeatures.mapNotNull { feature ->
                checkActive()
                var bestDistance = Double.POSITIVE_INFINITY
                var bestAlong = 0.0
                for (wayId in feature.vehicleWayIds) {
                    for (edgeIndex in routeEdgesByWay[wayId].orEmpty()) {
                        val projection = project(feature.point, route.points[edgeIndex], route.points[edgeIndex + 1])
                        if (projection.distanceMetres < bestDistance) {
                            bestDistance = projection.distanceMetres
                            val edgeLength = cumulative[edgeIndex + 1] - cumulative[edgeIndex]
                            bestAlong = cumulative[edgeIndex] + edgeLength * projection.fraction
                        }
                    }
                }
                if (bestDistance > CALMING_MATCH_RADIUS_METRES) null
                else MatchedCalmingFeature(feature.osmId, bestAlong, feature.type)
            }.distinctBy { it.osmId }

            return Result(matched, calming)
        }
    }

    private data class Candidate(val segment: OsmSpeedSegment, val distance: Double, val followsOsmWay: Boolean, val headingFit: Double)

    private class SegmentIndex(segments: List<OsmSpeedSegment>, checkActive: () -> Unit) {
        private val cells = mutableMapOf<Long, MutableList<OsmSpeedSegment>>()

        init {
            var remainingReferences = MAX_INDEX_REFERENCES
            for (segment in segments) {
                checkActive()
                val middleLat = (segment.start.latitude + segment.end.latitude) / 2.0
                val latMargin = MATCH_RADIUS_METRES / METRES_PER_DEGREE
                val lonMargin = MATCH_RADIUS_METRES / (METRES_PER_DEGREE * cos(Math.toRadians(middleLat)).coerceAtLeast(0.1))
                val south = floor((min(segment.start.latitude, segment.end.latitude) - latMargin) * GRID_CELLS_PER_DEGREE).toInt()
                val north = floor((max(segment.start.latitude, segment.end.latitude) + latMargin) * GRID_CELLS_PER_DEGREE).toInt()
                val west = floor((min(segment.start.longitude, segment.end.longitude) - lonMargin) * GRID_CELLS_PER_DEGREE).toInt()
                val east = floor((max(segment.start.longitude, segment.end.longitude) + lonMargin) * GRID_CELLS_PER_DEGREE).toInt()
                remainingReferences -= (north - south + 1L) * (east - west + 1L)
                check(remainingReferences >= 0L) { "Road matching index budget exceeded" }
                for (lat in south..north) for (lon in west..east) {
                    cells.getOrPut(key(lat, lon)) { mutableListOf() } += segment
                }
            }
        }

        fun nearest(point: Coordinates, routeDirection: Vector, tags: Map<Long, Map<String, String>>): Candidate? {
            val latCell = floor(point.latitude * GRID_CELLS_PER_DEGREE).toInt()
            val lonCell = floor(point.longitude * GRID_CELLS_PER_DEGREE).toInt()
            val candidates = cells[key(latCell, lonCell)].orEmpty()
            var best: Candidate? = null
            for (segment in candidates) {
                val roadTags = tags[segment.wayId] ?: continue
                if (restrictedAccess(roadTags)) continue
                val osmDirection = vector(segment.start, segment.end)
                val headingFit = dot(routeDirection, osmDirection) / (magnitude(routeDirection) * magnitude(osmDirection)).coerceAtLeast(1e-9)
                if (kotlin.math.abs(headingFit) < HEADING_COSINE_MIN) continue
                val distance = project(point, segment.start, segment.end).distanceMetres
                if (distance > MATCH_RADIUS_METRES) continue
                val candidate = Candidate(segment, distance, headingFit >= 0.0, kotlin.math.abs(headingFit))
                val previous = best
                if (previous == null || candidate.distance < previous.distance - 0.25 ||
                    (kotlin.math.abs(candidate.distance - previous.distance) <= 0.25 && candidate.headingFit > previous.headingFit)) {
                    best = candidate
                }
            }
            return best
        }

        private fun restrictedAccess(tags: Map<String, String>): Boolean =
            listOf("motorcar", "motor_vehicle", "vehicle", "access").any { key ->
                tags[key]?.trim()?.lowercase() in setOf("no", "private", "agricultural", "forestry")
            }
    }

    private data class Vector(val east: Double, val north: Double)
    private data class Projection(val fraction: Double, val distanceMetres: Double)

    private fun key(lat: Int, lon: Int): Long = (lat.toLong() shl 32) xor (lon.toLong() and 0xffffffffL)

    private fun vector(start: Coordinates, end: Coordinates): Vector {
        val meanLat = Math.toRadians((start.latitude + end.latitude) / 2.0)
        return Vector(
            (end.longitude - start.longitude) * METRES_PER_DEGREE * cos(meanLat),
            (end.latitude - start.latitude) * METRES_PER_DEGREE,
        )
    }

    private fun magnitude(value: Vector) = sqrt(value.east * value.east + value.north * value.north)

    private fun dot(a: Vector, b: Vector) = a.east * b.east + a.north * b.north

    private fun interpolate(start: Coordinates, end: Coordinates, fraction: Double) = Coordinates(
        start.latitude + (end.latitude - start.latitude) * fraction,
        start.longitude + (end.longitude - start.longitude) * fraction,
    )

    private fun project(point: Coordinates, start: Coordinates, end: Coordinates): Projection {
        val meanLat = Math.toRadians(point.latitude)
        val startX = (start.longitude - point.longitude) * METRES_PER_DEGREE * cos(meanLat)
        val startY = (start.latitude - point.latitude) * METRES_PER_DEGREE
        val endX = (end.longitude - point.longitude) * METRES_PER_DEGREE * cos(meanLat)
        val endY = (end.latitude - point.latitude) * METRES_PER_DEGREE
        val dx = endX - startX
        val dy = endY - startY
        val lengthSquared = dx * dx + dy * dy
        val fraction = if (lengthSquared <= 1e-9) 0.0 else (-(startX * dx + startY * dy) / lengthSquared).coerceIn(0.0, 1.0)
        val east = startX + fraction * dx
        val north = startY + fraction * dy
        return Projection(fraction, sqrt(east * east + north * north))
    }

    private fun cumulativeDistances(points: List<Coordinates>): DoubleArray {
        val cumulative = DoubleArray(points.size)
        for (index in 1 until points.size) cumulative[index] = cumulative[index - 1] + distanceMetres(points[index - 1], points[index])
        return cumulative
    }

    private fun distanceMetres(a: Coordinates, b: Coordinates): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = kotlin.math.sin(dLat / 2).let { it * it } +
            kotlin.math.cos(lat1) * kotlin.math.cos(lat2) * kotlin.math.sin(dLon / 2).let { it * it }
        return 2.0 * 6_371_000.0 * kotlin.math.asin(sqrt(h.coerceIn(0.0, 1.0)))
    }
}
