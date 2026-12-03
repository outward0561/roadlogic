package dev.roadlogic.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LocationFix(
    val coordinates: Coordinates,
    val accuracyMetres: Float,
    val speedMetresPerSecond: Float?,
    val bearingDegrees: Float?,
    val speedAccuracyMetresPerSecond: Float? = null,
    val elapsedRealtimeMillis: Long? = null,
    val bearingAccuracyDegrees: Float? = null,
)

class LocationRepository(context: Context) {
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(LocationManager::class.java)
    private val mutableFix = MutableStateFlow<LocationFix?>(null)
    val fix = mutableFix.asStateFlow()
    private var listening = false

    private val listener = LocationListener { location: Location ->
        val time = location.elapsedRealtimeNanos / 1_000_000
        val previous = mutableFix.value
        val age = previous?.elapsedRealtimeMillis?.let { time - it }
        if (age != null && (age <= 0 ||
                (age < 4_000 && location.provider != LocationManager.GPS_PROVIDER &&
                    location.accuracy > previous.accuracyMetres + 12))) return@LocationListener
        mutableFix.value = LocationFix(
            Coordinates(location.latitude, location.longitude),
            location.accuracy,
            location.speed.takeIf { location.hasSpeed() },
            location.bearing.takeIf { location.hasBearing() },
            location.speedAccuracyMetersPerSecond.takeIf { location.hasSpeedAccuracy() },
            time,
            location.bearingAccuracyDegrees.takeIf { location.hasBearingAccuracy() },
        )
    }

    fun start(): Boolean {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return false
        if (listening) return true

        return try {
            val providers = if (fine) listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                else listOf(LocationManager.NETWORK_PROVIDER)
            var started = false
            for (provider in providers) {
                if (manager.isProviderEnabled(provider)) {
                    manager.getLastKnownLocation(provider)?.let(listener::onLocationChanged)
                    manager.requestLocationUpdates(provider, 1_000L, 2f, listener, Looper.getMainLooper())
                    started = true
                }
            }
            listening = started
            started
        } catch (_: SecurityException) {
            false
        }
    }

    fun stop() {
        if (listening) manager.removeUpdates(listener)
        listening = false
    }

    companion object {
        @Volatile private var instance: LocationRepository? = null

        fun getInstance(context: Context): LocationRepository = instance ?: synchronized(this) {
            instance ?: LocationRepository(context.applicationContext).also { instance = it }
        }
    }
}
