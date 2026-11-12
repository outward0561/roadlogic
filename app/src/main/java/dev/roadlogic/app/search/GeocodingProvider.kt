package dev.roadlogic.app.search

import dev.roadlogic.app.Coordinates

data class GeocodingResult(
    val title: String,
    val subtitle: String?,
    val coordinates: Coordinates,
)

fun interface GeocodingProvider {
    suspend fun search(query: String): List<GeocodingResult>
}

sealed interface DestinationSearchState {
    data object Idle : DestinationSearchState
    data object Loading : DestinationSearchState
    data class Results(val places: List<GeocodingResult>) : DestinationSearchState
    data object Empty : DestinationSearchState
    data object Unavailable : DestinationSearchState
}
