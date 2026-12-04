package dev.roadlogic.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.roadlogic.app.search.DestinationSearchState
import dev.roadlogic.app.search.GeocodingResult
import dev.roadlogic.app.zones.RoadZoneMatcher
import dev.roadlogic.app.zones.RoadZoneWarning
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
    val tripStops by model.tripStops.collectAsStateWithLifecycle()
    val pausedTrip by model.pausedTrip.collectAsStateWithLifecycle()
    val addingTripStop by model.addingTripStop.collectAsStateWithLifecycle()
    val nextStopIndex by model.nextStopIndex.collectAsStateWithLifecycle()
    val arrivalNotice by model.arrivalNotice.collectAsStateWithLifecycle()
    val resumeStartRequest by model.resumeStartRequest.collectAsStateWithLifecycle()
    val searchForStart by model.searchForStart.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val roadZoneData by model.roadZoneData.collectAsStateWithLifecycle()
    val locationAvailable by model.locationAvailable.collectAsStateWithLifecycle()
    val routes by model.routes.collectAsStateWithLifecycle()
    val routeIndex by model.routeIndex.collectAsStateWithLifecycle()
    val routing by model.routing.collectAsStateWithLifecycle()
    val routeError by model.routeError.collectAsStateWithLifecycle()
    val navigationMode by model.navigationMode.collectAsStateWithLifecycle()
    val progress by model.navigationProgress.collectAsStateWithLifecycle()
    val laneGuidance by model.adaptiveLaneGuidance.collectAsStateWithLifecycle()
    val simulatedFix by model.simulatedFix.collectAsStateWithLifecycle()
    val travelBearing by model.travelBearing.collectAsStateWithLifecycle()
    var recentreRequest by remember { mutableIntStateOf(0) }
    val selectedRoute = routes?.routes?.getOrNull(routeIndex)
    LaunchedEffect(resumeStartRequest) {
        if (resumeStartRequest > 0) startGpsNavigation()
    }
    val driving = navigationMode != NavigationMode.NONE || progress?.completed == true
    var routeDetailsExpanded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(destination) { routeDetailsExpanded = false }
    LaunchedEffect(routeError) { if (routeError != null) routeDetailsExpanded = true }
    var zoneWarnings by remember(selectedRoute) { mutableStateOf<List<RoadZoneWarning>>(emptyList()) }
    LaunchedEffect(selectedRoute, roadZoneData, settings.showRoadZones) {
        val route = selectedRoute
        val zones = roadZoneData
        zoneWarnings = if (settings.showRoadZones && route != null && zones != null) {
            withContext(Dispatchers.Default) { RoadZoneMatcher.warningsForRoute(route, zones) }
        } else emptyList()
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val searching = !driving && (searchOpen || searchForStart)
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    fun closeSearch() {
        keyboard?.hide()
        focusManager.clearFocus()
        searchOpen = false
        model.searchForStart.value = false
        model.cancelAddingTripStop()
        model.updatePlaceSearchQuery("")
    }
    BackHandler(enabled = searching) { closeSearch() }

    Box(Modifier.fillMaxSize()) {
        MapSurface(
            modifier = Modifier.fillMaxSize(),
            theme = settings.theme,
            signals = mappedSignals,
            location = simulatedFix ?: fix,
            destination = destination,
            route = selectedRoute,
            tripStops = tripStops,
            navigationProgress = progress,
            zoneGeoJson = roadZoneData?.geoJson.takeIf { settings.showRoadZones },
            onViewportChanged = { bounds -> if (!driving) model.loadSignalsForMap(bounds) },
            signalStatus = junctionDataError,
            signalCoverage = signalCoverage,
            signalsLoading = junctionDataLoading,
            onRetrySignals = model::retrySignalsForMap,
            followNavigation = navigationMode != NavigationMode.NONE,
            travelBearing = if (navigationMode == NavigationMode.SIMULATION) simulatedFix?.bearingDegrees?.toDouble()
                else travelBearing ?: progress?.routeBearingDegrees,
            recentreRequest = recentreRequest,
            showSignalStatus = !driving && !searching && destination == null,
            onDestinationSelected = { point ->
                if (!driving) {
                    if (searchForStart) model.setManualOrigin(point, "Map pin")
                    else if (addingTripStop) model.addTripStop(point)
                    else model.selectDestination(point)
                    closeSearch()
                }
            },
        )

        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(horizontal = 12.dp)) {
            val controlWidth = Modifier.widthIn(max = 580.dp).fillMaxWidth()
            val detailsHeight = maxHeight * 0.48f
            val currentFix = simulatedFix ?: fix
            if (driving) {
                val status = when {
                    arrivalNotice != null -> arrivalNotice
                    progress?.completed == true -> destinationLabel
                    routing -> "Recalculating route…"
                    progress?.offRoute == true -> routeError ?: "Finding a route ahead…"
                    currentFix != null && (!currentFix.accuracyMetres.isFinite() || currentFix.accuracyMetres > 50f) -> "Waiting for a more accurate GPS signal"
                    else -> null
                }
                NavigationBanner(progress, settings.units, laneGuidance, status,
                    Modifier.align(Alignment.TopCenter).padding(top = 10.dp).then(controlWidth))
                Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).then(controlWidth)) {
                    if (currentFix != null && progress?.completed != true) {
                        RecentreButton({ recentreRequest++ }, Modifier.align(Alignment.End))
                    }
                    MapCredit()
                    DrivingSummary(
                        progress = progress,
                        fix = currentFix,
                        units = settings.units,
                        mode = navigationMode,
                        speechEnabled = settings.spokenInstructions,
                        nextStopLabel = tripStops.getOrNull(nextStopIndex)?.label,
                        finalArrivalMillis = progress?.estimatedArrivalMillis.takeIf { tripStops.size > 1 },
                        onMute = { model.setSpokenInstructions(!settings.spokenInstructions) },
                        onPause = model::pauseTrip,
                        onStop = stopGuidance,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                val top = Modifier.align(Alignment.TopCenter).padding(top = 10.dp).then(controlWidth)
                if (searching) {
                    SearchPanel(
                        model = model,
                        choosingOrigin = searchForStart,
                        onClose = ::closeSearch,
                        onSelection = { result -> model.selectSearchResult(result); closeSearch() },
                        maxResultsHeight = (maxHeight * 0.5f).coerceAtMost(280.dp),
                        modifier = top,
                    )
                } else {
                    Surface(top, shape = RoundedCornerShape(16.dp), tonalElevation = 2.dp, shadowElevation = 5.dp) {
                        Row(Modifier.padding(horizontal = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { searchOpen = true }, modifier = Modifier.weight(1f)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    SearchIcon()
                            Text(if (addingTripStop) "Search a stop" else "Search destination", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                }
                            }
                            TextButton(onClick = onSettings) { Text("Settings") }
                        }
                    }
                }

                Column(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).then(controlWidth)) {
                    if (!searching) {
                        val point = destination
                        if (fix != null && hasLocationPermission) {
                            RecentreButton({ recentreRequest++ }, Modifier.align(Alignment.End))
                        }
                        MapCredit()
                        if (pausedTrip != null) {
                            PausedTripSheet(
                                stops = pausedTrip!!.stops,
                                error = routeError,
                                onResume = model::resumeTrip,
                                onEnd = model::clearDestination,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else if (point != null) {
                            RoutePreviewSheet(
                                model = model,
                                destinationLabel = destinationLabel ?: "Map pin",
                                tripStops = tripStops,
                                location = fix,
                                units = settings.units,
                                canUseLocation = hasLocationPermission,
                                onRequestLocation = requestLocationPermission,
                                onChangeStart = {
                                    routeDetailsExpanded = false
                                    model.searchForStart.value = true
                                    model.updatePlaceSearchQuery("")
                                },
                                onStart = startGpsNavigation,
                                onAddStop = {
                                    model.beginAddTripStop()
                                    searchOpen = true
                                },
                                onMoveStop = model::moveTripStop,
                                onRemoveStop = model::removeTripStop,
                                expanded = routeDetailsExpanded,
                                onExpandedChange = { routeDetailsExpanded = it },
                                zoneWarnings = zoneWarnings,
                                maxDetailsHeight = detailsHeight,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else if (!hasLocationPermission || !locationAvailable) {
                            Surface(shape = RoundedCornerShape(14.dp), tonalElevation = 2.dp) {
                                if (!hasLocationPermission) {
                                    TextButton(onClick = requestLocationPermission) { Text("Use my location") }
                                } else {
                                    Text("Location unavailable. Check your device location settings.",
                                        Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentreButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalIconButton(
        onClick = onClick,
        modifier = modifier.padding(bottom = 4.dp).size(48.dp)
            .semantics { contentDescription = "Recentre map" },
    ) {
        val color = MaterialTheme.colorScheme.onSecondaryContainer
        Canvas(Modifier.size(24.dp)) {
            val line = 2.dp.toPx()
            drawCircle(color, size.minDimension * 0.33f, style = Stroke(line))
            drawCircle(color, size.minDimension * 0.11f)
            drawLine(color, Offset(center.x, 0f), Offset(center.x, 5.dp.toPx()), line)
            drawLine(color, Offset(center.x, size.height - 5.dp.toPx()), Offset(center.x, size.height), line)
            drawLine(color, Offset(0f, center.y), Offset(5.dp.toPx(), center.y), line)
            drawLine(color, Offset(size.width - 5.dp.toPx(), center.y), Offset(size.width, center.y), line)
        }
    }
}
@Composable
private fun SearchIcon() {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.size(20.dp)) {
        val radius = size.minDimension * 0.30f
        val center = Offset(radius + 2.dp.toPx(), radius + 2.dp.toPx())
        drawCircle(color, radius, center = center, style = Stroke(width = 2.dp.toPx()))
        val end = Offset(size.width - 1.dp.toPx(), size.height - 1.dp.toPx())
        drawLine(color, center + Offset(radius * 0.72f, radius * 0.72f), end, 2.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
private fun SearchPanel(
    model: AppViewModel,
    choosingOrigin: Boolean,
    onClose: () -> Unit,
    onSelection: (GeocodingResult) -> Unit,
    maxResultsHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val query by model.placeSearchQuery.collectAsStateWithLifecycle()
    val state by model.placeSearchState.collectAsStateWithLifecycle()
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(choosingOrigin) {
        field.requestFocus()
        keyboard?.show()
    }
    Surface(modifier, shape = RoundedCornerShape(16.dp), tonalElevation = 2.dp, shadowElevation = 5.dp) {
        Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (choosingOrigin) "Starting place" else "Destination", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onClose) { Text("Close") }
            }
            OutlinedTextField(
                value = query,
                onValueChange = model::updatePlaceSearchQuery,
                label = { Text(if (choosingOrigin) "Search starting place" else "Search destination") },
                placeholder = { Text("Address, place or postcode") },
                singleLine = true,
                trailingIcon = {
                    if (query.isNotEmpty()) TextButton(onClick = { model.updatePlaceSearchQuery("") }) { Text("Clear") }
                },
                modifier = Modifier.fillMaxWidth().focusRequester(field),
            )
            when (val results = state) {
                DestinationSearchState.Idle -> Text("Long-press the map to use a pin.", Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall)
                DestinationSearchState.Loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                DestinationSearchState.Empty -> Text("No places found. Try a different search.", Modifier.padding(8.dp))
                DestinationSearchState.Unavailable -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Online search unavailable.", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = model::retryPlaceSearch) { Text("Retry") }
                }
                is DestinationSearchState.Results -> Column(
                    Modifier.heightIn(max = maxResultsHeight).verticalScroll(rememberScrollState()),
                ) {
                    if (query.isBlank()) Text("Recent places", Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                    results.places.forEach { result ->
                        TextButton(onClick = { onSelection(result) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(result.title, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
                                result.subtitle?.let {
                                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MapCredit() {
    val linkStyle = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.primary))
    Surface(
        Modifier.padding(bottom = 4.dp),
        shape = RoundedCornerShape(4.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
    ) {
        Text(buildAnnotatedString {
            append("Map © ")
            withLink(LinkAnnotation.Url("https://www.openstreetmap.org/copyright", linkStyle)) { append("OpenStreetMap contributors") }
            append(" • OpenFreeMap • ")
            withLink(LinkAnnotation.Url("https://www.openstreetmap.org/fixthemap", linkStyle)) { append("Fix the map") }
        }, Modifier.padding(horizontal = 6.dp, vertical = 3.dp), style = MaterialTheme.typography.labelSmall)
    }
}
