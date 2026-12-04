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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.roadlogic.app.routing.RoutePlan
import dev.roadlogic.app.routing.RouteLeg
import dev.roadlogic.app.routing.JourneyStop
import dev.roadlogic.app.navigation.NavigationProgress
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
import org.maplibre.android.style.layers.PropertyFactory.textColor
import org.maplibre.android.style.layers.PropertyFactory.textField
import org.maplibre.android.style.layers.PropertyFactory.textSize
import org.maplibre.android.style.layers.PropertyFactory.textAllowOverlap
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.cos
import kotlin.math.sin

private const val ZONE_SOURCE = "roadlogic-zones"
private const val LOCATION_SOURCE = "roadlogic-location"
private const val DESTINATION_SOURCE = "roadlogic-destination"
private const val COMPLETED_ROUTE_SOURCE = "roadlogic-completed-route"
private const val MAX_VISIBLE_ROUTE_LEGS = 10

@Composable
fun MapSurface(
    modifier: Modifier = Modifier,
    theme: MapTheme,
    signals: List<Coordinates> = emptyList(),
    location: LocationFix?,
    destination: Coordinates?,
    route: RoutePlan?,
    tripStops: List<JourneyStop> = emptyList(),
    navigationProgress: NavigationProgress? = null,
    zoneGeoJson: String? = null,
    onViewportChanged: (OsmMapBounds) -> Unit = {},
    signalStatus: String? = null,
    signalCoverage: OsmMapBounds? = null,
    signalsLoading: Boolean = false,
    onRetrySignals: () -> Unit = {},
    followNavigation: Boolean,
    travelBearing: Double? = null,
    recentreRequest: Int = 0,
    showSignalStatus: Boolean = true,
    onDestinationSelected: (Coordinates) -> Unit,
) {
    val context = LocalContext.current
    val pixelsPerDp = LocalDensity.current.density
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mapView = remember { MapView(context).apply { onCreate(null) } }
    val currentDestinationCallback by rememberUpdatedState(onDestinationSelected)
    val currentViewportCallback by rememberUpdatedState(onViewportChanged)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styleGeneration by remember { mutableIntStateOf(0) }
    var mapZoom by remember { mutableStateOf(11.0) }
    var visibleBounds by remember { mutableStateOf<OsmMapBounds?>(null) }
    var centeredOnLocation by remember { mutableStateOf(false) }
    var following by remember { mutableStateOf(followNavigation) }
    var movedByGesture by remember { mutableStateOf(false) }
    var appliedRecentre by remember { mutableIntStateOf(recentreRequest) }
    val locationSmoother = remember { LocationDisplaySmoother() }
    var animatedLocation by remember { mutableStateOf<LocationFix?>(location) }
    val latestAnimatedLocation by rememberUpdatedState(animatedLocation)
    val latestTravelBearing by rememberUpdatedState(travelBearing)
    val latestNavigationProgress by rememberUpdatedState(navigationProgress)
    val latestFollowing by rememberUpdatedState(following)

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
            readyMap.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    movedByGesture = true
                    following = false
                }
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
            repeat(MAX_VISIBLE_ROUTE_LEGS) { index ->
                val sourceId = "roadlogic-route-$index"
                style.addSource(GeoJsonSource(sourceId))
                style.addLayer(LineLayer("roadlogic-route-outline-$index", sourceId).withProperties(
                    lineColor(if (useDarkStyle) Color.rgb(12, 20, 25) else Color.WHITE), lineWidth(18f),
                ))
                style.addLayer(LineLayer("roadlogic-route-line-$index", sourceId).withProperties(
                    lineColor(JourneyRoutePalette.colorAt(index)), lineWidth(12f),
                ))
            }
            style.addSource(GeoJsonSource(COMPLETED_ROUTE_SOURCE))
            style.addLayer(LineLayer("roadlogic-route-completed", COMPLETED_ROUTE_SOURCE).withProperties(
                lineColor(if (useDarkStyle) Color.rgb(135, 143, 151) else Color.rgb(100, 108, 117)),
                lineWidth(8f),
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
                circleColor(Color.rgb(238, 94, 73)), circleRadius(13f),
                circleStrokeColor(Color.WHITE), circleStrokeWidth(3f),
            ))
            style.addLayer(org.maplibre.android.style.layers.SymbolLayer("roadlogic-stop-numbers", DESTINATION_SOURCE).withProperties(
                textField("{number}"), textColor(Color.WHITE), textSize(12f), textAllowOverlap(true),
            ))
            styleGeneration++
        }
    }

    LaunchedEffect(map, styleGeneration, zoneGeoJson) {
        map?.style?.getSourceAs<GeoJsonSource>(ZONE_SOURCE)?.setGeoJson(
            zoneGeoJson ?: "{\"type\":\"FeatureCollection\",\"features\":[]}"
        )
    }
    LaunchedEffect(map, styleGeneration, route?.id, route?.legs, followNavigation, navigationProgress?.activeLegIndex, navigationProgress?.confirmedDistanceAlongMetres) {
        val activeRoute = route
        val routeLegs = activeRoute?.let { current ->
            current.legs.ifEmpty {
                if (current.points.size >= 2) listOf(RouteLeg(0, 0, current.points.lastIndex, current.distanceMetres, current.durationSeconds, current.points.last()))
                else emptyList()
            }
        }.orEmpty()
        repeat(MAX_VISIBLE_ROUTE_LEGS) { index ->
            val source = map?.style?.getSourceAs<GeoJsonSource>("roadlogic-route-$index") ?: return@repeat
            val leg = routeLegs.getOrNull(index)
            if (leg == null || activeRoute == null) {
                source.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
            } else {
                val from = leg.startShapeIndex.coerceIn(0, activeRoute.points.lastIndex)
                val to = leg.endShapeIndex.coerceIn(from, activeRoute.points.lastIndex)
                val points = activeRoute.points.subList(from, to + 1)
                if (points.size >= 2) source.setGeoJson(Feature.fromGeometry(
                    LineString.fromLngLats(points.map { Point.fromLngLat(it.longitude, it.latitude) }),
                )) else source.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
            }
            map?.style?.getLayerAs<LineLayer>("roadlogic-route-line-$index")?.setProperties(
                lineWidth(if (followNavigation && index == navigationProgress?.activeLegIndex) 16f else 12f),
            )
        }
        val travelled = if (followNavigation && activeRoute != null && navigationProgress?.positionUncertain == false) {
            routePointsThrough(activeRoute, navigationProgress.confirmedDistanceAlongMetres)
        } else emptyList()
        map?.style?.getSourceAs<GeoJsonSource>(COMPLETED_ROUTE_SOURCE)?.let { source ->
            if (travelled.size >= 2) source.setGeoJson(
                Feature.fromGeometry(LineString.fromLngLats(travelled.map { Point.fromLngLat(it.longitude, it.latitude) })),
            ) else source.setGeoJson("{\"type\":\"FeatureCollection\",\"features\":[]}")
        }
    }
    LaunchedEffect(map, styleGeneration, destination, tripStops) {
        map?.style?.getSourceAs<GeoJsonSource>(DESTINATION_SOURCE)?.let { source ->
            val stops = tripStops.ifEmpty { listOfNotNull(destination?.let { JourneyStop("destination", "Destination", it) }) }
            source.setGeoJson(org.maplibre.geojson.FeatureCollection.fromFeatures(stops.mapIndexed { index, stop ->
                Feature.fromGeometry(Point.fromLngLat(stop.coordinates.longitude, stop.coordinates.latitude))
                    .apply { addNumberProperty("number", index + 1) }
            }))
        }
    }
    LaunchedEffect(location, followNavigation, navigationProgress?.matchedPosition, navigationProgress?.positionUncertain) {
        val fix = location ?: return@LaunchedEffect
        val target = if (followNavigation && navigationProgress?.positionUncertain == false) {
            navigationProgress.matchedPosition ?: fix.coordinates
        } else fix.coordinates
        locationSmoother.accept(target, android.os.SystemClock.elapsedRealtime())
        animatedLocation = fix
    }

    LaunchedEffect(followNavigation) {
        following = followNavigation
    }
    LaunchedEffect(map, styleGeneration, followNavigation) {
        if (!followNavigation) return@LaunchedEffect
        val activeMap = map ?: return@LaunchedEffect
        var smoothHeading = activeMap.cameraPosition.bearing
        while (true) {
            val fix = latestAnimatedLocation
            if (fix == null) {
                delay(33)
                continue
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val point = locationSmoother.positionAt(now) ?: fix.coordinates
            map?.style?.getSourceAs<GeoJsonSource>(LOCATION_SOURCE)?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(point.longitude, point.latitude)),
            )
            val fixAge = fix.elapsedRealtimeMillis?.let { now - it }
            if (latestFollowing && (fixAge == null || fixAge in 0..3_000)) {
                val desiredHeading = latestTravelBearing ?: latestNavigationProgress?.routeBearingDegrees ?: smoothHeading
                smoothHeading = smoothAngle(smoothHeading, desiredHeading, 0.2)
                val speed = fix.speedMetresPerSecond?.takeIf { it.isFinite() }?.coerceIn(0f, 40f) ?: 0f
                val turnDistance = latestNavigationProgress?.distanceToManeuverMetres
                val speedZoom = (17.0 - speed * 0.023).coerceIn(15.9, 17.0)
                val turnZoom = if (turnDistance != null && turnDistance < 350.0) 0.35 else 0.0
                val target = targetAheadOf(point, smoothHeading, 36 + 1.35 * speed)
                val camera = CameraPosition.Builder()
                    .target(target)
                    .bearing(smoothHeading)
                    .tilt(50.0)
                    .zoom((speedZoom + turnZoom).coerceAtMost(17.25))
                    .build()
                activeMap.moveCamera(CameraUpdateFactory.newCameraPosition(camera))
            }
            delay(33)
        }
    }

    LaunchedEffect(map, styleGeneration, followNavigation, recentreRequest, location) {
        if (followNavigation) {
            if (recentreRequest != appliedRecentre) {
                appliedRecentre = recentreRequest
                centeredOnLocation = true
                movedByGesture = false
                following = true
            }
        } else {
            val fix = location ?: return@LaunchedEffect
            val recentering = recentreRequest != appliedRecentre
            val initialFix = !centeredOnLocation && !movedByGesture && route == null
            if (!recentering && !initialFix) return@LaunchedEffect
            centeredOnLocation = true
            movedByGesture = false
            appliedRecentre = recentreRequest
            val camera = CameraPosition.Builder()
                .target(LatLng(fix.coordinates.latitude, fix.coordinates.longitude))
                .bearing(0.0)
                .tilt(0.0)
                .zoom(15.0)
                .build()
            map?.animateCamera(CameraUpdateFactory.newCameraPosition(camera), 550)
        }
    }

    LaunchedEffect(map, styleGeneration, location, followNavigation) {
        if (!followNavigation && location != null) {
            map?.style?.getSourceAs<GeoJsonSource>(LOCATION_SOURCE)?.setGeoJson(
                Feature.fromGeometry(Point.fromLngLat(location.coordinates.longitude, location.coordinates.latitude)),
            )
        }
    }

    LaunchedEffect(map, followNavigation) {
        if (!followNavigation && route == null) {
            val activeMap = map ?: return@LaunchedEffect
            val camera = activeMap.cameraPosition
            if (camera.tilt > 0.0 || camera.bearing != 0.0) {
                activeMap.moveCamera(CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder(camera).tilt(0.0).bearing(0.0).build(),
                ))
            }
        }
    }

    LaunchedEffect(map, styleGeneration, signals) {
        map?.style?.getSourceAs<GeoJsonSource>("roadlogic-signals")?.setGeoJson(
            org.maplibre.geojson.FeatureCollection.fromFeatures(signals.map {
                Feature.fromGeometry(Point.fromLngLat(it.longitude, it.latitude))
            })
        )
    }

    LaunchedEffect(map, route?.id, followNavigation) {
        if (route != null && !followNavigation) {
            val bounds = LatLngBounds.Builder().includes(route.points.map { LatLng(it.latitude, it.longitude) }).build()
            mapView.post {
                if (mapView.height <= 0 || mapView.width <= 0) return@post
                val side = (28 * pixelsPerDp).toInt().coerceAtMost(mapView.width / 5)
                val top = (100 * pixelsPerDp).toInt().coerceAtMost(mapView.height / 4)
                val bottom = (190 * pixelsPerDp).toInt().coerceAtMost(mapView.height / 3)
                map?.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 0.0, 0.0, side, top, side, bottom), 700)
            }
        }
    }

    val visibleSignalCount = remember(showSignalStatus, visibleBounds, signals) {
        val bounds = visibleBounds
        if (!showSignalStatus || bounds == null) 0
        else signals.count { it.latitude in bounds.south..bounds.north && it.longitude in bounds.west..bounds.east }
    }
    val fullCoverage = visibleBounds?.let { signalCoverage?.contains(it) } == true
    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (showSignalStatus) {
            Surface(
                Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 120.dp).widthIn(max = 230.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
            ) {
                Text(
                    when {
                        signalStatus != null && signalsLoading -> signalStatus
                        signalStatus != null -> "$signalStatus · tap to retry"
                        signalsLoading -> "Loading mapped signals…"
                        signals.isNotEmpty() && mapZoom < 12 -> "Zoom in to see mapped signals"
                        signalCoverage != null && !fullCoverage -> "$visibleSignalCount signals mapped in part of this area"
                        visibleSignalCount > 0 -> "$visibleSignalCount mapped signals"
                        else -> if (fullCoverage) "No OSM signals mapped in this area" else "No mapped signals loaded here · tap to retry"
                    },
                    Modifier.then(if (!signalsLoading) Modifier.clickable(onClick = onRetrySignals) else Modifier).padding(8.dp),
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
    }
}

private fun targetAheadOf(point: Coordinates, bearing: Double, metres: Double): LatLng {
    val heading = Math.toRadians(bearing)
    val latitude = point.latitude + cos(heading) * metres / 111_195
    val scale = cos(Math.toRadians(point.latitude)).coerceAtLeast(0.01)
    val longitude = point.longitude + sin(heading) * metres / (111_195 * scale)
    return LatLng(latitude.coerceIn(-85.0, 85.0), (longitude + 540.0) % 360.0 - 180.0)
}

private class LocationDisplaySmoother {
    private var from: Coordinates? = null
    private var to: Coordinates? = null
    private var startedAtMillis = 0L

    fun accept(target: Coordinates, nowMillis: Long) {
        val current = positionAt(nowMillis) ?: target
        from = current
        to = target
        startedAtMillis = nowMillis
    }

    fun positionAt(nowMillis: Long): Coordinates? {
        val start = from ?: return to
        val end = to ?: return start
        val fraction = ((nowMillis - startedAtMillis).toDouble() / 900.0).coerceIn(0.0, 1.0)
        val eased = fraction * fraction * (3.0 - 2.0 * fraction)
        return Coordinates(
            start.latitude + (end.latitude - start.latitude) * eased,
            start.longitude + (end.longitude - start.longitude) * eased,
        )
    }
}

private fun smoothAngle(current: Double, target: Double, amount: Double): Double {
    val difference = (target - current + 540.0) % 360.0 - 180.0
    return (current + difference * amount + 360.0) % 360.0
}

private fun routePointsThrough(route: RoutePlan, distanceMetres: Double): List<Coordinates> {
    if (distanceMetres <= 0.0 || route.points.size < 2) return emptyList()
    val result = mutableListOf(route.points.first())
    var cumulative = 0.0
    for (index in 1 until route.points.size) {
        val start = route.points[index - 1]
        val end = route.points[index]
        val latitudeScale = 111_195.0
        val longitudeScale = latitudeScale * kotlin.math.cos(Math.toRadians((start.latitude + end.latitude) / 2.0))
        val length = kotlin.math.hypot((end.latitude - start.latitude) * latitudeScale, (end.longitude - start.longitude) * longitudeScale)
        if (cumulative + length >= distanceMetres) {
            val fraction = if (length <= 0.0) 0.0 else ((distanceMetres - cumulative) / length).coerceIn(0.0, 1.0)
            result += Coordinates(
                start.latitude + (end.latitude - start.latitude) * fraction,
                start.longitude + (end.longitude - start.longitude) * fraction,
            )
            return result
        }
        result += end
        cumulative += length
    }
    return result
}
