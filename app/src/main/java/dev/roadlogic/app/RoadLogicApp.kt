package dev.roadlogic.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.roadlogic.app.junctions.JunctionSettings
import dev.roadlogic.app.junctions.CrossTrafficSettings
import dev.roadlogic.app.routing.RoutingMode
import dev.roadlogic.app.search.DestinationSearchState
import dev.roadlogic.app.zones.RoadZoneMatcher
import dev.roadlogic.app.zones.RoadZoneWarning
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun RoadLogicApp(
    model: AppViewModel,
    hasLocationPermission: Boolean,
    requestLocationPermission: () -> Unit,
    startGpsNavigation: () -> Unit,
    stopGuidance: () -> Unit,
) {
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    if (settingsOpen) {
        val closeSettings = {
            settingsOpen = false
            model.refreshRoutePreviewAfterSettings()
        }
        BackHandler(onBack = closeSettings)
        SettingsScreen(model, onBack = closeSettings)
    } else {
        MapScreen(model, hasLocationPermission, requestLocationPermission, startGpsNavigation, stopGuidance, onSettings = { settingsOpen = true })
    }
}

@Composable
private fun MapScreen(
    model: AppViewModel,
    hasLocationPermission: Boolean,
    requestLocationPermission: () -> Unit,
    startGpsNavigation: () -> Unit,
    stopGuidance: () -> Unit,
    onSettings: () -> Unit,
) {
    val fix by model.location.collectAsStateWithLifecycle()
    val mappedSignals by model.mappedSignals.collectAsStateWithLifecycle()
    val junctionDataLoading by model.junctionDataLoading.collectAsStateWithLifecycle()
    val junctionDataError by model.junctionDataError.collectAsStateWithLifecycle()
    val signalCoverage by model.signalCoverage.collectAsStateWithLifecycle()
    val destination by model.destination.collectAsStateWithLifecycle()
    val destinationLabel by model.destinationLabel.collectAsStateWithLifecycle()
    val searchForStart by model.searchForStart.collectAsStateWithLifecycle()
    val placeSearchQuery by model.placeSearchQuery.collectAsStateWithLifecycle()
    val placeSearchState by model.placeSearchState.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val roadZoneData by model.roadZoneData.collectAsStateWithLifecycle()
    val locationAvailable by model.locationAvailable.collectAsStateWithLifecycle()
    val routeBundle by model.routes.collectAsStateWithLifecycle()
    val routeIndex by model.routeIndex.collectAsStateWithLifecycle()
    val junctionPreview by model.junctionPreview.collectAsStateWithLifecycle()
    val navigationMode by model.navigationMode.collectAsStateWithLifecycle()
    val navigationProgress by model.navigationProgress.collectAsStateWithLifecycle()
    val adaptiveLaneGuidance by model.adaptiveLaneGuidance.collectAsStateWithLifecycle()
    val simulatedFix by model.simulatedFix.collectAsStateWithLifecycle()
    val selectedRoute = routeBundle?.routes?.getOrNull(routeIndex)
    var routeZoneWarnings by remember { mutableStateOf<List<RoadZoneWarning>>(emptyList()) }
    LaunchedEffect(selectedRoute, roadZoneData, settings.showRoadZones) {
        routeZoneWarnings = if (settings.showRoadZones && selectedRoute != null && roadZoneData != null) {
            withContext(Dispatchers.Default) { RoadZoneMatcher.warningsForRoute(selectedRoute, roadZoneData!!) }
        } else emptyList()
    }
    var latitude by rememberSaveable { mutableStateOf("") }
    var longitude by rememberSaveable { mutableStateOf("") }
    var invalidCoordinates by remember { mutableStateOf(false) }
    var enteringCoordinates by rememberSaveable { mutableStateOf(false) }
    var panelsCollapsed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(searchForStart) { if (searchForStart) panelsCollapsed = false }

    Box(Modifier.fillMaxSize()) {
        MapSurface(
            modifier = Modifier.fillMaxSize(),
            theme = settings.theme,
            signals = mappedSignals,
            location = simulatedFix ?: fix,
            destination = destination,
            route = selectedRoute,
            zoneGeoJson = roadZoneData?.geoJson.takeIf { settings.showRoadZones },
            onViewportChanged = model::loadSignalsForMap,
            signalStatus = junctionDataError,
            signalCoverage = signalCoverage,
            signalsLoading = junctionDataLoading,
            onRetrySignals = model::retrySignalsForMap,
            followNavigation = navigationMode != NavigationMode.NONE,
            onDestinationSelected = model::selectDestination,
        )

        Card(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelHandle(panelsCollapsed) { panelsCollapsed = it }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (navigationProgress != null) NavigationBanner(navigationProgress!!, settings.units, adaptiveLaneGuidance)
                        else {
                            Text("RoadLogic", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("Search or select a destination on the map", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    OutlinedButton(onClick = onSettings) { Text("Settings") }
                }
                if (!panelsCollapsed && navigationProgress == null) {
                    if (searchForStart) TextButton(onClick = { model.searchForStart.value = false; model.updatePlaceSearchQuery("") }) { Text("Back to destination search") }
                    OutlinedTextField(
                        value = placeSearchQuery,
                        onValueChange = model::updatePlaceSearchQuery,
                        label = { Text(if (searchForStart) "Search starting place" else "Search destination") },
                        placeholder = { Text("e.g. Coventry or B1 1BB") },
                        singleLine = true,
                        trailingIcon = {
                            if (placeSearchQuery.isNotEmpty()) {
                                TextButton(onClick = { model.updatePlaceSearchQuery("") }) { Text("Clear") }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    when (val searchState = placeSearchState) {
                        DestinationSearchState.Idle -> Unit
                        DestinationSearchState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        DestinationSearchState.Empty -> Text("No places found. Try a different search.", style = MaterialTheme.typography.bodySmall)
                        DestinationSearchState.Unavailable -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Online search unavailable. Check your connection or try again later.", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = model::retryPlaceSearch) { Text("Retry") }
                        }
                        is DestinationSearchState.Results -> Column(
                            Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
                        ) {
                            searchState.places.forEach { result ->
                                TextButton(
                                    onClick = { model.selectSearchResult(result) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(result.title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                                        result.subtitle?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        Card(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                PanelHandle(panelsCollapsed) { panelsCollapsed = it }
                if (panelsCollapsed) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        val preview = routeBundle?.routes?.getOrNull(routeIndex)
                        Text(preview?.let { "${formatDistance(it.distanceMetres, settings.units)} · ${formatDuration(it.estimatedDurationSeconds)}" } ?: "Route details", style = MaterialTheme.typography.titleMedium)
                        val summary = when {
                            junctionPreview.checkingCrossings -> "Checking for fewer difficult crossings…"
                            preview?.crossTraffic?.dataAvailable == true -> {
                                val count = preview.crossTraffic.junctionCount
                                "$count mapped difficult crossing${if (count == 1) "" else "s"}"
                            }
                            else -> "Swipe up for route details"
                        }
                        Text(summary, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasLocationPermission) {
                    Text("Location is off. You can still choose a destination on the map.")
                    Button(onClick = requestLocationPermission) { Text("Use my location") }
                } else if (!locationAvailable) {
                    Text("Location is unavailable. Check device location services.")
                } else {
                    Text("Current location: ${fix?.coordinates?.display() ?: "Finding position…"}")
                }

                if (destination != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Destination: ${destinationLabel ?: destination!!.display()}", modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = model::clearDestination) { Text("Clear") }
                    }
                } else if (!enteringCoordinates) {
                    OutlinedButton(onClick = { enteringCoordinates = true }) { Text("Enter coordinates") }
                }
                if (enteringCoordinates) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = latitude,
                            onValueChange = { latitude = it; invalidCoordinates = false },
                            label = { Text("Latitude") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedTextField(
                            value = longitude,
                            onValueChange = { longitude = it; invalidCoordinates = false },
                            label = { Text("Longitude") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    if (invalidCoordinates) Text("Enter valid decimal latitude and longitude.", color = MaterialTheme.colorScheme.error)
                    Button(onClick = {
                        val chosen = Coordinates.parse(latitude, longitude)
                        if (chosen == null) invalidCoordinates = true else {
                            model.selectDestination(chosen)
                            enteringCoordinates = false
                        }
                    }) { Text("Set destination") }
                }
                if (destination != null) RoutePanel(model, fix, settings.units, startGpsNavigation, stopGuidance, routeZoneWarnings)
                val linkStyles = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary))
                Text(buildAnnotatedString {
                    append("Map © OpenStreetMap contributors · OpenFreeMap · ")
                    withLink(LinkAnnotation.Url("https://www.openstreetmap.org/fixthemap", linkStyles)) {
                        append("Fix the map")
                    }
                }, style = MaterialTheme.typography.labelSmall)
            }
                }
            }
        }
    }
}

@Composable
private fun PanelHandle(collapsed: Boolean, onCollapsed: (Boolean) -> Unit) {
    var dragDistance by remember { mutableStateOf(0f) }
    TextButton(
        onClick = { onCollapsed(!collapsed) },
        modifier = Modifier.fillMaxWidth().draggable(
            orientation = Orientation.Vertical,
            state = rememberDraggableState { dragDistance += it },
            onDragStarted = { dragDistance = 0f },
            onDragStopped = {
                if (dragDistance > 30f) onCollapsed(true)
                else if (dragDistance < -30f) onCollapsed(false)
            },
        ),
    ) { Text(if (collapsed) "━━  Show panels" else "━━  Swipe down to view map") }
}

@Composable
private fun SettingsScreen(model: AppViewModel, onBack: () -> Unit) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val junctionSettings by model.junctionSettings.collectAsStateWithLifecycle()
    var routingServerDraft by rememberSaveable { mutableStateOf(settings.routingServerUrl) }
    var geoapifyKey by remember { mutableStateOf("") }
    var photonServerDraft by rememberSaveable { mutableStateOf(settings.photonServerUrl) }
    var routingPreferencesDraft by remember(settings.routingPreferences) { mutableStateOf(settings.routingPreferences) }
    var laneGuidancePreferencesDraft by remember(settings.laneGuidancePreferences) { mutableStateOf(settings.laneGuidancePreferences) }
    LaunchedEffect(settings.routingServerUrl) { routingServerDraft = settings.routingServerUrl }
    LaunchedEffect(settings.photonServerUrl) { photonServerDraft = settings.photonServerUrl }
    Scaffold(topBar = {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("Back") }
            Spacer(Modifier.width(16.dp))
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MapTheme.entries.forEach { option ->
                    FilterChip(selected = settings.theme == option, onClick = { model.setTheme(option) }, label = { Text(option.name.lowercase().replaceFirstChar(Char::uppercase)) })
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(settings.showRoadZones, { model.setShowRoadZones(it) })
                Text("Show congestion and clean-air zone borders and route warnings")
            }
            Text("Boundaries are stored on the phone. Warnings do not determine whether your vehicle must pay; check current scheme and vehicle rules.",
                style = MaterialTheme.typography.bodySmall)
            Text("Road units", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DistanceUnits.entries.forEach { option ->
                    FilterChip(selected = settings.units == option, onClick = { model.setUnits(option) }, label = { Text(if (option == DistanceUnits.IMPERIAL) "Miles / mph" else "Kilometres / km/h") })
                }
            }
            Text("Junction Preferences", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(junctionSettings.enabled, { model.setJunctionSettings(junctionSettings.copy(enabled = it)) })
                Text("Account for traffic-light delays")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = junctionSettings.preferRoundabouts,
                    onCheckedChange = { model.setJunctionSettings(junctionSettings.copy(preferRoundabouts = it)) },
                    enabled = junctionSettings.enabled || junctionSettings.avoidCrossTraffic,
                )
                Text("Prefer unsignalised roundabouts")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = junctionSettings.avoidCrossTraffic,
                    onCheckedChange = { model.setJunctionSettings(junctionSettings.copy(avoidCrossTraffic = it)) },
                )
                Text("Avoid difficult busy-road crossings")
            }
            if (junctionSettings.avoidCrossTraffic) {
                Text("Maximum extra realistic journey time · ${junctionSettings.crossTrafficMaximumExtraMinutes} min")
                Slider(
                    value = junctionSettings.crossTrafficMaximumExtraMinutes.toFloat(),
                    onValueChange = {
                        model.setJunctionSettings(junctionSettings.copy(crossTrafficMaximumExtraMinutes = it.roundToInt()))
                    },
                    valueRange = 0f..CrossTrafficSettings.MAX_EXTRA_MINUTES.toFloat(),
                    steps = CrossTrafficSettings.MAX_EXTRA_MINUTES - 1,
                )
                Text(
                    "This assumes left-hand traffic, such as in the UK or Ireland. Turn it off in right-hand-traffic countries. RoadLogic checks mapped road connections and avoids right turns out of minor roads and straight crossings of busy two-way roads. Signals, one-way exits, roundabouts and mapped two-stage crossings are allowed. Residential streets are not treated as busy from road class alone.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("RoadLogic downloads the DfT count-point index once, then can match historic hourly surveys to nearby OSM roads with the same road number. It requests matched count-point IDs, not route coordinates. Matching direction, hour and weekday are used when available; otherwise it falls back to road class, lane count and local time. This is historical data, not live traffic.",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (junctionSettings.enabled) {
                Text("Expected wait per signal junction · ${junctionSettings.defaultWaitSeconds} sec")
                Slider(
                    value = junctionSettings.defaultWaitSeconds.toFloat(),
                    onValueChange = { model.setJunctionSettings(junctionSettings.copy(defaultWaitSeconds = it.roundToInt())) },
                    valueRange = 0f..JunctionSettings.MAX_WAIT_SECONDS.toFloat(),
                    steps = JunctionSettings.MAX_WAIT_SECONDS - 1,
                )
                Text("The default 15 sec assumes a 27 sec wait when you hit red and about a 56% chance of hitting red. Adjust it for your journeys.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Maximum extra router time · ${junctionSettings.extraMinutes} min")
                Slider(
                    value = junctionSettings.extraMinutes.toFloat(),
                    onValueChange = { model.setJunctionSettings(junctionSettings.copy(extraMinutes = it.roundToInt())) },
                    valueRange = 0f..JunctionSettings.MAX_EXTRA_MINUTES.toFloat(),
                    steps = JunctionSettings.MAX_EXTRA_MINUTES - 1,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(junctionSettings.learnWaits, {
                        model.setJunctionSettings(junctionSettings.copy(learnWaits = it))
                    })
                    Text("Learn signal waits from GPS journeys")
                }
                Text("Optional. RoadLogic keeps average waits on this device by approach, time of day and weekday.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = model::clearSignalWaitHistory) { Text("Clear learned signal waits") }
            }
            if ((junctionSettings.enabled || junctionSettings.avoidCrossTraffic) &&
                !settings.routingServerUrl.trimEnd('/').equals("https://valhalla1.openstreetmap.de", ignoreCase = true)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(junctionSettings.useStockValhallaSpeeds, {
                        model.setJunctionSettings(junctionSettings.copy(useStockValhallaSpeeds = it))
                    })
                    Text("Use base road speeds on this stock Valhalla server")
                }
                Text("The cross-traffic preference uses bounded OSM road topology and DfT historic hourly surveys where road number, location, direction and time match. Missing, old or incomplete surveys fall back to a road-class and local-time estimate; there is no live traffic-speed feed. The detour limit includes the estimated waiting time when RoadLogic can identify a static Valhalla baseline.",
                    style = MaterialTheme.typography.bodySmall)
            }
            Text("Routing mode", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(RoutingMode.FASTEST, RoutingMode.BALANCED).forEach { mode ->
                    FilterChip(
                        selected = routingPreferencesDraft.mode == mode,
                        onClick = { routingPreferencesDraft = routingPreferencesDraft.copy(mode = mode) },
                        label = { Text(if (mode == RoutingMode.FASTEST) "Fastest" else "Balanced") },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(RoutingMode.MAIN_ROADS_PREFERRED, RoutingMode.SHORTEST).forEach { mode ->
                    FilterChip(
                        selected = routingPreferencesDraft.mode == mode,
                        onClick = { routingPreferencesDraft = routingPreferencesDraft.copy(mode = mode) },
                        label = { Text(if (mode == RoutingMode.MAIN_ROADS_PREFERRED) "Main roads" else "Shortest") },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val mode = RoutingMode.CUSTOM
                FilterChip(
                    selected = routingPreferencesDraft.mode == mode,
                    onClick = { routingPreferencesDraft = routingPreferencesDraft.copy(mode = mode) },
                    label = { Text("Custom") },
                )
            }
            Text("Additional time allowed for Balanced and Main roads: ${routingPreferencesDraft.maximumExtraMinutes.toInt()} min and ${(routingPreferencesDraft.maximumExtraFraction * 100).toInt()}% maximum", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = routingPreferencesDraft.maximumExtraMinutes.toFloat(),
                onValueChange = { routingPreferencesDraft = routingPreferencesDraft.copy(maximumExtraMinutes = it.toDouble()) },
                valueRange = 0f..20f,
            )
            Slider(
                value = routingPreferencesDraft.maximumExtraFraction.toFloat(),
                onValueChange = { routingPreferencesDraft = routingPreferencesDraft.copy(maximumExtraFraction = it.toDouble()) },
                valueRange = 0f..0.25f,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(routingPreferencesDraft.avoidTolls, onCheckedChange = { routingPreferencesDraft = routingPreferencesDraft.copy(avoidTolls = it) })
                Text("Avoid toll roads")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(routingPreferencesDraft.avoidFerries, onCheckedChange = { routingPreferencesDraft = routingPreferencesDraft.copy(avoidFerries = it) })
                Text("Avoid ferries")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(routingPreferencesDraft.discourageLivingStreets, onCheckedChange = { routingPreferencesDraft = routingPreferencesDraft.copy(discourageLivingStreets = it) })
                Text("Discourage residential shortcuts")
            }
            if (routingPreferencesDraft.mode == RoutingMode.CUSTOM) {
                Text("Junction penalty: ${routingPreferencesDraft.customManeuverPenaltySeconds.toInt()} sec per manoeuvre", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = routingPreferencesDraft.customManeuverPenaltySeconds.toFloat(),
                    onValueChange = { routingPreferencesDraft = routingPreferencesDraft.copy(customManeuverPenaltySeconds = it.toDouble()) },
                    valueRange = 0f..60f,
                )
                Text("Minor-road penalty: ${routingPreferencesDraft.customMinorRoadPenaltySeconds.toInt()} sec", style = MaterialTheme.typography.bodyMedium)
                Slider(
                    value = routingPreferencesDraft.customMinorRoadPenaltySeconds.toFloat(),
                    onValueChange = { routingPreferencesDraft = routingPreferencesDraft.copy(customMinorRoadPenaltySeconds = it.toDouble()) },
                    valueRange = 0f..300f,
                )
            }
            Text("Minimum traffic reroute saving: ${routingPreferencesDraft.rerouteSavingMinutes.toInt()} min", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = routingPreferencesDraft.rerouteSavingMinutes.toFloat(),
                onValueChange = { routingPreferencesDraft = routingPreferencesDraft.copy(rerouteSavingMinutes = it.toDouble()) },
                valueRange = 0f..10f,
            )
            Text("Traffic reports", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(settings.trafficEnabled, onCheckedChange = model::setTrafficEnabled)
                Text("Fetch TfL road disruption reports while planning routes")
            }
            Text("Optional. When enabled, RoadLogic sends major-road identifiers from route instructions to TfL. It does not send your precise location to TfL. Coverage is limited to TfL-listed London roads. This feed contains incidents and closures, not live speeds; route ETAs remain Valhalla estimates. TfL coverage, licensing, and API quota may change.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { model.setRoutingPreferences(routingPreferencesDraft) }) { Text("Save routing preferences") }
            Text("Lane guidance", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(laneGuidancePreferencesDraft.enabled, onCheckedChange = { laneGuidancePreferencesDraft = laneGuidancePreferencesDraft.copy(enabled = it) })
                Text("Show lane guidance when lane data is available")
            }
            Text("Base preparation time: ${laneGuidancePreferencesDraft.preparationTimeSeconds.toInt()} sec", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = laneGuidancePreferencesDraft.preparationTimeSeconds.toFloat(),
                onValueChange = { laneGuidancePreferencesDraft = laneGuidancePreferencesDraft.copy(preparationTimeSeconds = it.toDouble()) },
                valueRange = 20f..180f,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(laneGuidancePreferencesDraft.alwaysShowUpcoming, onCheckedChange = { laneGuidancePreferencesDraft = laneGuidancePreferencesDraft.copy(alwaysShowUpcoming = it) })
                Text("Always show upcoming lane information")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(laneGuidancePreferencesDraft.complexityAdjustmentEnabled, onCheckedChange = { laneGuidancePreferencesDraft = laneGuidancePreferencesDraft.copy(complexityAdjustmentEnabled = it) })
                Text("Adjust timing for junction complexity")
            }
            Text("Lane diagram size: ${(laneGuidancePreferencesDraft.diagramScale * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
            Slider(
                value = laneGuidancePreferencesDraft.diagramScale.toFloat(),
                onValueChange = { laneGuidancePreferencesDraft = laneGuidancePreferencesDraft.copy(diagramScale = it.toDouble()) },
                valueRange = 0.75f..1.5f,
            )
            Text("Simple junctions use a shorter lead time; complex junctions add 30 seconds. Decision points are estimated from maneuver distance.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { model.setLaneGuidancePreferences(laneGuidancePreferencesDraft) }) { Text("Save lane guidance") }
            Text("Development routing server", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = routingServerDraft,
                onValueChange = { routingServerDraft = it },
                label = { Text("Valhalla URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { model.setRoutingServerUrl(routingServerDraft) }) { Text("Save routing server") }
            Text("Route requests send the start and destination coordinates to this server. The default uses the public FOSSGIS Valhalla demo for light personal testing; availability is not guaranteed.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(value = geoapifyKey, onValueChange = { geoapifyKey = it }, label = { Text("Optional Geoapify API key") }, modifier = Modifier.fillMaxWidth())
            Button(onClick = { model.setGeoapifyKey(geoapifyKey) }) { Text("Save Geoapify key") }
            Text("Photon place search server", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = photonServerDraft,
                onValueChange = { photonServerDraft = it },
                label = { Text("Photon URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { model.setPhotonServerUrl(photonServerDraft) }) { Text("Save Photon server") }
            Text("Default: https://photon.komoot.io. No server installation is required. Search text is sent to the provider. Public Photon is for light personal use and has no availability guarantee.", style = MaterialTheme.typography.bodySmall)
            Text("The viewed map area is requested from OpenFreeMap. No account or analytics are required.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
