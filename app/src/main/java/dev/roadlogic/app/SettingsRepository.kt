package dev.roadlogic.app

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.roadlogic.app.routing.RoutingMode
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.lanes.LaneGuidancePreferences
import dev.roadlogic.app.voice.VoiceId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsStore by preferencesDataStore(name = "settings")

enum class MapTheme { DARK, LIGHT, SYSTEM }
enum class DistanceUnits { IMPERIAL, METRIC }

data class AppSettings(
    val theme: MapTheme = MapTheme.DARK,
    val units: DistanceUnits = DistanceUnits.IMPERIAL,
    val spokenInstructions: Boolean = true,
    val voice: VoiceId? = null,
    val trafficEnabled: Boolean = false,
    val showRoadZones: Boolean = true,
    val routingServerUrl: String = "https://valhalla1.openstreetmap.de",
    val photonServerUrl: String = "https://photon.komoot.io",
    val routingPreferences: RoutingPreferences = RoutingPreferences(),
    val laneGuidancePreferences: LaneGuidancePreferences = LaneGuidancePreferences(),
)

class SettingsRepository(private val context: Context) {
    private val themeKey = stringPreferencesKey("theme")
    private val unitsKey = stringPreferencesKey("units")
    private val spokenKey = booleanPreferencesKey("spoken_instructions")
    private val voiceEngineKey = stringPreferencesKey("voice_engine")
    private val voiceNameKey = stringPreferencesKey("voice_name")
    private val trafficEnabledKey = booleanPreferencesKey("traffic_enabled")
    private val showRoadZonesKey = booleanPreferencesKey("show_road_zones")
    private val routingServerKey = stringPreferencesKey("routing_server_url")
    private val photonServerKey = stringPreferencesKey("photon_server_url")
    private val routingModeKey = stringPreferencesKey("routing_mode")
    private val avoidTollsKey = booleanPreferencesKey("avoid_tolls")
    private val avoidFerriesKey = booleanPreferencesKey("avoid_ferries")
    private val discourageLivingStreetsKey = booleanPreferencesKey("discourage_living_streets")
    private val maximumExtraMinutesKey = floatPreferencesKey("maximum_extra_minutes")
    private val maximumExtraFractionKey = floatPreferencesKey("maximum_extra_fraction")
    private val rerouteSavingMinutesKey = floatPreferencesKey("reroute_saving_minutes")
    private val customManeuverPenaltyKey = floatPreferencesKey("custom_maneuver_penalty_seconds")
    private val customMinorRoadPenaltyKey = floatPreferencesKey("custom_minor_road_penalty_seconds")
    private val laneGuidanceEnabledKey = booleanPreferencesKey("lane_guidance_enabled")
    private val lanePreparationTimeKey = floatPreferencesKey("lane_preparation_time_seconds")
    private val alwaysShowUpcomingLanesKey = booleanPreferencesKey("always_show_upcoming_lanes")
    private val laneComplexityAdjustmentKey = booleanPreferencesKey("lane_complexity_adjustment")
    private val laneDiagramScaleKey = floatPreferencesKey("lane_diagram_scale")

