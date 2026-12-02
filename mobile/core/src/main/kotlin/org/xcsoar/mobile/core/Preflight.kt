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
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max

/** Metres a degree of latitude spans. */
const val METRES_PER_DEGREE = 111_195.0

/**
 * Metres to [other], on a plane around the two: close enough over the
 * tens of kilometres a check looks at.
 */
fun GeoPosition.metresTo(other: GeoPosition): Double {
    val k = cos(Math.toRadians((latitude + other.latitude) / 2))
    return hypot((longitude - other.longitude) * k, latitude - other.latitude) * METRES_PER_DEGREE
}

/** The positions along [lines], every [step] metres or closer, ends included. */
internal fun sampleLines(lines: List<List<GeoPosition>>, step: Double): List<GeoPosition> {
    val samples = mutableListOf<GeoPosition>()
    for (line in lines) {
        line.firstOrNull()?.let { samples += it }
        for ((a, b) in line.zipWithNext()) {
            val n = max(1, ceil(a.metresTo(b) / step).toInt()).coerceAtMost(MAX_STEPS)
            for (i in 1..n) {
                val t = i.toDouble() / n
                samples += GeoPosition(a.latitude + (b.latitude - a.latitude) * t,
                                       a.longitude + (b.longitude - a.longitude) * t)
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
                line.joinToString(",", "[", "]") { "[${it.longitude},${it.latitude}]" }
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
    /** The countries it is in, lower case ("fr"); empty in an index that does not say. */
    val countries: List<String> = emptyList(),
) {
    val fileName get() = "$name.pmtiles"

    /** Whether the region reaches within [margin] metres of [p]. */
    fun near(p: GeoPosition, margin: Double): Boolean {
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
 * A terrain file on Buteo's map server: a country's relief from the
 * Copernicus DEM, as the .xcm the core reads, listed in the server's
 * terrain index (terrain.json, made by mobile/tools/terrain_regions.py).
 */
@Serializable
data class TerrainRegion(
    /** The file's name without ".xcm", e.g. "terrain-france". */
    val name: String,
    /** As the pilot reads it, e.g. "France". */
    val title: String = name,
    /** Absolute once the index is parsed. */
    val url: String,
    /** Bytes. */
    val size: Long? = null,
    val sha256: String? = null,
    /** The day of the file's data, "2026-12-02"; a file made again gets a later one. */
    val date: String,
    /** West, south, east, north: the country's, and a margin. */
    val bbox: List<Double>,
    /** The countries it is in, lower case ("fr"). */
    val countries: List<String> = emptyList(),
    /** The country's own file: not an overseas part, nor one part of a country cut in several. */
    val main: Boolean = false,
) {
    val fileName get() = "$name.xcm"

    /**
     * Whether the file holds everything within [margin] metres of [p]:
     * the core's test of its own terrain (`xcs_data_coverage`), so that
     * a file chosen for the flight shows no gap once in use.
     */
    fun holds(p: GeoPosition, margin: Double): Boolean {
        val (west, south, east, north) = bbox.takeIf { it.size == 4 } ?: return false
        val dlat = margin / METRES_PER_DEGREE
        val dlon = dlat / max(cos(Math.toRadians(p.latitude)), 0.01)
        return p.longitude - dlon >= west && p.longitude + dlon <= east &&
            p.latitude - dlat >= south && p.latitude + dlat <= north
    }

    /** The size of [bbox] in square degrees, to find the closest fit. */
    internal val bboxSize: Double
        get() = bbox.takeIf { it.size == 4 }?.let { (west, south, east, north) ->
            (east - west) * (north - south)
        } ?: Double.POSITIVE_INFINITY

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        @Serializable
        private data class Index(val terrain: List<TerrainRegion>)

        /** The files of the index at [base], their URLs made absolute. */
        fun parseIndex(text: String, base: String): List<TerrainRegion> =
            json.decodeFromString(Index.serializer(), text).terrain.map {
                it.copy(url = URI(base).resolve(it.url).toString())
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
) {
    val isTask get() = points.isNotEmpty()

    /** The vector map's own margin: it is checked, and fetched, further out. */
    val mapMargin get() = if (isTask) MAP_TASK_MARGIN else MAP_AROUND_MARGIN

    /** The vector map's tiles the flight needs. */
    val mapTiles: Set<MapTile> by lazy { FlightTiles.of(lines, mapMargin) }

    /** Those to fetch: the flight's, and around the glider when it is elsewhere. */
    val fetchTiles: Set<MapTile>
        get() = here?.let { mapTiles + FlightTiles.of(listOf(listOf(it)), AROUND_MARGIN) } ?: mapTiles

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
        fun of(task: TaskOutline?, position: GeoPosition?): FlightArea? = when {
            task != null && task.points.isNotEmpty() ->
                FlightArea(task.lines + task.points.map { listOf(it.position) }, TASK_MARGIN,
                           task.points, here = position)
            position != null -> FlightArea(listOf(listOf(position)), AROUND_MARGIN, emptyList())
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
    /** The files of [folder] it replaces: deleted once it is in use. */
    val supersedes: List<String> = emptyList(),
    /** Tiles of the vector map rather than a file; [url] is empty. */
    val map: MapPlan? = null,
)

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
    /** The phone's country codes, best first ("fr"): the map's regions without a position. */
    val regionHints: List<String> = emptyList(),
    /** Buteo's terrain files; null when its index could not be read (not published, no network). */
    val terrainIndex: List<TerrainRegion>? = null,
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

        fun of(area: FlightArea?, data: PreflightData): PreflightCheck {
            val status = data.status
            val coverage = data.coverage.takeIf { area != null }
            val checks = mutableListOf<DataCheck>()

            val mapFiles = status.map.files
            val terrainGap = coverage?.terrainGap
            val terrainOk = status.map.terrain && terrainGap == null
            // Buteo's own terrain files among those in use; the others are the
            // pilot's (XCSoar's, imported): they may hold waypoints, so they
            // are never replaced without the pilot's say
            val ownFiles = mapFiles.map(::fileName).filter { name ->
                data.terrainIndex.orEmpty().any { it.fileName == name }
            }
            val mayReplace = mapFiles.none { fileName(it) in data.fileDates } ||
                (mapFiles.isNotEmpty() && ownFiles.size == mapFiles.size)
            // A Buteo file on the phone that its index says holds the flight, yet
            // the core has no terrain or a gap: the file is at fault (it did not
            // load, or is not what the index says), and another would be swapped
            // for it back and forth, a download each time.  The check stays not ok.
            val ownCovers = data.terrainIndex.orEmpty().any { f ->
                f.fileName in ownFiles && f.fileName in data.fileDates &&
                    (area == null || area.samples.all { f.holds(it, area.margin) })
            }
            val covering = if (terrainOk || ownCovers) null else data.terrainFor(area, mapFiles)
            // the file to switch to by itself, and the Buteo file it takes the place of
            val switchTo = covering?.takeIf { mayReplace }
            checks += DataCheck(
                DataKind.TERRAIN, mapFiles.map(::fileName),
                ok = terrainOk,
                gap = terrainGap != null, gapNear = terrainGap?.let { area?.nearest(it) },
                date = mapFiles.firstNotNullOfOrNull { data.repositoryDate(it) }
                    ?: mapFiles.firstNotNullOfOrNull { data.fileDates[fileName(it)] },
                updates = mapFiles.mapNotNull { data.update(it, DataFile.MAP) } +
                    mapFiles.mapNotNull { data.terrainUpdate(it) } +
                    listOfNotNull(switchTo?.download(ownFiles.filter { it != switchTo.fileName })),
                suggestion = when {
                    terrainOk -> null
                    // the pilot's own file stays unless they choose
                    covering != null -> covering.takeIf { !mayReplace }?.download()
                    else -> data.suggest(area, mapFiles, "map")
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
                    updates = if (area == null) data.hintedRegions()
                              else listOfNotNull(stored.plan?.let(::mapDownload)))
            }

            val airspaceFiles = status.airspace.files
            val hasAirspace = airspaceFiles.isNotEmpty() || status.airspace.count > 0
            val airspaceNear = coverage?.airspace
            // the oldest of the files in use, by the day on the phone
            // (the repository's day for a file downloaded from it)
            val airspaceDay = airspaceFiles.mapNotNull { data.fileDates[fileName(it)] }.minOrNull()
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
                ok = hasAirspace && airspaceNear != 0 && !airspaceOutdated,
                count = airspaceNear,
                date = airspaceDay ?: airspaceFiles.firstNotNullOfOrNull { data.repositoryDate(it) },
                ageDays = airspaceAge, outdated = airspaceOutdated,
                updates = airspaceFiles.mapNotNull { data.update(it, DataFile.AIRSPACE) },
                suggestion = if (hasAirspace && airspaceNear != 0) null
                             else data.suggest(area, airspaceFiles, "airspace",
                                               "-ASP-National-OpenAIP.txt"))

            val waypointFiles = status.waypoints.files
            val hasWaypoints = waypointFiles.isNotEmpty() || status.waypoints.count > 0
            val landables = coverage?.landables
            checks += DataCheck(
                DataKind.WAYPOINTS, waypointFiles.map(::fileName),
                ok = hasWaypoints && landables != 0,
                count = landables,
                date = waypointFiles.firstNotNullOfOrNull { data.repositoryDate(it) },
                updates = waypointFiles.mapNotNull { data.update(it, DataFile.WAYPOINTS) },
                suggestion = if (hasWaypoints && landables != 0) null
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

            return PreflightCheck(area, checks)
        }

        private fun fileName(path: String) = path.substringAfterLast('/')

        private fun PreflightData.repositoryDate(path: String): String? =
            repository?.firstOrNull { it.name == fileName(path) }?.updated

        /** The repository's file of the same name, when newer than the phone's. */
        private fun PreflightData.update(path: String, use: DataFile): DataDownload? {
            val name = fileName(path)
            val file = repository?.firstOrNull { it.name == name } ?: return null
            val updated = file.updated ?: return null
            val local = fileDates[name] ?: return null
            if (updated <= local) return null
            return file.download(use)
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

        /** Buteo's file of the same name as [path], when newer than the phone's. */
        private fun PreflightData.terrainUpdate(path: String): DataDownload? {
            val name = fileName(path)
            val file = terrainIndex?.firstOrNull { it.fileName == name } ?: return null
            val local = fileDates[name] ?: return null
            return if (file.date > local) file.download() else null
        }

        /**
         * Buteo's terrain file for the flight, not one in use: the smallest
         * that holds the whole area and its margin, as the core will test
         * it; without an area, the phone's country's own file.
         */
        private fun PreflightData.terrainFor(area: FlightArea?, inUse: List<String>): TerrainRegion? {
            // one that is gone from the disk is not in use: it may come again
            val used = inUse.map(::fileName).filter { it in fileDates }.toSet()
            val files = terrainIndex.orEmpty().filter { it.fileName !in used }
            if (area == null) {
                val country = regionHints.firstOrNull()?.lowercase() ?: return null
                return files.filter { it.main && country in it.countries }.minByOrNull { it.bboxSize }
            }
            return files.filter { f -> area.samples.all { f.holds(it, area.margin) } }
                .minByOrNull { it.bboxSize }
        }

        private fun TerrainRegion.download(supersedes: List<String> = emptyList()) = DataDownload(
            fileName, title, url, sha256, size, "maps", DataFile.MAP, date, supersedes)

        private fun RepositoryFile.download(use: DataFile): DataDownload? = DataDownload(
            name = name, title = name, url = uri, sha256 = sha256, size = null,
            folder = folder ?: return null, use = use, date = updated)

        private fun mapDownload(plan: MapPlan) = DataDownload(
            "map", "map", url = "", sha256 = null, size = plan.size, folder = "maps",
            use = null, date = plan.date, map = plan)

        /**
         * With neither a route nor a position (no location permission,
         * or no fix yet): the regions of the phone's country, so that
         * the map is not blank.  Not for a country whose regions weigh
         * more than [HINT_MAX_BYTES] (the United States): there the
         * route and the glider's position choose.
         */
        private fun PreflightData.hintedRegions(): List<DataDownload> {
            val stored = regions?.dates ?: return emptyList()
            val country = regionHints.firstOrNull()?.lowercase() ?: return emptyList()
            val inCountry = regionIndex.orEmpty().filter { country in it.countries }
            if (inCountry.sumOf { it.size ?: 0L } > HINT_MAX_BYTES) return emptyList()
            return inCountry
                // an undated file (no Planetiler metadata) stays: it would come again and again
                .filter { r -> r.name !in stored || stored[r.name]?.let { it < r.date } == true }
                .map { r ->
                    DataDownload(r.fileName, r.title, r.url, r.sha256, r.size, "maps",
                                 use = null, date = r.date)
                }
        }

        /** The most the phone's country may weigh to download without a position. */
        const val HINT_MAX_BYTES = 500_000_000L
    }
}
