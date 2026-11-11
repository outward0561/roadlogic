package dev.roadlogic.app

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsStore by preferencesDataStore(name = "settings")

enum class MapTheme { DARK, LIGHT, SYSTEM }
enum class DistanceUnits { IMPERIAL, METRIC }

data class AppSettings(
    val theme: MapTheme = MapTheme.DARK,
    val units: DistanceUnits = DistanceUnits.IMPERIAL,
    val spokenInstructions: Boolean = false,
    val routingServerUrl: String = "http://10.0.2.2:8002",
)

class SettingsRepository(private val context: Context) {
    private val themeKey = stringPreferencesKey("theme")
    private val unitsKey = stringPreferencesKey("units")
    private val spokenKey = booleanPreferencesKey("spoken_instructions")
    private val routingServerKey = stringPreferencesKey("routing_server_url")

    val settings: Flow<AppSettings> = context.settingsStore.data.map { values ->
        AppSettings(
            theme = values[themeKey]?.let { runCatching { MapTheme.valueOf(it) }.getOrNull() } ?: MapTheme.DARK,
            units = values[unitsKey]?.let { runCatching { DistanceUnits.valueOf(it) }.getOrNull() } ?: DistanceUnits.IMPERIAL,
            spokenInstructions = values[spokenKey] ?: false,
            routingServerUrl = values[routingServerKey] ?: "http://10.0.2.2:8002",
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

    suspend fun setRoutingServerUrl(url: String) {
        context.settingsStore.edit { it[routingServerKey] = url.trim().trimEnd('/') }
    }
}
