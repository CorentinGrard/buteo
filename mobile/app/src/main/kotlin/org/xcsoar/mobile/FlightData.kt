// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile

import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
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
import org.xcsoar.mobile.core.CountryGrid
import org.xcsoar.mobile.core.DataFile
import org.xcsoar.mobile.core.addDataFile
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
import org.xcsoar.mobile.core.StoredTerrain
import org.xcsoar.mobile.core.TerrainBlock
import org.xcsoar.mobile.core.TerrainFile
import org.xcsoar.mobile.core.TerrainPlan
import org.xcsoar.mobile.core.metresTo
import org.xcsoar.mobile.core.GeoPosition
import org.xcsoar.mobile.core.HoleFill
import org.xcsoar.mobile.ui.flight.MapNetwork
import org.xcsoar.mobile.core.TileStore
import org.xcsoar.mobile.core.dataMillis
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

/** The distances around the glider to choose from, metres. */
val DOWNLOAD_DISTANCES = listOf(50_000, 100_000, 150_000, 250_000, 400_000)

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
        /** The map and the terrain above this many bytes are the pilot's to accept. */
        val asksAbove: Long = WIFI_ASKS_ABOVE,
        /** Waiting for the pilot's answer. */
        val offer: Offer? = null,
        /** The size of another distance is being worked out. */
        val sizing: Boolean = false,
    )

    /** The map and the terrain to download, if the pilot accepts. */
    data class Offer(
        val files: List<DataDownload>,
        /** Of the tiles to download, and of those on the phone already. */
        val size: Long,
        val held: Long,
        /** Metres around the glider; null along a route. */
        val around: Double?,
        /** Where the flight is. */
        val focus: GeoPosition?,
        /** The distance before the pilot chose another, to go back to. */
        val previous: Int? = null,
    )

    private val stateFlow = MutableStateFlow(State())
    val state: StateFlow<State> = stateFlow.asStateFlow()

    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val downloads = Mutex()

    /* the last offer the pilot put off, until the app starts again */
    private var declined: Offer? = null

    /** Where the terrain tiles are, apart: every PMTiles file of [regionDir] is the map's. */
    private val terrainDir get() = File(app.xcsoarDataDir, "terrain-tiles")

    /** Where the vector map's region files are. */
    val regionDir: File get() = File(app.xcsoarDataDir, "maps")

    private val holeFill = HoleFill()

    /**
     * The files downloaded since the app started: one that is no newer for
     * it does not come again at each check.
     */
    private val fetched = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Where each country's airspace is. */
    val grid by lazy {
        CountryGrid.parse(app.assets.open("airspace-countries.txt").bufferedReader()
                              .use { it.readText() })
    }

    init {
        MapNetwork.fillHoles = app.fillHoles
        scope.launch {
            while (true) {
                delay(FILL_INTERVAL_MS)
                if (!app.fillHoles) continue
                try {
                    fillHoles()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.d(TAG, "map holes: ${e.message}")
                    holeFill.failed(SystemClock.elapsedRealtime())
                }
            }
        }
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
    private fun downloadLater(files: List<DataDownload>) {
        scope.launch { download(files) }
    }

    /** The pilot asked for [files] of [check]: their size first, if it is to be accepted. */
    fun request(files: List<DataDownload>, check: PreflightCheck?) {
        val offer = offer(files, check)
        if (offer.size > asksAbove) stateFlow.update { it.copy(offer = offer) }
        else downloadLater(files)
    }

    /** The pilot's answer to the offer. */
    fun answer(accepted: Boolean) {
        val offer = stateFlow.value.offer ?: return
        stateFlow.update { it.copy(offer = null) }
        when {
            accepted -> {
                declined = null
                downloadLater(offer.files)
            }
            // the distance as it was
            offer.previous != null -> app.downloadDistance = offer.previous
            else -> declined = offer
        }
    }

    /** Another distance: the size of what it adds, to accept. */
    fun changeDistance(metres: Int) {
        val previous = app.downloadDistance
        if (metres == previous || stateFlow.value.sizing) return
        stateFlow.update { it.copy(sizing = true) }
        app.downloadDistance = metres
        scope.launch {
            try {
                val check = check()
                val offer = offer(check.automatic.filter { it.isTiles }, check)
                    .copy(previous = previous)
                if (offer.size > 0) stateFlow.update { it.copy(offer = offer) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.d(TAG, "distance: ${e.message}")
            } finally {
                stateFlow.update { it.copy(sizing = false) }
            }
        }
    }

    private fun offer(files: List<DataDownload>, check: PreflightCheck?): Offer {
        val area = check?.area
        return Offer(files, files.filter { it.isTiles }.sumOf { it.size ?: 0 }, check?.held ?: 0,
                     area?.takeUnless { it.isTask }?.mapMargin, area?.focus)
    }

    /** The pilot put off this much, near there. */
    private fun declined(offer: Offer): Boolean {
        val d = declined ?: return false
        return d.around == offer.around && offer.size <= d.size * 3 / 2 &&
            d.focus != null && offer.focus != null && d.focus.metresTo(offer.focus) < DECLINED_NEAR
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

    /** Above how many bytes of the map and the terrain the pilot is asked. */
    private val asksAbove
        get() = when {
            unmetered -> WIFI_ASKS_ABOVE
            app.mapMobileData == MapMobileData.ALWAYS -> Long.MAX_VALUE
            else -> 0L
        }

    /**
     * On the ground, unless downloading already: what the check finds
     * to download, on an unmetered network.  On another, what is
     * missing alone: the airspace and the waypoints always ([MapMobileData]
     * is the map's), the map and the terrain where the pilot allows it.
     * Much of the map is offered.
     */
    private suspend fun automatic() {
        val unmetered = unmetered
        val map = mapFetch == MapFetch.AUTOMATIC
        if (capabilities == null ||
            app.anyCore.flightState.value?.flying == true || downloads.isLocked ||
            stateFlow.value.offer != null || stateFlow.value.sizing)
            return
        val check = check()
        stateFlow.update { it.copy(lastCheck = System.currentTimeMillis()) }
        val inUse = check.checks.flatMap { it.files }.toSet()
        var files = if (unmetered) check.automatic else check.automatic.filter {
            if (it.isTiles) map
            else (it.use == DataFile.AIRSPACE || it.use == DataFile.WAYPOINTS) && it.name !in inUse
        }
        files = files.filterNot { it.name in inUse && it.name in fetched }
        val offer = offer(files.filter { it.isTiles }, check)
        if (offer.size > asksAbove) {
            files = files.filterNot { it.isTiles }
            if (!declined(offer) && !stateFlow.value.sizing)
                stateFlow.update { it.copy(offer = it.offer ?: offer) }
        }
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
                                       ?: app.lastKnownPosition(),
                                 app.downloadDistance.toDouble())
        var status = core.dataStatus()
        var coverage = area?.let { core.dataCoverage(it.lines, it.margin) }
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
        val blocks = try {
            val index = app.downloader.index(BuildConfig.TERRAIN_TILES_URL, "terrain-tiles.json", fresh)
            TerrainBlock.parseIndex(withContext(Dispatchers.IO) { index.readText() },
                                    BuildConfig.TERRAIN_TILES_URL)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "terrain index: ${e.message}")
            null
        }
        var terrain = withContext(Dispatchers.IO) { storedTerrain(area, status.map.files, blocks) }
        // the tiles are on the phone: the file alone is to make
        val join = terrain.plan?.takeIf { plan ->
            plan.size == 0L && core.flightState.value?.flying != true &&
                status.map.files.all { File(it).name in terrain.own || !File(it).exists() }
        }
        if (join != null && downloads.tryLock())
            try {
                fetchTerrain(join)
                status = core.dataStatus()
                coverage = area?.let { core.dataCoverage(it.lines, it.margin) }
                terrain = withContext(Dispatchers.IO) { storedTerrain(area, status.map.files, null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "terrain file", e)
            } finally {
                downloads.unlock()
            }
        val files = status
        val fileDates = withContext(Dispatchers.IO) {
            (files.map.files + files.airspace.files + files.waypoints.files)
                .map(::File).filter { it.isFile }
                .associate { it.name to day(it.lastModified()) }
        }
        stateFlow.update { it.copy(mapFetch = mapFetch, asksAbove = asksAbove) }
        val regions = withContext(Dispatchers.IO) { storedRegions(area, regionIndex) }
        val charts = withContext(Dispatchers.IO) { app.vacStore.names() }
        return PreflightCheck.of(area, PreflightData(status, coverage, repository, fileDates,
                                                     regions, regionIndex, charts,
                                                     terrain = terrain, grid = grid,
                                                     hints = app.regionHints()))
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
                                refresh = unmetered) { directory(it) {} }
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
                                 plan = plan?.takeUnless { it.noDownload },
                                 held = map?.bytes(area.fetchTiles) ?: 0)
        } finally {
            map?.close()
        }
    }

    /** The pilot lets the map's holes be filled in flight, or not. */
    fun setFillHoles(fill: Boolean) {
        app.fillHoles = fill
        MapNetwork.fillHoles = fill
        // the map opens again, with or without its files' bounds
        stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
    }

    /**
     * In flight, over any network the phone has: the vector map's tiles
     * ahead that it lacks ([HoleFill]).  Not the terrain's: the core
     * would stop for seconds to load it.
     */
    private suspend fun fillHoles() {
        val state = app.anyCore.flightState.value ?: return
        // a replay is on the ground: not at the cost of mobile data
        if (state.replay && !unmetered) return
        // "Never" on mobile data holds in flight too
        if (mapFetch == MapFetch.NEEDS_WIFI) return
        val network = capabilities
        val phone = HoleFill.Phone(
            SystemClock.elapsedRealtime(),
            online = network != null && network.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                network.notRoaming,
            battery = app.getSystemService(BatteryManager::class.java)
                ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 },
            batterySaver = app.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true)
        val position = state.position
        val lines = holeFill.next(state.flying, position, state.track.takeUnless { state.circling },
                                  phone) ?: return
        if (position == null || !downloads.tryLock()) return
        try {
            withContext(Dispatchers.IO) { fillHoles(lines, position) }
        } finally {
            downloads.unlock()
        }
    }

    private suspend fun fillHoles(lines: List<List<GeoPosition>>, position: GeoPosition) {
        val wanted = FlightTiles.of(lines, HoleFill.MARGIN)
        val map = openMap()
        val plan = try {
            if (map?.missing(wanted)?.isEmpty() == true) {
                holeFill.filled(position)
                return
            }
            val index = app.downloader.index(BuildConfig.MAP_REGIONS_URL, "map-regions.json")
            val regions = MapPlan.regionsNear(
                MapRegion.parseIndex(index.readText(), BuildConfig.MAP_REGIONS_URL),
                lines, HoleFill.MARGIN)
            MapPlan.of(wanted, map, regions, refresh = false) { region ->
                directory(region) { holeFill.count(it) }
            }
        } finally {
            map?.close()
        }
        if (plan == null) {
            holeFill.filled(position)  // no region there
            return
        }
        if (plan.size > holeFill.left) {
            holeFill.exhausted()
            Log.i(TAG, "map holes: no more in this flight")
            return
        }
        try {
            TileStore(regionDir, flight = true).fetch(plan, { region, offset, length ->
                holeFill.count(length.toLong())
                app.downloader.range(region.url, offset, length, region.size)
            })
            holeFill.filled(position)
        } finally {
            // also the part that came; the map reads it without being made again
            MapNetwork.setFetched(openMap())
        }
        Log.i(TAG, "map holes: ${plan.size} bytes, ${holeFill.used} in this flight")
    }

    /** Buteo's terrain against [area], and the tiles to fetch for it. */
    private suspend fun storedTerrain(area: FlightArea?, inUse: List<String>,
                                      blocks: List<TerrainBlock>?): StoredTerrain {
        val own = inUse.map(::File).filter(TerrainFile::isOwn)
        // beside another file, the core's own test
        val contents = own.singleOrNull()?.takeIf { inUse.size == 1 }?.let(TerrainFile::read)
        val names = own.map { it.name }.toSet()
        if (area == null) return StoredTerrain(names, contents, null)
        val stored = OfflineMap.open(terrainDir) { file, e -> Log.w(TAG, "terrain tiles $file", e) }
        try {
            val plan = try {
                TerrainPlan.of(area.terrainTiles, area.focus, stored, contents,
                               blocks.takeIf { mapFetch != MapFetch.NEEDS_WIFI },
                               refresh = unmetered) { directory(it) {} }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "terrain plan", e)
                null
            }
            return StoredTerrain(names, contents, plan, stored?.bytes(area.terrainTiles) ?: 0)
        } finally {
            stored?.close()
        }
    }

    private fun openMap() =
        OfflineMap.open(regionDir) { file, e -> Log.w(TAG, "region map $file", e) }

    /** The beginning of a region's file, kept in the cache. */
    private suspend fun directory(region: MapRegion, count: (Long) -> Unit): File {
        val dir = File(app.cacheDir, "map-directories").apply { mkdirs() }
        val file = File(dir, "${region.name}-${region.date}-${region.sha256?.take(8)}")
        if (file.exists()) return file
        val old = System.currentTimeMillis() - DIRECTORY_MAX_AGE_MS
        dir.listFiles { f -> f.lastModified() < old }?.forEach { it.delete() }
        val header = app.downloader.range(region.url, 0, PmTiles.HEADER_LENGTH, region.size)
        val bytes = app.downloader.range(region.url, 0, PmTiles.prefixLength(header), region.size)
        count((header.size + bytes.size).toLong())
        val partial = File(dir, "${file.name}.part")
        partial.writeBytes(bytes)
        if (!partial.renameTo(file)) throw IOException("cannot write $file")
        return file
    }

    private suspend fun fetchTiles(store: TileStore, plan: MapPlan, title: String) {
        if (!plan.noDownload && mapFetch == MapFetch.NEEDS_WIFI)
            throw MessageException(text(R.string.preflight_map_needs_wifi), "no network for the map")
        val unmeteredAtStart = unmetered
        withContext(Dispatchers.IO) {
            store.fetch(plan, { region, offset, length ->
                // out of the Wi-Fi: not on with mobile data
                if (unmeteredAtStart && !unmetered)
                    throw MessageException(text(R.string.preflight_map_needs_wifi), "Wi-Fi gone")
                app.downloader.range(region.url, offset, length, region.size)
            }) { p -> stateFlow.update { it.copy(downloading = Progress(title, p)) } }
        }
    }

    private suspend fun fetchMap(plan: MapPlan) {
        try {
            fetchTiles(TileStore(regionDir), plan, app.getString(R.string.preflight_vector_map))
        } finally {
            // also the part that came
            stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
        }
        Log.i(TAG, "map: ${plan.size} bytes")
    }

    /** The tiles of [plan], the file made of them, in use in place of Buteo's earlier one. */
    private suspend fun fetchTerrain(plan: TerrainPlan) {
        plan.tiles?.let {
            fetchTiles(TileStore(terrainDir, vector = false), it, app.getString(R.string.terrain))
        }
        // loading a large file holds the core for seconds: the next check on
        // the ground makes it
        if (app.anyCore.flightState.value?.flying == true) return
        val file = withContext(Dispatchers.IO) {
            val stored = OfflineMap.open(terrainDir) ?: throw IOException("no terrain tiles")
            stored.use { TerrainFile.write(regionDir, plan, it) }
        }
        app.anyCore.setDataFile(DataFile.MAP, file.path)
        stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
        withContext(Dispatchers.IO) {
            regionDir.listFiles { f -> f != file && TerrainFile.isOwn(f) }?.forEach { it.delete() }
        }
        Log.i(TAG, "terrain: ${plan.size} bytes, ${file.name}")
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
            file.terrain?.let { plan ->
                fetchTerrain(plan)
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
            val modified = app.downloader.download(file.url, target, file.sha256) { p ->
                stateFlow.update { it.copy(downloading = Progress(file.title, p)) }
            }
            // dated by its data (the age check counts from it)
            dataMillis(file.url, file.date, modified)?.let { target.setLastModified(it) }
            fetched += file.name
            val use = file.use
            if (use == null) {
                stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
            } else if (app.anyCore.flightState.value?.flying != true) {
                // the core stops to load it: not in the air, where the
                // newer copy waits for the next start
                app.anyCore.addDataFile(use, target.path)
                if (use == DataFile.MAP)
                    stateFlow.update { it.copy(regionsVersion = it.regionsVersion + 1) }
            }
            Log.i(TAG, "downloaded ${file.name}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "download of ${file.name}", e)
            stateFlow.update { it.copy(error = e.toText()) }
        }
    }

    companion object {
        /** On Wi-Fi: the map and the terrain of a flight in most places come under it. */
        const val WIFI_ASKS_ABOVE = 50_000_000L
        /** Metres: elsewhere the pilot is asked again. */
        private const val DECLINED_NEAR = 50_000.0
        private const val TAG = "XCSoar"
        private const val FILL_INTERVAL_MS = 60_000L
        /** Android 8 (API 26-27) does not say. */
        private val NetworkCapabilities.notRoaming
            get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.P ||
                hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING)
        private const val START_DELAY_MS = 20_000L
        private const val CHECK_INTERVAL_MS = 5 * 60_000L
        private const val DIRECTORY_MAX_AGE_MS = 60 * 24 * 3600_000L

        /** "2026-11-24" in the phone's time zone. */
        private fun day(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
            .toLocalDate().toString()
    }
}
