package dev.roadlogic.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.roadlogic.app.navigation.NavigationProgress
import dev.roadlogic.app.lanes.AdaptiveLaneGuidanceState
import dev.roadlogic.app.lanes.LaneConfidence
import dev.roadlogic.app.lanes.LaneWarningStage
import dev.roadlogic.app.lanes.ManeuverLaneGuidance
import dev.roadlogic.app.routing.RouteManeuver
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.JourneyStop
import dev.roadlogic.app.traffic.MatchedTrafficIncident
import dev.roadlogic.app.traffic.RouteTrafficState
import dev.roadlogic.app.traffic.TrafficDataConfidence
import dev.roadlogic.app.zones.RoadZoneWarning
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

@Composable
fun RoutePreviewSheet(
    model: AppViewModel,
    destinationLabel: String,
    tripStops: List<JourneyStop>,
    location: LocationFix?,
    units: DistanceUnits,
    canUseLocation: Boolean,
    onRequestLocation: () -> Unit,
    onChangeStart: () -> Unit,
    onStart: () -> Unit,
    onAddStop: () -> Unit,
    onMoveStop: (Int, Int) -> Unit,
    onRemoveStop: (Int) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    zoneWarnings: List<RoadZoneWarning>,
    maxDetailsHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val origin by model.manualOrigin.collectAsStateWithLifecycle()
    val originLabel by model.manualOriginLabel.collectAsStateWithLifecycle()
    val bundle by model.routes.collectAsStateWithLifecycle()
    val selectedIndex by model.routeIndex.collectAsStateWithLifecycle()
    val routing by model.routing.collectAsStateWithLifecycle()
    val junctionPreview by model.junctionPreview.collectAsStateWithLifecycle()
    val error by model.routeError.collectAsStateWithLifecycle()
    val routeTraffic by model.routeTrafficState.collectAsStateWithLifecycle()
    val alternatives = bundle?.routes.orEmpty()
    val route = alternatives.getOrNull(selectedIndex)
    val checking = routing || junctionPreview.checkingCrossings
    val gpsStart = canUseLocation && origin == null && location != null
    val expandedForInput = route == null
    var simulationSpeed by rememberSaveable { mutableFloatStateOf(15f) }
    val showDetails = expanded || expandedForInput
    var dragDistance by remember { mutableFloatStateOf(0f) }
    val dragThreshold = with(LocalDensity.current) { 24.dp.toPx() }

    Surface(modifier, shape = RoundedCornerShape(18.dp), shadowElevation = 5.dp, tonalElevation = 2.dp) {
        Column {
            Column(
                Modifier.fillMaxWidth().draggable(
                    orientation = Orientation.Vertical,
                    state = rememberDraggableState { dragDistance += it },
                    enabled = !expandedForInput,
                    onDragStarted = { dragDistance = 0f },
                    onDragStopped = {
                        if (dragDistance > dragThreshold) onExpandedChange(false)
                        else if (dragDistance < -dragThreshold) onExpandedChange(true)
                    },
                ),
            ) {
                if (!expandedForInput) {
                    TextButton(
                        onClick = { onExpandedChange(!expanded) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(if (expanded) "Hide route details" else "Show route details", style = MaterialTheme.typography.labelLarge)
                            Text(if (expanded) "⌄" else "⌃", Modifier.clearAndSetSemantics {})
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 12.dp, top = if (expandedForInput) 12.dp else 0.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(destinationLabel, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (route != null) {
                            Text(formatDuration(route.estimatedDurationSeconds), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            val eta = formatArrival(System.currentTimeMillis() + (route.estimatedDurationSeconds * 1_000).toLong())
                            Text("${formatDistance(route.distanceMetres, units)} • Arrive $eta", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else if (checking) {
                            Text("Calculating route…", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (route != null && gpsStart) {
                        Column(horizontalAlignment = Alignment.End) {
                            Button(onClick = onStart, enabled = !checking) { Text("Start guidance") }
                            TextButton(onClick = onAddStop, enabled = !checking) { Text("Add stop") }
                        }
                    }
                }
            }
            if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!showDetails && zoneWarnings.isNotEmpty()) {
                TextButton(onClick = { onExpandedChange(true) }, modifier = Modifier.padding(start = 8.dp)) {
                    Text("Enters ${zoneWarnings.first().name}", color = MaterialTheme.colorScheme.error)
                }
            }
            if (showDetails) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    Modifier.fillMaxWidth().heightIn(max = maxDetailsHeight)
                        .verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                    tripStops.forEachIndexed { index, stop ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(13.dp).background(Color(JourneyRoutePalette.colorAt(index)), CircleShape))
                                Column {
                                    Text("Leg ${index + 1}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(stop.label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                            }
                            if (index > 0) TextButton(onClick = { onMoveStop(index, index - 1) }, enabled = !checking) { Text("↑") }
                            if (index < tripStops.lastIndex) TextButton(onClick = { onMoveStop(index, index + 1) }, enabled = !checking) { Text("↓") }
                            TextButton(onClick = { onRemoveStop(index) }, enabled = !checking) { Text("Remove") }
                        }
                    }
                    TextButton(onClick = onAddStop, enabled = !checking) { Text("Add another stop") }
                    if (tripStops.size > 1) {
                        Text("Each numbered leg has its own colour on the map.", style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (alternatives.size > 1) {
                        val quickest = alternatives.minOf { it.estimatedDurationSeconds }
                        alternatives.forEachIndexed { index, alternative ->
                            val slowerBy = alternative.estimatedDurationSeconds - quickest
                            val title = buildString {
                                append("Route ${index + 1}")
                                if (alternative.id == junctionPreview.recommendedRouteId) append(" · Recommended")
                                if (slowerBy >= 60) append(" · ${formatDuration(slowerBy)} slower")
                            }
                            FilterChip(
                                selected = index == selectedIndex,
                                enabled = !checking,
                                onClick = { model.selectRoute(index) },
                                modifier = Modifier.fillMaxWidth(),
                                label = {
                                    Column(Modifier.padding(vertical = 6.dp)) {
                                        Text(title, style = MaterialTheme.typography.labelMedium)
                                        Text(
                                            "${formatDuration(alternative.estimatedDurationSeconds)} · ${formatDistance(alternative.distanceMetres, units)}",
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                        alternative.signalDelay?.let {
                                            Text("${it.junctionCount} signals · ${formatSignalWait(it.expectedSeconds)} estimated wait", style = MaterialTheme.typography.labelSmall)
                                        }
                                        alternative.crossTraffic?.takeIf { it.dataAvailable }?.let {
                                            Text("${it.junctionCount} difficult crossings", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                },
                            )
                        }
                    }
                    Text("From ${originLabel ?: origin?.display() ?: "current location"}", style = MaterialTheme.typography.titleSmall)
                    if (origin != null) {
                        TextButton(onClick = {
                            model.setManualOrigin(null)
                            if (!canUseLocation) onRequestLocation()
                        }) { Text("Use current location") }
                    } else if (!canUseLocation) {
                        OutlinedButton(onClick = onRequestLocation) { Text("Use my location") }
                    } else if (location == null) {
                        Text("Waiting for location. You can choose a starting place to preview the route.")
                    }
                    TextButton(onClick = onChangeStart) { Text("Choose a different starting place") }
                    if ((route == null || error != null) && (origin != null || location != null) && !checking) {
                        OutlinedButton(onClick = { model.calculateRoute() }) { Text("Calculate route") }
                    }
                    if (route != null) RouteDetails(route, units, junctionPreview, routeTraffic, zoneWarnings)
                    if (route != null && BuildConfig.DEBUG) {
                        Text("Developer replay • ${(simulationSpeed * 2.23694f).roundToInt()} mph", style = MaterialTheme.typography.labelLarge)
                        Slider(value = simulationSpeed, onValueChange = { simulationSpeed = it }, valueRange = 3f..30f)
                        OutlinedButton(onClick = { model.startSimulation(simulationSpeed) }, enabled = !checking) {
                            Text("Simulate journey ×20")
                        }
                    }
                    TextButton(onClick = model::clearDestination) { Text("Clear route") }
                }
            }
        }
    }
}

@Composable
fun PausedTripSheet(
    stops: List<JourneyStop>,
    error: String?,
    onResume: () -> Unit,
    onEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), shadowElevation = 5.dp, tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Trip paused", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            stops.forEachIndexed { index, stop ->
                Text("${index + 1}. ${stop.label}", style = MaterialTheme.typography.bodyMedium)
            }
            if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = onResume, modifier = Modifier.weight(1f)) { Text("Resume trip") }
                TextButton(onClick = onEnd) { Text("End trip") }
            }
        }
    }
}

@Composable
private fun RouteDetails(
    route: RoutePlan,
    units: DistanceUnits,
    junctionPreview: JunctionPreviewStatus,
    routeTraffic: RouteTrafficState?,
    zoneWarnings: List<RoadZoneWarning>,
) {
    if (zoneWarnings.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(8.dp)).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text("Route enters a mapped restriction zone", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
            Text(zoneWarnings.joinToString { "${it.name} (${it.kind.label})" }, style = MaterialTheme.typography.bodySmall)
            Text("Boundary warning only. Whether a charge or restriction applies depends on your vehicle, exemptions and current scheme rules.",
                style = MaterialTheme.typography.bodySmall)
        }
    }

    route.maneuvers.firstOrNull()?.takeIf { it.type in 1..3 }?.let {
        Text(it.instruction, style = MaterialTheme.typography.bodyMedium)
    }
    if (route.roadSpeedEstimate == null) {
        Text("Mapped speed data is unavailable for this route. Using Valhalla journey times.", style = MaterialTheme.typography.bodySmall)
    }
    route.roadSpeedEstimate?.let { estimate ->
        estimate.segments.firstNotNullOfOrNull { it.speedLimitMetresPerSecond }?.let {
            Text("First mapped speed limit • ${formatPostedSpeed(it, units)}", style = MaterialTheme.typography.bodyMedium)
        }
        Text(
            "OSM speed limits mapped on ${"%.0f".format(Locale.UK, estimate.speedLimitCoverage * 100)}% of this route",
            style = MaterialTheme.typography.bodySmall,
        )
        Text("Static map estimate; live traffic and temporary limits are not included.", style = MaterialTheme.typography.labelSmall)
        if (estimate.bumpCount > 0) {
            Text(
                "${estimate.bumpCount} mapped traffic-calming feature${if (estimate.bumpCount == 1) "" else "s"} · " +
                    "about ${formatSignalWait(estimate.bumpDelaySeconds)} modelled slowdown",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        estimate.snapshotDate?.let { Text("Road data: OpenStreetMap · $it", style = MaterialTheme.typography.labelSmall) }
    }
    if (junctionPreview.checking) {
        val message = if (junctionPreview.checkingCrossings) "Looking for a route with fewer difficult crossings…"
            else "Checking junctions…"
        Text(message, style = MaterialTheme.typography.bodySmall)
    }
    junctionPreview.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (route.selectionReason.isNotBlank()) {
        Text(route.selectionReason, style = MaterialTheme.typography.bodySmall)
    }
    route.signalDelay?.let { delay ->
        Text("${delay.junctionCount} estimated signal junctions · ${formatSignalWait(delay.expectedSeconds)} expected wait",
            style = MaterialTheme.typography.bodySmall)
        if (route.usesStockValhallaSpeeds) {
            Text("Driving estimate ${formatDuration(route.drivingDurationSeconds)} · ${formatSignalWait(delay.additionalSeconds)} added to ETA",
                style = MaterialTheme.typography.labelSmall)
        }
        if (delay.uncertainJunctions > 0) {
            Text("${delay.uncertainJunctions} possible signals could not be matched confidently.",
                style = MaterialTheme.typography.labelSmall)
        }
        if (delay.waits.any { it.learned }) {
            Text("Includes waits learned from your recent GPS journeys.", style = MaterialTheme.typography.labelSmall)
        }
    }
    route.crossTraffic?.takeIf { it.dataAvailable }?.let { crossTraffic ->
        Text(
            "${crossTraffic.junctionCount} estimated busy-road crossing${if (crossTraffic.junctionCount == 1) "" else "s"} · ${formatSignalWait(crossTraffic.expectedWaitSeconds)} expected waiting · ${formatCrossTrafficDetour(crossTraffic.detourFromStandardSeconds)}",
            style = MaterialTheme.typography.bodySmall,
        )
        if (route.usesStockValhallaSpeeds && crossTraffic.additionalSeconds > 0.0) {
            Text("Includes ${formatSignalWait(crossTraffic.additionalSeconds)} beyond Valhalla's generic turn allowance.",
                style = MaterialTheme.typography.labelSmall)
        }
        if (crossTraffic.uncertainJunctions > 0) {
            Text("${crossTraffic.uncertainJunctions} nearby junctions could not be matched confidently.",
                style = MaterialTheme.typography.labelSmall)
        }
        val historical = crossTraffic.passages.count { it.trafficSource.startsWith("DfT raw survey") }
        Text(
            if (historical > 0) "$historical of ${crossTraffic.junctionCount} crossing estimates use matched DfT historic surveys; these are not live traffic readings."
            else "No recent DfT survey matched this route; busy-road crossing waits use road-class and local-time estimates.",
            style = MaterialTheme.typography.labelSmall,
        )
    }
    if (route.signalDelay != null || route.crossTraffic?.dataAvailable == true) {
        junctionPreview.snapshotDate?.let { Text("UK junction data · $it", style = MaterialTheme.typography.labelSmall) }
    }
    if (routeTraffic != null) TrafficReports(routeTraffic, route.id)
}

@Composable
private fun TrafficReports(state: RouteTrafficState, routeId: String) {
    var nowMillis by remember(state.fetchedAtMillis) { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.fetchedAtMillis) {
        while (true) {
            delay(30_000)
            nowMillis = System.currentTimeMillis()
        }
    }
    val allReports = state.matchesByRouteId.values.flatten()
    val activeReports = allReports.filter { it.incident.expiresAtMillis > nowMillis }
    val selectedReports = state.matchesByRouteId[routeId].orEmpty().filter { it.incident.expiresAtMillis > nowMillis }
    val selectedClosureIds = selectedReports.filter { it.confirmedClosure }.map { it.incident.id }.toSet()
    val alternateClosures = state.matchesByRouteId.filterKeys { it != routeId }.values.flatten().filter { match ->
        match.incident.expiresAtMillis > nowMillis &&
        match.confirmedClosure && selectedReports.none { it.incident.id == match.incident.id }
    }.distinctBy { it.incident.id }
    val reports = (selectedReports + alternateClosures).distinctBy { it.incident.id }
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text("Road reports · ${state.source}", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        Text(
            if (allReports.isNotEmpty() && activeReports.isEmpty()) "Stored reports expired. Recalculate the route to fetch current reports."
            else state.statusMessage,
            style = MaterialTheme.typography.bodySmall,
        )
        if (alternateClosures.any { it.incident.id !in selectedClosureIds }) {
            Text("A closure report matched another route candidate; closure-free routes are preferred.", style = MaterialTheme.typography.bodySmall)
        }
        reports.take(4).forEach { match -> TrafficReportRow(match, onAlternate = match in alternateClosures) }
        if (reports.size > 4) Text("${reports.size - 4} more reports near this route", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun TrafficReportRow(match: MatchedTrafficIncident, onAlternate: Boolean) {
    val report = match.incident
    val updated = report.updatedAtMillis?.let { "updated ${formatArrival(it)}" } ?: "update time unavailable"
    val confidence = when (match.confidence) {
        TrafficDataConfidence.HIGH -> "high confidence"
        TrafficDataConfidence.MEDIUM -> "medium confidence"
        TrafficDataConfidence.LOW -> "low confidence"
    }
    Column(Modifier.fillMaxWidth().padding(start = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            "${if (onAlternate) "Other route · " else ""}${if (match.confirmedClosure) "Closure reported · " else ""}${report.category}${report.location?.let { " · $it" }.orEmpty()}",
            style = MaterialTheme.typography.bodyMedium,
            color = if (match.confirmedClosure) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            fontWeight = if (match.confirmedClosure) FontWeight.SemiBold else FontWeight.Normal,
        )
        Text(report.description.take(260), style = MaterialTheme.typography.bodySmall)
        Text("$confidence · $updated · ${report.source}", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun NavigationBanner(
    progress: NavigationProgress?,
    units: DistanceUnits,
    laneTiming: AdaptiveLaneGuidanceState?,
    status: String?,
    modifier: Modifier = Modifier,
) {
    val maneuver = progress?.takeUnless { it.offRoute }?.nextManeuver
    val laneGuidance = progress?.takeUnless { it.offRoute }?.laneGuidance ?: maneuver?.laneGuidance
    Surface(modifier, shape = RoundedCornerShape(18.dp), shadowElevation = 5.dp, tonalElevation = 2.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (maneuver != null) ManeuverSymbol(maneuver)
                Column(Modifier.weight(1f)) {
                    if (progress?.completed != true && progress?.offRoute != true) {
                        progress?.distanceToManeuverMetres?.let {
                            Text(formatDistance(it, units), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                    Text(
                        when {
                            progress?.completed == true -> "Arrived at destination"
                            progress?.offRoute == true -> "Route recovery"
                            progress == null -> "Finding your position"
                            else -> maneuver?.instruction ?: "Continue to your destination"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            if (progress?.completed != true && laneTiming?.showLanes == true) {
                laneGuidance?.takeIf { it.confidence != LaneConfidence.LOW }?.let {
                    LaneGuidanceDiagram(it, laneTiming.stage, laneTiming.diagramScale)
                }
            }
        }
    }
}

@Composable
fun DrivingSummary(
    progress: NavigationProgress?,
    fix: LocationFix?,
    units: DistanceUnits,
    mode: NavigationMode,
    speechEnabled: Boolean,
    nextStopLabel: String?,
    finalArrivalMillis: Long?,
    onMute: () -> Unit,
    onPause: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier, shape = RoundedCornerShape(18.dp), shadowElevation = 5.dp, tonalElevation = 2.dp) {
        Column(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface.copy(alpha = 0.98f))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (progress?.completed != true) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val usableLocation = fix != null && fix.accuracyMetres in 0f..50f
                    val speed = fix?.speedMetresPerSecond?.takeIf {
                        usableLocation && it.isFinite() && it >= 0f && (fix.speedAccuracyMetresPerSecond ?: 0f) in 0f..5f
                    }
                    Column(Modifier.weight(1f)) {
                        Text(if (speed == null) "Speed unavailable" else formatPostedSpeed(speed.toDouble(), units),
                            style = if (speed == null) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold)
                        if (mode == NavigationMode.SIMULATION) Text("Route replay", style = MaterialTheme.typography.labelSmall)
                    }
                    if (usableLocation && progress?.offRoute == false) {
                        progress.speedLimitMetresPerSecond?.let { limit -> SpeedLimitSign(limit, units) }
                    }
                    progress?.let {
                        Column(Modifier.weight(1.5f), horizontalAlignment = Alignment.End) {
                            Text("Arrive${nextStopLabel?.let { " · $it" }.orEmpty()}",
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(formatArrival(it.nextStopArrivalMillis ?: it.estimatedArrivalMillis),
                                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            Text("${formatDistance(it.distanceToNextStopMetres ?: it.distanceRemainingMetres, units)} · ${formatDuration(it.durationToNextStopSeconds ?: it.durationRemainingSeconds)}",
                                style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            finalArrivalMillis?.takeIf { final -> final != it.nextStopArrivalMillis }?.let { final ->
                                Text("Final arrival ${formatArrival(final)}", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (mode == NavigationMode.GPS && progress?.completed != true) {
                    TextButton(onClick = onMute) { Text(if (speechEnabled) "Mute voice" else "Unmute voice") }
                }
                if (mode == NavigationMode.GPS && progress?.completed != true) {
                    TextButton(onClick = onPause) { Text("Pause trip") }
                }
                TextButton(onClick = onStop) { Text(if (progress?.completed == true) "Done" else "End guidance") }
            }
        }
    }
}

@Composable
private fun SpeedLimitSign(limit: Double, units: DistanceUnits) {
    val label = formatPostedSpeed(limit, units)
    Box(
        Modifier.size(50.dp)
            .clip(CircleShape)
            .background(Color.White)
            .border(3.dp, Color(0xFFD52B2B), CircleShape)
            .clearAndSetSemantics { contentDescription = "Mapped speed limit $label" },
        contentAlignment = Alignment.Center,
    ) {
        Text(label.substringBefore(' '), color = Color.Black, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun LaneGuidanceDiagram(guidance: ManeuverLaneGuidance, stage: LaneWarningStage, scale: Double) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            guidance.laneAdvice()?.trimEnd('.') ?: when {
                stage == LaneWarningStage.EARLY_PREVIEW -> "Lane preview"
                guidance.confidence == LaneConfidence.HIGH -> "Recommended lanes"
                else -> "Mapped lane markings"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val diagramScale = scale.coerceIn(0.75, 1.5).toFloat()
            val gap = 3.dp
            val targetWidth = when (stage) {
                LaneWarningStage.EARLY_PREVIEW -> 62.dp
                LaneWarningStage.FINAL -> 76.dp
                else -> 70.dp
            } * diagramScale
            val laneWidth = ((maxWidth - gap * (guidance.lanes.size - 1)) / guidance.lanes.size)
                .coerceIn(1.dp, targetWidth)
            Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            guidance.lanes.forEachIndexed { index, lane ->
                val recommended = guidance.confidence == LaneConfidence.HIGH && lane.active == true && lane.valid == true
                val permitted = lane.valid == true
                val background = when {
                    recommended -> MaterialTheme.colorScheme.primary
                    permitted -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.surfaceVariant
                }
                val foreground = when {
                    recommended -> MaterialTheme.colorScheme.onPrimary
                    permitted -> MaterialTheme.colorScheme.onSecondaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val directions = lane.directions.joinToString(", ") { it.spokenLabel }
                val arrowSize = ((laneWidth.value - 6) / (lane.directions.size * 0.9f)).coerceIn(18f, 36f).sp
                Column(
                    Modifier.width(laneWidth)
                        .background(background, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 8.dp)
                        .semantics {
                            contentDescription = "Lane ${index + 1}: $directions" +
                                if (recommended) ", recommended" else if (permitted) ", permitted" else ""
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(lane.directions.joinToString("") { it.symbol }, color = foreground, fontSize = arrowSize, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
                    lane.destination?.let {
                        Text(it, color = foreground, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun ManeuverSymbol(maneuver: RouteManeuver?) {
    if (maneuver?.isRoundabout == true) {
        val exit = maneuver.roundaboutExitNumber
        val ringColor = MaterialTheme.colorScheme.primary
        val textStyle = MaterialTheme.typography.titleMedium.copy(
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = (if ((exit ?: 0) >= 10) 15f else 18f).div(LocalDensity.current.fontScale.coerceAtLeast(1f)).sp,
            fontWeight = FontWeight.Bold,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
        val measurer = rememberTextMeasurer()
        val number = exit?.toString()?.let { measurer.measure(it, style = textStyle, maxLines = 1) }
        Canvas(Modifier.size(54.dp).clearAndSetSemantics {
            contentDescription = exit?.let { "Roundabout, exit $it" } ?: "Roundabout"
        }) {
            val radius = 19.dp.toPx()
            val width = 3.dp.toPx()
            val startAngle = 54f
            val sweep = 302f
            drawArc(ringColor, startAngle, sweep, useCenter = false,
                topLeft = center - Offset(radius, radius), size = Size(radius * 2, radius * 2),
                style = Stroke(width, cap = StrokeCap.Round))
            val angle = Math.toRadians((startAngle + sweep).toDouble())
            val outward = Offset(cos(angle).toFloat(), sin(angle).toFloat())
            val tangent = Offset(-outward.y, outward.x)
            val tip = center + outward * radius
            val base = tip - tangent * 7.dp.toPx()
            drawLine(ringColor, tip, base + outward * 4.5.dp.toPx(), width, StrokeCap.Round)
            drawLine(ringColor, tip, base - outward * 4.5.dp.toPx(), width, StrokeCap.Round)
            number?.let {
                drawText(it, topLeft = center - Offset(it.size.width / 2f, it.size.height / 2f))
            }
        }
        return
    }
    val symbol = when (maneuver?.type) {
        9, 10, 11, 18, 20, 23 -> "↱"
        14, 15, 16, 19, 21, 24 -> "↰"
        12, 13 -> "↶"
        4, 5, 6 -> "◎"
        else -> "↑"
    }
    Text(symbol, Modifier.clearAndSetSemantics {}, fontSize = 44.sp, color = MaterialTheme.colorScheme.primary)
}

fun formatDistance(metres: Double, units: DistanceUnits): String = if (units == DistanceUnits.IMPERIAL) {
    val miles = metres / 1_609.344
    if (miles < 0.2) "${(metres / 0.9144).roundToInt()} yd" else String.format(Locale.UK, "%.1f mi", miles)
} else {
    if (metres < 1_000) "${metres.roundToInt()} m" else String.format(Locale.UK, "%.1f km", metres / 1_000)
}

fun formatDuration(seconds: Double): String {
    val minutes = (seconds / 60).roundToInt().coerceAtLeast(0)
    val hours = minutes / 60
    return if (hours > 0) "${hours}h ${minutes % 60}m" else "${minutes} min"
}

private fun formatPostedSpeed(metresPerSecond: Double, units: DistanceUnits): String = if (units == DistanceUnits.IMPERIAL) {
    "${(metresPerSecond * 2.236936).roundToInt()} mph"
} else {
    "${(metresPerSecond * 3.6).roundToInt()} km/h"
}

private fun formatSignalWait(seconds: Double): String {
    val total = seconds.roundToInt().coerceAtLeast(0)
    return if (total >= 60) "${total / 60} min ${total % 60} sec" else "$total sec"
}

private fun formatCrossTrafficDetour(seconds: Double?): String {
    if (seconds == null || kotlin.math.abs(seconds) < 30.0) return "standard time"
    return if (seconds > 0.0) "+${formatDuration(seconds)}" else "${formatDuration(-seconds)} quicker"
}

fun formatArrival(epochMillis: Long): String = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMillis))
