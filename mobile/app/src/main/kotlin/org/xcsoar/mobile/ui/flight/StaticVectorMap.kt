// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.flight

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.xcsoar.mobile.R

/**
 * The vector map as a still picture of the box [north] .. [east]
 * (degrees), as a chart's backdrop: no gestures, no layers of the
 * flight.  It reads the region files and the relief from [MapNetwork],
 * as the flight screen's map under the page sets them.
 */
@Composable
fun StaticVectorMap(north: Double, west: Double, south: Double, east: Double,
                    modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapNetwork.install(context)
        // a texture, not a surface: it is drawn inside a page that scrolls and
        // clips it, as a surface under a rounded, scrolling parent is not
        MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true))
            .apply { onCreate(null) }
    }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        var started = false
        var resumed = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> { mapView.onStart(); started = true }
                Lifecycle.Event.ON_RESUME -> { mapView.onResume(); resumed = true }
                Lifecycle.Event.ON_PAUSE -> { mapView.onPause(); resumed = false }
                Lifecycle.Event.ON_STOP -> { mapView.onStop(); started = false }
                else -> {}
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (resumed) mapView.onPause()
            if (started) mapView.onStop()
            mapView.onDestroy()
        }
    }

    DisposableEffect(mapView) {
        mapView.getMapAsync { loaded ->
            loaded.uiSettings.apply {
                setAllGesturesEnabled(false)
                isCompassEnabled = false
                isLogoEnabled = false
                isAttributionEnabled = false
            }
            val json = context.resources.openRawResource(R.raw.vector_map_style)
                .bufferedReader().use { it.readText() }
            loaded.setStyle(Style.Builder().fromJson(vectorMapStyle(json, MapNetwork.offline))) {
                map = loaded
            }
        }
        onDispose {}
    }

    // the box again when the chart's size or area changes
    LaunchedEffect(map, north, west, south, east, size) {
        if (size == IntSize.Zero) return@LaunchedEffect
        map?.moveCamera(CameraUpdateFactory.newLatLngBounds(
            LatLngBounds.from(north, east, south, west), 0))
    }

    Box(modifier.onSizeChanged { size = it }) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        // takes the touches, so the page scrolls over the map and the map
        // is not moved by a finger MapLibre would take for its own
        Box(Modifier.matchParentSize().pointerInput(Unit) {})
    }
}
