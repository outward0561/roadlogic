package dev.roadlogic.app

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.roadlogic.app.junctions.JunctionDataUnavailable
import dev.roadlogic.app.junctions.JunctionSelector
import dev.roadlogic.app.junctions.JunctionSettings
import dev.roadlogic.app.junctions.CrossTrafficSettings
import dev.roadlogic.app.junctions.CrossTrafficSelector
import dev.roadlogic.app.junctions.SignalWaitRecorder
import dev.roadlogic.app.junctions.SignalWaitStore
import dev.roadlogic.app.navigation.NavigationProgress
import dev.roadlogic.app.navigation.RouteProgressTracker
import dev.roadlogic.app.lanes.AdaptiveLaneGuidanceController
import dev.roadlogic.app.lanes.AdaptiveLaneGuidanceState
import dev.roadlogic.app.lanes.LaneConfidence
import dev.roadlogic.app.lanes.LaneGuidancePreferences
import dev.roadlogic.app.routing.RouteBundle
import dev.roadlogic.app.routing.RouteScorer
import dev.roadlogic.app.routing.RoutingEngine
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.routing.ValhallaRoutingEngine
import dev.roadlogic.app.search.DestinationSearchState
import dev.roadlogic.app.search.GeocodingResult
import dev.roadlogic.app.search.PhotonGeocodingProvider
import dev.roadlogic.app.traffic.RoadIdentifierExtractor
import dev.roadlogic.app.traffic.RouteTrafficMatcher
import dev.roadlogic.app.traffic.RouteTrafficState
import dev.roadlogic.app.traffic.TflTrafficProvider
import dev.roadlogic.app.traffic.TrafficIncidentProvider
import dev.roadlogic.app.zones.RoadZoneData
import dev.roadlogic.app.zones.RoadZoneRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class NavigationMode { NONE, GPS, SIMULATION }

class AppViewModel(context: Context) : ViewModel() {
    private val searchPreferences = context.getSharedPreferences("place_search", Context.MODE_PRIVATE)
    private var recentPlaces = runCatching { com.google.gson.Gson().fromJson(searchPreferences.getString("recent", "[]"), Array<GeocodingResult>::class.java).toList() }.getOrDefault(emptyList())
    private val junctionRepository = dev.roadlogic.app.junctions.OsmJunctionRepository(context)
    private val roadZoneRepository = RoadZoneRepository(context)
    private val mutableRoadZoneData = MutableStateFlow<RoadZoneData?>(null)
    val roadZoneData = mutableRoadZoneData.asStateFlow()
    val mappedSignals = junctionRepository.signals
    val junctionDataLoading = junctionRepository.loading
    val junctionDataError = junctionRepository.error
    val signalCoverage = junctionRepository.coverage
    private val junctionPrefs = context.getSharedPreferences("junction_preferences", Context.MODE_PRIVATE)
    private val signalWaitStore = SignalWaitStore(context)
    private val signalWaitRecorder = SignalWaitRecorder()
    val junctionSettings = MutableStateFlow(JunctionSettings(
        enabled = junctionPrefs.getBoolean("enabled", true),
        preferRoundabouts = junctionPrefs.getBoolean("roundabouts", true),
        extraMinutes = junctionPrefs.getInt("extra", JunctionSettings.MAX_EXTRA_MINUTES)
            .coerceIn(0, JunctionSettings.MAX_EXTRA_MINUTES),
        defaultWaitSeconds = junctionPrefs.getInt("defaultWaitSeconds", JunctionSettings.DEFAULT_WAIT_SECONDS)
            .coerceIn(0, JunctionSettings.MAX_WAIT_SECONDS),
        useStockValhallaSpeeds = junctionPrefs.getBoolean("useStockValhallaSpeeds", false),
        learnWaits = junctionPrefs.getBoolean("learnWaits", false),
        avoidCrossTraffic = junctionPrefs.getBoolean("avoidCrossTraffic", true),
        crossTrafficMaximumExtraMinutes = junctionPrefs.getInt(
            "crossTrafficMaximumExtraMinutes", CrossTrafficSettings.DEFAULT_MAX_EXTRA_MINUTES,
        ).coerceIn(0, CrossTrafficSettings.MAX_EXTRA_MINUTES),
    ))

