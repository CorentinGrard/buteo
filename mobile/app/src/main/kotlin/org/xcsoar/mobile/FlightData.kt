// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.xcsoar.mobile.core.DataDownload
import org.xcsoar.mobile.core.DataFile
import org.xcsoar.mobile.core.FlightArea
import org.xcsoar.mobile.core.FlightTiles
import org.xcsoar.mobile.core.MapFeatures
import org.xcsoar.mobile.core.MapPlan
import org.xcsoar.mobile.core.MapRegion
import org.xcsoar.mobile.core.OfflineMap
import org.xcsoar.mobile.core.PmTiles
import org.xcsoar.mobile.core.PreflightCheck
import org.xcsoar.mobile.core.PreflightData
import org.xcsoar.mobile.core.REPOSITORY_URI
import org.xcsoar.mobile.core.StoredRegions
import org.xcsoar.mobile.core.TaskOutline
import org.xcsoar.mobile.core.TerrainRegion
import org.xcsoar.mobile.core.TileStore
import org.xcsoar.mobile.core.dataDayMillis
import org.xcsoar.mobile.ui.MessageException
import org.xcsoar.mobile.ui.UiText
import org.xcsoar.mobile.ui.text
import org.xcsoar.mobile.ui.toText
import java.io.File
import java.io.IOException
import java.time.LocalDate
import org.xcsoar.mobile.core.Vac
import java.time.Instant
import java.time.ZoneId

/** The map before a flight, on a metered network (mobile data, a phone's hotspot). */
enum class MapMobileData {
    /** Its size is shown; the pilot downloads it. */
    ASK,
    /** By itself, as on Wi-Fi. */
    ALWAYS,
    NEVER,
}

/** How the map can come now: the network, and [MapMobileData]. */
enum class MapFetch { AUTOMATIC, ASK, NEEDS_WIFI }

/**
 * The data a flight needs (D31): checked against the task, or the area
 * around the glider ([PreflightCheck], the pre-flight page), and kept
 * up to date.  On an unmetered network, on the ground, while the app
 * runs, it downloads without asking what the check finds: newer
 * versions of the files in use from XCSoar's repository, and the
 * vector map's tiles for the flight (those on a metered network too,
 * if the pilot allows: [MapMobileData]).  Another file to cover the
 * flight (a larger map) is the pilot's choice, on the page.
 */
class FlightData(private val app: XcsoarApp, private val scope: CoroutineScope) {
    /** A file coming down: its title and progress (0..1, -1 unknown). */
    data class Progress(val title: String, val fraction: Float)

    data class State(
        val downloading: Progress? = null,
        /** The last download that failed, and why. */
        val error: UiText? = null,
        /** When the automatic downloads last looked, ms since the epoch. */
        val lastCheck: Long? = null,
        /**
         * Counts changes of the vector map's region files, and of the terrain
         * file: the map opens them again (its relief's tiles asked before
         * there was terrain are empty).
         */
        val regionsVersion: Int = 0,
        /** At the last check. */
        val mapFetch: MapFetch = MapFetch.AUTOMATIC,
    )

    private val stateFlow = MutableStateFlow(State())
    val state: StateFlow<State> = stateFlow.asStateFlow()

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val downloads = Mutex()

    /** Where the vector map's region files are. */
    val regionDir: File get() = File(app.xcsoarDataDir, "maps")

