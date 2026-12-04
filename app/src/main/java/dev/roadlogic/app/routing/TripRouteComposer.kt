package dev.roadlogic.app.routing

import dev.roadlogic.app.lanes.RouteLaneDecision

/** Builds bounded whole-trip candidates from independently routed legs. */
object TripRouteComposer {
    private const val MAX_CANDIDATES = 24
    private const val MAX_OPTIONS_PER_LEG = 4

    fun compose(optionsByLeg: List<List<RoutePlan>>): List<RoutePlan> {
        require(optionsByLeg.isNotEmpty() && optionsByLeg.all { it.isNotEmpty() })
        val options = optionsByLeg.map { routes ->
            routes.distinctBy { it.points }.sortedBy { it.estimatedDurationSeconds }.take(MAX_OPTIONS_PER_LEG)
        }
        var combinations = listOf(emptyList<Int>())
        options.forEach { legOptions ->
            combinations = combinations.flatMap { prefix ->
                legOptions.indices.map { optionIndex -> prefix + optionIndex }
            }.sortedBy { indices -> indices.indices.sumOf { options[it][indices[it]].estimatedDurationSeconds } }
                .take(MAX_CANDIDATES)
        }
        return combinations.mapNotNull { indices ->
            combine(indices.indices.map { options[it][indices[it]] })
        }.distinctBy { it.points }
    }

    private fun combine(selected: List<RoutePlan>): RoutePlan? {
        val points = mutableListOf<dev.roadlogic.app.Coordinates>()
        val maneuvers = mutableListOf<RouteManeuver>()
        val legs = mutableListOf<RouteLeg>()
        val laneDecisions = mutableListOf<RouteLaneDecision>()
        var distanceOffset = 0.0
        selected.forEachIndexed { index, route ->
            if (route.points.size < 2) return null
            val sharedBoundary = points.lastOrNull() == route.points.first()
            val shapeOffset = if (sharedBoundary) points.lastIndex else points.size
            val startShapeIndex = if (sharedBoundary) points.lastIndex else points.size
            if (sharedBoundary) points.addAll(route.points.drop(1)) else points.addAll(route.points)
            val localLegs = route.legs.ifEmpty {
                listOf(RouteLeg(0, 0, route.points.lastIndex, route.distanceMetres, route.durationSeconds, route.points.last()))
            }
            localLegs.forEach { leg ->
                legs += leg.copy(
                    index = legs.size,
                    startShapeIndex = leg.startShapeIndex + shapeOffset,
                    endShapeIndex = leg.endShapeIndex + shapeOffset,
                )
            }
            maneuvers += route.maneuvers.map { maneuver ->
                maneuver.copy(
                    beginShapeIndex = maneuver.beginShapeIndex + shapeOffset,
                    endShapeIndex = maneuver.endShapeIndex + shapeOffset,
                )
            }
            laneDecisions += route.laneDecisions.map { it.copy(distanceAlongMetres = it.distanceAlongMetres + distanceOffset) }
            distanceOffset += route.points.zipWithNext().sumOf { (start, end) ->
                val latitude = Math.toRadians((start.latitude + end.latitude) / 2.0)
                val north = (end.latitude - start.latitude) * 111_195.0
                val east = (end.longitude - start.longitude) * 111_195.0 * kotlin.math.cos(latitude)
                kotlin.math.hypot(north, east)
            }
        }
        if (points.size < 2) return null
        return RoutePlan(
            id = "trip-${selected.joinToString("-") { it.id }.hashCode()}",
            points = points,
            maneuvers = maneuvers,
            distanceMetres = selected.sumOf { it.distanceMetres },
            durationSeconds = selected.sumOf { it.durationSeconds },
            profile = selected.first().profile,
            hasHighway = selected.any { it.hasHighway },
            hasToll = selected.any { it.hasToll },
            hasFerry = selected.any { it.hasFerry },
            hasConfirmedClosure = selected.any { it.hasConfirmedClosure },
            routerCost = selected.mapNotNull { it.routerCost }.takeIf { it.size == selected.size }?.sum(),
            usesStockValhallaSpeeds = selected.any { it.usesStockValhallaSpeeds },
            legs = legs,
            laneDecisions = laneDecisions,
        )
    }
}
