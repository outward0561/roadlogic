package dev.roadlogic.app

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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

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
        SettingsScreen(model, onBack = { settingsOpen = false })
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
    val destination by model.destination.collectAsStateWithLifecycle()
    val settings by model.settings.collectAsStateWithLifecycle()
    val locationAvailable by model.locationAvailable.collectAsStateWithLifecycle()
    val routeBundle by model.routes.collectAsStateWithLifecycle()
    val routeIndex by model.routeIndex.collectAsStateWithLifecycle()
    val navigationMode by model.navigationMode.collectAsStateWithLifecycle()
    val navigationProgress by model.navigationProgress.collectAsStateWithLifecycle()
    val simulatedFix by model.simulatedFix.collectAsStateWithLifecycle()
    var latitude by rememberSaveable { mutableStateOf("") }
    var longitude by rememberSaveable { mutableStateOf("") }
    var invalidCoordinates by remember { mutableStateOf(false) }
    var enteringCoordinates by rememberSaveable { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        MapSurface(
            modifier = Modifier.fillMaxSize(),
            theme = settings.theme,
            location = simulatedFix ?: fix,
            destination = destination,
            route = routeBundle?.routes?.getOrNull(routeIndex),
            followNavigation = navigationMode != NavigationMode.NONE,
            onDestinationSelected = model::selectDestination,
        )

        Card(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    if (navigationProgress != null) NavigationBanner(navigationProgress!!, settings.units)
                    else {
                        Text("RoadLogic", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Long-press the map to select a destination", style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedButton(onClick = onSettings) { Text("Settings") }
            }
        }

        Card(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
            shape = RoundedCornerShape(10.dp),
        ) {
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
                        Text("Destination: ${destination!!.display()}", modifier = Modifier.weight(1f))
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
                if (destination != null) RoutePanel(model, fix, settings.units, startGpsNavigation, stopGuidance)
                Text("Map © OpenStreetMap contributors · OpenFreeMap", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun SettingsScreen(model: AppViewModel, onBack: () -> Unit) {
    val settings by model.settings.collectAsStateWithLifecycle()
    var routingServerDraft by rememberSaveable { mutableStateOf(settings.routingServerUrl) }
    LaunchedEffect(settings.routingServerUrl) { routingServerDraft = settings.routingServerUrl }
    Scaffold(topBar = {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("Back") }
            Spacer(Modifier.width(16.dp))
            Text("Settings", style = MaterialTheme.typography.titleLarge)
        }
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Appearance", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MapTheme.entries.forEach { option ->
                    FilterChip(selected = settings.theme == option, onClick = { model.setTheme(option) }, label = { Text(option.name.lowercase().replaceFirstChar(Char::uppercase)) })
                }
            }
            Text("Road units", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DistanceUnits.entries.forEach { option ->
                    FilterChip(selected = settings.units == option, onClick = { model.setUnits(option) }, label = { Text(if (option == DistanceUnits.IMPERIAL) "Miles / mph" else "Kilometres / km/h") })
                }
            }
            Text("Development routing server", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = routingServerDraft,
                onValueChange = { routingServerDraft = it },
                label = { Text("Valhalla URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(onClick = { model.setRoutingServerUrl(routingServerDraft) }) { Text("Save routing server") }
            Text("Route requests send the start and destination coordinates to this server. The default works with an Android emulator and local Docker Valhalla.", style = MaterialTheme.typography.bodySmall)
            Text("The viewed map area is requested from OpenFreeMap. No account or analytics are required.", style = MaterialTheme.typography.bodySmall)
        }
    }
}
