package ua.megaopen.companion.ui.map

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.location.Location
import android.view.Gravity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.OnCameraTrackingChangedListener
import org.maplibre.android.location.OnLocationCameraTransitionListener
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.map.Here
import ua.megaopen.companion.map.MapStyle
import java.io.File

/** What a map's buttons ask of it. */
class MapHandle {
    internal var map: MapLibreMap? = null
    /** The camera goes with the car; false after the user moved the map. */
    var following by mutableStateOf(true)
        internal set

    fun follow() { following = true }
    fun zoom(by: Double) { map?.easeCamera(CameraUpdateFactory.zoomBy(by), 250) }
}

/**
 * The street map from above (docs/design/street-map.md): MapLibre on the file of this head unit,
 * the car as an arrow, the map turned the way it drives ([north]: north up, flat). [mini]: the round one
 * over the 3D car, no gestures, no names, half the frames. By [night] the dark palette.
 * One MapView, made and let go with the composable; its own GL context beside Filament's.
 */
@SuppressLint("MissingPermission")   // the puck is fed by hand (Here), MapLibre never asks the receiver
@Composable
fun StreetMap(graph: AppGraph, file: File, mini: Boolean, night: Boolean, north: Boolean, handle: MapHandle, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val here by graph.here.collectAsStateWithLifecycle()
    val heat by graph.gfx.thermal.collectAsStateWithLifecycle()
    val view = remember(file) { mapView(ctx) }
    var map by remember(view) { mutableStateOf<MapLibreMap?>(null) }
    /** The style is in and the arrow stands on it. */
    var ready by remember(view) { mutableStateOf<Style?>(null) }
    val upNow by rememberUpdatedState(north)

    MapLife(view)
    LaunchedEffect(view) {
        view.getMapAsync { m ->
            m.uiSettings.apply {
                isLogoEnabled = false; isAttributionEnabled = false; isCompassEnabled = false   // the credits are ours (MapScreen)
                setAllGesturesEnabled(!mini)
                isRotateGesturesEnabled = false
            }
            m.setMinZoomPreference(6.0); m.setMaxZoomPreference(18.5)
            // the file is at hand: tiles kept or fetched for later only take memory. The cache is the renderer's,
            // made with the first surface: asked before that, MapLibre dies (SIGSEGV, 2026-12-25)
            m.prefetchZoomDelta = 0
            view.addOnDidFinishRenderingMapListener(object : MapView.OnDidFinishRenderingMapListener {
                override fun onDidFinishRenderingMap(fully: Boolean) {
                    view.removeOnDidFinishRenderingMapListener(this)
                    m.tileCacheEnabled = false
                }
            })
            // tilted, the far tiles coarser and sooner than MapLibre's own 60 degrees and three tiles
            m.tileLodPitchThreshold = Math.toRadians(30.0); m.tileLodMinRadius = 1.5
            m.cameraPosition = CameraPosition.Builder().target(START).zoom(10.0).build()
            handle.map = m
            map = m
        }
    }
    LaunchedEffect(view, heat) {
        view.setMaximumFps(if (heat >= Thermal.SEVERE) 8 else if (mini) 15 else 30)
    }
    LaunchedEffect(map, night) {
        val m = map ?: return@LaunchedEffect
        ready = null
        m.setStyle(Style.Builder().fromJson(MapStyle.load(ctx.assets, night, file))) { s ->
            icons(ctx, s)
            if (mini) for (l in s.layers) if (l is org.maplibre.android.style.layers.SymbolLayer && l.id != "poi" ||
                l is org.maplibre.android.style.layers.FillExtrusionLayer) s.removeLayer(l)
            m.locationComponent.apply {
                activateLocationComponent(LocationComponentActivationOptions.builder(ctx, s).useDefaultLocationEngine(false)
                    .locationComponentOptions(LocationComponentOptions.builder(ctx)
                        .gpsDrawable(R.drawable.map_arrow).foregroundDrawable(R.drawable.map_arrow)
                        .backgroundDrawable(R.drawable.map_none).backgroundDrawableStale(R.drawable.map_none).foregroundDrawableStale(R.drawable.map_arrow)
                        .bearingDrawable(R.drawable.map_none)
                        .minZoomIconScale(if (mini) 0.8f else 1f).maxZoomIconScale(if (mini) 0.8f else 1.1f)
                        .accuracyAlpha(0f).elevation(0f).compassAnimationEnabled(false).enableStaleState(false).build()).build())
                isLocationComponentEnabled = true
                setMaxAnimationFps(if (mini) 15 else 30)
                addOnCameraTrackingChangedListener(object : OnCameraTrackingChangedListener {
                    override fun onCameraTrackingDismissed() { handle.following = false }
                    override fun onCameraTrackingChanged(mode: Int) {}
                })
            }
            ready = s
        }
    }
    // the arrow and, while following, the camera
    LaunchedEffect(ready, here) {
        val h = here ?: return@LaunchedEffect
        val lc = map?.locationComponent?.takeIf { ready != null } ?: return@LaunchedEffect
        val (lat, lon) = h.ahead(1f)
        lc.forceLocationUpdate(Location("car").apply { latitude = lat; longitude = lon; bearing = h.course; speed = h.speedMs; time = h.at })
        if (handle.following && lc.cameraMode != CameraMode.NONE) lc.zoomWhileTracking(Here.zoom(h.speedMs, mini), 900)
    }
    LaunchedEffect(ready, handle.following, north, here != null) {
        val m = map ?: return@LaunchedEffect
        if (ready == null || here == null) return@LaunchedEffect
        val lc = m.locationComponent
        lc.renderMode = RenderMode.GPS
        if (!handle.following) { lc.cameraMode = CameraMode.NONE; return@LaunchedEffect }
        lc.setCameraMode(if (upNow) CameraMode.TRACKING_GPS_NORTH else CameraMode.TRACKING_GPS, 600,
            Here.zoom(here?.speedMs ?: 0f, mini), if (upNow) 0.0 else null, if (upNow) 0.0 else if (mini) 35.0 else 52.0,
            object : OnLocationCameraTransitionListener {
                // the car stands low on the map: more of the way ahead (MapLibre takes no padding while the camera is on its way)
                override fun onLocationCameraTransitionFinished(mode: Int) =
                    lc.paddingWhileTracking(doubleArrayOf(0.0, if (upNow) 0.0 else view.height * if (mini) 0.25 else 0.35, 0.0, 0.0), 300)
                override fun onLocationCameraTransitionCanceled(mode: Int) {}
            })
    }
    AndroidView(factory = { view }, modifier = modifier)
}

