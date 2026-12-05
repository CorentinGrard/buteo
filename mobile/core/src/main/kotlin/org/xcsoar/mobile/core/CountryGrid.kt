// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import kotlin.math.cos
import kotlin.math.floor

/**
 * The degree cells each country's airspace touches, to choose the files
 * of a flight (assets/airspace-countries.txt, made by
 * tools/airspace_countries.py).  The boxes in XCSoar's repository are
 * too coarse: the United States' goes around the world.
 */
class CountryGrid private constructor(
    /** Lower case country codes by cell. */
    private val countries: Map<Int, List<String>>,
    /** All that the grid knows; another is judged by its file's box. */
    val known: Set<String>,
) {
    /**
     * The countries within [margin] metres of [points].
     *
     * @param around cells more on each side: zones have changed since the
     * grid was made, and a file too many only costs its download
     */
    fun near(points: List<GeoPosition>, margin: Double, around: Int = 0): Set<String> =
        points.flatMapTo(mutableSetOf()) { p -> cells(p, margin, around) }
            .flatMapTo(mutableSetOf()) { countries[it].orEmpty() }

    /** The first of [points] with no country's airspace within a cell; null if none. */
    fun firstGap(points: List<GeoPosition>): GeoPosition? =
        points.firstOrNull { p -> cells(p, 0.0, 1).none { it in countries } }

    private fun cells(p: GeoPosition, margin: Double, around: Int): List<Int> {
        val dLat = margin / METRES_PER_DEGREE
        val dLon = dLat / cos(Math.toRadians(p.latitude)).coerceAtLeast(0.05)
        val souths = (floor(p.latitude - dLat).toInt() - around)..(floor(p.latitude + dLat).toInt() + around)
        val wests = (floor(p.longitude - dLon).toInt() - around)..(floor(p.longitude + dLon).toInt() + around)
        return souths.flatMap { s -> wests.map { w -> key(s, w) } }
    }

    companion object {
        private const val METRES_PER_DEGREE = 111_195.0

        private fun key(south: Int, west: Int) = (south + 90) * 360 + (west + 180).mod(360)

        fun parse(text: String): CountryGrid {
            val countries = mutableMapOf<Int, MutableList<String>>()
            val known = mutableSetOf<String>()
            for (line in text.lineSequence()) {
                if (line.isBlank() || line.startsWith('#')) continue
                val words = line.trim().split(' ')
                val country = words.first()
                known += country
                for (run in words.drop(1)) {
                    val (south, west, east) = run.split(":", "..").map { it.toInt() }
                    for (w in west..east)
                        countries.getOrPut(key(south, w)) { mutableListOf() } += country
                }
            }
            return CountryGrid(countries, known)
        }
    }
}

/**
 * The national files of one kind a flight needs, against those in use.
 * The files' names say their country, so that it works offline
 * ("FR-ASP-National-OpenAIP.txt").
 */
data class NationalFiles(
    /** Countries of the area without a file. */
    val missing: Set<String>,
    /** Those and their neighbours': what to download. */
    val toFetch: Set<String>,
    /** Files in use that are no repository country's: the pilot's own. */
    val own: Set<String>,
    /** All the countries in the area or next to it. */
    val near: Set<String>,
) {
    companion object {
        private val AIRSPACE = Regex("([A-Z]{2})-ASP-.*", RegexOption.IGNORE_CASE)
        private val WAYPOINTS = Regex("([A-Z]{2})-WPT-.*", RegexOption.IGNORE_CASE)

        /** Lower case; null for a file that is not named as the repository's. */
        fun country(name: String, kind: DataFile): String? =
            (if (kind == DataFile.AIRSPACE) AIRSPACE else WAYPOINTS)
                .matchEntire(name)?.groupValues?.get(1)?.lowercase()

        /**
         * [code]'s alone, without an area (the phone's country).
         *
         * @param inUse names of the files of [kind] in use and on the phone
         */
        fun of(code: String, kind: DataFile, inUse: Collection<String>): NationalFiles {
            val held = inUse.mapNotNull { country(it, kind) }.toSet()
            val here = setOf(code) - held
            return NationalFiles(here, here, inUse.filter { country(it, kind) == null }.toSet(),
                                 setOf(code))
        }

        /**
         * @param inUse names of the files of [kind] in use and on the phone
         * @param repository to judge the countries the grid does not know
         */
        fun of(area: FlightArea, grid: CountryGrid, kind: DataFile, inUse: Collection<String>,
               repository: List<RepositoryFile>?): NationalFiles {
            val others = repository.orEmpty()
                .filter { it.dataFile == kind && country(it.name, kind) != null }
                .filter { it.country !in grid.known && area.samples.any(it::covers) }
                .map { it.country }
            val here = grid.near(area.samples, area.margin) + others
            val near = grid.near(area.samples, area.margin, around = 1) + others
            val held = inUse.mapNotNull { country(it, kind) }.toSet()
            return NationalFiles(here - held, near - held,
                                 inUse.filter { country(it, kind) == null }.toSet(), near)
        }
    }
}

/**
 * Use [paths] for [kind] beside the files in use (airspace and waypoints;
 * the last in place of the file otherwise), and load them again, once.
 * A file of the same name as one in use takes its place.
 */
suspend fun XcsoarCore.addDataFile(kind: DataFile, vararg paths: String) {
    if (paths.isEmpty()) return
    if (!kind.several) {
        setDataFile(kind, paths.last())
        return
    }
    val names = paths.map { it.substringAfterLast('/') }.toSet()
    setDataFile(kind, (filesOf(kind).filter { it.substringAfterLast('/') !in names } +
                       paths.distinctBy { it.substringAfterLast('/') })
        .joinToString("|"))
}

/** Stop using [path] for [kind]; the other files stay.  The file stays on the phone. */
suspend fun XcsoarCore.removeDataFile(kind: DataFile, path: String) {
    setDataFile(kind, filesOf(kind).filter { it != path }.joinToString("|").ifEmpty { null })
}

private suspend fun XcsoarCore.filesOf(kind: DataFile): List<String> = when (kind) {
    DataFile.MAP -> dataStatus().map.files
    DataFile.AIRSPACE -> dataStatus().airspace.files
    DataFile.WAYPOINTS -> dataStatus().waypoints.files
    DataFile.RASP -> dataStatus().rasp.files
}
