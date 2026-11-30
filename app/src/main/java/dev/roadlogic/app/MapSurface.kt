package dev.roadlogic.app

import android.graphics.Color
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.clickable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.junctions.OsmMapBounds
import dev.roadlogic.app.junctions.contains
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point

private const val ROUTE_SOURCE = "roadlogic-route"
private const val ZONE_SOURCE = "roadlogic-zones"
private const val LOCATION_SOURCE = "roadlogic-location"
private const val DESTINATION_SOURCE = "roadlogic-destination"

@Composable
fun MapSurface(
    modifier: Modifier = Modifier,
    theme: MapTheme,
    signals: List<Coordinates> = emptyList(),
    location: LocationFix?,
    destination: Coordinates?,
    route: RoutePlan?,
    zoneGeoJson: String? = null,
    onViewportChanged: (OsmMapBounds) -> Unit = {},
    signalStatus: String? = null,
    signalCoverage: OsmMapBounds? = null,
    signalsLoading: Boolean = false,
    onRetrySignals: () -> Unit = {},
    followNavigation: Boolean,
    onDestinationSelected: (Coordinates) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    val currentDestinationCallback by rememberUpdatedState(onDestinationSelected)
    val currentViewportCallback by rememberUpdatedState(onViewportChanged)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleGeneration by remember { mutableIntStateOf(0) }
    var mapZoom by remember { mutableStateOf(11.0) }
    var visibleBounds by remember { mutableStateOf<OsmMapBounds?>(null) }
    var centeredOnLocation by remember { mutableStateOf(false) }

    DisposableEffect(mapView, lifecycle) {
        var started = false
        var resumed = false
        var destroyed = false
        fun start() { if (!started) { mapView.onStart(); started = true } }
        fun resume() { if (!resumed) { start(); mapView.onResume(); resumed = true } }
        fun pause() { if (resumed) { mapView.onPause(); resumed = false } }
        fun stop() { if (started) { pause(); mapView.onStop(); started = false } }
        fun destroy() { if (!destroyed) { stop(); mapView.onDestroy(); destroyed = true } }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> start()
                Lifecycle.Event.ON_RESUME -> resume()
                Lifecycle.Event.ON_PAUSE -> pause()
                Lifecycle.Event.ON_STOP -> stop()
                Lifecycle.Event.ON_DESTROY -> destroy()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) start()
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) resume()
        onDispose { lifecycle.removeObserver(observer); destroy() }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { readyMap ->
            readyMap.cameraPosition = CameraPosition.Builder().target(LatLng(52.4862, -1.8904)).zoom(11.0).build()
            readyMap.addOnMapLongClickListener { point ->
                currentDestinationCallback(Coordinates(point.latitude, point.longitude))
                true
            }
            readyMap.addOnCameraIdleListener {
                mapZoom = readyMap.cameraPosition.zoom
                val bounds = readyMap.projection.visibleRegion.latLngBounds
                val visible = OsmMapBounds(bounds.latitudeSouth, bounds.longitudeWest, bounds.latitudeNorth, bounds.longitudeEast)
                visibleBounds = visible
                currentViewportCallback(visible)
            }
            map = readyMap
        }
    }

    LaunchedEffect(map, styleGeneration, location) {
        if (map != null && location == null && styleGeneration > 0) {
            delay(1_500)
            val bounds = map?.projection?.visibleRegion?.latLngBounds ?: return@LaunchedEffect
            currentViewportCallback(OsmMapBounds(bounds.latitudeSouth, bounds.longitudeWest, bounds.latitudeNorth, bounds.longitudeEast))
        }
    }

    val useDarkStyle = theme == MapTheme.DARK || (theme == MapTheme.SYSTEM && androidx.compose.foundation.isSystemInDarkTheme())
    val styleUrl = if (useDarkStyle) "https://tiles.openfreemap.org/styles/dark" else "https://tiles.openfreemap.org/styles/liberty"
    LaunchedEffect(map, styleUrl) {
        map?.setStyle(styleUrl) { style ->
            style.addSource(GeoJsonSource(ZONE_SOURCE))
            style.addLayer(FillLayer("roadlogic-zone-fills", ZONE_SOURCE).withProperties(
                fillColor(Color.rgb(228, 157, 60)), fillOpacity(0.16f),
            ))
            style.addLayer(LineLayer("roadlogic-zone-borders", ZONE_SOURCE).withProperties(
                lineColor(Color.rgb(237, 167, 62)), lineWidth(2f),
            ))
            style.addSource(GeoJsonSource(ROUTE_SOURCE))
            style.addLayer(LineLayer("roadlogic-route-line", ROUTE_SOURCE).withProperties(
                lineColor(Color.rgb(31, 184, 174)), lineWidth(6f),
            ))
            style.addSource(GeoJsonSource("roadlogic-signals"))
            val icon = android.graphics.Bitmap.createBitmap(24, 48, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(icon)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.WHITE
            canvas.drawRoundRect(0f, 0f, 24f, 48f, 5f, 5f, paint)
            paint.color = Color.rgb(25,25,25)
            canvas.drawRoundRect(2f, 2f, 22f, 46f, 4f, 4f, paint)
            listOf(Color.rgb(230,70,60), Color.rgb(245,185,40), Color.rgb(60,180,110)).forEachIndexed { index, color ->
                paint.color = color
                canvas.drawCircle(12f, 10f + index * 14f, 5f, paint)
            }
            style.addImage("traffic-signal", icon)
            style.addLayer(org.maplibre.android.style.layers.SymbolLayer("roadlogic-signal-icons", "roadlogic-signals").withProperties(
                org.maplibre.android.style.layers.PropertyFactory.iconImage("traffic-signal"),
                org.maplibre.android.style.layers.PropertyFactory.iconSize(0.8f),
                org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap(true),
            ).apply { minZoom = 12f })
            style.addSource(GeoJsonSource(LOCATION_SOURCE))
            style.addLayer(CircleLayer("roadlogic-location-dot", LOCATION_SOURCE).withProperties(
                circleColor(Color.rgb(47, 151, 239)), circleRadius(9f),
                circleStrokeColor(Color.WHITE), circleStrokeWidth(3f),
            ))
            style.addSource(GeoJsonSource(DESTINATION_SOURCE))
            style.addLayer(CircleLayer("roadlogic-destination-dot", DESTINATION_SOURCE).withProperties(
                circleColor(Color.rgb(238, 94, 73)), circleRadius(10f),
                circleStrokeColor(Color.WHITE), circleStrokeWidth(3f),
            ))
            styleGeneration++
        }
    }

    LaunchedEffect(map, styleGeneration, zoneGeoJson) {
        map?.style?.getSourceAs<GeoJsonSource>(ZONE_SOURCE)?.setGeoJson(
            zoneGeoJson ?: "{\"type\":\"FeatureCollection\",\"features\":[]}"
        )
    }
    LaunchedEffect(map, styleGeneration, route?.id) {
        map?.style?.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.let { source ->
            if (route != null) source.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(route.points.map { Point.fromLngLat(it.longitude, it.latitude) })))
            else source.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
        }
    }
    LaunchedEffect(map, styleGeneration, destination) {
        map?.style?.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE)?.let { source ->
            if (destination != null) source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(destination.longitude, destination.latitude)))
            else source.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
        }
    }
    LaunchedEffect(map, styleGeneration, location, followNavigation) {
        map?.style?.getSourceAs<GeoJsonSource>(LOCATION_SOURCE)?.let { source ->
            if (location != null) source.setGeoJson(Feature.fromGeometry(Point.fromLngLat(location.coordinates.longitude, location.coordinates.latitude)))
        }
        if (map != null && styleGeneration > 0 && location != null && (!centeredOnLocation || followNavigation)) {
            val update = CameraUpdateFactory.newLatLngZoom(LatLng(location.coordinates.latitude, location.coordinates.longitude), if (followNavigation) 16.0 else 15.0)
            map?.animateCamera(update, if (followNavigation) 240 else 800)
            centeredOnLocation = true
        }
    }

    LaunchedEffect(map, styleGeneration, signals) {
        map?.style?.getSourceAs<GeoJsonSource>("roadlogic-signals")?.setGeoJson(
            org.maplibre.geojson.FeatureCollection.fromFeatures(signals.map {
                Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude))
            })
        )
    }

    LaunchedEffect(map, route?.id) {
        if (route != null && !followNavigation) {
            val bounds = LatLngBounds.Builder().includes(route.points.map { LatLng(it.latitude, it.longitude) }).build()
            mapView.post { map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 100), 700) }
        }
    }

    val visibleSignalCount = signals.count { point ->
        visibleBounds?.let { point.latitude in it.south..it.north && point.longitude in it.west..it.east } ?: false
    }
    val fullCoverage = visibleBounds?.let { signalCoverage?.contains(it) } == true
    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        Surface(
            Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).widthIn(max = 240.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        ) {
            Text(
                when {
                    signalStatus != null && signalsLoading -> signalStatus
                    signalStatus != null -> "$signalStatus · tap to retry"
                    signalsLoading -> "Loading mapped signals…"
                    signals.isNotEmpty() && mapZoom < 12 -> "Mapped signals loaded · zoom in to see them"
                    signalCoverage != null && !fullCoverage -> "$visibleSignalCount mapped signals · partial area; zoom in or pan for more"
                    visibleSignalCount > 0 -> "$visibleSignalCount mapped signal locations · not live"
                    else -> if (fullCoverage) "No OSM signals mapped in this area" else "No mapped signals loaded here · tap to retry"
                },
                Modifier.padding(8.dp).then(if (!signalsLoading) Modifier.clickable(onClick = onRetrySignals) else Modifier),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}
