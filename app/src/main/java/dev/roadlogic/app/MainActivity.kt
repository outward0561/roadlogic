package dev.roadlogic.app

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.startForegroundService
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.maplibre.android.MapLibre

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppViewModel> { AppViewModel.Factory(applicationContext) }
    private var hasLocationPermission by mutableStateOf(false)
    private var waitingForNotificationPermission = false

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshLocationPermission()
        if (hasLocationPermission) model.startLocation()
    }
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (waitingForNotificationPermission) startNavigationService()
        waitingForNotificationPermission = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        refreshLocationPermission()
        setContent {
            val settings by model.settings.collectAsStateWithLifecycle()
            RoadLogicTheme(settings.theme) {
                RoadLogicApp(
                    model = model,
                    hasLocationPermission = hasLocationPermission,
                    requestLocationPermission = {
                        permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    },
                    startGpsNavigation = ::beginGpsNavigation,
                    stopGuidance = ::stopGuidance,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        refreshLocationPermission()
        if (hasLocationPermission) model.startLocation()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == NavigationForegroundService.ACTION_STOP) stopGuidance()
    }

    override fun onStop() {
        model.stopLocationUnlessNavigating()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing && model.isGpsNavigationActive) stopGuidance()
        super.onDestroy()
    }

    private fun beginGpsNavigation() {
        if (!model.startGpsNavigation()) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            waitingForNotificationPermission = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else startNavigationService()
    }

    private fun startNavigationService() {
        startForegroundService(this, Intent(this, NavigationForegroundService::class.java))
    }

    private fun stopGuidance() {
        model.stopNavigation()
        stopService(Intent(this, NavigationForegroundService::class.java))
        if (hasLocationPermission) model.startLocation()
    }

    private fun refreshLocationPermission() {
        hasLocationPermission = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }
}

@Composable
private fun RoadLogicTheme(theme: MapTheme, content: @Composable () -> Unit) {
    val dark = theme == MapTheme.DARK || (theme == MapTheme.SYSTEM && isSystemInDarkTheme())
    val colours = if (dark) darkColorScheme(
        primary = Color(0xFF86D5C5),
        onPrimary = Color(0xFF00382F),
        background = Color(0xFF101719),
        surface = Color(0xFF172023),
    ) else lightColorScheme(
        primary = Color(0xFF006B5B),
        background = Color(0xFFF8FAF9),
        surface = Color.White,
    )
    MaterialTheme(colorScheme = colours, content = content)
}