    fun setJunctionSettings(value: JunctionSettings) {
        if (!value.enabled || !value.learnWaits) signalWaitRecorder.discardCrossing()
        junctionSettings.value = value
        junctionPrefs.edit()
            .putBoolean("enabled", value.enabled)
            .putBoolean("roundabouts", value.preferRoundabouts)
            .putInt("extra", value.extraMinutes)
            .putInt("defaultWaitSeconds", value.defaultWaitSeconds)
            .putBoolean("useStockValhallaSpeeds", value.useStockValhallaSpeeds)
            .putBoolean("learnWaits", value.learnWaits)
            .putBoolean("avoidCrossTraffic", value.avoidCrossTraffic)
            .putInt("crossTrafficMaximumExtraMinutes", value.crossTrafficMaximumExtraMinutes)
            .apply()
    }

    fun clearSignalWaitHistory() {
        signalWaitRecorder.discardCrossing()
        signalWaitStore.clear()
        previewJunctionSettings = null
        requestedJunctionSettings = null
        previewCrossTrafficSettings = null
        requestedCrossTrafficSettings = null
    }

    private val locationRepository = LocationRepository.getInstance(context)
    private val settingsRepository = SettingsRepository(context)
    private val trafficProvider: TrafficIncidentProvider = TflTrafficProvider()
    private val mutableDestination = MutableStateFlow<Coordinates?>(null)
    val searchForStart = MutableStateFlow(false)
    private val mutableDestinationLabel = MutableStateFlow<String?>(null)
    private val mutablePlaceSearchQuery = MutableStateFlow("")
    private val mutablePlaceSearchState = MutableStateFlow<DestinationSearchState>(if (recentPlaces.isEmpty()) DestinationSearchState.Idle else DestinationSearchState.Results(recentPlaces))
    private val mutableLocationAvailable = MutableStateFlow(true)
    private val mutableManualOrigin = MutableStateFlow<Coordinates?>(null)
    private val mutableRoutes = MutableStateFlow<RouteBundle?>(null)
    private val mutableRouteIndex = MutableStateFlow(0)
    private val mutableRouting = MutableStateFlow(false)
    private val mutableRouteError = MutableStateFlow<String?>(null)
    private val mutableRouteTrafficState = MutableStateFlow<RouteTrafficState?>(null)
    private val mutableNavigationMode = MutableStateFlow(NavigationMode.NONE)
    private val mutableNavigationProgress = MutableStateFlow<NavigationProgress?>(null)
    private val mutableAdaptiveLaneGuidance = MutableStateFlow<AdaptiveLaneGuidanceState?>(null)
    private val mutableSimulatedFix = MutableStateFlow<LocationFix?>(null)
    private val laneGuidanceController = AdaptiveLaneGuidanceController()
    private var tracker: RouteProgressTracker? = null
    private var routingJob: Job? = null
    private var placeSearchJob: Job? = null
    private var visibleSignalJob: Job? = null
    private var latestSignalBounds: dev.roadlogic.app.junctions.OsmMapBounds? = null
    private var placeSearchRequestId = 0
    private var simulationJob: Job? = null
    private var lastRecalculationMillis = 0L
    private var routeRequestId = 0
    private var requestedJunctionSettings: JunctionSettings? = null
    private var previewJunctionSettings: JunctionSettings? = null
    private var requestedCrossTrafficSettings: CrossTrafficSettings? = null
    private var previewCrossTrafficSettings: CrossTrafficSettings? = null

