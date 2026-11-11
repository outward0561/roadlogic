package dev.roadlogic.app

import java.util.Locale

data class Coordinates(val latitude: Double, val longitude: Double) {
    init {
        require(latitude.isFinite() && latitude in -90.0..90.0) { "Latitude must be between -90 and 90" }
        require(longitude.isFinite() && longitude in -180.0..180.0) { "Longitude must be between -180 and 180" }
    }

    fun display(): String = String.format(Locale.UK, "%.5f, %.5f", latitude, longitude)

    companion object {
        fun parse(latitude: String, longitude: String): Coordinates? {
            val lat = latitude.trim().toDoubleOrNull() ?: return null
            val lon = longitude.trim().toDoubleOrNull() ?: return null
            return runCatching { Coordinates(lat, lon) }.getOrNull()
        }
    }
}
