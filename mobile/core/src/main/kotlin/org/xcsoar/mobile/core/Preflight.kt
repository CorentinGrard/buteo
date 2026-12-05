// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URI
import java.time.temporal.ChronoUnit
import kotlin.math.IEEErem
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** Metres a degree of latitude spans. */
const val METRES_PER_DEGREE = 111_195.0

/** Degrees from longitude [from] east to [to], the short way: across 180 E too. */
fun degreesEast(from: Double, to: Double) = (to - from).IEEErem(360.0)

/** [longitude] within -180..180. */
internal fun onGlobe(longitude: Double) =
    if (longitude in -180.0..180.0) longitude else longitude.IEEErem(360.0)

/**
 * Metres to [other], on a plane around the two: close enough over the
 * tens of kilometres a check looks at.
 */
fun GeoPosition.metresTo(other: GeoPosition): Double {
    val k = cos(Math.toRadians((latitude + other.latitude) / 2))
    return hypot(degreesEast(other.longitude, longitude) * k, latitude - other.latitude) * METRES_PER_DEGREE
}

/** The positions along [lines], every [step] metres or closer, ends included. */
internal fun sampleLines(lines: List<List<GeoPosition>>, step: Double): List<GeoPosition> {
    val samples = mutableListOf<GeoPosition>()
    for (line in lines) {
        line.firstOrNull()?.let { samples += GeoPosition(it.latitude, onGlobe(it.longitude)) }
        for ((a, b) in line.zipWithNext()) {
            val n = max(1, ceil(a.metresTo(b) / step).toInt()).coerceAtMost(MAX_STEPS)
            for (i in 1..n) {
                val t = i.toDouble() / n
                samples += GeoPosition(a.latitude + (b.latitude - a.latitude) * t,
                                       onGlobe(a.longitude + degreesEast(a.longitude, b.longitude) * t))
            }
        }
    }
    return samples
}

private const val MAX_STEPS = 10_000

