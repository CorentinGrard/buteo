// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.ui.flight

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.util.Log
import kotlinx.coroutines.runBlocking
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import org.xcsoar.mobile.core.OfflineMap
import org.xcsoar.mobile.core.PmTiles
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException

private const val TAG = "VectorMap"

/**
 * The vector map's style: its tiles come only from the region files on
 * the phone ([OfflineMap], answered by [MapNetwork]): Protomaps'
 * basemap (schema 4) cut by region (D31).  Where they have no tile, the
 * world's overview in the app shows (D43).  The detailed land is drawn
 * opaque over the overview, which is too coarse to show under it.  The fonts are in the
 * app and the relief comes from the core's terrain.
 */
fun vectorMapStyle(json: String, offline: OfflineMap?): String {
    val style = JSONObject(json)
    if (offline != null) {
        val b = offline.bounds
        val osm = style.getJSONObject("sources").getJSONObject("osm")
            .put("minzoom", offline.minZoom)
            .put("maxzoom", offline.maxZoom)
        // beyond the files, tiles may come in flight
        if (!MapNetwork.fillHoles)
            osm.put("bounds", JSONArray().put(b[0]).put(b[1]).put(b[2]).put(b[3]))
    }
    // MapLibre keeps the relief's tiles for minutes: not those of another
    // terrain file, when the map opens again for it
    style.getJSONObject("sources").optJSONObject("dem")?.let { dem ->
        val tiles = dem.getJSONArray("tiles")
        tiles.put(0, "${tiles.getString(0)}?opened=${System.currentTimeMillis()}")
    }
    addRecentTrail(style)
    return style.toString()
}

/**
 * The trail's last two minutes (`MapFeatures.TRAIL_RECENT`), sent with
 * every fix, as a source and layer of their own over the whole trail,
 * which is sent less often: drawn alike, so the two look as one line
 * that follows the glider.
 */
private fun addRecentTrail(style: JSONObject) {
    val sources = style.getJSONObject("sources")
    val trail = sources.optJSONObject("trail") ?: return
    sources.put("trail-recent", JSONObject(trail.toString()))
    val layers = style.getJSONArray("layers")
    val withRecent = JSONArray()
    for (i in 0 until layers.length()) {
        val layer = layers.getJSONObject(i)
        withRecent.put(layer)
        if (layer.optString("id") == "trail")
            withRecent.put(JSONObject(layer.toString())
                .put("id", "trail-recent").put("source", "trail-recent"))
    }
    style.put("layers", withRecent)
}

/**
 * What the vector map takes from the network.  The relief's tiles are
 * made from the core's terrain (the glide computer's, from the map
 * file) and never leave the phone; in flight nothing else does either,
 * so the map shows in the air what it showed on the ground with the
 * network off.
 */
object MapNetwork {
    /** The relief's tiles: answered here (".invalid" never resolves). */
    const val TERRAIN_HOST = "terrain.buteo.invalid"
    private const val TERRAIN_SIZE = 256
    /** The region files' tiles, answered here too. */
    const val TILES_HOST = "tiles.buteo.invalid"

    /** The overview's tiles, too. */
    const val OVERVIEW_HOST = "overview.buteo.invalid"
    /** The overview in the app's assets (the build's worldOverview task). */
    private const val OVERVIEW_ASSET = "overview.pmtiles"

    /** The overview, open as long as the app runs; null: the build has none. */
    @Volatile
    private var overview: PmTiles? = null

    /** The world's runways with their surface (D49), in the app's assets. */
    const val RUNWAYS_HOST = "runways.buteo.invalid"
    private const val RUNWAYS_ASSET = "runways.pmtiles"

    /** As [overview]. */
    @Volatile
    private var runways: PmTiles? = null
    /** holds the assets open: their descriptors are the files' */
    private val openAssets = ArrayList<AssetFileDescriptor>()

    /** The region files on the phone, null without. */
    @Volatile
    var offline: OfflineMap? = null

    /** The pilot lets the map's holes be filled in flight: a tile may come later. */
    @Volatile
    var fillHoles = false

    /** The files again, with the tiles that came since the map opened [offline]. */
    @Volatile
    private var fetched: OfflineMap? = null

    @Synchronized
    fun setFetched(map: OfflineMap?) {
        val old = fetched
        fetched = map
        old?.close()  // a tile read from it now is drawn at the next try
    }

    /** In flight: only what is on the phone. */
    @Volatile
    var inFlight = false

    /** The core's [org.xcsoar.mobile.core.XcsoarCore.terrainTile]. */
    @Volatile
    var terrain: (suspend (zoom: Int, x: Int, y: Int, size: Int) -> ShortArray?)? = null

