package dev.roadlogic.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.roadlogic.app.junctions.CrossTrafficSettings
import dev.roadlogic.app.junctions.JunctionSettings
import dev.roadlogic.app.routing.RoutingMode
import dev.roadlogic.app.voice.VoiceId
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(model: AppViewModel, onBack: () -> Unit) {
    val settings by model.settings.collectAsStateWithLifecycle()
    val junctionSettings by model.junctionSettings.collectAsStateWithLifecycle()
    var routingServerDraft by rememberSaveable { mutableStateOf(settings.routingServerUrl) }
    var geoapifyKey by remember { mutableStateOf("") }
    var photonServerDraft by rememberSaveable { mutableStateOf(settings.photonServerUrl) }
    var routingPreferencesDraft by remember(settings.routingPreferences) { mutableStateOf(settings.routingPreferences) }
    var laneGuidancePreferencesDraft by remember(settings.laneGuidancePreferences) { mutableStateOf(settings.laneGuidancePreferences) }
    LaunchedEffect(settings.routingServerUrl) { routingServerDraft = settings.routingServerUrl }
    LaunchedEffect(settings.photonServerUrl) { photonServerDraft = settings.photonServerUrl }
    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TextButton(onClick = onBack) { Text("Back") }
                    Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 620.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SettingsGroup("Voice guidance", initiallyExpanded = true) {
                    VoiceControls(model, settings)
                }
                SettingsGroup("Display and units") {
                    Text("Appearance", style = MaterialTheme.typography.titleMedium)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DistanceUnits.entries.forEach { option ->
                            FilterChip(selected = settings.units == option, onClick = { model.setUnits(option) }, label = { Text(if (option == DistanceUnits.IMPERIAL) "Miles / mph" else "Kilometres / km/h") })
                        }
                    }
                }
                SettingsGroup("Junction preferences") {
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
                }
                SettingsGroup("Routing preferences") {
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
                    Button(onClick = { model.setRoutingPreferences(routingPreferencesDraft) }) { Text("Save routing preferences") }
                }
                SettingsGroup("Traffic reports") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(settings.trafficEnabled, onCheckedChange = model::setTrafficEnabled)
                        Text("Fetch TfL road disruption reports while planning routes")
                    }
                    Text("Optional. When enabled, RoadLogic sends major-road identifiers from route instructions to TfL. It does not send your precise location to TfL. Coverage is limited to TfL-listed London roads. This feed contains incidents and closures, not live speeds; route ETAs remain Valhalla estimates. TfL coverage, licensing, and API quota may change.", style = MaterialTheme.typography.bodySmall)
                }
                SettingsGroup("Lane guidance") {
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
                }
                SettingsGroup("Data providers") {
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
                    OutlinedTextField(value = geoapifyKey, onValueChange = { geoapifyKey = it }, label = { Text("Optional Geoapify API key") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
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
    }
}

@Composable
private fun SettingsGroup(title: String, initiallyExpanded: Boolean = false, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp)
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(if (expanded) "⌄" else "⌃", Modifier.clearAndSetSemantics {}, color = MaterialTheme.colorScheme.primary)
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun VoiceControls(model: AppViewModel, settings: AppSettings) {
    val catalogue by model.voiceCatalogue.collectAsStateWithLifecycle()
    val mode by model.navigationMode.collectAsStateWithLifecycle()
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var playbackFailed by remember(settings.voice) { mutableStateOf(false) }
    DisposableEffect(model) {
        model.prepareVoices()
        onDispose { model.stopVoicePreview() }
    }
    val labels = remember(catalogue.voices) {
        catalogue.voices.groupBy { it.locale }.values.flatMap { voices ->
            voices.mapIndexed { index, voice ->
                val label = voice.locale.getDisplayName(Locale.UK)
                voice.id to if (voices.size == 1) label else "$label • Voice ${index + 1}"
            }
        }.toMap()
    }
    val actual = catalogue.resolve(settings.voice)
    val actualLabel = actual?.let { labels[it.id] }
    val currentLabel = when {
        catalogue.loading -> "Loading voices…"
        actualLabel == null -> "Voice unavailable"
        actual.id == settings.voice -> actualLabel
        else -> "Default • $actualLabel"
    }

    Row(
        Modifier.fillMaxWidth().heightIn(min = 50.dp).toggleable(
            value = settings.spokenInstructions,
            role = Role.Switch,
            onValueChange = model::setSpokenInstructions,
        ),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Spoken directions", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = settings.spokenInstructions, onCheckedChange = null)
    }
    OutlinedButton(
        onClick = { pickerOpen = true },
        enabled = actual != null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text("Voice • $currentLabel")
    }
    when {
        !catalogue.loading && actual == null -> Text(
            "Install an offline English voice in Android’s text-to-speech settings.",
            style = MaterialTheme.typography.bodySmall,
        )
        settings.voice != null && actual != null && actual.id != settings.voice -> Text(
            "Your saved voice is unavailable. Using $actualLabel.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    OutlinedButton(
        onClick = { playbackFailed = !model.previewVoice() },
        enabled = actual != null && mode == NavigationMode.NONE,
    ) { Text("Test voice") }
    if (playbackFailed) Text("Could not play the sample. Check your audio output and try again.",
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)

    if (pickerOpen && catalogue.voices.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = { Text("Navigation voice") },
            text = {
                Column(
                    Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).selectableGroup(),
                ) {
                    val choices = listOf<Pair<VoiceId?, String>>(null to "Default") +
                        catalogue.voices.map { it.id to labels.getValue(it.id) }
                    choices.forEach { (id, label) ->
                        val selected = settings.voice == id
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(selected = selected, role = Role.RadioButton, onClick = {
                                    model.setVoice(id)
                                    pickerOpen = false
                                }),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pickerOpen = false }) { Text("Close") } },
        )
    }
}
