package dev.roadlogic.app

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.maplibre.android.MapLibre

class MainActivity : ComponentActivity() {
    private val model by viewModels<AppViewModel> { AppViewModel.Factory(applicationContext) }
    private var hasLocationPermission by mutableStateOf(false)
    private var waitingForNotificationPermission = false
    private var askedAboutNotifications = false

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshLocationPermission()
        if (hasLocationPermission) model.startLocation()
    }
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (waitingForNotificationPermission) model.startGpsNavigation()
        waitingForNotificationPermission = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        waitingForNotificationPermission = savedInstanceState?.getBoolean("waitingForNotifications") ?: false
        askedAboutNotifications = savedInstanceState?.getBoolean("askedAboutNotifications") ?: false
        MapLibre.getInstance(this)
        refreshLocationPermission()
        setContent {
            val settings by model.settings.collectAsStateWithLifecycle()
            val mode by model.navigationMode.collectAsStateWithLifecycle()
            LaunchedEffect(mode) {
                if (mode == NavigationMode.NONE) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            val dark = useDarkTheme(settings.theme)
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !dark
                    isAppearanceLightNavigationBars = !dark
                }
            }
            RoadLogicTheme(settings.theme) {
                RoadLogicApp(
                    model = model,
                    hasLocationPermission = hasLocationPermission,
                    requestLocationPermission = {
                        permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    },
                    startGpsNavigation = ::beginGpsNavigation,
                    stopGuidance = model::stopNavigation,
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
        if (intent.action == NavigationForegroundService.ACTION_STOP) model.stopNavigation()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("waitingForNotifications", waitingForNotificationPermission)
        outState.putBoolean("askedAboutNotifications", askedAboutNotifications)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        model.stopLocationUnlessNavigating()
        super.onStop()
    }

    override fun onDestroy() {
        if (isFinishing && model.isGpsNavigationActive) model.stopNavigation()
        super.onDestroy()
    }

    private fun beginGpsNavigation() {
        if (waitingForNotificationPermission) return
        if (Build.VERSION.SDK_INT >= 33 && !askedAboutNotifications &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            waitingForNotificationPermission = true
            askedAboutNotifications = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else model.startGpsNavigation()
    }

    private fun refreshLocationPermission() {
        hasLocationPermission = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }
}

@Composable
private fun useDarkTheme(theme: MapTheme): Boolean =
    theme == MapTheme.DARK || (theme == MapTheme.SYSTEM && isSystemInDarkTheme())

@Composable
private fun RoadLogicTheme(theme: MapTheme, content: @Composable () -> Unit) {
    val dark = useDarkTheme(theme)
    val colours = if (dark) darkColorScheme(
        primary = Color(0xFF95E1D0),
        onPrimary = Color(0xFF00382E),
        background = Color(0xFF101719),
        surface = Color(0xFF142022),
        onSurface = Color(0xFFF0F6F5),
        surfaceVariant = Color(0xFF243335),
        onSurfaceVariant = Color(0xFFBACBC9),
        surfaceContainer = Color(0xFF1A282A),
        surfaceContainerHigh = Color(0xFF233234),
        secondaryContainer = Color(0xFF2B4945),
        onSecondaryContainer = Color(0xFFCAE9E3),
        outline = Color(0xFF8DA39F),
        outlineVariant = Color(0xFF344745),
    ) else lightColorScheme(
        primary = Color(0xFF006A58),
        background = Color(0xFFF4F8F7),
        surface = Color.White,
        onSurface = Color(0xFF162321),
        surfaceVariant = Color(0xFFE5EFEC),
        onSurfaceVariant = Color(0xFF455A56),
        surfaceContainer = Color(0xFFF2F8F6),
        surfaceContainerHigh = Color(0xFFE9F2EF),
        secondaryContainer = Color(0xFFD5EEE6),
        onSecondaryContainer = Color(0xFF183D34),
        outline = Color(0xFF677B76),
        outlineVariant = Color(0xFFC9D8D4),
    )
    MaterialTheme(colorScheme = colours, content = content)
}