    private var installed = false

    /** After MapLibre.getInstance(). */
    @Synchronized
    fun install(context: Context) {
        if (installed) return
        installed = true
        overview = openAsset(context.assets, OVERVIEW_ASSET)
        runways = openAsset(context.assets, RUNWAYS_ASSET)
        // MapLibre stops asking without a network, the relief's tiles too
        MapLibre.setConnected(true)
        val dispatcher = Dispatcher().apply { maxRequestsPerHost = 20 }  // MapLibre's own
        HttpRequestUtil.setOkHttpClient(OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .addInterceptor(Interceptor { chain ->
                val request = chain.request()
                when {
                    request.url.host == TERRAIN_HOST -> terrainTile(request)
                    request.url.host == TILES_HOST ->
                        vectorTile(request) { z, x, y ->
                            offline?.tile(z, x, y) ?: fetched?.tile(z, x, y)
                        }
                    request.url.host == OVERVIEW_HOST ->
                        vectorTile(request) { z, x, y -> overview?.tile(z, x, y) }
                    request.url.host == RUNWAYS_HOST ->
                        vectorTile(request) { z, x, y -> runways?.tile(z, x, y) }
                    inFlight -> throw IOException("no network for the map in flight")
                    else -> chain.proceed(request)
                }
            })
            .build())
    }

    /** Read where it is in the APK, where it is not compressed. */
    private fun openAsset(assets: AssetManager, name: String): PmTiles? =
        try {
            val asset = assets.openFd(name)
            openAssets += asset
            // not the asset's own stream: its channel may count from the asset's beginning
            PmTiles.open(File(name), FileInputStream(asset.fileDescriptor).channel,
                         asset.startOffset)
        } catch (e: IOException) {
            Log.w(TAG, "no $name", e)
            null
        }

    /** /{z}/{x}/{y}.pbf from [find]; none: no content. */
    private fun vectorTile(request: Request, find: (Int, Int, Int) -> ByteArray?): Response {
        val path = request.url.pathSegments
        val zoom = path.getOrNull(0)?.toIntOrNull()
        val x = path.getOrNull(1)?.toIntOrNull()
        val y = path.getOrNull(2)?.removeSuffix(".pbf")?.toIntOrNull()
        val tile = try {
            if (zoom != null && x != null && y != null) find(zoom, x, y) else null
        } catch (e: Exception) {
            // a file replaced or closed under the map: drawn without the tile
            Log.w(TAG, "tile $zoom/$x/$y", e)
            null
        }
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        if (tile == null || tile.isEmpty())
            return response.code(204).message("No tile")
                // asked again, also when it was first on the ground
                .apply { if (fillHoles) header("Cache-Control", "max-age=60") }
                .body(ByteArray(0).toResponseBody(null)).build()
        return response.code(200).message("OK")
            .body(tile.toResponseBody("application/x-protobuf".toMediaType()))
            .build()
    }

    /** /{z}/{x}/{y}.png as Terrarium heights: (R * 256 + G) - 32768 m. */
    private fun terrainTile(request: Request): Response {
        val path = request.url.pathSegments
        val zoom = path.getOrNull(0)?.toIntOrNull()
        val x = path.getOrNull(1)?.toIntOrNull()
        val y = path.getOrNull(2)?.removeSuffix(".png")?.toIntOrNull()
        val heights = try {
            if (zoom != null && x != null && y != null)
                runBlocking { terrain?.invoke(zoom, x, y, TERRAIN_SIZE) }
            else null
        } catch (e: Exception) {
            // thrown on OkHttp's thread, anything but an IOException
            // would end the app: the map goes without this tile
            Log.w(TAG, "terrain $zoom/$x/$y", e)
            null
        }
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
        if (heights == null || heights.size != TERRAIN_SIZE * TERRAIN_SIZE)
            return response.code(404).message("No terrain")
                .body(ByteArray(0).toResponseBody(null)).build()

        val pixels = IntArray(heights.size) { i ->
            val v = heights[i] + 32768
            (0xFF shl 24) or ((v shr 8) shl 16) or ((v and 0xFF) shl 8)
        }
        val bitmap = Bitmap.createBitmap(pixels, TERRAIN_SIZE, TERRAIN_SIZE,
                                         Bitmap.Config.ARGB_8888)
        val png = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, png)
        bitmap.recycle()
        // made again after a while: the core may have loaded finer terrain
        return response.code(200).message("OK")
            .header("Cache-Control", "max-age=300")
            .body(png.toByteArray().toResponseBody("image/png".toMediaType()))
            .build()
    }
}