/** What the data files hold along a flight (`xcs_data_coverage`). */
data class DataCoverage(
    /** The terrain's west, south, east and north; null without terrain. */
    val terrainBounds: List<Double>?,
    /** The first place along the lines that the terrain does not reach. */
    val terrainGap: GeoPosition? = null,
    /** Within the margin of the lines. */
    val airspace: Int = 0,
    val waypoints: Int = 0,
    val landables: Int = 0,
    /** The codes of the airports among them ("LFLQ"). */
    val airports: List<String> = emptyList(),
) {
    companion object {
        fun parse(text: String): DataCoverage {
            val o = Json.parseToJsonElement(text).jsonObject
            val terrain = o["terrain"] as? JsonObject
            fun count(key: String) = o[key]?.jsonPrimitive?.int ?: 0
            return DataCoverage(
                terrainBounds = terrain?.get("bounds")?.jsonArray?.map { it.jsonPrimitive.double },
                terrainGap = terrain?.get("gap")?.jsonArray?.let {
                    GeoPosition(it[1].jsonPrimitive.double, it[0].jsonPrimitive.double)
                },
                airspace = count("airspace"),
                waypoints = count("waypoints"),
                landables = count("landables"),
                airports = o["airports"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty())
        }

        /** [[[lon, lat], ...], ...], as `xcs_data_coverage` takes them. */
        fun encode(lines: List<List<GeoPosition>>): String =
            lines.joinToString(",", "[", "]") { line ->
                line.joinToString(",", "[", "]") { "[${onGlobe(it.longitude)},${it.latitude}]" }
            }
    }
}

/**
 * A region of the vector map on Buteo's server: one PMTiles file cut
 * from one build of the map ([OfflineMap]), listed in the server's
 * index (regions.json, made by mobile/tools/map_regions.py).
 */
@Serializable
data class MapRegion(
    /** The file's name without ".pmtiles", e.g. "rhone-alpes". */
    val name: String,
    /** As the pilot reads it, e.g. "Rhône-Alpes". */
    val title: String = name,
    /** Absolute once the index is parsed. */
    val url: String,
    /** Bytes. */
    val size: Long? = null,
    val sha256: String? = null,
    /** The day of the OpenStreetMap data, "2026-11-24". */
    val date: String,
    /** West, south, east, north. */
    val bbox: List<Double>,
    /** The region's outer rings (islands too), [[[lon, lat], ...], ...]; else its [bbox]. */
    val outlines: List<List<List<Double>>>? = null,
) {
    val fileName get() = "$name.pmtiles"

    /** Whether the region reaches within [margin] metres of [p], across 180 E too. */
    fun near(p: GeoPosition, margin: Double) =
        listOf(0.0, 360.0, -360.0).any { nearHere(GeoPosition(p.latitude, p.longitude + it), margin) }

    private fun nearHere(p: GeoPosition, margin: Double): Boolean {
        if (bbox.size != 4) return false
        val (west, south, east, north) = bbox
        val dLat = margin / METRES_PER_DEGREE
        val dLon = dLat / cos(Math.toRadians(p.latitude)).coerceAtLeast(0.01)
        if (p.latitude < south - dLat || p.latitude > north + dLat ||
            p.longitude < west - dLon || p.longitude > east + dLon)
            return false

        val rings = outlines.orEmpty()
            .map { ring -> ring.filter { it.size >= 2 }.map { GeoPosition(it[1], it[0]) } }
            .filter { it.size >= 3 }
        if (rings.isEmpty()) return true  // within the margin of the box
        if (rings.any { inside(it, p) }) return true
        // a plane in metres around p
        val k = cos(Math.toRadians(p.latitude)) * METRES_PER_DEGREE
        fun x(q: GeoPosition) = (q.longitude - p.longitude) * k
        fun y(q: GeoPosition) = (q.latitude - p.latitude) * METRES_PER_DEGREE
        return rings.any { ring ->
            (ring + ring.first()).zipWithNext().any { (a, b) ->
                distanceToSegment(x(a), y(a), x(b), y(b)) <= margin
            }
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        @Serializable
        private data class Index(val regions: List<MapRegion>)

        /** The regions of the index at [base], their URLs made absolute. */
        fun parseIndex(text: String, base: String): List<MapRegion> =
            json.decodeFromString(Index.serializer(), text).regions.map {
                it.copy(url = URI(base).resolve(it.url).toString())
            }

        /** Ray casting: whether [p] is inside [ring]. */
        private fun inside(ring: List<GeoPosition>, p: GeoPosition): Boolean {
            var c = false
            for ((a, b) in (ring + ring.first()).zipWithNext())
                if ((a.latitude > p.latitude) != (b.latitude > p.latitude) &&
                    p.longitude < a.longitude + (p.latitude - a.latitude) *
                    (b.longitude - a.longitude) / (b.latitude - a.latitude))
                    c = !c
            return c
        }

        /** From the origin to the segment (ax, ay)-(bx, by). */
        private fun distanceToSegment(ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dx = bx - ax
            val dy = by - ay
            val l = dx * dx + dy * dy
            val t = if (l == 0.0) 0.0 else ((-ax * dx - ay * dy) / l).coerceIn(0.0, 1.0)
            return hypot(ax + t * dx, ay + t * dy)
        }
    }
}

/**
 * Where a flight goes, for the check before it: along the task, else
 * around the glider (or the phone's last position).
 */
data class FlightArea(
    /** The task's legs, zones and points; else one position. */
    val lines: List<List<GeoPosition>>,
    /** Metres around [lines] the flight may go. */
    val margin: Double,
    /** The task's points, to name where data is missing; empty around a position. */
    val points: List<MapPoint>,
    /**
     * Along a task, where the glider (or the phone) is: the map there
     * downloads too, [AROUND_MARGIN] around, though the check is the task's.
     */
    val here: GeoPosition? = null,
    /** Around a position, metres of the map and the terrain to fetch. */
    val around: Double = MAP_AROUND_MARGIN,
) {
    val isTask get() = points.isNotEmpty()

    /** The vector map's own margin: it is checked, and fetched, further out. */
    val mapMargin get() = if (isTask) MAP_TASK_MARGIN else around

    /** The vector map's tiles the flight needs. */
    val mapTiles: Set<MapTile> by lazy { FlightTiles.of(lines, mapMargin) }

    /** Those to fetch: the flight's, and around the glider when it is elsewhere. */
    val fetchTiles: Set<MapTile>
        get() = here?.let { mapTiles + FlightTiles.of(listOf(listOf(it)), AROUND_MARGIN) } ?: mapTiles

    /** The terrain tiles to fetch, as far as the map's. */
    val terrainTiles: Set<MapTile> by lazy {
        val tiles = TerrainGrid.of(lines, mapMargin)
        here?.let { tiles + TerrainGrid.around(it, AROUND_MARGIN) } ?: tiles
    }

    /** Where the terrain file is about, should it not hold all. */
    val focus get() = here ?: lines.first().first()

    /** The regions of [index] that may have [fetchTiles]. */
    fun mapRegions(index: List<MapRegion>): List<MapRegion> =
        (MapPlan.regionsNear(index, lines, mapMargin) +
            here?.let { MapPlan.regionsNear(index, listOf(listOf(it)), AROUND_MARGIN) }.orEmpty())
            .distinctBy { it.name }

    /** Along the lines, closely enough for the [margin] around them. */
    val samples: List<GeoPosition> by lazy { sampleLines(lines, max(margin / 2, 1000.0)) }

    /** The task's point nearest [p]; null around a position. */
    fun nearest(p: GeoPosition): String? = points.minByOrNull { it.position.metresTo(p) }?.name

    companion object {
        /** A detour from the task's lines. */
        const val TASK_MARGIN = 10_000.0
        /** A local flight without a task. */
        const val AROUND_MARGIN = 50_000.0
        /** The vector map along a task, and without one. */
        const val MAP_TASK_MARGIN = 50_000.0
        const val MAP_AROUND_MARGIN = 150_000.0

        /** Along [task] when it has points, else around [position]; null without either. */
        fun of(task: TaskOutline?, position: GeoPosition?,
               around: Double = MAP_AROUND_MARGIN): FlightArea? = when {
            task != null && task.points.isNotEmpty() ->
                FlightArea(task.lines + task.points.map { listOf(it.position) }, TASK_MARGIN,
                           task.points, here = position, around = around)
            position != null -> FlightArea(listOf(listOf(position)), AROUND_MARGIN, emptyList(),
                                             around = around)
            else -> null
        }
    }
}

/** The kinds of data a flight needs. */
enum class DataKind { TERRAIN, VECTOR_MAP, AIRSPACE, WAYPOINTS, CHARTS }

/** A file to fetch for the flight. */
data class DataDownload(
    /** The file's name in XCSoarData. */
    val name: String,
    /** What the pilot reads: the region's title, else [name]. */
    val title: String,
    val url: String,
    val sha256: String?,
    /** Bytes, when the server says. */
    val size: Long?,
    /** The XCSoarData folder: "maps", "airspace"… */
    val folder: String,
    /** The data file it becomes; null for a vector map region (all are used together). */
    val use: DataFile?,
    /** The day of its data. */
    val date: String?,
    /** Tiles of the vector map rather than a file; [url] is empty. */
    val map: MapPlan? = null,
    /** Terrain tiles, and the file to make of them; [url] is empty. */
    val terrain: TerrainPlan? = null,
) {
    /** For the flight's place: its size is the pilot's to accept. */
    val isTiles get() = map != null || terrain != null
}

/** One kind of data against the flight. */
data class DataCheck(
    val kind: DataKind,
    /** The files in use, by name; empty without. */
    val files: List<String>,
    /** All there for the flight. */
    val ok: Boolean,
    /** The data ends within the flight's area: near [gapNear] along a task. */
    val gap: Boolean = false,
    val gapNear: String? = null,
    /** Airspaces, or landables, within the area; null without an area. */
    val count: Int? = null,
    /** The day of the data, when known. */
    val date: String? = null,
    /** Newer or missing files, downloaded without asking on Wi-Fi. */
    val updates: List<DataDownload> = emptyList(),
    /** Another file that would cover the flight, for the pilot to choose. */
    val suggestion: DataDownload? = null,
    /** Days since the day of the data on the phone; null where age is not checked or unknown. */
    val ageDays: Long? = null,
    /** Older than the data lasts ([PreflightCheck.AIRSPACE_MAX_AGE_DAYS]): the pilot is told. */
    val outdated: Boolean = false,
    /** Country codes of the area whose file is not on the phone. */
    val missing: List<String> = emptyList(),
)

/** The vector map's region files on the phone and what they leave out. */
data class StoredRegions(
    /** The day of each region's data, by name. */
    val dates: Map<String, String?>,
    /** The first place along the area the files do not reach. */
    val gap: GeoPosition?,
    /** The day of the oldest data along the area. */
    val date: String? = dates.values.filterNotNull().minOrNull(),
    /** The tiles to fetch for the area; null when none, or not known (no network). */
    val plan: MapPlan? = null,
    /** Bytes on the phone of the tiles for the area. */
    val held: Long = 0,
)

/** Buteo's terrain on the phone. */
data class StoredTerrain(
    /** Buteo's own among the terrain files in use, by name. */
    val own: Set<String>,
    /** What the one in use holds; null without, or a country's (D41). */
    val contents: TerrainFile.Contents?,
    /** The tiles to fetch, and the file to make; null when none, or not known. */
    val plan: TerrainPlan?,
    /** Bytes on the phone of the tiles for the area. */
    val held: Long = 0,
)

/** What the check reads besides the area. */
data class PreflightData(
    val status: DataStatus,
    /** Along the area; null without an area or the core. */
    val coverage: DataCoverage?,
    /** XCSoar's repository; null when its index could not be read. */
    val repository: List<RepositoryFile>?,
    /** The day each data file on the phone was written, by name. */
    val fileDates: Map<String, String>,
    /** Null when the vector map is not used. */
    val regions: StoredRegions?,
    /** The server's regions; null when its index could not be read. */
    val regionIndex: List<MapRegion>?,
    /** The files in XCSoarData/vac; null leaves the charts out. */
    val charts: Set<String>? = null,
    /** The AIRAC cycle of the charts to have. */
    val chartCycle: java.time.LocalDate = Vac.currentCycle(),
    /** The day the data's age is counted to (UTC). */
    val today: java.time.LocalDate = java.time.LocalDate.now(java.time.ZoneOffset.UTC),
    /** Null in tests that leave Buteo's terrain out. */
    val terrain: StoredTerrain? = null,
    /** Where each country's airspace is; null in tests without. */
    val grid: CountryGrid? = null,
    /**
     * Country codes for where the phone is, best first: without an area,
     * the national files of the first the repository has.
     */
    val hints: List<String> = emptyList(),
)

/**
 * The data a flight needs, checked before it (the pre-flight screen):
 * the terrain, the vector map, airspace and waypoints against the
 * task (or the area around the glider), with what to download.
 */
data class PreflightCheck(
    /** Null: no task and no position, the files alone. */
    val area: FlightArea?,
    val checks: List<DataCheck>,
    /** Bytes the phone has of the map and the terrain for the area. */
    val held: Long = 0,
) {
    val ok get() = checks.all { it.ok }

    /** What the app downloads by itself on Wi-Fi: updates, the map's regions. */
    val automatic: List<DataDownload> get() = checks.flatMap { it.updates }.distinctBy { it.name }

    companion object {
        /**
         * How long airspace data is good for: an AIRAC cycle, the 28 days
         * after which published airspace changes.  Counted from the
         * day of the data on the phone, so it needs no network.
         */
        const val AIRSPACE_MAX_AGE_DAYS = 28L

        /** OpenAIP's airspace downloads again after this. */
        const val AIRSPACE_REFRESH_DAYS = 7L

        fun of(area: FlightArea?, data: PreflightData): PreflightCheck {
            val status = data.status
            val coverage = data.coverage.takeIf { area != null }
            val checks = mutableListOf<DataCheck>()

            val mapFiles = status.map.files
            val own = data.terrain?.own.orEmpty()
            // Buteo's file says which of its tiles it has; the core knows a
            // file's box alone
            val contents = data.terrain?.contents
            val terrainGap = when {
                area == null -> null
                contents != null -> TerrainGrid.firstGap(area.lines, area.margin, contents)
                else -> coverage?.terrainGap
            }
            val terrainOk = status.map.terrain && terrainGap == null
            // the other files are the pilot's (XCSoar's, imported): they may hold
            // waypoints, so they are never replaced without the pilot's say
            val mayReplace = mapFiles.none { fileName(it) in data.fileDates && fileName(it) !in own }
            val terrainPlan = data.terrain?.plan?.let(::terrainDownload)
            checks += DataCheck(
                DataKind.TERRAIN, mapFiles.map(::fileName),
                ok = terrainOk,
                gap = terrainGap != null, gapNear = terrainGap?.let { area?.nearest(it) },
                date = contents?.date?.ifEmpty { null }
                    ?: mapFiles.firstNotNullOfOrNull { data.repositoryDate(it) }
                    ?: mapFiles.firstNotNullOfOrNull { data.fileDates[fileName(it)] },
                updates = mapFiles.mapNotNull { data.update(it, DataFile.MAP) } +
                    listOfNotNull(terrainPlan.takeIf { mayReplace }),
                suggestion = when {
                    terrainOk -> null
                    // Buteo's comes when it can
                    else -> terrainPlan?.takeIf { !mayReplace }
                })

            data.regions?.let { stored ->
                val gap = stored.gap.takeIf { area != null }
                checks += DataCheck(
                    // as the server's index names them ("Bourgogne"), else by file
                    DataKind.VECTOR_MAP, stored.dates.keys.sorted().map { name ->
                        data.regionIndex?.firstOrNull { it.name == name }?.title ?: name
                    },
                    ok = stored.dates.isNotEmpty() && gap == null,
                    gap = gap != null, gapNear = gap?.let { area?.nearest(it) },
                    date = stored.date,
                    updates = listOfNotNull(stored.plan?.let(::mapDownload)))
            }

            val airspaceFiles = status.airspace.files
            val airspaces = data.nationalFiles(area, airspaceFiles, DataFile.AIRSPACE)
            // the pilot's own file may be any country's: nothing is added to it
            val airspaceMissing = airspaces?.takeIf { it.own.isEmpty() }?.missing.orEmpty().sorted()
            val airspaceGap = airspaces?.takeIf { it.own.isEmpty() }
                ?.let { data.grid?.firstGap(area!!.samples) }
            val hasAirspace = airspaceFiles.isNotEmpty() || status.airspace.count > 0
            val airspaceNear = coverage?.airspace
            // the oldest of the files in use, by the day on the phone
            // (the repository's day for a file downloaded from it)
            // not those of a country far from the flight
            val airspaceDay = airspaceFiles.filter { airspaces.concerns(it, DataFile.AIRSPACE) }
                .mapNotNull { data.fileDates[fileName(it)] }.minOrNull()
            val airspaceAge = airspaceDay?.let {
                try {
                    ChronoUnit.DAYS.between(java.time.LocalDate.parse(it), data.today)
                } catch (_: java.time.format.DateTimeParseException) {
                    null
                }
            }
            val airspaceOutdated = airspaceAge != null && airspaceAge > AIRSPACE_MAX_AGE_DAYS
            checks += DataCheck(
                DataKind.AIRSPACE, airspaceFiles.map(::fileName),
                ok = hasAirspace && airspaceNear != 0 && !airspaceOutdated &&
                    airspaceMissing.isEmpty() && airspaceGap == null,
                gap = airspaceGap != null, gapNear = airspaceGap?.let { area?.nearest(it) },
                missing = airspaceMissing,
                count = airspaceNear,
                date = airspaceDay ?: airspaceFiles.firstNotNullOfOrNull { data.repositoryDate(it) },
                ageDays = airspaceAge, outdated = airspaceOutdated,
                updates = airspaceFiles.filter { airspaces.concerns(it, DataFile.AIRSPACE) }
                    .mapNotNull { data.update(it, DataFile.AIRSPACE) } +
                    data.newFiles(airspaces ?: data.phoneCountry(area, airspaceFiles,
                                                                 DataFile.AIRSPACE)) { it.airspace },
                suggestion = if (hasAirspace && airspaceNear != 0) null
                             // the country's comes by itself
                             else if (airspaces != null && airspaces.own.isEmpty()) null
                             else data.suggest(area, airspaceFiles, "airspace",
                                               "-ASP-National-OpenAIP.txt"))

            val waypointFiles = status.waypoints.files
            val waypoints = data.nationalFiles(area, waypointFiles, DataFile.WAYPOINTS)
            val hasWaypoints = waypointFiles.isNotEmpty() || status.waypoints.count > 0
            val landables = coverage?.landables
            checks += DataCheck(
                DataKind.WAYPOINTS, waypointFiles.map(::fileName),
                ok = hasWaypoints && landables != 0,
                count = landables,
                date = waypointFiles.firstNotNullOfOrNull { data.repositoryDate(it) },
                updates = waypointFiles.filter { waypoints.concerns(it, DataFile.WAYPOINTS) }
                    .mapNotNull { data.update(it, DataFile.WAYPOINTS) } +
                    data.newFiles(waypoints ?: data.phoneCountry(area, waypointFiles,
                                                                 DataFile.WAYPOINTS)) { it.waypoints },
                suggestion = if (hasWaypoints && landables != 0) null
                             else if (waypoints != null && waypoints.own.isEmpty()) null
                             else data.suggest(area, waypointFiles, "waypoint",
                                               "-WPT-National-XCSoar.cup",
                                               "-WPT-Airports-OpenAIP.cupx"))

            // the approach charts of the French airports along the task
            val codes = coverage?.airports.orEmpty().filter(Vac::covers).distinct().sorted()
            if (data.charts != null && codes.isNotEmpty()) {
                val cycle = data.chartCycle
                val missing = codes.filter {
                    Vac.fileName(it, cycle) !in data.charts && Vac.noneName(it, cycle) !in data.charts
                }
                checks += DataCheck(
                    DataKind.CHARTS, codes.filter { Vac.fileName(it, cycle) in data.charts },
                    ok = missing.isEmpty(), count = codes.size, date = cycle.toString(),
                    updates = missing.map {
                        DataDownload(Vac.fileName(it, cycle), "VAC $it", Vac.url(it, cycle),
                                     null, null, Vac.FOLDER, null, cycle.toString())
                    })
            }

            return PreflightCheck(area, checks, held = (data.regions?.held ?: 0) +
                                      (data.terrain?.held ?: 0))
        }

        private fun fileName(path: String) = path.substringAfterLast('/')

        /** A configured file that is not on the phone counts as missing. */
        private fun PreflightData.nationalFiles(area: FlightArea?, inUse: List<String>,
                                                kind: DataFile): NationalFiles? {
            if (area == null || grid == null) return null
            return NationalFiles.of(area, grid, kind,
                                    inUse.map(::fileName).filter { it in fileDates }, repository)
        }

        /**
         * Without an area (no route, no position): the phone's country's
         * ([PreflightData.hints]), to download.
         */
        private fun PreflightData.phoneCountry(area: FlightArea?, inUse: List<String>,
                                               kind: DataFile): NationalFiles? {
            if (area != null || repository == null) return null
            val country = RegionFiles.country(repository, null, hints) ?: return null
            return NationalFiles.of(country, kind, inUse.map(::fileName).filter { it in fileDates })
        }

        /** Whether [path] is for the area: not another country's. */
        private fun NationalFiles?.concerns(path: String, kind: DataFile): Boolean {
            val country = NationalFiles.country(fileName(path), kind) ?: return true
            return this == null || country in near
        }

        /** The repository's files of the countries without one. */
        private fun PreflightData.newFiles(files: NationalFiles?,
                                           pick: (RegionFiles) -> RepositoryFile?): List<DataDownload> {
            if (files == null || files.own.isNotEmpty() || repository == null) return emptyList()
            return files.toFetch.sorted().mapNotNull { country ->
                val file = pick(RegionFiles.suggest(repository, country))
                file?.dataFile?.let { kind ->
                    // named otherwise, it would come again at every check
                    if (NationalFiles.country(file.name, kind) == country) file.download(kind)
                    else null
                }
            }
        }

        private fun PreflightData.repositoryDate(path: String): String? =
            repository?.firstOrNull { it.name == fileName(path) }?.updated

        /** The repository's file of the same name, when newer than the phone's. */
        private fun PreflightData.update(path: String, use: DataFile): DataDownload? {
            val name = fileName(path)
            val file = repository?.firstOrNull { it.name == name } ?: return null
            val updated = file.updated ?: return null
            val local = fileDates[name] ?: return null
            if (updated > local) return file.download(use)
            // the repository's day of OpenAIP's files may be weeks behind them
            val stale = use == DataFile.AIRSPACE && isOpenAip(file.uri) &&
                local <= today.minusDays(AIRSPACE_REFRESH_DAYS).toString()
            return if (stale) file.download(use)?.copy(date = null) else null
        }

        /**
         * A repository file of [type] that covers the whole area (the
         * smallest; the ones named with a [preferred] ending first), not
         * one in use already.
         */
        private fun PreflightData.suggest(area: FlightArea?, inUse: List<String>, type: String,
                                          vararg preferred: String): DataDownload? {
            val samples = area?.samples ?: return null
            val used = inUse.map(::fileName).toSet()
            val covering = repository.orEmpty().filter { f ->
                f.type == type && f.name !in used && !f.name.contains("HighRes") &&
                    samples.all { f.covers(it) }
            }
            val best = preferred.firstNotNullOfOrNull { ending ->
                covering.filter { it.name.endsWith(ending, ignoreCase = true) }
                    .minByOrNull { it.bboxSize }
            } ?: covering.minByOrNull { it.bboxSize }
            return best?.download(best.dataFile ?: return null)
        }

        private fun terrainDownload(plan: TerrainPlan) = DataDownload(
            "terrain", "terrain", url = "", sha256 = null, size = plan.size, folder = "maps",
            use = DataFile.MAP, date = plan.tiles?.date, terrain = plan)

        private fun RepositoryFile.download(use: DataFile): DataDownload? = DataDownload(
            name = name, title = name, url = uri, sha256 = sha256, size = null,
            folder = folder ?: return null, use = use, date = updated)

        private fun mapDownload(plan: MapPlan) = DataDownload(
            "map", "map", url = "", sha256 = null, size = plan.size, folder = "maps",
            use = null, date = plan.date, map = plan)
    }
}