    val destination = mutableDestination.asStateFlow()
    val destinationLabel = mutableDestinationLabel.asStateFlow()
    val placeSearchQuery = mutablePlaceSearchQuery.asStateFlow()
    val placeSearchState = mutablePlaceSearchState.asStateFlow()
    val location = locationRepository.fix
    val locationAvailable = mutableLocationAvailable.asStateFlow()
    val manualOrigin = mutableManualOrigin.asStateFlow()
    val routes = mutableRoutes.asStateFlow()
    val routeIndex = mutableRouteIndex.asStateFlow()
    val routing = mutableRouting.asStateFlow()
    val routeError = mutableRouteError.asStateFlow()
    val routeTrafficState = mutableRouteTrafficState.asStateFlow()
    val navigationMode = mutableNavigationMode.asStateFlow()
    val navigationProgress = mutableNavigationProgress.asStateFlow()
    val adaptiveLaneGuidance = mutableAdaptiveLaneGuidance.asStateFlow()
    val simulatedFix = mutableSimulatedFix.asStateFlow()
    val isGpsNavigationActive: Boolean get() = mutableNavigationMode.value == NavigationMode.GPS
    val settings = settingsRepository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    init {
        viewModelScope.launch {
            runCatching { roadZoneRepository.loadBundled() }
                .onSuccess { mutableRoadZoneData.value = it }
        }
        viewModelScope.launch {
            junctionRepository.restoreSavedSignals()
        }
        viewModelScope.launch {
            location.collect { fix ->
                if (fix != null && mutableDestination.value != null && mutableManualOrigin.value == null && mutableRoutes.value == null && !mutableRouting.value && mutableRouteError.value == null) calculateRoute(fix.coordinates)
                if (fix != null && mutableNavigationMode.value == NavigationMode.GPS) {
                    val progress = tracker?.update(fix.coordinates, fix.accuracyMetres)
                    mutableNavigationProgress.value = progress
                    if (progress != null && junctionSettings.value.let { it.enabled && it.learnWaits }) {
                        val fixTime = fix.elapsedRealtimeMillis?.takeIf { SystemClock.elapsedRealtime() - it in 0..6_000 }
                        signalWaitRecorder.update(
                            travelledMetres = progress.projectedDistanceAlongMetres,
                            matchErrorMetres = progress.distanceFromRouteMetres,
                            accuracyMetres = fix.accuracyMetres,
                            speed = fix.speedMetresPerSecond?.takeIf {
                                (fix.speedAccuracyMetresPerSecond ?: 0f) in 0f..1.5f
                            },
                            fixTimeMillis = fixTime,
                            wallTimeMillis = System.currentTimeMillis(),
                        )?.let(signalWaitStore::add)
                    }
                    mutableAdaptiveLaneGuidance.value = progress?.let {
                        calculateAdaptiveLaneGuidance(it, fix.speedMetresPerSecond, fix.accuracyMetres, settings.value.laneGuidancePreferences, fix.speedAccuracyMetresPerSecond)
                    }
                    if (progress?.offRoute == true && !mutableRouting.value && SystemClock.elapsedRealtime() - lastRecalculationMillis > 30_000) {
                        lastRecalculationMillis = SystemClock.elapsedRealtime()
                        calculateRoute(fix.coordinates)
                    }
                }
            }
        }
    }

    fun startLocation() {
        mutableLocationAvailable.value = locationRepository.start()
    }

    fun loadSignalsForMap(bounds: dev.roadlogic.app.junctions.OsmMapBounds) {
        val previous = latestSignalBounds
        latestSignalBounds = bounds
        if (visibleSignalJob?.isActive == true && previous != null &&
            dev.roadlogic.app.junctions.SignalArea.forBounds(previous) ==
            dev.roadlogic.app.junctions.SignalArea.forBounds(bounds)) return
        visibleSignalJob?.cancel()
        visibleSignalJob = viewModelScope.launch {
            delay(500)
            try {
                junctionRepository.loadVisibleSignals(bounds)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Map use and standard routing continue when the map data service is unavailable.
            }
        }
    }

    fun retrySignalsForMap() {
        latestSignalBounds?.let(::loadSignalsForMap)
    }

