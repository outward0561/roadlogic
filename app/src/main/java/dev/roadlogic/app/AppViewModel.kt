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
import dev.roadlogic.app.navigation.TravelCourse
import dev.roadlogic.app.navigation.distanceBetween
import dev.roadlogic.app.navigation.isFresh
import dev.roadlogic.app.lanes.AdaptiveLaneGuidanceController
import dev.roadlogic.app.lanes.AdaptiveLaneGuidanceState
import dev.roadlogic.app.lanes.LaneConfidence
import dev.roadlogic.app.lanes.LaneGuidancePreferences
import dev.roadlogic.app.routing.RouteBundle
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.JourneyStop
import dev.roadlogic.app.routing.RouteLeg
import dev.roadlogic.app.routing.TripRouteComposer
import dev.roadlogic.app.routing.RecoveryRetry
import dev.roadlogic.app.routing.RouteHttpFailure
import dev.roadlogic.app.routing.RouteScorer
import dev.roadlogic.app.routing.RoutingPreferences
import dev.roadlogic.app.routing.ValhallaRoutingEngine
import dev.roadlogic.app.routing.hasEarlyDoubleBack
import dev.roadlogic.app.routing.leavesInDirection
import dev.roadlogic.app.search.DestinationSearchState
import dev.roadlogic.app.search.GeocodingResult
import dev.roadlogic.app.search.PhotonGeocodingProvider
import dev.roadlogic.app.traffic.RoadIdentifierExtractor
import dev.roadlogic.app.traffic.MatchedTrafficIncident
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class NavigationMode { NONE, GPS, SIMULATION }
private const val MAX_TRIP_STOPS = 10

data class PausedTrip(val stops: List<JourneyStop>, val nextStopIndex: Int)

data class JunctionPreviewStatus(
    val checking: Boolean = false,
    val notice: String? = null,
    val snapshotDate: String? = null,
    val checkingCrossings: Boolean = false,
    val recommendedRouteId: String? = null,
)

class AppViewModel(private val context: Context) : ViewModel() {
    private val tripPreferences = context.getSharedPreferences("saved_trip", Context.MODE_PRIVATE)
    private val restoredPausedTrip = runCatching {
        com.google.gson.Gson().fromJson(tripPreferences.getString("paused", null), PausedTrip::class.java)
    }.getOrNull()?.takeIf { it.stops.isNotEmpty() && it.nextStopIndex in it.stops.indices }
    private val mutableTripStops = MutableStateFlow(restoredPausedTrip?.stops.orEmpty())
    private val mutablePausedTrip = MutableStateFlow(restoredPausedTrip)
    private val mutableAddingTripStop = MutableStateFlow(false)
    private val mutableNextStopIndex = MutableStateFlow(restoredPausedTrip?.nextStopIndex ?: 0)
    private val mutableRouteStopOffset = MutableStateFlow(restoredPausedTrip?.nextStopIndex ?: 0)
    private val mutableArrivalNotice = MutableStateFlow<String?>(null)
    private val mutableResumeStartRequest = MutableStateFlow(0)
    private var pendingResumeStart = false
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
    private var arrivalNoticeJob: Job? = null
    private var laneFetchJob: Job? = null
    private var laneFetchRouteId: String? = null
    private val trafficProvider: TrafficIncidentProvider = TflTrafficProvider()
    private val mutableDestination = MutableStateFlow(restoredPausedTrip?.stops?.lastOrNull()?.coordinates)
    val searchForStart = MutableStateFlow(false)
    private val mutableDestinationLabel = MutableStateFlow(restoredPausedTrip?.stops?.lastOrNull()?.label)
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
    private val travelCourse = TravelCourse()
    private val mutableTravelBearing = MutableStateFlow<Double?>(null)
    private val recoveryRetry = RecoveryRetry()
    private var recoveringRoute = false
    private var etaRefreshJob: Job? = null
    private var routeRequestId = 0
    private var requestedJunctionSettings: JunctionSettings? = null
    private var previewJunctionSettings: JunctionSettings? = null
    private var requestedCrossTrafficSettings: CrossTrafficSettings? = null
    private var previewCrossTrafficSettings: CrossTrafficSettings? = null

