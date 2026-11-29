package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Scores real router candidates while keeping estimated journey time separate from preferences. */
object RouteScorer {
    private const val DUPLICATE_OVERLAP = 0.88
    private const val GEOMETRY_MATCH_METRES = 40.0
    private const val SECONDS_PER_KILOMETRE_FOR_DISTANCE_PENALTIES = 72.0

    fun rank(candidates: List<RoutePlan>, preferences: RoutingPreferences): List<RoutePlan> {
        require(candidates.isNotEmpty()) { "No route candidates" }
        val diverse = removeNearDuplicates(candidates)
        val closureFree = diverse.filterNot { it.hasConfirmedClosure }
        val closureFreeAvailable = closureFree.isNotEmpty()
        val closureCandidates = closureFree.ifEmpty { diverse }
        val preferred = closureCandidates.filter { route ->
            (!preferences.avoidTolls || !route.hasToll) &&
                (!preferences.avoidFerries || !route.hasFerry)
        }.ifEmpty { closureCandidates }
        val fastestSeconds = closureCandidates.minOf { it.realisticDurationSeconds.coerceAtLeast(0.0) }
        val withinAllowance = when (preferences.mode) {
            RoutingMode.BALANCED, RoutingMode.MAIN_ROADS_PREFERRED -> {
                val allowanceSeconds = min(
                    preferences.maximumExtraMinutes.coerceAtLeast(0.0) * 60.0,
                    fastestSeconds * preferences.maximumExtraFraction.coerceAtLeast(0.0),
                )
                preferred.filter { it.realisticDurationSeconds <= fastestSeconds + allowanceSeconds }
                    .ifEmpty { preferred }
            }
            else -> preferred
        }

        return withinAllowance.map { score(it, preferences, closureFreeAvailable) }
            .sortedWith(compareBy<RoutePlan> { it.cost?.selectionScore ?: Double.POSITIVE_INFINITY }
                .thenBy { it.realisticDurationSeconds })
    }

