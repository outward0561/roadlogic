package dev.roadlogic.app

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.roadlogic.app.navigation.NavigationProgress
import dev.roadlogic.app.navigation.RouteProgressTracker
import dev.roadlogic.app.routing.RouteBundle
import dev.roadlogic.app.routing.RoutingEngine
import dev.roadlogic.app.routing.ValhallaRoutingEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class NavigationMode { NONE, GPS, SIMULATION }

class AppViewModel(context: Context) : ViewModel() {
    private val locationRepository = LocationRepository.getInstance(context)
    private val settingsRepository = SettingsRepository(context)
    private val mutableDestination = MutableStateFlow<Coordinates?>(null)
    private val mutableLocationAvailable = MutableStateFlow(true)
    private val mutableManualOrigin = MutableStateFlow<Coordinates?>(null)
    private val mutableRoutes = MutableStateFlow<RouteBundle?>(null)
    private val mutableRouteIndex = MutableStateFlow(0)
    private val mutableRouting = MutableStateFlow(false)
    private val mutableRouteError = MutableStateFlow<String?>(null)
    private val mutableNavigationMode = MutableStateFlow(NavigationMode.NONE)
    private val mutableNavigationProgress = MutableStateFlow<NavigationProgress?>(null)
    private val mutableSimulatedFix = MutableStateFlow<LocationFix?>(null)
    private var tracker: RouteProgressTracker? = null
    private var routingJob: Job? = null
    private var simulationJob: Job? = null
    private var lastRecalculationMillis = 0L
    private var routeRequestId = 0

    val destination = mutableDestination.asStateFlow()
    val location = locationRepository.fix
    val locationAvailable = mutableLocationAvailable.asStateFlow()
    val manualOrigin = mutableManualOrigin.asStateFlow()
    val routes = mutableRoutes.asStateFlow()
    val routeIndex = mutableRouteIndex.asStateFlow()
    val routing = mutableRouting.asStateFlow()
    val routeError = mutableRouteError.asStateFlow()
    val navigationMode = mutableNavigationMode.asStateFlow()
    val navigationProgress = mutableNavigationProgress.asStateFlow()
    val simulatedFix = mutableSimulatedFix.asStateFlow()
    val isGpsNavigationActive: Boolean get() = mutableNavigationMode.value == NavigationMode.GPS
    val settings = settingsRepository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    init {
        viewModelScope.launch {
            location.collect { fix ->
                if (fix != null && mutableNavigationMode.value == NavigationMode.GPS) {
                    val progress = tracker?.update(fix.coordinates, fix.accuracyMetres)
                    mutableNavigationProgress.value = progress
                    if (progress?.offRoute == true && System.currentTimeMillis() - lastRecalculationMillis > 30_000) {
                        lastRecalculationMillis = System.currentTimeMillis()
                        calculateRoute(fix.coordinates)
                    }
                }
            }
        }
    }

    fun startLocation() {
        mutableLocationAvailable.value = locationRepository.start()
    }

    fun stopLocation() = locationRepository.stop()
    fun stopLocationUnlessNavigating() {
        if (mutableNavigationMode.value != NavigationMode.GPS) locationRepository.stop()
    }
    fun selectDestination(coordinates: Coordinates) {
        stopNavigation()
        routingJob?.cancel()
        routeRequestId++
        mutableRouting.value = false
        mutableDestination.value = coordinates
        mutableRoutes.value = null
        mutableRouteError.value = null
        if (mutableManualOrigin.value != null || location.value != null) calculateRoute()
    }
    fun clearDestination() {
        stopNavigation()
        routingJob?.cancel()
        routeRequestId++
        mutableRouting.value = false
        mutableDestination.value = null
        mutableRoutes.value = null
        mutableRouteError.value = null
    }
    fun setManualOrigin(coordinates: Coordinates?) {
        stopNavigation()
        routingJob?.cancel()
        routeRequestId++
        mutableRouting.value = false
        mutableManualOrigin.value = coordinates
        mutableRoutes.value = null
        if (coordinates != null && mutableDestination.value != null) calculateRoute()
    }
    fun selectRoute(index: Int) {
        if (mutableNavigationMode.value == NavigationMode.NONE && index in (mutableRoutes.value?.routes?.indices ?: IntRange.EMPTY)) {
            mutableRouteIndex.value = index
            mutableNavigationProgress.value = null
        }
    }

