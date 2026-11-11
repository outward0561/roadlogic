package dev.roadlogic.app

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(context: Context) : ViewModel() {
    private val locationRepository = LocationRepository(context)
    private val settingsRepository = SettingsRepository(context)
    private val mutableDestination = MutableStateFlow<Coordinates?>(null)
    private val mutableLocationAvailable = MutableStateFlow(true)

    val destination = mutableDestination.asStateFlow()
    val location = locationRepository.fix
    val locationAvailable = mutableLocationAvailable.asStateFlow()
    val settings = settingsRepository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    fun startLocation() {
        mutableLocationAvailable.value = locationRepository.start()
    }

    fun stopLocation() = locationRepository.stop()
    fun selectDestination(coordinates: Coordinates) { mutableDestination.value = coordinates }
    fun clearDestination() { mutableDestination.value = null }
    fun setTheme(value: MapTheme) = viewModelScope.launch { settingsRepository.setTheme(value) }
    fun setUnits(value: DistanceUnits) = viewModelScope.launch { settingsRepository.setUnits(value) }
    fun setSpokenInstructions(value: Boolean) = viewModelScope.launch { settingsRepository.setSpokenInstructions(value) }

    override fun onCleared() {
        locationRepository.stop()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(context.applicationContext) as T
    }
}