    private fun score(route: RoutePlan, preferences: RoutingPreferences, closureFreeAvailable: Boolean): RoutePlan {
        val time = route.realisticDurationSeconds.coerceAtLeast(0.0)
        val manoeuvres = route.maneuvers.filterNot { it.type == 1 || it.type == 4 }
        val complexManoeuvres = manoeuvres.count { it.type in setOf(11, 12, 13, 14, 26) }
        val avoidPenalty = (if (preferences.avoidTolls && route.hasToll) 1_800.0 else 0.0) +
            (if (preferences.avoidFerries && route.hasFerry) 3_600.0 else 0.0)
        val unavoidableClosurePenalty = if (!closureFreeAvailable && route.hasConfirmedClosure) 900.0 else 0.0

        var roadPenaltySeconds = avoidPenalty + unavoidableClosurePenalty
        var manoeuvrePenaltySeconds = 0.0
        var selectionScore: Double
        var selectionMetric = "seconds"
        val reason: String
        when (preferences.mode) {
            RoutingMode.FASTEST -> {
                selectionScore = time + roadPenaltySeconds
                reason = "Lowest predicted travel time among the available routes"
            }
            RoutingMode.SHORTEST -> {
                // The base objective is distance. Convert explicit avoid-road penalties to a
                // distance equivalent so a requested toll/ferry avoidance still has an effect.
                selectionMetric = "metres"
                val avoidPenaltyMetres = roadPenaltySeconds / SECONDS_PER_KILOMETRE_FOR_DISTANCE_PENALTIES * 1_000.0
                selectionScore = route.distanceMetres.coerceAtLeast(0.0) + avoidPenaltyMetres
                reason = "Shortest available distance${if (avoidPenalty == 0.0) "" else "; avoid preference applied"}"
            }
            RoutingMode.BALANCED -> {
                val profilePenalty = if (route.profile == RouteProfile.BALANCED) 0.0 else 45.0
                roadPenaltySeconds += profilePenalty
                manoeuvrePenaltySeconds = manoeuvres.size * 12.0 + complexManoeuvres * 24.0
                selectionScore = time + roadPenaltySeconds + manoeuvrePenaltySeconds
                reason = "Balances predicted time with ${manoeuvres.size} junction manoeuvres"
            }
            RoutingMode.MAIN_ROADS_PREFERRED -> {
                // Valhalla's summary only exposes a route-level highway flag, so this is a
                // conservative proxy; it cannot distinguish every UK road class yet.
                val majorRoadPenalty = if (route.hasHighway || route.profile == RouteProfile.MAIN_ROADS) 0.0 else 180.0
                val profilePenalty = if (route.profile == RouteProfile.MAIN_ROADS) 0.0 else 60.0
                roadPenaltySeconds += majorRoadPenalty + profilePenalty
                manoeuvrePenaltySeconds = manoeuvres.size * 8.0 + complexManoeuvres * 18.0
                selectionScore = time + roadPenaltySeconds + manoeuvrePenaltySeconds
                reason = if (majorRoadPenalty == 0.0) {
                    "Favors a major-road candidate within the time allowance"
                } else {
                    "No major-road candidate was identified; favors a straightforward route"
                }
            }
            RoutingMode.CUSTOM -> {
                if (!route.hasHighway && route.profile != RouteProfile.CUSTOM) {
                    roadPenaltySeconds += preferences.customMinorRoadPenaltySeconds.coerceAtLeast(0.0)
                }
                manoeuvrePenaltySeconds = manoeuvres.size * preferences.customManeuverPenaltySeconds.coerceAtLeast(0.0)
                selectionScore = time + roadPenaltySeconds + manoeuvrePenaltySeconds
                reason = "Applies custom road and junction preferences"
            }
        }
        val completeReason = if (unavoidableClosurePenalty > 0.0) {
            "$reason; no closure-free candidate was returned, so this reported closure remains flagged"
        } else reason
        return route.copy(
            selectionReason = completeReason,
            cost = RouteCost(
                predictedTimeSeconds = time,
                roadPreferencePenaltySeconds = roadPenaltySeconds,
                maneuverPenaltySeconds = manoeuvrePenaltySeconds,
                reliabilityPenaltySeconds = 0.0,
                selectionScore = selectionScore,
                selectionMetric = selectionMetric,
                reason = completeReason,
            ),
        )
    }

    private fun removeNearDuplicates(candidates: List<RoutePlan>): List<RoutePlan> {
        val unique = mutableListOf<RoutePlan>()
        for (candidate in candidates) {
            if (unique.none { overlap(candidate.points, it.points) >= DUPLICATE_OVERLAP }) unique += candidate
        }
        return unique
    }

    private fun overlap(first: List<Coordinates>, second: List<Coordinates>): Double {
        if (first.isEmpty() || second.isEmpty()) return 0.0
        val firstSamples = sample(first)
        val secondSamples = sample(second)
        val firstCovered = firstSamples.count { point -> secondSamples.any { distanceMetres(point, it) <= GEOMETRY_MATCH_METRES } }.toDouble() / firstSamples.size
        val secondCovered = secondSamples.count { point -> firstSamples.any { distanceMetres(point, it) <= GEOMETRY_MATCH_METRES } }.toDouble() / secondSamples.size
        return min(firstCovered, secondCovered)
    }

    private fun sample(points: List<Coordinates>): List<Coordinates> = if (points.size <= 24) points else
        (0..23).map { index -> points[index * points.lastIndex / 23] }

    private fun distanceMetres(a: Coordinates, b: Coordinates): Double {
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(lat1) * cos(lat2) * sin(dLon / 2).pow(2)
        return 2.0 * 6_371_000.0 * kotlin.math.asin(sqrt(min(1.0, h)))
    }
}

object ReroutePolicy {
    fun isUseful(currentDurationSeconds: Double, alternativeDurationSeconds: Double, minimumSavingMinutes: Double): Boolean {
        if (!currentDurationSeconds.isFinite() || !alternativeDurationSeconds.isFinite()) return false
        val saving = currentDurationSeconds - alternativeDurationSeconds
        return saving >= minimumSavingMinutes.coerceAtLeast(0.0) * 60.0
    }
}
