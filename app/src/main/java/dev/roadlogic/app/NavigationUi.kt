package dev.roadlogic.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun RoutePanel(
    model: AppViewModel,
    currentLocation: LocationFix?,
    units: DistanceUnits,
    startGpsNavigation: () -> Unit,
    stopGuidance: () -> Unit,
) {
    val manualOrigin by model.manualOrigin.collectAsStateWithLifecycle()
    val bundle by model.routes.collectAsStateWithLifecycle()
    val selectedIndex by model.routeIndex.collectAsStateWithLifecycle()
    val routing by model.routing.collectAsStateWithLifecycle()
    val error by model.routeError.collectAsStateWithLifecycle()
    val navigationMode by model.navigationMode.collectAsStateWithLifecycle()
    val progress by model.navigationProgress.collectAsStateWithLifecycle()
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
    if (!showStartEntry) {
        OutlinedButton(onClick = { showStartEntry = true }) { Text("Enter starting point") }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(startLatitude, { startLatitude = it; invalidStart = false }, label = { Text("Start latitude") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(startLongitude, { startLongitude = it; invalidStart = false }, label = { Text("Start longitude") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        if (invalidStart) Text("Enter a valid starting latitude and longitude.", color = MaterialTheme.colorScheme.error)
        Button(onClick = {
            val coordinates = Coordinates.parse(startLatitude, startLongitude)
            if (coordinates == null) invalidStart = true else {
                model.setManualOrigin(coordinates)
                showStartEntry = false
            }
        }) { Text("Set starting point") }
    }

    if (routing) Text("Calculating route…")
    if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
    if (route == null) {
        Button(onClick = { model.calculateRoute() }, enabled = !routing) { Text("Calculate route") }
        return
    }

    Text("${formatDistance(route.distanceMetres, units)} · ${formatDuration(route.durationSeconds)}", style = MaterialTheme.typography.titleMedium)
    if (route.selectionReason.isNotBlank()) {
        Text(route.selectionReason, style = MaterialTheme.typography.bodySmall)
        Text("Estimated time is shown above; preference penalties only affect route ranking.", style = MaterialTheme.typography.labelSmall)
    }
    if ((bundle?.routes?.size ?: 0) > 1 && navigationMode == NavigationMode.NONE) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            bundle!!.routes.forEachIndexed { index, alternative ->
                FilterChip(
                    selected = index == selectedIndex,
                    onClick = { model.selectRoute(index) },
                    label = { Text("Route ${index + 1} · ${formatDuration(alternative.durationSeconds)}") },
                )
            }
        }
    }

    if (navigationMode == NavigationMode.NONE && progress?.completed != true) {
        if (currentLocation != null && manualOrigin == null) {
            Button(onClick = startGpsNavigation) { Text("Start GPS guidance") }
        }
        if (BuildConfig.DEBUG) {
            Text("Developer route replay · ${(simulationSpeed * 2.23694f).roundToInt()} mph")
            Slider(value = simulationSpeed, onValueChange = { simulationSpeed = it }, valueRange = 3f..30f)
            OutlinedButton(onClick = { model.startSimulation(simulationSpeed) }) { Text("Simulate journey ×20") }
        }
    } else {
        if (progress?.completed == true) Text("Arrived at destination", style = MaterialTheme.typography.titleMedium)
        else {
            Text("${formatDistance(progress?.distanceRemainingMetres ?: route.distanceMetres, units)} remaining · ${formatDuration(progress?.durationRemainingSeconds ?: route.durationSeconds)}")
            Text("ETA ${formatArrival(progress?.estimatedArrivalMillis ?: System.currentTimeMillis())}")
        }
        if (progress?.offRoute == true) Text("Off route · recalculating", color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = if (navigationMode == NavigationMode.GPS) stopGuidance else model::stopNavigation) { Text("Stop guidance") }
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

fun formatArrival(epochMillis: Long): String = DateTimeFormatter.ofPattern("HH:mm", Locale.UK)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMillis))
