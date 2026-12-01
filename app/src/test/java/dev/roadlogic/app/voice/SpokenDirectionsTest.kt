package dev.roadlogic.app.voice

import dev.roadlogic.app.Coordinates
import dev.roadlogic.app.DistanceUnits
import dev.roadlogic.app.LocationFix
import dev.roadlogic.app.navigation.NavigationProgress
import dev.roadlogic.app.routing.RouteManeuver
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenDirectionsTest {
    private val turn = RouteManeuver(
        type = 15, instruction = "Turn left onto Church Road.", beginShapeIndex = 20,
        distanceMetres = 0.0, roundaboutExitNumber = null,
        spokenInstruction = "Turn left onto Church Road.", succinctSpokenInstruction = "Turn left.",
    )

    @Test
    fun preparationDistanceGrowsWithGpsSpeed() {
        for (mph in listOf(10, 30, 50, 70)) {
            val directions = SpokenDirections()
            val speed = mph * 0.44704f
            val preparationDistance = speed * 20
            assertNull(directions.update(progress(preparationDistance + 5.0), fix(speed), DistanceUnits.IMPERIAL, 1_000))
            val prompt = directions.update(progress(preparationDistance - 5.0), fix(speed), DistanceUnits.IMPERIAL, 1_000)
            assertEquals("At $mph mph", SpokenStage.PREPARATION, prompt?.stage)
            assertTrue(prompt!!.text.startsWith("In "))
        }
    }

    @Test
    fun eachStageIsAnnouncedOnceAndFinalUsesShortText() {
        val directions = SpokenDirections()
        assertEquals(
            "In 150 metres, Turn left onto Church Road.",
            directions.update(progress(150.0), fix(12f), DistanceUnits.METRIC, 1_000)?.text,
        )
        assertNull(directions.update(progress(130.0), fix(12f, at = 2_000), DistanceUnits.METRIC, 2_000))
        val final = directions.update(progress(30.0), fix(12f, at = 3_000), DistanceUnits.METRIC, 3_000)
        assertEquals(SpokenPrompt(SpokenStage.FINAL, "Turn left."), final)
        assertNull(directions.update(progress(70.0), fix(12f, at = 4_000), DistanceUnits.METRIC, 4_000))
        assertNull(directions.update(progress(10.0), fix(0f, at = 5_000), DistanceUnits.METRIC, 5_000))
    }

    @Test
    fun rejectsStaleOrInaccurateFixesAndDoesNotSpeakOnOldRoute() {
        val directions = SpokenDirections()
        val near = progress(12.0)
        assertNull(directions.update(near, fix(15f, accuracy = 85f), DistanceUnits.IMPERIAL, 1_000))
        assertNull(directions.update(near, fix(15f), DistanceUnits.IMPERIAL, 8_000))
        assertNull(directions.update(near.copy(offRoute = true), fix(15f), DistanceUnits.IMPERIAL, 1_000))
        assertNull(directions.update(near.copy(distanceFromRouteMetres = 45.0), fix(15f), DistanceUnits.IMPERIAL, 1_000))
        assertEquals(SpokenStage.FINAL, directions.update(near, fix(15f), DistanceUnits.IMPERIAL, 1_000)?.stage)
        directions.reset()
        assertEquals(SpokenStage.FINAL, directions.update(near, fix(15f), DistanceUnits.IMPERIAL, 1_000)?.stage)
    }

    @Test
    fun finalCanInterruptPreparationForCloselySpacedJunctions() {
        val directions = SpokenDirections()
        assertNotNull(directions.update(progress(150.0), fix(12f), DistanceUnits.IMPERIAL, 1_000))
        val second = progress(90.0).copy(maneuverKey = "second")
        assertNull(directions.update(second, fix(12f, at = 2_000), DistanceUnits.IMPERIAL, 2_000))
        assertEquals(
            SpokenStage.FINAL,
            directions.update(second.copy(distanceToManeuverMetres = 10.0), fix(12f, at = 3_000), DistanceUnits.IMPERIAL, 3_000)?.stage,
        )
    }

    @Test
    fun arrivalIsLeftToTheGpsSessionAndMissingSpeechUsesVisualText() {
        val directions = SpokenDirections()
        assertNull(directions.update(progress(0.0).copy(completed = true), fix(0f), DistanceUnits.METRIC, 1_000))
        val roundabout = turn.copy(
            type = 26, instruction = "At the roundabout take the third exit.",
            roundaboutExitNumber = 3, spokenInstruction = null, succinctSpokenInstruction = null,
        )
        val prompt = directions.update(progress(12.0).copy(nextManeuver = roundabout), fix(12f), DistanceUnits.METRIC, 1_000)
        assertEquals(roundabout.instruction, prompt?.text)
    }

    @Test
    fun voiceSelectionUsesStoredVoiceThenTheBestInstalledDefault() {
        val british = InstalledVoice(VoiceId("local.engine", "en-gb"), Locale.UK)
        val american = InstalledVoice(VoiceId("local.engine", "en-us"), Locale.US)
        val catalogue = VoiceCatalogue(loading = false, voices = listOf(american, british), systemVoice = american.id)
        assertEquals(american, catalogue.resolve(american.id))
        assertEquals(british, catalogue.resolve(null))
        assertEquals(british, catalogue.resolve(VoiceId("previous.engine", "en-us")))
        assertEquals(american, catalogue.copy(voices = listOf(american)).resolve(british.id))
        assertNull(VoiceCatalogue(loading = false).resolve(american.id))
    }

    private fun fix(speed: Float, at: Long = 1_000, accuracy: Float = 5f) =
        LocationFix(Coordinates(52.0, -1.0), accuracy, speed, null, elapsedRealtimeMillis = at)

    private fun progress(distance: Double) = NavigationProgress(
        distanceRemainingMetres = 2_000.0,
        durationRemainingSeconds = 120.0,
        estimatedArrivalMillis = 0,
        nextManeuver = turn,
        distanceToManeuverMetres = distance,
        followingJunctionDistanceMetres = null,
        maneuverKey = "first",
        offRoute = false,
        completed = false,
        distanceFromRouteMetres = 2.0,
    )
}
