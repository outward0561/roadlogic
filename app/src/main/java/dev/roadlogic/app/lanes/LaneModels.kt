package dev.roadlogic.app.lanes

enum class LaneConfidence { HIGH, MEDIUM, LOW }

enum class LaneDirection(val symbol: String, val spokenLabel: String) {
    SHARP_LEFT("↶", "sharp left"), LEFT("←", "left"), SLIGHT_LEFT("↖", "slight left"),
    STRAIGHT("↑", "straight ahead"), SLIGHT_RIGHT("↗", "slight right"), RIGHT("→", "right"),
    SHARP_RIGHT("↷", "sharp right"), U_TURN("↩", "U-turn"),
    MERGE_LEFT("⇤", "merge left"), MERGE_RIGHT("⇥", "merge right"), UNKNOWN("·", "direction unknown");

    companion object {
        // Valhalla's native directions are a mask defined in baldr/turnlanes.h.
        private val nativeDirections = listOf(
            SHARP_LEFT to 4, LEFT to 8, SLIGHT_LEFT to 16, STRAIGHT to 2,
            SLIGHT_RIGHT to 32, RIGHT to 64, SHARP_RIGHT to 128, U_TURN to 256,
            MERGE_LEFT to 512, MERGE_RIGHT to 1024,
        )

        fun fromValhallaMask(mask: Int): List<LaneDirection> =
            nativeDirections.mapNotNull { (direction, bit) -> direction.takeIf { mask >= 0 && (mask and bit) != 0 } }

        fun parse(value: String): LaneDirection = when (value.trim().lowercase().replace('-', '_').replace(' ', '_')) {
            "sharp_left" -> SHARP_LEFT
            "left" -> LEFT
            "slight_left", "keep_left" -> SLIGHT_LEFT
            "straight", "through", "continue" -> STRAIGHT
            "slight_right", "keep_right" -> SLIGHT_RIGHT
            "right" -> RIGHT
            "sharp_right" -> SHARP_RIGHT
            "reverse", "uturn", "u_turn", "uturn_left", "uturn_right" -> U_TURN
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

    fun laneAdvice(): String? {
        if (confidence != LaneConfidence.HIGH) return null
        val recommended = recommendedLaneIndices.sorted()
        if (recommended.isEmpty() || recommended.size == lanes.size) return null
        return when (recommended) {
            listOf(0) -> "Use the left lane."
            listOf(lanes.lastIndex) -> "Use the right lane."
            else -> if (recommended.size == 1) "Use lane ${recommended.single() + 1} from the left."
            else "Use lanes ${recommended.joinToString(" or ") { (it + 1).toString() }} from the left."
        }
    }
}

data class RouteLaneDecision(
    val distanceAlongMetres: Double,
    val guidance: ManeuverLaneGuidance,
)