/** Warsaw's middle: what shows before the first fix. */
private val START = LatLng(52.2297, 21.0122)

private fun mapView(ctx: Context): MapView {
    MapLibre.getInstance(ctx)
    MapLibre.setConnected(false)   // nothing here is on the network, and nothing shall be asked there
    return MapView(ctx, MapLibreMapOptions.createFromAttributes(ctx).textureMode(true).logoEnabled(false).attributionEnabled(false)
        .compassEnabled(false).compassGravity(Gravity.TOP)).also { it.onCreate(null) }
}

/** The MapView's own life from the screen's: started and stopped with it, destroyed when it leaves. */
@Composable
private fun MapLife(view: MapView) {
    val life = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(view, life) {
        val o = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> {}
            }
        }
        life.addObserver(o)   // brings it up to the screen's state at once
        onDispose {
            life.removeObserver(o)
            if (life.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (life.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }
}

/** The map's own icons, drawn here (no picture of anybody's): a round badge with a mark for each kind of place, the road number's shield. */
private fun icons(ctx: Context, s: Style) {
    val d = ctx.resources.displayMetrics.density
    fun badge(color: Int, mark: Canvas.(Paint) -> Unit): Bitmap {
        val px = (26 * d).toInt()
        val b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(px / 24f, px / 24f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFF11130F.toInt(); c.drawCircle(12f, 12f, 12f, p)
        p.color = color; c.drawCircle(12f, 12f, 10.4f, p)
        p.color = 0xFFFFFFFF.toInt(); p.strokeWidth = 1.8f
        c.mark(p)
        return b
    }
    s.addImage("poi-fuel", badge(0xFFD9822B.toInt()) { p ->
        drawRoundRect(RectF(7f, 6f, 13.5f, 18f), 1f, 1f, p)
        p.style = Paint.Style.STROKE; drawPath(Path().apply { moveTo(14f, 12f); lineTo(16.2f, 12f); lineTo(16.2f, 16f); lineTo(18f, 16f); lineTo(18f, 9.5f); lineTo(16f, 7.5f) }, p)
        p.style = Paint.Style.FILL; p.color = 0xFFD9822B.toInt(); drawRect(8.4f, 7.6f, 12.1f, 10.6f, p)
    })
    s.addImage("poi-hospital", badge(0xFFC8453C.toInt()) { p -> drawRect(10.4f, 6.5f, 13.6f, 17.5f, p); drawRect(6.5f, 10.4f, 17.5f, 13.6f, p) })
    s.addImage("poi-police", badge(0xFF2F4E8C.toInt()) { p ->
        drawPath(Path().apply { moveTo(12f, 5.5f); lineTo(17.5f, 7.5f); lineTo(17f, 13f); lineTo(12f, 18.5f); lineTo(7f, 13f); lineTo(6.5f, 7.5f); close() }, p)
    })
    s.addImage("poi-railway", badge(0xFF5B6470.toInt()) { p ->
        drawRoundRect(RectF(7.5f, 5.5f, 16.5f, 16f), 2.5f, 2.5f, p)
        p.style = Paint.Style.STROKE; drawLine(9f, 16.5f, 7.5f, 19f, p); drawLine(15f, 16.5f, 16.5f, 19f, p)
        p.style = Paint.Style.FILL; p.color = 0xFF5B6470.toInt(); drawRect(9f, 7.5f, 15f, 11.5f, p); drawCircle(10f, 13.8f, 0.9f, p); drawCircle(14f, 13.8f, 0.9f, p)
    })
    val w = (24 * d).toInt()
    val h = (16 * d).toInt()
    val shield = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    Canvas(shield).apply {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFFFFFFFF.toInt(); drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), 4 * d, 4 * d, p)
        p.color = 0xFFB23A2E.toInt(); drawRoundRect(RectF(d, d, w - d, h - d), 3 * d, 3 * d, p)
    }
    s.addImage("shield", shield)
}
