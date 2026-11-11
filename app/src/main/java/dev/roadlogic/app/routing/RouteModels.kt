package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates

data class RouteManeuver(
    val type: Int,
    val instruction: String,
    val beginShapeIndex: Int,
    val distanceMetres: Double,
    val roundaboutExitNumber: Int?,
) {
    val isRoundabout: Boolean get() = type == 26
}

data class RoutePlan(
    val id: String,
    val points: List<Coordinates>,
    val maneuvers: List<RouteManeuver>,
    val distanceMetres: Double,
    val durationSeconds: Double,
    val source: String = "Valhalla",
)

data class RouteBundle(val routes: List<RoutePlan>) {
    init { require(routes.isNotEmpty()) }
}

interface RoutingEngine {
    suspend fun calculate(origin: Coordinates, destination: Coordinates, alternatives: Int = 2): RouteBundle
}