    init {
        scope.launch {
            delay(START_DELAY_MS)
            while (true) {
                try {
                    automatic()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // the core may not run yet, or the network went: later
                    Log.d(TAG, "flight data: ${e.message}")
                }
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    /** [automatic] now, in the app's scope (the pre-flight page opened). */
    fun automaticNow() {
        scope.launch {
            try {
                automatic()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "flight data: ${e.message}")
            }
        }
    }

    /** [download] in the app's scope: it goes on when the page closes. */
    fun downloadLater(files: List<DataDownload>) {
        scope.launch { download(files) }
    }

    private val capabilities
        get() = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
    private val unmetered
        get() = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true
    private val mapFetch
        get() = when {
            unmetered -> MapFetch.AUTOMATIC
            capabilities == null -> MapFetch.NEEDS_WIFI
            else -> when (app.mapMobileData) {
                MapMobileData.ASK -> MapFetch.ASK
                MapMobileData.ALWAYS -> MapFetch.AUTOMATIC
                MapMobileData.NEVER -> MapFetch.NEEDS_WIFI
            }
        }

    /**
     * On the ground, unless downloading already: what the check finds
     * to download, on an unmetered network; the map alone on another
     * where the pilot allows it.
     */
    private suspend fun automatic() {
        val unmetered = unmetered
        if (mapFetch != MapFetch.AUTOMATIC ||
            app.anyCore.flightState.value?.flying == true || downloads.isLocked)
            return
        val check = check()
        stateFlow.update { it.copy(lastCheck = System.currentTimeMillis()) }
        val files = if (unmetered) check.automatic else check.automatic.filter { it.map != null }
        if (files.isNotEmpty()) {
            Log.i(TAG, "downloading for the flight: ${files.map { it.name }}")
            download(files)
        }
    }

    /**
     * The data against the task (else around the glider or the phone's
     * last position).
     *
     * @param fresh read the indexes again (the pilot asked)
     */
    suspend fun check(fresh: Boolean = false): PreflightCheck {
        val core = app.anyCore
        val task = core.mapFeatures(MapFeatures.TASK)?.let {
            try {
                TaskOutline.parse(it)
            } catch (e: Exception) {
                null
            }
        }
        val area = FlightArea.of(task, core.flightState.value?.position
                                       ?: app.lastKnownPosition())
        val status = core.dataStatus()
        val coverage = area?.let { core.dataCoverage(it.lines, it.margin) }
        val repository = try {
            core.repositoryFiles(app.downloader.index(REPOSITORY_URI, fresh = fresh).path)
        } catch (e: Exception) {
            Log.d(TAG, "repository index: ${e.message}")
            null
        }
        val regionIndex = try {
            val index = app.downloader.index(BuildConfig.MAP_REGIONS_URL, "map-regions.json", fresh)
            MapRegion.parseIndex(withContext(Dispatchers.IO) { index.readText() },
                                 BuildConfig.MAP_REGIONS_URL)
        } catch (e: Exception) {
            Log.d(TAG, "map regions index: ${e.message}")
            null
        }
        // not published yet, or no network: the check goes on with the repository's maps
        val terrainIndex = try {
            val index = app.downloader.index(BuildConfig.TERRAIN_REGIONS_URL, "terrain-regions.json", fresh)
            TerrainRegion.parseIndex(withContext(Dispatchers.IO) { index.readText() },
                                     BuildConfig.TERRAIN_REGIONS_URL)
        } catch (e: Exception) {
            Log.d(TAG, "terrain index: ${e.message}")
            null
        }
        val fileDates = withContext(Dispatchers.IO) {
            (status.map.files + status.airspace.files + status.waypoints.files)
                .map(::File).filter { it.isFile }
                .associate { it.name to day(it.lastModified()) }
        }
        stateFlow.update { it.copy(mapFetch = mapFetch) }
        val regions = withContext(Dispatchers.IO) { storedRegions(area, regionIndex) }
        val charts = withContext(Dispatchers.IO) { app.vacStore.names() }
        return PreflightCheck.of(area, PreflightData(status, coverage, repository, fileDates,
                                                     regions, regionIndex, charts,
                                                     regionHints = app.regionHints(),
                                                     terrainIndex = terrainIndex))
    }

    /** The map on the phone against [area], and the tiles to fetch for it. */
    private suspend fun storedRegions(area: FlightArea?, index: List<MapRegion>?): StoredRegions {
        val map = openMap()
        try {
            val dates = map?.regions.orEmpty().associate { it.name to it.date }
            if (area == null) return StoredRegions(dates, gap = null)
            val missing = map?.missing(area.mapTiles) ?: area.mapTiles
            val plan = try {
                if (index == null || mapFetch == MapFetch.NEEDS_WIFI) null
                else MapPlan.of(area.fetchTiles, map, area.mapRegions(index),
                                refresh = unmetered, ::directory)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "map plan", e)
                null
            }
            // open sea: nothing to download, only to note
            if (plan?.noDownload == true && downloads.tryLock())
                try {
                    fetchMap(plan)
                    return storedRegions(area, null)
                } finally {
                    downloads.unlock()
                }
            return StoredRegions(dates,
                                 gap = FlightTiles.firstGap(area.lines, area.mapMargin, missing),
                                 date = map?.date(area.mapTiles),
                                 plan = plan?.takeUnless { it.noDownload })
        } finally {
            map?.close()
        }
    }

    private fun openMap() =
        OfflineMap.open(regionDir) { file, e -> Log.w(TAG, "region map $file", e) }

    /** The beginning of a region's file, kept in the cache. */
    private suspend fun directory(region: MapRegion): File {
        val dir = File(app.cacheDir, "map-directories").apply { mkdirs() }
        val file = File(dir, "${region.name}-${region.date}-${region.sha256?.take(8)}")
        if (file.exists()) return file
        val old = System.currentTimeMillis() - DIRECTORY_MAX_AGE_MS
        dir.listFiles { f -> f.lastModified() < old }?.forEach { it.delete() }
        val header = app.downloader.range(region.url, 0, PmTiles.HEADER_LENGTH, region.size)
        val bytes = app.downloader.range(region.url, 0, PmTiles.prefixLength(header), region.size)
        val partial = File(dir, "${file.name}.part")
        partial.writeBytes(bytes)
        if (!partial.renameTo(file)) throw IOException("cannot write $file")
        return file
    }

    private suspend fun fetchMap(plan: MapPlan) {
        val title = app.getString(R.string.preflight_vector_map)
        if (!plan.noDownload && mapFetch == MapFetch.NEEDS_WIFI)
            throw MessageException(text(R.string.preflight_map_needs_wifi), "no network for the map")
        val unmeteredAtStart = unmetered
        try {
            withContext(Dispatchers.IO) {
                TileStore(regionDir).fetch(plan, { region, offset, length ->
                    // out of the Wi-Fi: not on with mobile data
                    if (unmeteredAtStart && !unmetered)
                        throw MessageException(text(R.string.preflight_map_needs_wifi), "Wi-Fi gone")
                    app.downloader.range(region.url, offset, length, region.size)
                }) { p -> stateFlow.update { it.copy(downloading = Progress(title, p)) } }
            }
        } finally {
            // also the part that came
            stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
        }
        Log.i(TAG, "map: ${plan.size} bytes")
    }

    /**
     * Download [files] one after the other (one list at a time) and use
     * them: a data file replaces the one of its kind, a region joins
     * the vector map's.  A failure is kept in [state] and the next
     * file comes.
     */
    suspend fun download(files: List<DataDownload>) = downloads.withLock {
        try {
            for (file in files)
                fetch(file)
        } finally {
            stateFlow.update { it.copy(downloading = null) }
        }
    }

    private suspend fun fetch(file: DataDownload) {
        stateFlow.update { it.copy(downloading = Progress(file.title, 0f), error = null) }
        try {
            file.map?.let { plan ->
                fetchMap(plan)
                return
            }
            // a chart: checked and the older edition dropped
            if (file.folder == Vac.FOLDER) {
                val icao = Vac.icaoOf(file.name) ?: return
                app.vacStore.fetch(icao, LocalDate.parse(file.date))
                Log.i(TAG, "downloaded ${file.name}")
                return
            }
            val target = File(File(app.xcsoarDataDir, file.folder), file.name)
            app.downloader.download(file.url, target, file.sha256) { p ->
                stateFlow.update { it.copy(downloading = Progress(file.title, p)) }
            }
            // dated by its data (the age check counts from it)
            dataDayMillis(file.date)?.let { target.setLastModified(it) }
            val use = file.use
            if (use == null) {
                stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
            } else if (use(use, target)) {
                app.anyCore.setDataFile(use, target.path)
                if (use == DataFile.MAP)
                    stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
                // Buteo's earlier terrain file: the new one covers the flight instead
                for (old in file.supersedes)
                    File(target.parentFile, old).takeIf { it != target }?.delete()
            }
            Log.i(TAG, "downloaded ${file.name}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download of ${file.name}", e)
            stateFlow.update { it.copy(error = e.toText()) }
        }
    }

    /**
     * Whether to give the core [target] as its [kind] of file: a new
     * file, or the one file in use (loaded again).  With several files
     * of the kind, setting one would drop the others: the newer copy
     * loads at the next start.
     */
    private suspend fun use(kind: DataFile, target: File): Boolean {
        val status = app.anyCore.dataStatus()
        val inUse = when (kind) {
            DataFile.MAP -> status.map.files
            DataFile.AIRSPACE -> status.airspace.files
            DataFile.WAYPOINTS -> status.waypoints.files
            DataFile.RASP -> status.rasp.files
        }.map { File(it).name }
        return target.name !in inUse || inUse.size == 1
    }

    private companion object {
        const val TAG = "XCSoar"
        const val START_DELAY_MS = 20_000L
        const val CHECK_INTERVAL_MS = 5 * 60_000L
        const val DIRECTORY_MAX_AGE_MS = 60 * 24 * 3600_000L

        /** "2026-11-24" in the phone's time zone. */
        fun day(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
            .toLocalDate().toString()
    }
}