    fun stopLocation() = locationRepository.stop()
    fun stopLocationUnlessNavigating() {
        if (mutableNavigationMode.value != NavigationMode.GPS) locationRepository.stop()
    }
    fun selectDestination(coordinates: Coordinates) {
        stopNavigation()
        mutableDestinationLabel.value = null
        routingJob?.cancel()
        routeRequestId++
        mutableRouting.value = false
        mutableDestination.value = coordinates
        mutableRoutes.value = null
        mutableRouteTrafficState.value = null
        mutableRouteError.value = null
        if (mutableManualOrigin.value != null || location.value != null) calculateRoute()
    }
    fun clearDestination() {
        stopNavigation()
        mutableDestinationLabel.value = null
        routingJob?.cancel()
        routeRequestId++
        mutableRouting.value = false
        mutableDestination.value = null
        mutableRoutes.value = null
        mutableRouteTrafficState.value = null
        mutableRouteError.value = null
    }

    fun updatePlaceSearchQuery(query: String) {
        mutablePlaceSearchQuery.value = query
        placeSearchJob?.cancel()
        val requestId = ++placeSearchRequestId
        val normalized = query.trim()
        if (normalized.length < PhotonGeocodingProvider.MIN_QUERY_LENGTH) {
            mutablePlaceSearchState.value = if (recentPlaces.isEmpty()) DestinationSearchState.Idle else DestinationSearchState.Results(recentPlaces)
            return
        }
        mutablePlaceSearchState.value = DestinationSearchState.Loading
        placeSearchJob = viewModelScope.launch {
            delay(350)
            try {
                val provider = dev.roadlogic.app.search.OnlineSearchProvider(settings.value.photonServerUrl, searchPreferences.getString("geoapify_key", "").orEmpty())
                val places = provider.search(normalized)
                if (requestId == placeSearchRequestId && normalized == mutablePlaceSearchQuery.value.trim()) {
                    mutablePlaceSearchState.value = if (places.isEmpty()) DestinationSearchState.Empty else DestinationSearchState.Results(places)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (requestId == placeSearchRequestId) mutablePlaceSearchState.value = DestinationSearchState.Unavailable
            }
        }
    }

    fun retryPlaceSearch() {
        val query = mutablePlaceSearchQuery.value
        if (query.trim().length >= PhotonGeocodingProvider.MIN_QUERY_LENGTH) {
            updatePlaceSearchQuery(query)
        }
    }

    fun setGeoapifyKey(value: String) { searchPreferences.edit().putString("geoapify_key", value.trim()).apply() }

    fun selectSearchResult(result: GeocodingResult) {
        recentPlaces = (listOf(result) + recentPlaces).distinctBy { it.coordinates }.take(10)
        searchPreferences.edit().putString("recent", com.google.gson.Gson().toJson(recentPlaces)).apply()
        updatePlaceSearchQuery("")
        if (searchForStart.value) {
            searchForStart.value = false
            setManualOrigin(result.coordinates)
        } else {
            selectDestination(result.coordinates)
            mutableDestinationLabel.value = result.title
        }
    }
    fun setManualOrigin(coordinates: Coordinates?) {
        stopNavigation()
        routingJob?.cancel()
        routeRequestId++
        mutableRouting.value = false
        mutableManualOrigin.value = coordinates
        mutableRoutes.value = null
        mutableRouteTrafficState.value = null
        if (mutableDestination.value != null) calculateRoute()
    }
    fun selectRoute(index: Int) {
        if (mutableNavigationMode.value == NavigationMode.NONE && index in (mutableRoutes.value?.routes?.indices ?: IntRange.EMPTY)) {
            mutableRouteIndex.value = index
            mutableNavigationProgress.value = null
        }
    }

    fun refreshRoutePreviewAfterSettings() {
        val crossTraffic = crossTrafficSettings()
        if (mutableNavigationMode.value == NavigationMode.NONE &&
            (mutableRoutes.value != null || mutableRouting.value) &&
            (junctionSettings.value != (if (mutableRouting.value) requestedJunctionSettings else previewJunctionSettings) ||
                crossTraffic != (if (mutableRouting.value) requestedCrossTrafficSettings else previewCrossTrafficSettings))) {
            calculateRoute()
        }
    }

    private fun crossTrafficSettings() = CrossTrafficSettings(
        enabled = junctionSettings.value.avoidCrossTraffic,
        maximumExtraMinutes = junctionSettings.value.crossTrafficMaximumExtraMinutes,
    )

    fun calculateRoute(originOverride: Coordinates? = null) {
        calculateRouteWithPreferences(originOverride, settings.value.routingPreferences)
    }

    private fun calculateRouteWithPreferences(
        originOverride: Coordinates?,
        preferences: RoutingPreferences,
        trafficEnabled: Boolean = settings.value.trafficEnabled,
    ) {
        val destination = mutableDestination.value ?: return
        val origin = originOverride ?: mutableManualOrigin.value ?: location.value?.coordinates
        if (origin == null) {
            mutableRouteError.value = "Choose a starting point or enable location."
            return
        }
        routingJob?.cancel()
        val requestId = ++routeRequestId
        val junctionOptions = junctionSettings.value
        val crossTrafficOptions = crossTrafficSettings()
        requestedJunctionSettings = junctionOptions
        requestedCrossTrafficSettings = crossTrafficOptions
        routingJob = viewModelScope.launch {
            mutableRouting.value = true
            mutableRouteError.value = null
            mutableRouteTrafficState.value = null
            try {
                val engine: RoutingEngine = ValhallaRoutingEngine(
                    settings.value.routingServerUrl,
                    trafficLightAware = junctionOptions.enabled || crossTrafficOptions.enabled,
                    useStockValhallaSpeeds = junctionOptions.useStockValhallaSpeeds,
                )
                val candidates = engine.calculate(origin, destination, preferences = preferences)
                var routesForScoring = candidates.routes
                var trafficState: RouteTrafficState? = null
                if (trafficEnabled) {
                    val roadIds = RoadIdentifierExtractor.fromNames(candidates.routes.flatMap { route ->
                        route.maneuvers.flatMap { it.streetNames }
                    })
                    try {
                        val feed = trafficProvider.fetch(roadIds)
                        val matches = withContext(Dispatchers.Default) {
                            candidates.routes.associate { route ->
                                route.id to RouteTrafficMatcher.match(route, feed.incidents)
                            }
                        }
                        routesForScoring = candidates.routes.map { route ->
                            route.copy(hasConfirmedClosure = RouteTrafficMatcher.hasConfirmedClosure(matches[route.id].orEmpty()))
                        }
                        trafficState = RouteTrafficState(
                            source = feed.source,
                            fetchedAtMillis = feed.fetchedAtMillis,
                            successful = feed.successful,
                            statusMessage = if (feed.queriedRoadIds.isNotEmpty()) {
                                "${feed.statusMessage} Route times remain Valhalla baseline estimates; TfL does not provide live speeds here."
                            } else feed.statusMessage,
                            matchesByRouteId = matches,
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (exception: Exception) {
                        trafficState = RouteTrafficState(
                            source = trafficProvider.source,
                            fetchedAtMillis = System.currentTimeMillis(),
                            successful = false,
                            statusMessage = "TfL disruption feed unavailable: ${exception.message ?: "network error"}. Route times remain Valhalla baseline estimates.",
                            matchesByRouteId = emptyMap(),
                        )
                    }
                }
                val standard = RouteScorer.rank(routesForScoring, preferences)
                val analysisRoutes = when {
                    junctionOptions.enabled && crossTrafficOptions.enabled -> JunctionSelector.routesForAnalysis(
                        routesForScoring,
                        junctionOptions.extraMinutes.coerceIn(0, JunctionSettings.MAX_EXTRA_MINUTES) +
                            crossTrafficOptions.maximumExtraMinutes,
                        preferences,
                    )
                    junctionOptions.enabled -> JunctionSelector.eligibleRoutes(routesForScoring, junctionOptions, preferences)
                    crossTrafficOptions.enabled -> standard
                    else -> emptyList()
                }
                val selectedRoutes = if (analysisRoutes.isEmpty()) standard else try {
                    val analyses = junctionRepository.analyseRoutes(
                        analysisRoutes,
                        includeCrossTraffic = crossTrafficOptions.enabled,
                    )
                    val signalRanked = if (junctionOptions.enabled) {
                        JunctionSelector.rank(
                            analysisRoutes,
                            analyses.mapValues { it.value.signals },
                            junctionOptions,
                            standard,
                            preferences,
                        ) { approach, arrival ->
                            signalWaitStore.expectedWait(approach, arrival, junctionOptions.defaultWaitSeconds)
                        }
                    } else standard
                    if (crossTrafficOptions.enabled) {
                        val crossCandidates = if (junctionOptions.enabled) {
                            JunctionSelector.annotateRoutes(
                                analysisRoutes,
                                analyses.mapValues { it.value.signals },
                                junctionOptions,
                            ) { approach, arrival ->
                                signalWaitStore.expectedWait(approach, arrival, junctionOptions.defaultWaitSeconds)
                            } ?: signalRanked
                        } else analysisRoutes
                        CrossTrafficSelector.rank(
                            crossCandidates,
                            analyses.mapValues { it.value.crossTraffic },
                            crossTrafficOptions,
                            signalRanked,
                            preferences,
                        )
                    } else signalRanked
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val reason = (failure as? JunctionDataUnavailable)?.reason ?: "OpenStreetMap junction data was unavailable"
                    val eligible = if (junctionOptions.enabled) {
                        JunctionSelector.eligibleRoutes(routesForScoring, junctionOptions, preferences)
                    } else standard
                    val signalFallback = if (junctionOptions.enabled && crossTrafficOptions.enabled) {
                        val signalEligible = JunctionSelector.eligibleRoutes(routesForScoring, junctionOptions, preferences)
                        try {
                            val signalAnalyses = junctionRepository.analyse(signalEligible)
                            JunctionSelector.rank(routesForScoring, signalAnalyses, junctionOptions, standard, preferences) { approach, arrival ->
                                signalWaitStore.expectedWait(approach, arrival, junctionOptions.defaultWaitSeconds)
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    } else null
                    val fallbackRoutes = signalFallback ?: eligible.let { available ->
                        val standardWithinLimit = available.firstOrNull { it.points == standard.firstOrNull()?.points }
                            ?: available.firstOrNull()
                        if (standardWithinLimit == null) standard else
                            listOf(standardWithinLimit) + available.filter { it.id != standardWithinLimit.id }
                    }
                    fallbackRoutes.map { route ->
                        route.copy(selectionReason = if (crossTrafficOptions.enabled) {
                            "Cross-traffic analysis unavailable because $reason; using the standard route preferences."
                        } else {
                            "Signal analysis unavailable because $reason; showing Valhalla's route estimate."
                        })
                    }
                }
                val bundle = candidates.copy(routes = selectedRoutes)
                if (requestId != routeRequestId) return@launch
                mutableRoutes.value = bundle
                previewJunctionSettings = junctionOptions
                previewCrossTrafficSettings = crossTrafficOptions
                mutableRouteTrafficState.value = trafficState
                mutableRouteIndex.value = 0
                if (mutableNavigationMode.value == NavigationMode.GPS) {
                    startGpsProgress(bundle.routes[0])
                    location.value?.let { fix ->
                        val progress = tracker?.update(fix.coordinates, fix.accuracyMetres)
                        mutableNavigationProgress.value = progress
                        mutableAdaptiveLaneGuidance.value = progress?.let {
                            calculateAdaptiveLaneGuidance(it, fix.speedMetresPerSecond, fix.accuracyMetres, settings.value.laneGuidancePreferences, fix.speedAccuracyMetresPerSecond)
                        }
                    }
                }
            } catch (exception: Exception) {
                if (requestId == routeRequestId && exception !is kotlinx.coroutines.CancellationException) {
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
        startGpsProgress(route)
        mutableNavigationMode.value = NavigationMode.GPS
        val progress = tracker?.update(fix.coordinates, fix.accuracyMetres)
        mutableNavigationProgress.value = progress
        mutableAdaptiveLaneGuidance.value = progress?.let {
            calculateAdaptiveLaneGuidance(it, fix.speedMetresPerSecond, fix.accuracyMetres, settings.value.laneGuidancePreferences, fix.speedAccuracyMetresPerSecond)
        }
        return true
    }

    private fun startGpsProgress(route: dev.roadlogic.app.routing.RoutePlan) {
        val routeTracker = RouteProgressTracker(route)
        tracker = routeTracker
        signalWaitRecorder.start(route.signalDelay?.waits.orEmpty(), routeTracker.geometryLengthMetres)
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
                mutableAdaptiveLaneGuidance.value = calculateAdaptiveLaneGuidance(
                    progress,
                    speed,
                    5f,
                    settings.value.laneGuidancePreferences,
                )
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
        signalWaitRecorder.discardCrossing()
        laneGuidanceController.reset()
        mutableNavigationMode.value = NavigationMode.NONE
        mutableNavigationProgress.value = null
        mutableAdaptiveLaneGuidance.value = null
        mutableSimulatedFix.value = null
    }

    private fun selectedRoute() = mutableRoutes.value?.routes?.getOrNull(mutableRouteIndex.value)
    fun setTheme(value: MapTheme) = viewModelScope.launch { settingsRepository.setTheme(value) }
    fun setUnits(value: DistanceUnits) = viewModelScope.launch { settingsRepository.setUnits(value) }
    fun setShowRoadZones(value: Boolean) = viewModelScope.launch { settingsRepository.setShowRoadZones(value) }
    fun setSpokenInstructions(value: Boolean) = viewModelScope.launch { settingsRepository.setSpokenInstructions(value) }
    fun setTrafficEnabled(value: Boolean) = viewModelScope.launch {
        settingsRepository.setTrafficEnabled(value)
        if (mutableDestination.value != null) {
            calculateRouteWithPreferences(null, settings.value.routingPreferences, trafficEnabled = value)
        }
    }
    fun setRoutingServerUrl(value: String) = viewModelScope.launch { settingsRepository.setRoutingServerUrl(value) }
    fun setPhotonServerUrl(value: String) = viewModelScope.launch { settingsRepository.setPhotonServerUrl(value) }
    fun setRoutingPreferences(value: RoutingPreferences) = viewModelScope.launch {
        settingsRepository.setRoutingPreferences(value)
        if (mutableDestination.value != null) calculateRouteWithPreferences(null, value)
    }
    fun setLaneGuidancePreferences(value: LaneGuidancePreferences) = viewModelScope.launch {
        settingsRepository.setLaneGuidancePreferences(value)
        val progress = mutableNavigationProgress.value
        val fix = location.value
        if (progress != null && fix != null) {
            mutableAdaptiveLaneGuidance.value = calculateAdaptiveLaneGuidance(progress, fix.speedMetresPerSecond, fix.accuracyMetres, value, fix.speedAccuracyMetresPerSecond)
        }
    }

    private fun calculateAdaptiveLaneGuidance(
        progress: NavigationProgress,
        speedMetresPerSecond: Float?,
        accuracyMetres: Float,
        preferences: LaneGuidancePreferences,
        speedAccuracyMetresPerSecond: Float? = null,
    ): AdaptiveLaneGuidanceState {
        val maneuver = progress.nextManeuver
        val laneGuidance = maneuver?.laneGuidance
        return laneGuidanceController.update(
            maneuverKey = progress.maneuverKey,
            distanceToManeuverMetres = progress.distanceToManeuverMetres,
            followingJunctionDistanceMetres = progress.followingJunctionDistanceMetres,
            measuredSpeedMetresPerSecond = speedMetresPerSecond,
            accuracyMetres = accuracyMetres,
            laneCount = laneGuidance?.lanes?.size ?: 0,
            isRoundabout = maneuver?.isRoundabout == true,
            motorwaySplit = false,
            hasUsableLaneData = laneGuidance != null && laneGuidance.confidence != LaneConfidence.LOW,
            preferences = preferences,
            timeMillis = SystemClock.elapsedRealtime(),
            speedAccuracyMetresPerSecond = speedAccuracyMetresPerSecond,
        )
    }

    override fun onCleared() {
        if (mutableNavigationMode.value != NavigationMode.GPS) locationRepository.stop()
        simulationJob?.cancel()
        routingJob?.cancel()
        placeSearchJob?.cancel()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(context.applicationContext) as T
    }
}