    fun calculateRoute(originOverride: Coordinates? = null) {
        val destination = mutableDestination.value ?: return
        val origin = originOverride ?: mutableManualOrigin.value ?: location.value?.coordinates
        if (origin == null) {
            mutableRouteError.value = "Choose a starting point or enable location."
            return
        }
        routingJob?.cancel()
        val requestId = ++routeRequestId
        routingJob = viewModelScope.launch {
            mutableRouting.value = true
            mutableRouteError.value = null
            try {
                val engine: RoutingEngine = ValhallaRoutingEngine(settings.value.routingServerUrl)
                val bundle = engine.calculate(origin, destination)
                if (requestId != routeRequestId) return@launch
                mutableRoutes.value = bundle
                mutableRouteIndex.value = 0
                if (mutableNavigationMode.value == NavigationMode.GPS) {
                    tracker = RouteProgressTracker(bundle.routes[0])
                    location.value?.let { mutableNavigationProgress.value = tracker?.update(it.coordinates, it.accuracyMetres) }
                }
            } catch (exception: Exception) {
                if (exception !is kotlinx.coroutines.CancellationException) {
                    mutableRouteError.value = exception.message ?: "Could not calculate a route."
                }
            } finally {
                if (requestId == routeRequestId) mutableRouting.value = false
            }
        }
    }

    fun startGpsNavigation(): Boolean {
        if (mutableManualOrigin.value != null) {
            mutableRouteError.value = "Clear the manual starting point to use GPS navigation."
            return false
        }
        val route = selectedRoute() ?: return false
        val fix = location.value ?: run {
            mutableRouteError.value = "Waiting for device location."
            return false
        }
        stopNavigation()
        tracker = RouteProgressTracker(route)
        mutableNavigationMode.value = NavigationMode.GPS
        mutableNavigationProgress.value = tracker?.update(fix.coordinates, fix.accuracyMetres)
        return true
    }

    fun startSimulation(speedMetresPerSecond: Float) {
        val route = selectedRoute() ?: return
        stopNavigation()
        val simulationTracker = RouteProgressTracker(route)
        tracker = simulationTracker
        mutableNavigationMode.value = NavigationMode.SIMULATION
        simulationJob = viewModelScope.launch {
            var along = 0.0
            val speed = speedMetresPerSecond.coerceIn(2f, 35f)
            while (mutableNavigationMode.value == NavigationMode.SIMULATION) {
                val distance = along.coerceAtMost(simulationTracker.geometryLengthMetres)
                val point = simulationTracker.pointAt(distance)
                mutableSimulatedFix.value = LocationFix(point, 5f, speed, null)
                val progress = simulationTracker.update(point, 5f)
                mutableNavigationProgress.value = progress
                if (progress.completed || distance >= simulationTracker.geometryLengthMetres) break
                delay(250)
                along += speed * 5.0 // 20x replay speed at four updates per second.
            }
            mutableNavigationMode.value = NavigationMode.NONE
            mutableSimulatedFix.value = null
        }
    }

    fun stopNavigation() {
        simulationJob?.cancel()
        simulationJob = null
        tracker = null
        mutableNavigationMode.value = NavigationMode.NONE
        mutableNavigationProgress.value = null
        mutableSimulatedFix.value = null
    }

    private fun selectedRoute() = mutableRoutes.value?.routes?.getOrNull(mutableRouteIndex.value)
    fun setTheme(value: MapTheme) = viewModelScope.launch { settingsRepository.setTheme(value) }
    fun setUnits(value: DistanceUnits) = viewModelScope.launch { settingsRepository.setUnits(value) }
    fun setSpokenInstructions(value: Boolean) = viewModelScope.launch { settingsRepository.setSpokenInstructions(value) }
    fun setRoutingServerUrl(value: String) = viewModelScope.launch { settingsRepository.setRoutingServerUrl(value) }

    override fun onCleared() {
        if (mutableNavigationMode.value != NavigationMode.GPS) locationRepository.stop()
        simulationJob?.cancel()
        routingJob?.cancel()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(context.applicationContext) as T
    }
}
