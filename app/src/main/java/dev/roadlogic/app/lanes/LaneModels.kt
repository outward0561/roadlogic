package dev.roadlogic.app.lanes

enum class LaneConfidence { HIGH, MEDIUM, LOW }

enum class LaneDirection(val symbol: String, val spokenLabel: String) {
    SHARP_LEFT("↶", "sharp left"), LEFT("←", "left"), SLIGHT_LEFT("↖", "slight left"),
    STRAIGHT("↑", "straight ahead"), SLIGHT_RIGHT("↗", "slight right"), RIGHT("→", "right"),
    SHARP_RIGHT("↷", "sharp right"), U_TURN("↩", "U-turn"),
    MERGE_LEFT("⇤", "merge left"), MERGE_RIGHT("⇥", "merge right"), UNKNOWN("·", "direction unknown");

    companion object {
        fun parse(value: String): LaneDirection = when (value.trim().lowercase().replace('-', '_').replace(' ', '_')) {
            "sharp_left" -> SHARP_LEFT
            "left" -> LEFT
            "slight_left", "keep_left" -> SLIGHT_LEFT
            "straight", "through", "continue" -> STRAIGHT
            "slight_right", "keep_right" -> SLIGHT_RIGHT
            "right" -> RIGHT
            "sharp_right" -> SHARP_RIGHT
            "uturn", "u_turn", "uturn_left", "uturn_right" -> U_TURN
            "merge_left", "merge_to_left" -> MERGE_LEFT
            "merge_right", "merge_to_right" -> MERGE_RIGHT
            else -> UNKNOWN
        }
    }
}

data class LaneRecommendation(
    val directions: List<LaneDirection>,
    val valid: Boolean?,
    val active: Boolean?,
    val destination: String?,
)

data class ManeuverLaneGuidance(
    val lanes: List<LaneRecommendation>,
    val confidence: LaneConfidence,
    val source: String = "Valhalla route data",
) {
    val recommendedLaneIndices: Set<Int>
        get() = lanes.indices.filterTo(mutableSetOf()) { lanes[it].active == true && lanes[it].valid == true }
}
