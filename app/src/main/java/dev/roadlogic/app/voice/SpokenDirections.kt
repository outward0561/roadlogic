package dev.roadlogic.app.voice

import dev.roadlogic.app.DistanceUnits
import dev.roadlogic.app.LocationFix
import dev.roadlogic.app.lanes.GpsSpeedEstimator
import dev.roadlogic.app.navigation.NavigationProgress
import java.util.Locale
import kotlin.math.roundToInt

data class VoiceId(val engine: String, val name: String)

data class InstalledVoice(val id: VoiceId, val locale: Locale)

data class VoiceCatalogue(
    val loading: Boolean = true,
    val voices: List<InstalledVoice> = emptyList(),
    val systemVoice: VoiceId? = null,
) {
    fun resolve(selection: VoiceId?): InstalledVoice? {
        val default = voices.firstOrNull { it.id == systemVoice }
        return voices.firstOrNull { it.id == selection }
            ?: default?.takeIf { it.locale == Locale.UK }
            ?: voices.firstOrNull { it.locale == Locale.UK }
            ?: default
            ?: voices.firstOrNull()
    }
}

enum class SpokenStage { PREPARATION, FINAL }

data class SpokenPrompt(val stage: SpokenStage, val text: String)

fun isUsableGuidanceFix(progress: NavigationProgress, fix: LocationFix, nowMillis: Long): Boolean {
    val fixTime = fix.elapsedRealtimeMillis ?: return false
    return nowMillis - fixTime in 0..6_000 &&
        fix.accuracyMetres.isFinite() && fix.accuracyMetres in 0f..50f &&
        progress.distanceFromRouteMetres <= maxOf(25.0, fix.accuracyMetres.toDouble()) &&
        !progress.offRoute && !progress.positionUncertain
}

/** Offers each spoken stage once. This state belongs to one GPS route, independent of the UI. */
class SpokenDirections {
    private val speedEstimator = GpsSpeedEstimator()
    private var lastFixTime: Long? = null
    private var maneuverKey: String? = null
    private var lastStage: SpokenStage? = null
    private var lastPromptTime: Long? = null

    fun reset() {
        speedEstimator.reset()
        lastFixTime = null
        maneuverKey = null
        lastStage = null
        lastPromptTime = null
    }

    fun update(
        progress: NavigationProgress,
        fix: LocationFix,
        units: DistanceUnits,
        nowMillis: Long,
        laneAdviceEnabled: Boolean = true,
    ): SpokenPrompt? {
        if (!isUsableGuidanceFix(progress, fix, nowMillis) || progress.completed) return null
        val fixTime = fix.elapsedRealtimeMillis ?: return null
        if (lastFixTime?.let { fixTime - it > 6_000 } == true) speedEstimator.reset()
        lastFixTime = fixTime
        val speed = speedEstimator.update(
            fix.speedMetresPerSecond, fix.accuracyMetres, fixTime, fix.speedAccuracyMetresPerSecond,
        ).metresPerSecond
        val maneuver = progress.nextManeuver ?: return null
        val key = progress.maneuverKey ?: return null
        val distance = progress.distanceToManeuverMetres?.takeIf { it.isFinite() && it >= 0 } ?: return null
        if (key != maneuverKey) {
            maneuverKey = key
            lastStage = null
        }
        if (maneuver.type in 4..6) return null // Arrival is announced after the tracker confirms it.

        val stage = when {
            distance <= (speed * 4).coerceIn(20.0, 140.0) -> SpokenStage.FINAL
            maneuver.type in 1..3 -> return null
            distance <= (speed * 20).coerceIn(80.0, 850.0) -> SpokenStage.PREPARATION
            else -> return null
        }
        if (lastStage?.let { it >= stage } == true) return null
        if (stage == SpokenStage.PREPARATION && lastPromptTime?.let { nowMillis - it < 3_500 } == true) return null

        val instruction = when (stage) {
            SpokenStage.PREPARATION -> maneuver.spokenInstruction
            SpokenStage.FINAL -> maneuver.succinctSpokenInstruction ?: maneuver.spokenInstruction
        } ?: maneuver.instruction
        if (instruction.isBlank()) return null
        val text = if (stage == SpokenStage.PREPARATION && !instruction.startsWith("In ", ignoreCase = true)) {
            "In ${spokenDistance(distance, units)}, $instruction"
        } else instruction
        lastStage = stage
        lastPromptTime = nowMillis
        val advice = if (stage == SpokenStage.PREPARATION && laneAdviceEnabled) maneuver.laneGuidance?.laneAdvice() else null
        return SpokenPrompt(stage, if (advice == null) text else "${text.trimEnd('.')}. $advice")
    }
}

private fun spokenDistance(metres: Double, units: DistanceUnits): String {
    if (units == DistanceUnits.IMPERIAL) {
        val miles = metres / 1_609.344
        if (miles >= 0.2) return "${String.format(Locale.UK, "%.1f", miles)} miles"
        val yards = ((metres / 0.9144 / 10).roundToInt() * 10).coerceAtLeast(10)
        return "$yards yards"
    }
    return "${(metres / 10).roundToInt().coerceAtLeast(1) * 10} metres"
}
