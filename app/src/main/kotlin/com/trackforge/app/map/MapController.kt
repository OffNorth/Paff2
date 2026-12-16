package com.trackforge.app.map

import android.content.Context
import android.view.View
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.trackforge.app.data.Prefs
import com.trackforge.core.geo.BBox
import com.trackforge.core.geo.LatLon
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource

object MapIds {
    val SOURCES = listOf("roads", "cands", "track", "vertex", "marks", "measure", "me")
}

/** Owns the MapLibre map: style, GeoJSON overlays, camera and tap callbacks. */
class MapController(private val prefs: Prefs) {
    private var map: MapLibreMap? = null
    private var styleReady = false
    private val geo = HashMap<String, String>()
    private var pendingCamera: (() -> Unit)? = null

    var onTap: ((LatLon, Double) -> Unit)? = null
    var onLongTap: ((LatLon, Double) -> Unit)? = null
    var onCameraIdle: ((LatLon, Double, BBox?) -> Unit)? = null

    var satellite by mutableStateOf(false)
    var terrain3d by mutableStateOf(false)
    var ready by mutableStateOf(false)

    fun attach(m: MapLibreMap) {
        map = m
        m.uiSettings.isRotateGesturesEnabled = true
        m.uiSettings.isTiltGesturesEnabled = true
        m.uiSettings.isAttributionEnabled = true
        m.uiSettings.isLogoEnabled = false
        m.uiSettings.setAttributionMargins(16, 0, 0, 16)
        m.addOnMapClickListener { p -> onTap?.invoke(LatLon(p.latitude, p.longitude), metersPerPixel(p.latitude)); true }
        m.addOnMapLongClickListener { p -> onLongTap?.invoke(LatLon(p.latitude, p.longitude), metersPerPixel(p.latitude)); true }
        m.addOnCameraIdleListener {
            val c = m.cameraPosition.target ?: return@addOnCameraIdleListener
            onCameraIdle?.invoke(LatLon(c.latitude, c.longitude), m.cameraPosition.zoom, visibleBBox())
        }
        m.cameraPosition = CameraPosition.Builder().target(LatLng(prefs.lastLat.toDouble(), prefs.lastLon.toDouble())).zoom(prefs.lastZoom.toDouble()).build()
        loadStyle()
    }

    fun loadStyle() {
        val m = map ?: return
        styleReady = false
        m.setStyle(Style.Builder().fromJson(MapStyle.build(prefs, satellite, terrain3d))) { _ ->
            styleReady = true; ready = true
            geo.forEach { (id, json) -> push(id, json) }
            pendingCamera?.invoke(); pendingCamera = null
        }
    }

    fun applySatellite(on: Boolean) { if (satellite != on) { satellite = on; loadStyle() } }
    fun applyTerrain(on: Boolean) { if (terrain3d != on) { terrain3d = on; loadStyle() } }

    private fun push(id: String, json: String) {
        val style = map?.style ?: return
        style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(json)
    }

    fun setGeoJson(id: String, json: String) {
        geo[id] = json
        if (styleReady) push(id, json)
    }

    fun clear(id: String) = setGeoJson(id, GeoJsonBuilders.EMPTY)

    private fun withMap(block: (MapLibreMap) -> Unit) {
        val m = map
        if (m != null) block(m) else pendingCamera = { map?.let(block) }
    }

    fun moveTo(p: LatLon, zoom: Double? = null, animate: Boolean = true) = withMap { m ->
        val b = CameraPosition.Builder(m.cameraPosition).target(LatLng(p.lat, p.lon))
        if (zoom != null) b.zoom(zoom)
        val u = CameraUpdateFactory.newCameraPosition(b.build())
        if (animate) m.animateCamera(u, 600) else m.moveCamera(u)
    }

    fun fit(points: List<LatLon>, paddingPx: Int = 80, bottomPaddingPx: Int = 80) = withMap { m ->
        if (points.isEmpty()) return@withMap
        val b = LatLngBounds.Builder().apply { points.forEach { include(LatLng(it.lat, it.lon)) } }.build()
        m.animateCamera(CameraUpdateFactory.newLatLngBounds(b, paddingPx, paddingPx, paddingPx, bottomPaddingPx), 700)
    }

    fun fit(b: BBox) = fit(listOf(LatLon(b.south, b.west), LatLon(b.north, b.east)))

    fun tilt(pitch: Double, bearing: Double? = null, durationMs: Int = 800) = withMap { m ->
        val b = CameraPosition.Builder(m.cameraPosition).tilt(pitch)
        if (bearing != null) b.bearing(bearing)
        m.animateCamera(CameraUpdateFactory.newCameraPosition(b.build()), durationMs)
    }

    fun rotateBy(deg: Double) = withMap { m ->
        m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(m.cameraPosition).bearing(m.cameraPosition.bearing + deg).build()))
    }

    val bearing: Double get() = map?.cameraPosition?.bearing ?: 0.0
    val tiltDeg: Double get() = map?.cameraPosition?.tilt ?: 0.0
    val zoom: Double get() = map?.cameraPosition?.zoom ?: prefs.lastZoom.toDouble()
    val center: LatLon? get() = map?.cameraPosition?.target?.let { LatLon(it.latitude, it.longitude) }

    fun visibleBBox(): BBox? {
        val m = map ?: return null
        val r = m.projection.visibleRegion.latLngBounds
        return BBox(r.latitudeSouth, r.longitudeWest, r.latitudeNorth, r.longitudeEast)
    }

    fun metersPerPixel(lat: Double) = map?.projection?.getMetersPerPixelAtLatitude(lat) ?: 10.0

    fun saveCamera() {
        center?.let { prefs.lastLat = it.lat.toFloat(); prefs.lastLon = it.lon.toFloat() }
        prefs.lastZoom = zoom.toFloat()
    }

    // lifecycle plumbing
    var mapView: MapView? = null
        private set

    fun createView(ctx: Context): MapView {
        mapView?.let { return it }
        MapLibre.getInstance(ctx)
        return MapView(ctx).also { mv -> mapView = mv; mv.onCreate(null); mv.getMapAsync { attach(it) } }
    }
}

/** Forwards the Activity lifecycle to the MapView. Keep it composed for the whole app lifetime. */
@Composable
fun MapLifecycle(controller: MapController) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = remember { controller.createView(ctx) }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> { view.onPause(); controller.saveCamera() }
                Lifecycle.Event.ON_STOP -> view.onStop()
                Lifecycle.Event.ON_DESTROY -> view.onDestroy()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
}

/** Shows the single shared MapView; it survives tab changes. */
@Composable
fun MapHost(controller: MapController, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    AndroidView(factory = {
        val v = controller.createView(ctx)
        (v.parent as? android.view.ViewGroup)?.removeView(v)
        v as View
    }, modifier = modifier)
}