    val destination = mutableDestination.asStateFlow()
    val destinationLabel = mutableDestinationLabel.asStateFlow()
    val tripStops = mutableTripStops.asStateFlow()
    val pausedTrip = mutablePausedTrip.asStateFlow()
    val addingTripStop = mutableAddingTripStop.asStateFlow()
    val nextStopIndex = mutableNextStopIndex.asStateFlow()
    val arrivalNotice = mutableArrivalNotice.asStateFlow()
    val resumeStartRequest = mutableResumeStartRequest.asStateFlow()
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
    val travelBearing = mutableTravelBearing.asStateFlow()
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
                if (fix != null && mutablePausedTrip.value == null && mutableDestination.value != null && mutableManualOrigin.value == null && mutableRoutes.value == null && !mutableRouting.value && mutableRouteError.value == null) calculateRoute(fix.coordinates)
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
        pendingResumeStart = false
        cancelLaneEnrichment()
        stopNavigation()
        mutableDestinationLabel.value = null
        cancelRoutePlanning()
        mutableTripStops.value = listOf(JourneyStop.create("Map pin", coordinates))
        mutablePausedTrip.value = null
        mutableNextStopIndex.value = 0
        mutableRouteStopOffset.value = 0
        tripPreferences.edit().remove("paused").apply()
        mutableAddingTripStop.value = false
        mutableDestination.value = coordinates
        mutableRoutes.value = null
        mutableRouteTrafficState.value = null
        mutableRouteError.value = null
        if (mutableManualOrigin.value != null || location.value != null) calculateRoute()
    }
    fun clearDestination() {
        pendingResumeStart = false
        cancelLaneEnrichment()
        stopNavigation()
        mutableDestinationLabel.value = null
        cancelRoutePlanning()
        mutableDestination.value = null
        mutableTripStops.value = emptyList()
        mutablePausedTrip.value = null
        mutableNextStopIndex.value = 0
        mutableRouteStopOffset.value = 0
        tripPreferences.edit().remove("paused").apply()
        mutableAddingTripStop.value = false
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
        } else if (mutableAddingTripStop.value) {
            addTripStop(result.coordinates, result.title)
        } else {
            selectDestination(result.coordinates)
            mutableDestinationLabel.value = result.title
            mutableTripStops.value = mutableTripStops.value.mapIndexed { index, stop ->
                if (index == mutableTripStops.value.lastIndex) stop.copy(label = result.title) else stop
            }
        }
    }

    fun beginAddTripStop() {
        if (mutableTripStops.value.size >= MAX_TRIP_STOPS) {
            mutableRouteError.value = "A trip can have up to $MAX_TRIP_STOPS destinations."
            return
        }
        mutableAddingTripStop.value = true
        updatePlaceSearchQuery("")
        mutablePlaceSearchState.value = if (recentPlaces.isEmpty()) DestinationSearchState.Idle else DestinationSearchState.Results(recentPlaces)
    }

    fun cancelAddingTripStop() {
        mutableAddingTripStop.value = false
    }

    fun addTripStop(coordinates: Coordinates, label: String = "Map pin") {
        pendingResumeStart = false
        cancelLaneEnrichment()
        val nextStops = (mutableTripStops.value + JourneyStop.create(label, coordinates)).take(MAX_TRIP_STOPS)
        mutableTripStops.value = nextStops
        mutableDestination.value = nextStops.last().coordinates
        mutableDestinationLabel.value = nextStops.last().label
        mutableAddingTripStop.value = false
        mutablePausedTrip.value = null
        mutableNextStopIndex.value = 0
        mutableRouteStopOffset.value = 0
        tripPreferences.edit().remove("paused").apply()
        mutableRoutes.value = null
        mutableRouteTrafficState.value = null
        mutableRouteError.value = null
        if (mutableManualOrigin.value != null || location.value != null) calculateRoute()
    }

    fun moveTripStop(fromIndex: Int, toIndex: Int) {
        pendingResumeStart = false
        cancelLaneEnrichment()
        val stops = mutableTripStops.value.toMutableList()
        if (fromIndex !in stops.indices || toIndex !in stops.indices) return
        val item = stops.removeAt(fromIndex)
        stops.add(toIndex, item)
        mutableTripStops.value = stops
        mutableNextStopIndex.value = 0
        mutableRouteStopOffset.value = 0
        mutableDestination.value = stops.lastOrNull()?.coordinates
        mutableDestinationLabel.value = stops.lastOrNull()?.label
        mutableRoutes.value = null
        if (mutableDestination.value != null) calculateRoute()
    }

    fun removeTripStop(index: Int) {
        pendingResumeStart = false
        cancelLaneEnrichment()
        val stops = mutableTripStops.value.toMutableList()
        if (index !in stops.indices) return
        stops.removeAt(index)
        mutableTripStops.value = stops
        mutableNextStopIndex.value = 0
        mutableRouteStopOffset.value = 0
        mutablePausedTrip.value = null
        tripPreferences.edit().remove("paused").apply()
        mutableDestination.value = stops.lastOrNull()?.coordinates
        mutableDestinationLabel.value = stops.lastOrNull()?.label
        mutableRoutes.value = null
        if (stops.isEmpty()) clearDestination() else calculateRoute()
    }
    fun setManualOrigin(coordinates: Coordinates?, label: String? = null) {
        cancelLaneEnrichment()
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
        requestLaneEnrichment(route)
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
        val destination = mutableTripStops.value.lastOrNull()?.coordinates ?: mutableDestination.value ?: return
        val stopOffset = mutableNextStopIndex.value.coerceIn(0, (mutableTripStops.value.size - 1).coerceAtLeast(0))
        val remainingStops = mutableTripStops.value.drop(stopOffset).ifEmpty {
            listOf(JourneyStop.create(mutableDestinationLabel.value ?: "Destination", destination))
        }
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
                val candidates = calculateTripCandidates(engine, origin, remainingStops, preferences)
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
                            if (remainingStops.size > 1) return@findAlternative null
                            val candidate = engine.calculateAlternative(origin, destination, current.profile, preferences, hint)
                                ?: return@findAlternative null
                            val closureMatches = permissibleDetourMatches(current, candidate, incidents) ?: return@findAlternative null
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
                mutableRouteStopOffset.value = stopOffset
                mutableRouteTrafficState.value = trafficState
                mutableRouteIndex.value = selectedRoutes.indexOfFirst { it.id == chosenId }.coerceAtLeast(0)
                selectedRoute()?.let(::requestLaneEnrichment)
                mutableJunctionPreview.value = JunctionPreviewStatus(
                    notice = recommendation.notice, snapshotDate = recommendation.bundledDate,
                    recommendedRouteId = recommendation.routes.firstOrNull()?.id,
                )
                if (pendingResumeStart) {
                    pendingResumeStart = false
                    mutableResumeStartRequest.value++
                }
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

    private suspend fun calculateTripCandidates(
        engine: ValhallaRoutingEngine,
        origin: Coordinates,
        stops: List<JourneyStop>,
        preferences: RoutingPreferences,
        departureHeading: Double? = null,
        firstProfile: dev.roadlogic.app.routing.RouteProfile? = null,
    ): RouteBundle {
        require(stops.isNotEmpty()) { "Add a destination to calculate this trip." }
        if (stops.size == 1 && departureHeading == null) {
            return engine.calculate(origin, stops.single().coordinates, preferences = preferences)
        }
        val optionsByLeg = mutableListOf<List<RoutePlan>>()
        var legOrigin = origin
        stops.forEachIndexed { index, stop ->
            val legRoutes = if (index == 0 && departureHeading != null) {
                engine.recover(
                    legOrigin, stop.coordinates,
                    firstProfile ?: dev.roadlogic.app.routing.RouteProfile.BALANCED,
                    preferences, departureHeading, alternatives = true,
                ).routes
            } else {
                engine.calculate(legOrigin, stop.coordinates, alternatives = 2, preferences = preferences).routes
            }
            optionsByLeg += legRoutes
            legOrigin = stop.coordinates
        }
        val combined = TripRouteComposer.compose(optionsByLeg)
        if (combined.isEmpty()) throw IOException("The routing service could not join the selected stops.")
        return RouteBundle(combined)
    }

    private fun routeLegAsPlan(route: RoutePlan, leg: RouteLeg): RoutePlan {
        val start = leg.startShapeIndex.coerceIn(0, route.points.lastIndex)
        val end = leg.endShapeIndex.coerceIn(start + 1, route.points.lastIndex)
        val points = route.points.subList(start, end + 1)
        val startDistance = (0 until start).sumOf { distanceBetween(route.points[it], route.points[it + 1]) }
        val endDistance = startDistance + (start until end).sumOf { distanceBetween(route.points[it], route.points[it + 1]) }
        val maneuvers = route.maneuvers.filter { it.beginShapeIndex in start..end }.map {
            it.copy(beginShapeIndex = it.beginShapeIndex - start, endShapeIndex = (it.endShapeIndex - start).coerceAtLeast(0))
        }
        return RoutePlan(
            id = "${route.id}-leg-${leg.index}",
            points = points,
            maneuvers = maneuvers,
            distanceMetres = leg.distanceMetres,
            durationSeconds = leg.durationSeconds,
            profile = route.profile,
            hasHighway = route.hasHighway,
            hasToll = route.hasToll,
            hasFerry = route.hasFerry,
            usesStockValhallaSpeeds = route.usesStockValhallaSpeeds,
            legs = listOf(RouteLeg(0, 0, points.lastIndex, leg.distanceMetres, leg.durationSeconds, leg.destination)),
            laneDecisions = route.laneDecisions.filter { it.distanceAlongMetres in startDistance..endDistance }
                .map { it.copy(distanceAlongMetres = it.distanceAlongMetres - startDistance) },
        )
    }

    private fun cancelRoutePlanning() {
        routingJob?.cancel()
        etaRefreshJob?.cancel()
        surveyRefreshJob?.cancel()
        recoveringRoute = false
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
        mutableNavigationMode.value = NavigationMode.GPS
        val now = SystemClock.elapsedRealtime()
        val course = travelCourse.update(fix, now)
        mutableTravelBearing.value = travelCourse.lastHeading
        val progress = tracker?.match(fix, course, now)
        mutableNavigationProgress.value = progress
        mutableAdaptiveLaneGuidance.value = progress?.let {
            calculateAdaptiveLaneGuidance(it, fix.speedMetresPerSecond, fix.accuracyMetres, settings.value.laneGuidancePreferences, fix.speedAccuracyMetresPerSecond)
        }
        voice.prepare()
        requestLaneEnrichment(route)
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
        if (mutablePausedTrip.value != null) {
            mutablePausedTrip.value = null
            tripPreferences.edit().remove("paused").apply()
        }
        return true
    }

    private fun startGpsProgress(route: RoutePlan) {
        voice.stop()
        spokenDirections.reset()
        laneGuidanceController.reset()
        val routeTracker = RouteProgressTracker(route)
        tracker = routeTracker
        signalWaitRecorder.start(route.signalDelay?.waits.orEmpty(), routeTracker.geometryLengthMetres)
    }

    private fun requestLaneEnrichment(route: RoutePlan) {
        if (route.laneDecisions.isNotEmpty()) {
            if (laneFetchRouteId != null && laneFetchRouteId != route.id) cancelLaneEnrichment()
            return
        }
        if (laneFetchJob?.isActive == true && laneFetchRouteId == route.id) return
        laneFetchJob?.cancel()
        laneFetchRouteId = route.id
        laneFetchJob = viewModelScope.launch {
            try {
                val decisions = try {
                    withTimeoutOrNull(18_000) {
                        ValhallaRoutingEngine(settings.value.routingServerUrl).loadLaneDecisions(route)
                    }.orEmpty()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    emptyList()
                }
                val selected = selectedRoute()?.takeIf { it.id == route.id } ?: return@launch
                if (decisions.isEmpty()) return@launch
                val enriched = selected.copy(laneDecisions = decisions)
                mutableRoutes.value = mutableRoutes.value?.let { bundle ->
                    bundle.copy(routes = bundle.routes.map { if (it.id == route.id) enriched else it })
                }
                if (isGpsNavigationActive) tracker?.updateEstimate(enriched)
            } finally {
                if (laneFetchRouteId == route.id) laneFetchRouteId = null
            }
        }
    }

    private fun cancelLaneEnrichment() {
        laneFetchJob?.cancel()
        laneFetchJob = null
        laneFetchRouteId = null
    }

    private fun guidanceServiceRunning() = NavigationForegroundService.state.value?.let {
        it.running && it.sessionId == gpsSessionId
    } == true

    private fun canSpeak() = guidanceServiceRunning() && settingsLoaded &&
        settings.value.spokenInstructions && !speechMuted && voiceCatalogue.value.voices.isNotEmpty()

    private fun updateGpsProgress(fix: LocationFix) {
        if (arrivalJob != null) return
        val now = SystemClock.elapsedRealtime()
        val course = travelCourse.update(fix, now)
        mutableTravelBearing.value = travelCourse.lastHeading
        val progress = tracker?.match(fix, course, now) ?: return
        mutableNavigationProgress.value = progress
        announcePassedTripStops(progress, speak = true)
        if (progress.completed && isUsableGuidanceFix(progress, fix, now)) {
            if (canSpeak() && voice.speak("You have arrived at your destination.", settings.value.voice) { finishArrival() }) {
                arrivalJob = viewModelScope.launch {
                    delay(8_000)
                    finishArrival()
                }
            } else finishArrival()
            return
        }
        if (!progress.positionUncertain && junctionSettings.value.let { it.enabled && it.learnWaits }) {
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
        if (progress.positionUncertain) {
            voice.stop()
            if (progress.offRoute && !mutableRouting.value && fix.isFresh(now) &&
                fix.accuracyMetres in 0f..35f && recoveryRetry.ready(now)) {
                recoverRoute(fix, course)
            }
        } else {
            if (recoveringRoute) cancelRoutePlanning()
            recoveryRetry.reset()
            mutableRouteError.value = null
            speakCurrentProgress()
        }
    }

    private fun RouteProgressTracker.match(fix: LocationFix, course: Double?, now: Long) =
        update(
            fix.coordinates, fix.accuracyMetres,
            headingDegrees = course, fixTimeMillis = fix.elapsedRealtimeMillis, fresh = fix.isFresh(now),
        )

    private fun announcePassedTripStops(progress: NavigationProgress, speak: Boolean) {
        if (progress.positionUncertain) return
        progress.arrivedLegIndices.forEach { routeLegIndex ->
            val globalStopIndex = mutableRouteStopOffset.value + routeLegIndex
            val stops = mutableTripStops.value
            if (globalStopIndex < stops.lastIndex) {
                mutableNextStopIndex.value = maxOf(mutableNextStopIndex.value, globalStopIndex + 1)
                val reached = stops[globalStopIndex]
                val next = stops[globalStopIndex + 1]
                mutableArrivalNotice.value = "Reached stop ${globalStopIndex + 1} of ${stops.size} · ${reached.label}. Continuing to ${next.label}."
                arrivalNoticeJob?.cancel()
                arrivalNoticeJob = viewModelScope.launch {
                    delay(12_000)
                    mutableArrivalNotice.value = null
                }
                if (speak && canSpeak()) voice.speak(
                    "You have arrived at ${reached.label}. Continue to ${next.label}.", settings.value.voice,
                )
            }
        }
    }

    private fun recoverRoute(fix: LocationFix, heading: Double?) {
        val destination = mutableDestination.value ?: return
        val current = selectedRoute() ?: return
        val stops = mutableTripStops.value
        val nextIndex = mutableNextStopIndex.value.coerceIn(0, (stops.size - 1).coerceAtLeast(0))
        val remainingStops = stops.drop(nextIndex).ifEmpty { listOf(JourneyStop.create(mutableDestinationLabel.value ?: "Destination", destination)) }
        val localLegIndex = (nextIndex - mutableRouteStopOffset.value).coerceAtLeast(0)
        val followingLegs = current.legs.drop(localLegIndex + 1).map { routeLegAsPlan(current, it) }
        val app = settings.value
        val junction = junctionSettings.value
        val crossings = crossTrafficSettings()
        val cachedTraffic = mutableRouteTrafficState.value
        val incidents = cachedTraffic?.matchesByRouteId?.values.orEmpty().flatten()
            .map { it.incident }.filter { it.expiresAtMillis > System.currentTimeMillis() }.distinctBy { it.id }
        cancelRoutePlanning()
        val requestId = routeRequestId
        recoveringRoute = true
        mutableRouting.value = true
        mutableRouteError.value = null
        routingJob = viewModelScope.launch {
            try {
                val engine = ValhallaRoutingEngine(
                    app.routingServerUrl, trafficLightAware = junction.enabled || crossings.enabled,
                    useStockValhallaSpeeds = junction.useStockValhallaSpeeds,
                )
                val routes = withTimeoutOrNull(6_500) {
                    val activeLegRoutes = engine.recover(
                        fix.coordinates, remainingStops.first().coordinates, current.profile, app.routingPreferences,
                        heading, alternatives = crossings.enabled || junction.enabled || incidents.isNotEmpty(),
                    )
                    if (followingLegs.isEmpty()) activeLegRoutes else {
                        RouteBundle(TripRouteComposer.compose(listOf(activeLegRoutes.routes) + followingLegs.map { listOf(it) }))
                    }
                } ?: throw IOException("Routing is taking longer than expected. Retrying shortly.")
                val open = withContext(Dispatchers.Default) {
                    routes.routes.filterNot { route ->
                        RouteTrafficMatcher.hasConfirmedClosure(RouteTrafficMatcher.match(route, incidents))
                    }
                }
                if (open.isEmpty()) throw IOException("The available routes use a reported road closure. Looking for another route.")
                val standard = RouteScorer.rank(open, app.routingPreferences)
                val fallback = if (crossings.enabled && standard.first().hasEarlyDoubleBack()) {
                    open.filterNot(RoutePlan::hasEarlyDoubleBack).filter {
                        it.durationSeconds <= standard.first().durationSeconds + crossings.maximumExtraMinutes * 60 &&
                            (!it.hasToll || standard.first().hasToll) && (!it.hasFerry || standard.first().hasFerry)
                    }.minByOrNull { it.durationSeconds } ?: standard.first()
                } else standard.first()
                val review = try {
                    withTimeoutOrNull(2_500) {
                        junctionPlanner.recommend(
                            open, standard, junction, crossings, app.routingPreferences,
                            allowOnline = false, junctionHorizonMetres = 1_800.0,
                            findAlternative = checkDetour@{ baseline, hint ->
                                if (remainingStops.size > 1) return@checkDetour null
                                val candidate = withTimeoutOrNull(1_500) {
                                    engine.calculateAlternative(fix.coordinates, destination, baseline.profile, app.routingPreferences, hint, heading)
                                } ?: return@checkDetour null
                                if (!candidate.leavesInDirection(heading)) return@checkDetour null
                                candidate.takeIf { permissibleDetourMatches(baseline, it, incidents) != null }
                            },
                        ) { approach, arrival -> signalWaitStore.expectedWait(approach, arrival, junction.defaultWaitSeconds) }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                val revised = review?.routes?.firstOrNull()?.takeUnless {
                    crossings.enabled && it.hasEarlyDoubleBack() && !fallback.hasEarlyDoubleBack()
                } ?: fallback
                val matchedTraffic = cachedTraffic?.let {
                    withContext(Dispatchers.Default) { RouteTrafficMatcher.match(revised, incidents) }
                }
                if (requestId != routeRequestId || !isGpsNavigationActive) return@launch
                val latest = location.value
                if (latest != null && latest.isFresh(SystemClock.elapsedRealtime()) && latest.accuracyMetres in 0f..30f &&
                    distanceBetween(fix.coordinates, latest.coordinates) > 25) {
                    val latestProgress = RouteProgressTracker(revised).match(latest, null, SystemClock.elapsedRealtime())
                    if (latestProgress.positionUncertain) throw IOException("Your position changed. Finding a route ahead.")
                }
                mutableRoutes.value = RouteBundle(listOf(revised))
                mutableRouteIndex.value = 0
                mutableRouteStopOffset.value = mutableNextStopIndex.value
                mutableRouteTrafficState.value = cachedTraffic?.copy(
                    matchesByRouteId = mapOf(revised.id to matchedTraffic.orEmpty()),
                )
                mutableJunctionPreview.value = JunctionPreviewStatus(
                    notice = review?.notice ?: if (review == null && (junction.enabled || crossings.enabled)) {
                        "Using router directions while junction details are unavailable."
                    } else null,
                    snapshotDate = review?.bundledDate,
                )
                startGpsProgress(revised)
                requestLaneEnrichment(revised)
                recoveringRoute = false
                recoveryRetry.reset()
                mutableRouting.value = false
                location.value?.let(::updateGpsProgress)
                refreshRecoveryEta(revised, requestId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (requestId == routeRequestId) {
                    val wait = (error as? RouteHttpFailure)?.takeIf { it.code == 429 || it.code == 503 }
                        ?.let { (it.retryAfterSeconds ?: 30) * 1_000 }
                    recoveryRetry.failed(SystemClock.elapsedRealtime(), wait)
                    mutableRouteError.value = error.message ?: "Finding another route."
                }
            } finally {
                if (requestId == routeRequestId) {
                    recoveringRoute = false
                    mutableRouting.value = false
                }
            }
        }
    }

    private suspend fun permissibleDetourMatches(
        baseline: RoutePlan,
        candidate: RoutePlan,
        incidents: List<TrafficIncident>,
    ): List<MatchedTrafficIncident>? = withContext(Dispatchers.Default) {
        if ((!baseline.hasToll && candidate.hasToll) || (!baseline.hasFerry && candidate.hasFerry)) return@withContext null
        val matches = RouteTrafficMatcher.match(candidate, incidents)
        if (RouteTrafficMatcher.hasConfirmedClosure(matches)) return@withContext null
        val zones = roadZoneData.value ?: return@withContext matches
        val existing = RoadZoneMatcher.warningsForRoute(baseline, zones).mapTo(hashSetOf()) { it.zoneId }
        matches.takeUnless { RoadZoneMatcher.warningsForRoute(candidate, zones).any { zone -> zone.zoneId !in existing } }
    }

    private fun refreshRecoveryEta(route: RoutePlan, requestId: Int) {
        etaRefreshJob = viewModelScope.launch {
            val updated = try {
                roadAttributesRepository.estimateRoutes(listOf(route)).single()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@launch
            }
            if (requestId == routeRequestId && isGpsNavigationActive && selectedRoute()?.id == route.id) {
                tracker?.updateEstimate(updated)
                mutableRoutes.value = RouteBundle(listOf(updated))
            }
        }
    }

    private fun speakCurrentProgress() {
        if (!canSpeak() || mutableRouting.value || arrivalJob != null) return
        val progress = mutableNavigationProgress.value ?: return
        val fix = location.value ?: return
        spokenDirections.update(progress, fix, settings.value.units, SystemClock.elapsedRealtime(),
            laneAdviceEnabled = settings.value.laneGuidancePreferences.enabled)?.let {
            voice.speak(it.text, settings.value.voice)
        }
    }

    private fun finishArrival() {
        val arrived = mutableNavigationProgress.value?.takeIf { it.completed } ?: return
        stopNavigation()
        mutableNavigationProgress.value = arrived
    }

    fun pauseTrip() {
        val stops = mutableTripStops.value
        if (stops.isEmpty()) return
        val saved = PausedTrip(stops, mutableNextStopIndex.value.coerceIn(stops.indices))
        mutablePausedTrip.value = saved
        tripPreferences.edit().putString("paused", com.google.gson.Gson().toJson(saved)).apply()
        pendingResumeStart = false
        stopNavigation()
    }

    fun resumeTrip() {
        val saved = mutablePausedTrip.value ?: return
        val fix = location.value
        if (fix == null) {
            mutableRouteError.value = "Waiting for your current location before resuming the trip."
            return
        }
        mutableTripStops.value = saved.stops
        mutableNextStopIndex.value = saved.nextStopIndex.coerceIn(saved.stops.indices)
        mutableDestination.value = saved.stops.last().coordinates
        mutableDestinationLabel.value = saved.stops.last().label
        mutableManualOrigin.value = null
        pendingResumeStart = true
        calculateRouteWithPreferences(fix.coordinates, settings.value.routingPreferences)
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
                val progress = simulationTracker.update(point, 5f)
                mutableSimulatedFix.value = LocationFix(point, 5f, speed, progress.routeBearingDegrees?.toFloat())
                mutableNavigationProgress.value = progress
                announcePassedTripStops(progress, speak = false)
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
        travelCourse.reset()
        mutableTravelBearing.value = null
        recoveryRetry.reset()
        etaRefreshJob?.cancel()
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
            maneuverKey = progress.laneDecisionKey ?: progress.maneuverKey,
            distanceToManeuverMetres = progress.laneDecisionDistanceMetres ?: progress.distanceToManeuverMetres,
            followingJunctionDistanceMetres = progress.followingJunctionDistanceMetres,
            measuredSpeedMetresPerSecond = speedMetresPerSecond,
            accuracyMetres = accuracyMetres,
            laneCount = (progress.laneGuidance ?: laneGuidance)?.lanes?.size ?: 0,
            isRoundabout = maneuver?.isRoundabout == true,
            motorwaySplit = maneuver?.type in 17..24,
            hasUsableLaneData = (progress.laneGuidance ?: laneGuidance)?.confidence?.let { it != LaneConfidence.LOW } == true,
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
        cancelLaneEnrichment()
        arrivalNoticeJob?.cancel()
    }

    class Factory(private val context: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(context.applicationContext) as T
    }
}
