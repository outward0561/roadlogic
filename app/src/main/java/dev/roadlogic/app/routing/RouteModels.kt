package dev.roadlogic.app.routing

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.junctions.RouteSignalDelay
import dev.roadlogic.app.junctions.CrossTrafficRouteAnalysis
import dev.roadlogic.app.lanes.ManeuverLaneGuidance
import dev.roadlogic.app.lanes.RouteLaneDecision
import dev.roadlogic.app.speed.RoadSpeedEstimate
import java.util.UUID

data class RouteManeuver(
    val type: Int,
    val instruction: String,
    val beginShapeIndex: Int,
    val distanceMetres: Double,
    val roundaboutExitNumber: Int?,
    val laneGuidance: ManeuverLaneGuidance? = null,
    val streetNames: List<String> = emptyList(),
    val endShapeIndex: Int = beginShapeIndex,
    val durationSeconds: Double? = null,
    val spokenInstruction: String? = null,
    val succinctSpokenInstruction: String? = null,
) {
    val isRoundabout: Boolean get() = type == 26
}

data class RouteLeg(
    val index: Int,
    val startShapeIndex: Int,
    val endShapeIndex: Int,
    val distanceMetres: Double,
    val durationSeconds: Double,
    val destination: Coordinates,
)

data class JourneyStop(
    val id: String,
    val label: String,
    val coordinates: Coordinates,
) {
    companion object {
        fun create(label: String, coordinates: Coordinates) = JourneyStop(UUID.randomUUID().toString(), label, coordinates)
    }
}

enum class RoutingMode { FASTEST, BALANCED, MAIN_ROADS_PREFERRED, SHORTEST, CUSTOM }

enum class RouteProfile { FASTEST, BALANCED, MAIN_ROADS, SHORTEST, CUSTOM }

data class RoutingPreferences(
    val mode: RoutingMode = RoutingMode.BALANCED,
    val avoidTolls: Boolean = false,
    val avoidFerries: Boolean = false,
    val discourageLivingStreets: Boolean = true,
    val maximumExtraMinutes: Double = 5.0,
    val maximumExtraFraction: Double = 0.10,
    val rerouteSavingMinutes: Double = 4.0,
    val customManeuverPenaltySeconds: Double = 18.0,
    val customMinorRoadPenaltySeconds: Double = 90.0,
)

data class RouteCost(
    val predictedTimeSeconds: Double,
    val roadPreferencePenaltySeconds: Double,
    val maneuverPenaltySeconds: Double,
    val reliabilityPenaltySeconds: Double,
    val selectionScore: Double,
    val selectionMetric: String,
    val reason: String,
)

data class RoutePlan(
    val id: String,
    val points: List<Coordinates>,
    val maneuvers: List<RouteManeuver>,
    val distanceMetres: Double,
    val durationSeconds: Double,
    val source: String = "Valhalla",
    val profile: RouteProfile = RouteProfile.FASTEST,
    val hasHighway: Boolean = false,
    val hasToll: Boolean = false,
    val hasFerry: Boolean = false,
    val hasConfirmedClosure: Boolean = false,
    val routerCost: Double? = null,
    val selectionReason: String = "",
    val cost: RouteCost? = null,
    val usesStockValhallaSpeeds: Boolean = false,
    val signalDelay: RouteSignalDelay? = null,
    val crossTraffic: CrossTrafficRouteAnalysis? = null,
    val roadSpeedEstimate: RoadSpeedEstimate? = null,
    val legs: List<RouteLeg> = emptyList(),
    val laneDecisions: List<RouteLaneDecision> = emptyList(),
) {
    val drivingDurationSeconds get() = roadSpeedEstimate?.durationSeconds ?: durationSeconds
    val estimatedDurationSeconds get() = drivingDurationSeconds +
        (signalDelay?.additionalSeconds ?: 0.0) +
        (if (usesStockValhallaSpeeds) crossTraffic?.additionalSeconds ?: 0.0 else 0.0)
    /** Adds modeled junction waits for route comparison and the configured detour cap. */
    val realisticDurationSeconds get() = drivingDurationSeconds +
        (signalDelay?.additionalSeconds ?: 0.0) + (crossTraffic?.additionalSeconds ?: 0.0)
}

data class RouteBundle(val routes: List<RoutePlan>) {
    init { require(routes.isNotEmpty()) }
}

interface RoutingEngine {
    suspend fun calculate(
        origin: Coordinates,
        destination: Coordinates,
        alternatives: Int = 2,
        preferences: RoutingPreferences = RoutingPreferences(),
    ): RouteBundle
}