    val settings: Flow<AppSettings> = context.settingsStore.data.map { values ->
        AppSettings(
            theme = values[themeKey]?.let { runCatching { MapTheme.valueOf(it) }.getOrNull() } ?: MapTheme.DARK,
            units = values[unitsKey]?.let { runCatching { DistanceUnits.valueOf(it) }.getOrNull() } ?: DistanceUnits.IMPERIAL,
            spokenInstructions = values[spokenKey] ?: true,
            voice = values[voiceEngineKey]?.let { engine -> values[voiceNameKey]?.let { VoiceId(engine, it) } },
            trafficEnabled = values[trafficEnabledKey] ?: false,
            showRoadZones = values[showRoadZonesKey] ?: true,
            routingServerUrl = values[routingServerKey]?.takeUnless { it.contains("10.0.2.2") || it.contains("localhost") } ?: "https://valhalla1.openstreetmap.de",
            photonServerUrl = values[photonServerKey]?.takeUnless { it.contains("10.0.2.2") || it.contains("localhost") } ?: "https://photon.komoot.io",
            routingPreferences = RoutingPreferences(
                mode = values[routingModeKey]?.let { runCatching { RoutingMode.valueOf(it) }.getOrNull() } ?: RoutingMode.BALANCED,
                avoidTolls = values[avoidTollsKey] ?: false,
                avoidFerries = values[avoidFerriesKey] ?: false,
                discourageLivingStreets = values[discourageLivingStreetsKey] ?: true,
                maximumExtraMinutes = (values[maximumExtraMinutesKey] ?: 5f).toDouble().coerceIn(0.0, 60.0),
                maximumExtraFraction = (values[maximumExtraFractionKey] ?: 0.10f).toDouble().coerceIn(0.0, 1.0),
                rerouteSavingMinutes = (values[rerouteSavingMinutesKey] ?: 4f).toDouble().coerceIn(0.0, 30.0),
                customManeuverPenaltySeconds = (values[customManeuverPenaltyKey] ?: 18f).toDouble().coerceIn(0.0, 300.0),
                customMinorRoadPenaltySeconds = (values[customMinorRoadPenaltyKey] ?: 90f).toDouble().coerceIn(0.0, 3_600.0),
            ),
            laneGuidancePreferences = LaneGuidancePreferences(
                enabled = values[laneGuidanceEnabledKey] ?: true,
                preparationTimeSeconds = (values[lanePreparationTimeKey] ?: 60f).toDouble().coerceIn(20.0, 180.0),
                alwaysShowUpcoming = values[alwaysShowUpcomingLanesKey] ?: false,
                complexityAdjustmentEnabled = values[laneComplexityAdjustmentKey] ?: true,
                diagramScale = (values[laneDiagramScaleKey] ?: 1f).toDouble().coerceIn(0.75, 1.5),
            ),
        )
    }

    suspend fun setTheme(theme: MapTheme) {
        context.settingsStore.edit { it[themeKey] = theme.name }
    }

    suspend fun setUnits(units: DistanceUnits) {
        context.settingsStore.edit { it[unitsKey] = units.name }
    }

    suspend fun setSpokenInstructions(enabled: Boolean) {
        context.settingsStore.edit { it[spokenKey] = enabled }
    }

    suspend fun setVoice(voice: VoiceId?) {
        context.settingsStore.edit { settings ->
            if (voice == null) {
                settings.remove(voiceEngineKey)
                settings.remove(voiceNameKey)
            } else {
                settings[voiceEngineKey] = voice.engine
                settings[voiceNameKey] = voice.name
            }
        }
    }

    suspend fun setTrafficEnabled(enabled: Boolean) {
        context.settingsStore.edit { it[trafficEnabledKey] = enabled }
    }

    suspend fun setShowRoadZones(enabled: Boolean) {
        context.settingsStore.edit { it[showRoadZonesKey] = enabled }
    }

    suspend fun setRoutingServerUrl(url: String) {
        context.settingsStore.edit { it[routingServerKey] = url.trim().trimEnd('/') }
    }

    suspend fun setPhotonServerUrl(url: String) {
        context.settingsStore.edit { it[photonServerKey] = url.trim().trimEnd('/') }
    }

    suspend fun setRoutingPreferences(preferences: RoutingPreferences) {
        context.settingsStore.edit {
            it[routingModeKey] = preferences.mode.name
            it[avoidTollsKey] = preferences.avoidTolls
            it[avoidFerriesKey] = preferences.avoidFerries
            it[discourageLivingStreetsKey] = preferences.discourageLivingStreets
            it[maximumExtraMinutesKey] = preferences.maximumExtraMinutes.coerceIn(0.0, 60.0).toFloat()
            it[maximumExtraFractionKey] = preferences.maximumExtraFraction.coerceIn(0.0, 1.0).toFloat()
            it[rerouteSavingMinutesKey] = preferences.rerouteSavingMinutes.coerceIn(0.0, 30.0).toFloat()
            it[customManeuverPenaltyKey] = preferences.customManeuverPenaltySeconds.coerceIn(0.0, 300.0).toFloat()
            it[customMinorRoadPenaltyKey] = preferences.customMinorRoadPenaltySeconds.coerceIn(0.0, 3_600.0).toFloat()
        }
    }

    suspend fun setLaneGuidancePreferences(preferences: LaneGuidancePreferences) {
        context.settingsStore.edit {
            it[laneGuidanceEnabledKey] = preferences.enabled
            it[lanePreparationTimeKey] = preferences.preparationTimeSeconds.coerceIn(20.0, 180.0).toFloat()
            it[alwaysShowUpcomingLanesKey] = preferences.alwaysShowUpcoming
            it[laneComplexityAdjustmentKey] = preferences.complexityAdjustmentEnabled
            it[laneDiagramScaleKey] = preferences.diagramScale.coerceIn(0.75, 1.5).toFloat()
        }
    }
}
