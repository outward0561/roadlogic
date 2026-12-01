package dev.roadlogic.app

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.roadlogic.app.junctions.JunctionRoutePlanner
import dev.roadlogic.app.junctions.JunctionRouteRecommendation
import dev.roadlogic.app.junctions.JunctionSettings
import dev.roadlogic.app.junctions.CrossTrafficSettings
import dev.roadlogic.app.junctions.reconcileRoutePreview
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
import dev.roadlogic.app.traffic.TrafficIncident
import dev.roadlogic.app.zones.RoadZoneData
import dev.roadlogic.app.zones.RoadZoneMatcher
import dev.roadlogic.app.zones.RoadZoneRepository
import dev.roadlogic.app.speed.BundledRoadAttributesRepository
import dev.roadlogic.app.voice.AndroidNavigationVoice
import dev.roadlogic.app.voice.SpokenDirections
import dev.roadlogic.app.voice.VoiceId
import dev.roadlogic.app.voice.isUsableGuidanceFix
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class NavigationMode { NONE, GPS, SIMULATION }

data class JunctionPreviewStatus(
    val checking: Boolean = false,
    val notice: String? = null,
    val snapshotDate: String? = null,
    val checkingCrossings: Boolean = false,
)

class AppViewModel(private val context: Context) : ViewModel() {
    private val searchPreferences = context.getSharedPreferences("place_search", Context.MODE_PRIVATE)
    private var recentPlaces = runCatching { com.google.gson.Gson().fromJson(searchPreferences.getString("recent", "[]"), Array<GeocodingResult>::class.java).toList() }.getOrDefault(emptyList())
    private val junctionRepository = dev.roadlogic.app.junctions.OsmJunctionRepository(context)
    private val junctionPlanner = JunctionRoutePlanner(junctionRepository)
    private val roadZoneRepository = RoadZoneRepository(context)
    private val roadAttributesRepository = BundledRoadAttributesRepository(context)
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
    private val mutableSettings = MutableStateFlow(AppSettings())
    private val voice = AndroidNavigationVoice(context)
    private val spokenDirections = SpokenDirections()
    private var settingsLoaded = false
    private var speechMuted = false
    private var gpsSessionId: Long? = null
    private var foregroundLocationEnabled = false
    private var arrivalJob: Job? = null
    private val trafficProvider: TrafficIncidentProvider = TflTrafficProvider()
    private val mutableDestination = MutableStateFlow<Coordinates?>(null)
    val searchForStart = MutableStateFlow(false)
    private val mutableDestinationLabel = MutableStateFlow<String?>(null)
    private val mutablePlaceSearchQuery = MutableStateFlow("")
    private val mutablePlaceSearchState = MutableStateFlow<DestinationSearchState>(if (recentPlaces.isEmpty()) DestinationSearchState.Idle else DestinationSearchState.Results(recentPlaces))
    private val mutableLocationAvailable = MutableStateFlow(true)
    private val mutableManualOrigin = MutableStateFlow<Coordinates?>(null)
    private val mutableManualOriginLabel = MutableStateFlow<String?>(null)
    private val mutableRoutes = MutableStateFlow<RouteBundle?>(null)
    private val mutableRouteIndex = MutableStateFlow(0)
    private val mutableRouting = MutableStateFlow(false)
    private val mutableJunctionPreview = MutableStateFlow(JunctionPreviewStatus())
    private val mutableRouteError = MutableStateFlow<String?>(null)
    private val mutableRouteTrafficState = MutableStateFlow<RouteTrafficState?>(null)
    private val mutableNavigationMode = MutableStateFlow(NavigationMode.NONE)
    private val mutableNavigationProgress = MutableStateFlow<NavigationProgress?>(null)
    private val mutableAdaptiveLaneGuidance = MutableStateFlow<AdaptiveLaneGuidanceState?>(null)
    private val mutableSimulatedFix = MutableStateFlow<LocationFix?>(null)
    private val laneGuidanceController = AdaptiveLaneGuidanceController()
    private var tracker: RouteProgressTracker? = null
    private var routingJob: Job? = null
    private var surveyRefreshJob: Job? = null
    private var chosenPreviewRouteId: String? = null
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
    val manualOriginLabel = mutableManualOriginLabel.asStateFlow()
    val routes = mutableRoutes.asStateFlow()
    val routeIndex = mutableRouteIndex.asStateFlow()
    val routing = mutableRouting.asStateFlow()
    val junctionPreview = mutableJunctionPreview.asStateFlow()
    val routeError = mutableRouteError.asStateFlow()
    val routeTrafficState = mutableRouteTrafficState.asStateFlow()
    val navigationMode = mutableNavigationMode.asStateFlow()
    val navigationProgress = mutableNavigationProgress.asStateFlow()
    val adaptiveLaneGuidance = mutableAdaptiveLaneGuidance.asStateFlow()
    val simulatedFix = mutableSimulatedFix.asStateFlow()
    val isGpsNavigationActive: Boolean get() = mutableNavigationMode.value == NavigationMode.GPS
    val settings = mutableSettings.asStateFlow()
    val voiceCatalogue = voice.catalogue

