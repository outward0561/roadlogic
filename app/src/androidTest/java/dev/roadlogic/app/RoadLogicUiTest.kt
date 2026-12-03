package dev.roadlogic.app

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.ViewModelProvider
import androidx.core.content.ContextCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.roadlogic.app.routing.RoutingMode
import dev.roadlogic.app.voice.AndroidNavigationVoice
import dev.roadlogic.app.voice.VoiceId
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView

@RunWith(AndroidJUnit4::class)
class RoadLogicUiTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun voiceSettingsAreReachableAndTheSavedChoiceSurvivesReopen() {
        val settings = SettingsRepository(context)
        val previous = runBlocking { settings.settings.first() }
        try {
            val voice = VoiceId("dev.roadlogic.test", "en-gb-test")
            runBlocking {
                settings.setSpokenInstructions(true)
                settings.setVoice(voice)
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                click("Settings")
                awaitText("Test voice")
                click("Spoken directions")
                await { !runBlocking { SettingsRepository(context).settings.first().spokenInstructions } }
                val reopened = runBlocking { SettingsRepository(context).settings.first() }
                assertFalse(reopened.spokenInstructions)
                assertEquals(voice, reopened.voice)
                click("Back")
                awaitText("Search destination")
            }
        } finally {
            runBlocking {
                settings.setSpokenInstructions(previous.spokenInstructions)
                settings.setVoice(previous.voice)
            }
        }
    }

    @Test
    fun plansFromAChosenStartingPlaceAndCanCollapseRouteDetails() {
        val settings = SettingsRepository(context)
        val previousUrl = runBlocking { settings.settings.first().routingServerUrl }
        val junctions = context.getSharedPreferences("junction_preferences", 0)
        val previousSignals = junctions.getBoolean("enabled", true)
        val previousCrossings = junctions.getBoolean("avoidCrossTraffic", true)
        LocalRouter().use { router ->
            try {
                runBlocking { settings.setRoutingServerUrl(router.url) }
                junctions.edit().putBoolean("enabled", false).putBoolean("avoidCrossTraffic", false).commit()
                ActivityScenario.launch(MainActivity::class.java).use {
                    click("Search destination")
                    enterCoordinates("52.487, -1.889")
                    click("Coordinates")
                    await { findText("Show route details") != null || findText("Choose a different starting place") != null }
                    if (findText("Show route details") != null) click("Show route details")
                    click("Choose a different starting place")
                    enterCoordinates("52.4862, -1.8904")
                    click("Coordinates")
                    awaitText("Show route details")
                    SystemClock.sleep(650) // Let the IME finish hiding before acting on the sheet.
                    click("Show route details")
                    awaitText("Use current location")
                    swipe("route details", down = true)
                    await("Route details stayed visible after a downward swipe") { findText("Use current location") == null }
                    awaitText("route details")
                }
            } finally {
                runBlocking { settings.setRoutingServerUrl(previousUrl) }
                junctions.edit().putBoolean("enabled", previousSignals).putBoolean("avoidCrossTraffic", previousCrossings).commit()
            }
        }
    }

    @Test
    fun routeOptionsShowTimeAndDistanceAndIdentifyTheRecommendation() {
        val settings = SettingsRepository(context)
        val previous = runBlocking { settings.settings.first() }
        val junctions = context.getSharedPreferences("junction_preferences", 0)
        val previousSignals = junctions.getBoolean("enabled", true)
        val previousCrossings = junctions.getBoolean("avoidCrossTraffic", true)
        val alternateTrip = """
            {"summary":{"length":22.531,"time":1920},"legs":[{"shape":"??_kiF_af@_af@or_F"}]}
        """.trimIndent()
        LocalRouter("??_etB_vgC_g{Co}}B", lengthKm = 21.243, timeSeconds = 1620, alternateTrip = alternateTrip).use { router ->
            try {
                runBlocking {
                    settings.setRoutingServerUrl(router.url)
                    settings.setRoutingPreferences(previous.routingPreferences.copy(mode = RoutingMode.FASTEST))
                    settings.setTrafficEnabled(false)
                    settings.setUnits(DistanceUnits.IMPERIAL)
                }
                junctions.edit().putBoolean("enabled", false).putBoolean("avoidCrossTraffic", false).commit()
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    lateinit var model: AppViewModel
                    scenario.onActivity { activity ->
                        model = ViewModelProvider(activity, AppViewModel.Factory(context))[AppViewModel::class.java]
                    }
                    await { model.settings.value.routingServerUrl == router.url }
                    scenario.onActivity {
                        model.setManualOrigin(Coordinates(0.0, 0.0))
                        model.selectDestination(Coordinates(0.14, 0.135))
                    }
                    click("Show route details")
                    awaitText("Route 1 · Recommended")
                    awaitText("27 min · 13.2 mi")
                    awaitText("Route 2 · 5 min slower")
                    awaitText("32 min · 14.0 mi")
                    click("Route 2 · 5 min slower")
                    awaitText("14.0 mi • Arrive")
                    awaitText("Route 1 · Recommended")
                    scenario.onActivity { model.setUnits(DistanceUnits.METRIC) }
                    awaitText("27 min · 21.2 km")
                    awaitText("32 min · 22.5 km")
                }
            } finally {
                runBlocking {
                    settings.setRoutingServerUrl(previous.routingServerUrl)
                    settings.setRoutingPreferences(previous.routingPreferences)
                    settings.setTrafficEnabled(previous.trafficEnabled)
                    settings.setUnits(previous.units)
                }
                junctions.edit().putBoolean("enabled", previousSignals).putBoolean("avoidCrossTraffic", previousCrossings).commit()
            }
        }
    }

    @Test
    fun drivingShowsLanesAndCentredRoundaboutExitAndKeepsTheDisplayAwake() {
        val settings = SettingsRepository(context)
        val previousUrl = runBlocking { settings.settings.first().routingServerUrl }
        val junctions = context.getSharedPreferences("junction_preferences", 0)
        val signals = junctions.getBoolean("enabled", true)
        val crossings = junctions.getBoolean("avoidCrossTraffic", true)
        LocalRouter(shape = "obobcB~dkrBkz@syA{}L?").use { router ->
            try {
                runBlocking { settings.setRoutingServerUrl(router.url) }
                junctions.edit().putBoolean("enabled", false).putBoolean("avoidCrossTraffic", false).commit()
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    val map = AtomicReference<MapLibreMap>()
                    lateinit var model: AppViewModel
                    scenario.onActivity { activity ->
                        model = ViewModelProvider(activity, AppViewModel.Factory(context))[AppViewModel::class.java]
                    }
                    await { model.settings.value.routingServerUrl == router.url }
                    scenario.onActivity {
                        model.setManualOrigin(Coordinates(52.4862, -1.8904))
                        model.selectDestination(Coordinates(52.4943, -1.88895))
                    }
                    awaitText("Show route details")
                    scenario.onActivity { requireNotNull(it.window.decorView.mapView()).getMapAsync(map::set) }
                    await { map.get() != null }
                    scenario.onActivity { model.startSimulation(2f) }
                    await("Roundabout exit and active lane were not shown") {
                        findNode { it.contentDescription?.contains("Roundabout, exit 3") == true } != null &&
                            findText("Use the right lane") != null
                    }
                    await("The camera did not tilt and follow the route heading") {
                        var driving = false
                        scenario.onActivity {
                            val camera = map.get().cameraPosition
                            driving = camera.tilt > 40.0 && camera.bearing in 20.0..70.0
                        }
                        driving
                    }
                    scenario.onActivity {
                        assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
                        map.get().moveCamera(CameraUpdateFactory.newLatLng(LatLng(52.50, -1.86)))
                    }
                    val centre = requireNotNull(findNode { it.contentDescription?.contains("Recentre map") == true })
                    assertTrue(centre.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                    await("The camera did not return to the simulated vehicle") {
                        var centred = false
                        scenario.onActivity {
                            val camera = map.get().cameraPosition
                            centred = camera.tilt > 40 && camera.target!!.longitude in -1.892..-1.885
                        }
                        centred
                    }
                    scenario.onActivity { model.stopNavigation() }
                    await("The keep-awake flag remained active after guidance ended") {
                        var awake = true
                        scenario.onActivity {
                            awake = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0
                        }
                        !awake
                    }
                }
            } finally {
                runBlocking { settings.setRoutingServerUrl(previousUrl) }
                junctions.edit().putBoolean("enabled", signals).putBoolean("avoidCrossTraffic", crossings).commit()
            }
        }
    }

    @Test
    fun anInstalledOfflineVoiceCanSpeakWithTheScreenOff() {
        val voice = AndroidNavigationVoice(context)
        val session = SystemClock.elapsedRealtimeNanos()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { voice.prepare() }
                await { !voice.catalogue.value.loading }
                val installed = voice.catalogue.value.resolve(null)
                assumeTrue("The emulator has no installed offline English voice", installed != null)
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_COARSE_LOCATION)
                instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_FINE_LOCATION)
                activity.onActivity {
                    val service = Intent(it, NavigationForegroundService::class.java)
                        .putExtra(NavigationForegroundService.EXTRA_SESSION, session)
                    ContextCompat.startForegroundService(it, service)
                }
                await("The GPS foreground service did not start") {
                    NavigationForegroundService.state.value?.let { it.running && it.sessionId == session } == true
                }
                val power = context.getSystemService(PowerManager::class.java)
                shell("input keyevent KEYCODE_SLEEP")
                try {
                    await("The emulator screen did not turn off") { !power.isInteractive }
                    val finished = CountDownLatch(1)
                    val spoken = AtomicBoolean()
                    instrumentation.runOnMainSync {
                        assertTrue(voice.speak("Turn left.", installed?.id) { completed ->
                            spoken.set(completed)
                            finished.countDown()
                        })
                    }
                    assertTrue("Offline synthesis did not complete", finished.await(18, TimeUnit.SECONDS))
                    assertTrue("The speech engine did not complete playback", spoken.get())
                } finally {
                    shell("input keyevent KEYCODE_WAKEUP")
                    shell("wm dismiss-keyguard")
                }
            }
        } finally {
            instrumentation.runOnMainSync {
                voice.close()
                context.stopService(Intent(context, NavigationForegroundService::class.java))
            }
        }
    }

    private fun enterCoordinates(value: String) {
        assertTrue(await {
            val field = findNode { it.isEditable }
            field?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }) == true
        })
    }

    private fun click(text: String) {
        awaitText(text)
        await("Could not activate $text") {
            var node = findText(text)
            while (node != null && !node.isClickable) node = node.parent
            node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    private fun awaitText(text: String) = await("Could not find $text") { findText(text) != null }

    private fun swipe(label: String, down: Boolean) {
        awaitText(label)
        SystemClock.sleep(250)
        val bounds = Rect()
        requireNotNull(findText(label)).getBoundsInScreen(bounds)
        val distance = (80 * context.resources.displayMetrics.density).toInt()
        val end = bounds.centerY() + if (down) distance else -distance
        shell("input swipe ${bounds.centerX()} ${bounds.centerY()} ${bounds.centerX()} $end 350")
    }

    private fun shell(command: String) {
        val result = instrumentation.uiAutomation.executeShellCommand(command)
        ParcelFileDescriptor.AutoCloseInputStream(result).use { it.readBytes() }
    }

    private fun findText(text: String) = findNode {
        it.text?.contains(text) == true && it.refresh() && it.isVisibleToUser && it.text?.contains(text) == true
    }

    private fun findNode(predicate: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val automation = instrumentation.uiAutomation
        val info = automation.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            automation.serviceInfo = info
        }
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        automation.rootInActiveWindow?.takeIf { it.packageName == context.packageName }?.let(pending::addLast)
        if (pending.isEmpty()) {
            automation.windows.mapNotNull { it.root }.filter { it.packageName == context.packageName }.forEach(pending::addLast)
        }
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (current.isVisibleToUser && predicate(current)) return current
            for (index in 0 until current.childCount) {
                current.getChild(index)?.let(pending::addLast)
            }
        }
        return null
    }

    private fun await(message: String = "Timed out waiting for the app", predicate: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return true
            SystemClock.sleep(100)
        }
        val labels = mutableListOf<String>()
        findNode { node ->
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let(labels::add)
            false
        }
        throw AssertionError("$message. Visible labels: ${labels.distinct()}")
    }

    /** A tiny Valhalla fixture served to the real HTTP client in the debug app. */
    private fun View.mapView(): MapView? {
        if (this is MapView) return this
        if (this is ViewGroup) {
            for (index in 0 until childCount) getChildAt(index).mapView()?.let { return it }
        }
        return null
    }

    private class LocalRouter(
        shape: String = "obobcB~dkrBwQ_Xg^o}@",
        lengthKm: Double = 0.2,
        timeSeconds: Int = 60,
        alternateTrip: String? = null,
    ) : AutoCloseable {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val url = "http://127.0.0.1:${server.localPort}"
        private val json = """
            {"trip":{"summary":{"length":$lengthKm,"time":$timeSeconds},"legs":[{
              "shape":"$shape",
              "maneuvers":[
                {"type":1,"instruction":"Head north.","begin_shape_index":0,"length":0.05},
                {"type":26,"instruction":"Take the third exit.","begin_shape_index":1,"length":0.15,"roundabout_exit_count":3,
                 "lanes":[{"directions":2},{"directions":64,"active":64}]}
              ]
            }]}${alternateTrip?.let { ",\"alternates\":[{\"trip\":$it}]" }.orEmpty()}}
        """.trimIndent().toByteArray()

        private val worker = thread(isDaemon = true, name = "valhalla-test-server") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    it.soTimeout = 5_000
                    val request = it.getInputStream().bufferedReader()
                    val path = request.readLine()
                    var length = 0
                    while (true) {
                        val header = request.readLine() ?: break
                        if (header.isEmpty()) break
                        if (header.startsWith("Content-Length:", ignoreCase = true)) {
                            length = header.substringAfter(':').trim().toInt()
                        }
                    }
                    repeat(length) { request.read() }
                    val status = if (path?.contains(" /route") == true) "200 OK" else "404 Not Found"
                    val header = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n"
                    val response = it.getOutputStream()
                    response.write(header.toByteArray())
                    response.write(json)
                    response.flush()
                }
            }
        }

        override fun close() {
            server.close()
            worker.join(5_000)
        }
    }
}
