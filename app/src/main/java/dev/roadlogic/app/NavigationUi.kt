package dev.roadlogic.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.roadlogic.app.navigation.NavigationProgress
import dev.roadlogic.app.lanes.AdaptiveLaneGuidanceState
import dev.roadlogic.app.lanes.LaneConfidence
import dev.roadlogic.app.lanes.LaneWarningStage
import dev.roadlogic.app.lanes.ManeuverLaneGuidance
import dev.roadlogic.app.routing.RouteManeuver
import dev.roadlogic.app.traffic.MatchedTrafficIncident
import dev.roadlogic.app.traffic.RouteTrafficState
import dev.roadlogic.app.traffic.TrafficDataConfidence
import dev.roadlogic.app.zones.RoadZoneWarning
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun RoutePanel(
    model: AppViewModel,
    currentLocation: LocationFix?,
    units: DistanceUnits,
    startGpsNavigation: () -> Unit,
    stopGuidance: () -> Unit,
    zoneWarnings: List<RoadZoneWarning> = emptyList(),
) {
    val manualOrigin by model.manualOrigin.collectAsStateWithLifecycle()
    val bundle by model.routes.collectAsStateWithLifecycle()
    val selectedIndex by model.routeIndex.collectAsStateWithLifecycle()
    val routing by model.routing.collectAsStateWithLifecycle()
    val junctionPreview by model.junctionPreview.collectAsStateWithLifecycle()
    val error by model.routeError.collectAsStateWithLifecycle()
    val navigationMode by model.navigationMode.collectAsStateWithLifecycle()
    val progress by model.navigationProgress.collectAsStateWithLifecycle()
    val routeTraffic by model.routeTrafficState.collectAsStateWithLifecycle()
    var showStartEntry by rememberSaveable { mutableStateOf(false) }
    var startLatitude by rememberSaveable { mutableStateOf("") }
    var startLongitude by rememberSaveable { mutableStateOf("") }
    var invalidStart by rememberSaveable { mutableStateOf(false) }
    var simulationSpeed by rememberSaveable { mutableFloatStateOf(15f) }
    val route = bundle?.routes?.getOrNull(selectedIndex)

    if (manualOrigin != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Start: ${manualOrigin!!.display()}", modifier = Modifier.weight(1f))
            OutlinedButton(onClick = { model.setManualOrigin(null) }) { Text("Use GPS") }
        }
    } else if (currentLocation == null && !showStartEntry) {
        Text("Set a starting point to preview a route without GPS.")
    }
    if (manualOrigin == null) Text("Start: current location")
    OutlinedButton(onClick = { model.searchForStart.value = true; model.updatePlaceSearchQuery("") }) { Text("Choose a different starting place") }

    if (currentLocation != null && (!currentLocation.accuracyMetres.isFinite() || currentLocation.accuracyMetres > 50f)) {
        Text("GPS accuracy is low. Route progress is paused until the signal improves.", color = MaterialTheme.colorScheme.error)
    }
    if (routing) Text(if (navigationMode == NavigationMode.GPS) "Recalculating route…" else "Calculating route…")
    if (error != null) {
        Text(error!!, color = MaterialTheme.colorScheme.error)
        if (route != null) OutlinedButton(onClick = { model.calculateRoute() }, enabled = !routing) { Text("Retry route calculation") }
    }
    if (route == null) {
        Button(onClick = { model.calculateRoute() }, enabled = !routing) { Text("Calculate route") }
        return
    }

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

    Text("${formatDistance(route.distanceMetres, units)} · ${formatDuration(route.estimatedDurationSeconds)}", style = MaterialTheme.typography.titleMedium)
    if (navigationMode == NavigationMode.NONE) {
        route.maneuvers.firstOrNull()?.takeIf { it.type in 1..3 }?.let {
            Text(it.instruction, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (route.roadSpeedEstimate == null) {
        Text("Mapped speed data is unavailable for this route. Using Valhalla journey times.", style = MaterialTheme.typography.bodySmall)
    }
    route.roadSpeedEstimate?.let { estimate ->
        val currentLimit = progress?.let { estimate.speedLimitAt(it.projectedDistanceAlongMetres) }
        val firstLimit = estimate.segments.firstNotNullOfOrNull { it.speedLimitMetresPerSecond }
        val shownLimit = currentLimit ?: if (progress == null) firstLimit else null
        Text(
            shownLimit?.let {
                "${if (progress == null) "First mapped speed limit" else "Mapped speed limit"}: ${formatPostedSpeed(it, units)}"
            } ?: "No mapped speed limit ${if (progress == null) "at the route start" else "on this road"}; using Valhalla timing there.",
            style = MaterialTheme.typography.bodyMedium,
        )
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
            Text("Router time ${formatDuration(route.durationSeconds)} · ${formatSignalWait(delay.additionalSeconds)} added",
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
    if (routeTraffic != null) TrafficReports(routeTraffic!!, route.id)
    if ((bundle?.routes?.size ?: 0) > 1 && navigationMode == NavigationMode.NONE && !routing && !junctionPreview.checkingCrossings) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            bundle!!.routes.forEachIndexed { index, alternative ->
                FilterChip(
                    selected = index == selectedIndex,
                    onClick = { model.selectRoute(index) },
                    label = {
                        Column {
                            Text("Route ${index + 1} · ${formatDuration(alternative.estimatedDurationSeconds)}")
                            alternative.roadSpeedEstimate?.let { estimate ->
                                Text("${"%.0f".format(Locale.UK, estimate.speedLimitCoverage * 100)}% limits · ${estimate.bumpCount} calming features",
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            alternative.signalDelay?.let {
                                Text("${it.junctionCount} signals · ${formatSignalWait(it.expectedSeconds)} wait",
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            alternative.crossTraffic?.takeIf { it.dataAvailable }?.let {
                                Text("${it.junctionCount} busy-road crossings · ${formatSignalWait(it.expectedWaitSeconds)} wait · ${formatCrossTrafficDetour(it.detourFromStandardSeconds)}",
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    },
                )
            }
        }
    }

    if (navigationMode == NavigationMode.NONE && progress?.completed != true) {
        val canStart = !routing && !junctionPreview.checkingCrossings
        if (currentLocation != null && manualOrigin == null) {
            Button(onClick = startGpsNavigation, enabled = canStart) { Text("Start GPS guidance") }
        }
        if (BuildConfig.DEBUG) {
            Text("Developer route replay · ${(simulationSpeed * 2.23694f).roundToInt()} mph")
            Slider(value = simulationSpeed, onValueChange = { simulationSpeed = it }, valueRange = 3f..30f)
            OutlinedButton(onClick = { model.startSimulation(simulationSpeed) }, enabled = canStart) { Text("Simulate journey ×20") }
        }
    } else {
        if (progress?.completed == true) Text("Arrived at destination", style = MaterialTheme.typography.titleMedium)
        else {
            Text("${formatDistance(progress?.distanceRemainingMetres ?: route.distanceMetres, units)} remaining · ${formatDuration(progress?.durationRemainingSeconds ?: route.estimatedDurationSeconds)}")
            Text("ETA ${formatArrival(progress?.estimatedArrivalMillis ?: System.currentTimeMillis())}")
        }
        if (progress?.offRoute == true) Text("Off route · recalculating", color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = if (navigationMode == NavigationMode.GPS) stopGuidance else model::stopNavigation) { Text("Stop guidance") }
    }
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
fun NavigationBanner(progress: NavigationProgress, units: DistanceUnits, laneTiming: AdaptiveLaneGuidanceState?) {
    val maneuver = progress.nextManeuver
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ManeuverSymbol(maneuver)
            Spacer(Modifier.width(8.dp))
            Column {
                Text(maneuver?.instruction ?: "Arrive at destination", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                progress.distanceToManeuverMetres?.let { Text("In ${formatDistance(it, units)}", style = MaterialTheme.typography.bodyMedium) }
            }
        }
        if (laneTiming?.showLanes == true) {
            maneuver?.laneGuidance?.takeIf { it.confidence != LaneConfidence.LOW }?.let {
                LaneGuidanceDiagram(it, laneTiming.stage, laneTiming.diagramScale)
            }
        }
        progress.speedLimitMetresPerSecond?.let { limit ->
            val label = formatPostedSpeed(limit, units)
            Box(
                Modifier.size(52.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .border(3.dp, Color(0xFFD52B2B), CircleShape)
                    .semantics { contentDescription = "Mapped speed limit $label" },
                contentAlignment = Alignment.Center,
            ) {
                Text(label.substringBefore(' '), color = Color.Black, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun LaneGuidanceDiagram(guidance: ManeuverLaneGuidance, stage: LaneWarningStage, scale: Double) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            when {
                stage == LaneWarningStage.EARLY_PREVIEW -> "Lane preview"
                stage == LaneWarningStage.FINAL -> "Final lane guidance"
                guidance.confidence == LaneConfidence.HIGH -> "Recommended lanes"
                else -> "Known permitted lanes"
            },
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val diagramScale = scale.coerceIn(0.75, 1.5).toFloat()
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
                val laneWidth = when (stage) {
                    LaneWarningStage.EARLY_PREVIEW -> 48.dp
                    LaneWarningStage.FINAL -> 64.dp
                    else -> 58.dp
                } * diagramScale
                val arrowSize = when (stage) {
                    LaneWarningStage.EARLY_PREVIEW -> 19.sp
                    LaneWarningStage.FINAL -> 27.sp
                    else -> 22.sp
                } * diagramScale
                Column(
                    Modifier.width(laneWidth)
                        .background(background, RoundedCornerShape(4.dp))
                        .padding(horizontal = 4.dp, vertical = 5.dp)
                        .semantics {
                            contentDescription = "Lane ${index + 1}: $directions" +
                                if (recommended) ", recommended" else if (permitted) ", permitted" else ""
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(lane.directions.joinToString(" ") { it.symbol }, color = foreground, fontSize = arrowSize, fontWeight = FontWeight.Bold)
                    lane.destination?.let {
                        Text(it, color = foreground, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun ManeuverSymbol(maneuver: RouteManeuver?) {
    if (maneuver?.isRoundabout == true) {
        Box(Modifier.size(54.dp), contentAlignment = Alignment.Center) {
            Text("↻", fontSize = 48.sp, color = MaterialTheme.colorScheme.primary)
            maneuver.roundaboutExitNumber?.let { exit ->
                Text(exit.toString(), fontSize = 16.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            }
        }
        return
    }
    val symbol = when (maneuver?.type) {
        9, 10, 11, 18, 20, 23, 27 -> "↱"
        14, 15, 16, 19, 21, 24 -> "↰"
        12, 13 -> "↶"
        4, 5, 6 -> "◎"
        else -> "↑"
    }
    Text(symbol, fontSize = 44.sp, color = MaterialTheme.colorScheme.primary)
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