    init {
        viewModelScope.launch {
            settingsRepository.settings.catch { error ->
                if (error !is IOException) throw error
                emit(AppSettings(spokenInstructions = false))
            }.collect { saved ->
                settingsLoaded = true
                mutableSettings.value = saved
                if (saved.spokenInstructions) speakCurrentProgress()
                else if (isGpsNavigationActive) voice.stop()
            }
        }
        viewModelScope.launch {
            voiceCatalogue.collect {
                if (it.voices.isNotEmpty()) speakCurrentProgress()
            }
        }
        viewModelScope.launch {
            NavigationForegroundService.state.collect { service ->
                if (service == null) return@collect
                if (service.running && service.sessionId == gpsSessionId) {
                    location.value?.let(::updateGpsProgress)
                } else if (!service.running) {
                    if (service.sessionId == gpsSessionId) {
                        stopNavigation()
                        if (service.startFailed) {
                            mutableRouteError.value = "Could not start GPS guidance. Check location permissions and device location services."
                        }
                    }
                    if (gpsSessionId == null && foregroundLocationEnabled) startLocation()
                }
            }
        }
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
                if (fix != null && isGpsNavigationActive && guidanceServiceRunning()) updateGpsProgress(fix)
            }
        }
    }

    fun startLocation() {
        foregroundLocationEnabled = true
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

    fun stopLocationUnlessNavigating() {
        foregroundLocationEnabled = false
        if (!isGpsNavigationActive) {
            voice.stop()
            locationRepository.stop()
        }
    }
    fun selectDestination(coordinates: Coordinates) {
        stopNavigation()
        mutableDestinationLabel.value = null
        cancelRoutePlanning()
        mutableDestination.value = coordinates
        mutableRoutes.value = null
        mutableRouteTrafficState.value = null
        mutableRouteError.value = null
        if (mutableManualOrigin.value != null || location.value != null) calculateRoute()
    }
    fun clearDestination() {
        stopNavigation()
        mutableDestinationLabel.value = null
        cancelRoutePlanning()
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
        val parts = normalized.split(',', limit = 3)
        val coordinates = if (parts.size == 2) Coordinates.parse(parts[0], parts[1]) else null
        if (coordinates != null) {
            mutablePlaceSearchState.value = DestinationSearchState.Results(
                listOf(GeocodingResult(coordinates.display(), "Coordinates", coordinates)),
            )
            return
        }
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
            setManualOrigin(result.coordinates, result.title)
        } else {
            selectDestination(result.coordinates)
            mutableDestinationLabel.value = result.title
        }
    }
    fun setManualOrigin(coordinates: Coordinates?, label: String? = null) {
        stopNavigation()
        cancelRoutePlanning()
        mutableManualOrigin.value = coordinates
        mutableManualOriginLabel.value = label
        mutableRoutes.value = null
        mutableRouteTrafficState.value = null
        if (mutableDestination.value != null) calculateRoute()
    }
    fun selectRoute(index: Int) {
        if (mutableNavigationMode.value != NavigationMode.NONE || mutableRouting.value || mutableJunctionPreview.value.checkingCrossings) return
        val route = mutableRoutes.value?.routes?.getOrNull(index) ?: return
        chosenPreviewRouteId = route.id
        mutableRouteIndex.value = index
        mutableNavigationProgress.value = null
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
        val manualOrigin = mutableManualOrigin.value
        val fix = location.value
        val origin = originOverride ?: manualOrigin ?: fix?.coordinates
        if (origin == null) {
            mutableRouteError.value = "Choose a starting point or enable location."
            return
        }
        cancelRoutePlanning()
        val requestId = routeRequestId
        val planningPreview = mutableNavigationMode.value == NavigationMode.NONE
        val exploreOppositeDeparture = planningPreview && (manualOrigin != null || (fix?.speedMetresPerSecond ?: 0f) < 2f)
        val junctionOptions = junctionSettings.value
        val crossTrafficOptions = crossTrafficSettings()
        requestedJunctionSettings = junctionOptions
        requestedCrossTrafficSettings = crossTrafficOptions
        routingJob = viewModelScope.launch {
            if (isGpsNavigationActive) voice.stop()
            mutableRouting.value = true
            mutableRouteError.value = null
            mutableRouteTrafficState.value = null
            try {
                val engine = ValhallaRoutingEngine(
                    settings.value.routingServerUrl,
                    trafficLightAware = junctionOptions.enabled || crossTrafficOptions.enabled,
                    useStockValhallaSpeeds = junctionOptions.useStockValhallaSpeeds,
                )
                val candidates = engine.calculate(origin, destination, preferences = preferences)
                var routesForScoring = candidates.routes
                var trafficState: RouteTrafficState? = null
                var incidents = emptyList<TrafficIncident>()
                if (trafficEnabled) {
                    val roadIds = RoadIdentifierExtractor.fromNames(candidates.routes.flatMap { route ->
                        route.maneuvers.flatMap { it.streetNames }
                    })
                    try {
                        val feed = trafficProvider.fetch(roadIds)
                        incidents = feed.incidents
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
                                "${feed.statusMessage} TfL disruptions do not provide live speeds; route times use mapped OSM speed limits where available."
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
                            statusMessage = "TfL disruption feed unavailable: ${exception.message ?: "network error"}. Route times use bundled OSM speed limits where available.",
                            matchesByRouteId = emptyMap(),
                        )
                    }
                }
                routesForScoring = roadAttributesRepository.estimateRoutes(routesForScoring)
                val standard = RouteScorer.rank(routesForScoring, preferences)
                if (requestId != routeRequestId) return@launch
                previewJunctionSettings = junctionOptions
                previewCrossTrafficSettings = crossTrafficOptions
                val checkJunctions = junctionOptions.enabled || crossTrafficOptions.enabled
                if (planningPreview) {
                    mutableRoutes.value = candidates.copy(routes = standard)
                    mutableRouteIndex.value = 0
                    mutableRouteTrafficState.value = trafficState
                    mutableJunctionPreview.value = JunctionPreviewStatus(
                        checking = checkJunctions,
                        checkingCrossings = crossTrafficOptions.enabled,
                    )
                    mutableRouting.value = false
                }
                val recommendation = try {
                    junctionPlanner.recommend(
                        routesForScoring, standard, junctionOptions, crossTrafficOptions, preferences,
                        allowOnline = planningPreview,
                        exploreOppositeDeparture = exploreOppositeDeparture,
                        findAlternative = findAlternative@{ current, hint ->
                            val candidate = engine.calculateAlternative(origin, destination, current.profile, preferences, hint)
                                ?: return@findAlternative null
                            if ((!current.hasToll && candidate.hasToll) || (!current.hasFerry && candidate.hasFerry)) return@findAlternative null
                            val closureMatches = withContext(Dispatchers.Default) {
                                RouteTrafficMatcher.match(candidate, incidents)
                            }
                            if (RouteTrafficMatcher.hasConfirmedClosure(closureMatches)) return@findAlternative null
                            val zones = roadZoneData.value
                            if (zones != null && withContext(Dispatchers.Default) {
                                    val currentZones = RoadZoneMatcher.warningsForRoute(current, zones).mapTo(hashSetOf()) { it.zoneId }
                                    RoadZoneMatcher.warningsForRoute(candidate, zones).any { it.zoneId !in currentZones }
                                }) return@findAlternative null
                            val estimated = roadAttributesRepository.estimateRoutes(listOf(candidate)).single()
                            if (current.roadSpeedEstimate != null && estimated.roadSpeedEstimate == null) return@findAlternative null
                            trafficState = trafficState?.let {
                                it.copy(matchesByRouteId = it.matchesByRouteId + (estimated.id to closureMatches))
                            }
                            estimated
                        },
                    ) { approach, arrival ->
                        signalWaitStore.expectedWait(approach, arrival, junctionOptions.defaultWaitSeconds)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    val fallback = if (crossTrafficOptions.enabled) standard.take(1) else standard
                    JunctionRouteRecommendation(fallback, notice = "Junction preferences could not be checked.")
                }
                if (requestId != routeRequestId) return@launch
                val chosenId = chosenPreviewRouteId.takeIf { planningPreview }
                val selectedRoutes = reconcileRoutePreview(
                    standard, recommendation.routes, chosenId, onlyRanked = crossTrafficOptions.enabled,
                )
                val bundle = candidates.copy(routes = selectedRoutes)
                mutableRoutes.value = bundle
                mutableRouteTrafficState.value = trafficState
                mutableRouteIndex.value = selectedRoutes.indexOfFirst { it.id == chosenId }.coerceAtLeast(0)
                mutableJunctionPreview.value = JunctionPreviewStatus(
                    notice = recommendation.notice, snapshotDate = recommendation.bundledDate,
                )
                if (planningPreview && recommendation.trafficRoadways.isNotEmpty()) {
                    surveyRefreshJob = viewModelScope.launch {
                        junctionRepository.refreshHistoricalTraffic(recommendation.trafficRoadways)
                    }
                }
                if (mutableNavigationMode.value == NavigationMode.GPS) {
                    startGpsProgress(bundle.routes[0])
                    location.value?.let(::updateGpsProgress)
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

    private fun cancelRoutePlanning() {
        routingJob?.cancel()
        surveyRefreshJob?.cancel()
        routeRequestId++
        chosenPreviewRouteId = null
        mutableRouting.value = false
        mutableJunctionPreview.value = JunctionPreviewStatus()
    }

    private fun finishPreviewForGuidance() {
        surveyRefreshJob?.cancel()
        if (mutableJunctionPreview.value.checking) {
            cancelRoutePlanning()
            mutableJunctionPreview.value = JunctionPreviewStatus(
                notice = "Guidance started before the junction check finished.",
            )
        }
    }

    fun startGpsNavigation(): Boolean {
        if (mutableRouting.value || mutableJunctionPreview.value.checkingCrossings) return false
        if (mutableManualOrigin.value != null) {
            mutableRouteError.value = "Clear the manual starting point to use GPS navigation."
            return false
        }
        val route = selectedRoute() ?: return false
        val fix = location.value ?: run {
            mutableRouteError.value = "Waiting for device location."
            return false
        }
        finishPreviewForGuidance()
        stopNavigation()
        startGpsProgress(route)
        val sessionId = SystemClock.elapsedRealtimeNanos()
        gpsSessionId = sessionId
        lastRecalculationMillis = 0L
        mutableNavigationMode.value = NavigationMode.GPS
        val progress = tracker?.update(fix.coordinates, fix.accuracyMetres)
        mutableNavigationProgress.value = progress
        mutableAdaptiveLaneGuidance.value = progress?.let {
            calculateAdaptiveLaneGuidance(it, fix.speedMetresPerSecond, fix.accuracyMetres, settings.value.laneGuidancePreferences, fix.speedAccuracyMetresPerSecond)
        }
        voice.prepare()
        try {
            val intent = Intent(context, NavigationForegroundService::class.java)
                .putExtra(NavigationForegroundService.EXTRA_SESSION, sessionId)
            ContextCompat.startForegroundService(context, intent)
        } catch (_: IllegalStateException) {
            stopNavigation()
            mutableRouteError.value = "Open RoadLogic to start GPS guidance."
            return false
        } catch (_: SecurityException) {
            stopNavigation()
            mutableRouteError.value = "Allow location access to start GPS guidance."
            return false
        }
        return true
    }

    private fun startGpsProgress(route: dev.roadlogic.app.routing.RoutePlan) {
        voice.stop()
        spokenDirections.reset()
        laneGuidanceController.reset()
        val routeTracker = RouteProgressTracker(route)
        tracker = routeTracker
        signalWaitRecorder.start(route.signalDelay?.waits.orEmpty(), routeTracker.geometryLengthMetres)
    }

    private fun guidanceServiceRunning() = NavigationForegroundService.state.value?.let {
        it.running && it.sessionId == gpsSessionId
    } == true

    private fun canSpeak() = guidanceServiceRunning() && settingsLoaded &&
        settings.value.spokenInstructions && !speechMuted && voiceCatalogue.value.voices.isNotEmpty()

    private fun updateGpsProgress(fix: LocationFix) {
        if (arrivalJob != null) return
        val progress = tracker?.update(fix.coordinates, fix.accuracyMetres) ?: return
        val now = SystemClock.elapsedRealtime()
        mutableNavigationProgress.value = progress
        if (progress.completed && isUsableGuidanceFix(progress, fix, now)) {
            if (canSpeak() && voice.speak("You have arrived at your destination.", settings.value.voice) { finishArrival() }) {
                arrivalJob = viewModelScope.launch {
                    delay(8_000)
                    finishArrival()
                }
            } else finishArrival()
            return
        }
        if (junctionSettings.value.let { it.enabled && it.learnWaits }) {
            signalWaitRecorder.update(
                travelledMetres = progress.projectedDistanceAlongMetres,
                matchErrorMetres = progress.distanceFromRouteMetres,
                accuracyMetres = fix.accuracyMetres,
                speed = fix.speedMetresPerSecond?.takeIf { (fix.speedAccuracyMetresPerSecond ?: 0f) in 0f..1.5f },
                fixTimeMillis = fix.elapsedRealtimeMillis?.takeIf { now - it in 0..6_000 },
                wallTimeMillis = System.currentTimeMillis(),
            )?.let(signalWaitStore::add)
        }
        mutableAdaptiveLaneGuidance.value = calculateAdaptiveLaneGuidance(
            progress, fix.speedMetresPerSecond, fix.accuracyMetres,
            settings.value.laneGuidancePreferences, fix.speedAccuracyMetresPerSecond,
        )
        if (progress.offRoute) {
            voice.stop()
            if (!mutableRouting.value && now - lastRecalculationMillis > 30_000) {
                lastRecalculationMillis = now
                calculateRoute(fix.coordinates)
            }
        } else speakCurrentProgress()
    }

    private fun speakCurrentProgress() {
        if (!canSpeak() || mutableRouting.value || arrivalJob != null) return
        val progress = mutableNavigationProgress.value ?: return
        val fix = location.value ?: return
        spokenDirections.update(progress, fix, settings.value.units, SystemClock.elapsedRealtime())?.let {
            voice.speak(it.text, settings.value.voice)
        }
    }

    private fun finishArrival() {
        val arrived = mutableNavigationProgress.value?.takeIf { it.completed } ?: return
        stopNavigation()
        mutableNavigationProgress.value = arrived
    }

    fun startSimulation(speedMetresPerSecond: Float) {
        if (mutableRouting.value || mutableJunctionPreview.value.checkingCrossings) return
        val route = selectedRoute() ?: return
        finishPreviewForGuidance()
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
        val sessionId = gpsSessionId
        gpsSessionId = null
        if (sessionId != null) {
            context.stopService(Intent(context, NavigationForegroundService::class.java))
            if (mutableRouting.value) cancelRoutePlanning()
        }
        arrivalJob?.cancel()
        arrivalJob = null
        voice.stop()
        spokenDirections.reset()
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
    fun setSpokenInstructions(value: Boolean) {
        speechMuted = !value
        if (!value) {
            voice.stop()
            if (arrivalJob != null) finishArrival()
        }
        viewModelScope.launch { settingsRepository.setSpokenInstructions(value) }
    }
    fun prepareVoices() = voice.prepare()
    fun setVoice(value: VoiceId?) {
        voice.stop()
        viewModelScope.launch { settingsRepository.setVoice(value) }
    }
    fun previewVoice() = !isGpsNavigationActive && voice.speak(
        "In two hundred yards, turn left at the roundabout.", settings.value.voice,
    )
    fun stopVoicePreview() {
        if (!isGpsNavigationActive) voice.stop()
    }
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
        stopNavigation()
        voice.close()
        locationRepository.stop()
        simulationJob?.cancel()
        routingJob?.cancel()
        placeSearchJob?.cancel()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(context.applicationContext) as T
    }
}
