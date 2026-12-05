// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CountryGridTest {
    private val grid = CountryGrid.parse(
        "# a comment\nfr 43:3..5 44:3..6\nch 46:6..9\nit 44:7..9\nfj -18:177..179 -18:-180..-179\n")

    private fun p(lat: Double, lon: Double) = listOf(GeoPosition(lat, lon))

    @Test
    fun theCountriesNearAPoint() {
        assertEquals(setOf("fr"), grid.near(p(44.5, 4.7), 10_000.0))
        // by its margin
        assertEquals(setOf("fr", "it"), grid.near(p(44.5, 6.9), 50_000.0))
        // and a cell further
        assertEquals(setOf("fr", "it"), grid.near(p(44.5, 6.3), 0.0, around = 1))
        assertTrue(grid.near(p(0.0, 0.0), 50_000.0).isEmpty())
        // across 180 degrees, either side
        assertEquals(setOf("fj"), grid.near(p(-17.5, 179.9), 50_000.0))
        assertEquals(setOf("fj"), grid.near(p(-17.5, -179.9), 50_000.0))
    }

    @Test
    fun whereNoCountrysAirspaceIsKnown() {
        assertNull(grid.firstGap(p(44.5, 4.7)))
        assertEquals(GeoPosition(50.0, 30.0), grid.firstGap(p(44.5, 4.7) + p(50.0, 30.0)))
    }

    @Test
    fun theAppsGrid() {
        val app = CountryGrid.parse(File("../app/src/main/assets/airspace-countries.txt").readText())
        // not the United States' nor Russia's, whose boxes go around the world
        assertEquals(setOf("fr"), app.near(p(44.6, 4.7), 10_000.0))
        assertEquals(setOf("at", "de", "it"), app.near(p(47.3, 11.4), 10_000.0))
        assertEquals(setOf("us"), app.near(p(39.0, -119.8), 50_000.0))
        assertEquals(setOf("re"), app.near(p(-21.1, 55.5), 10_000.0))
        // Ukraine has no file
        assertTrue(app.firstGap(p(49.5, 32.0)) != null)
    }

    @Test
    fun theFilesAFlightNeeds() {
        val area = FlightArea.of(null, GeoPosition(44.5, 6.9))!!
        fun of(vararg names: String) =
            NationalFiles.of(area, grid, DataFile.AIRSPACE, names.toList(), null)
        assertEquals(setOf("fr", "it"), of().missing)
        assertEquals(setOf("it"), of("FR-ASP-National-OpenAIP.txt").missing)
        // the pilot's own, of any name
        assertEquals(setOf("mine.txt"), of("mine.txt", "IT-ASP-National-OpenAIP.txt").own)
        // a country the grid does not know, by its file's box
        val monaco = RepositoryFile("MC-ASP-National-OpenAIP.txt", "u", "airspace", "MC",
                                    bbox = listOf(6.0, 43.0, 8.0, 45.0))
        assertEquals(setOf("fr", "it", "mc"), NationalFiles.of(
            area, grid, DataFile.AIRSPACE, emptyList(), listOf(monaco)).missing)
        assertEquals("fr", NationalFiles.country("FR-WPT-National-XCSoar.cup", DataFile.WAYPOINTS))
        assertNull(NationalFiles.country("xcsoar_waypoints.cup", DataFile.WAYPOINTS))
    }

    @Test
    fun aFileBesideTheOthers() = runTest {
        val core = FakeXcsoarCore(backgroundScope)
        core.addDataFile(DataFile.AIRSPACE, "/x/FR-ASP.txt")
        core.addDataFile(DataFile.AIRSPACE, "/x/CH-ASP.txt")
        // again: loaded again, not twice
        core.addDataFile(DataFile.AIRSPACE, "/x/FR-ASP.txt")
        assertEquals(listOf("/x/CH-ASP.txt", "/x/FR-ASP.txt"), core.dataStatus().airspace.files)
        core.addDataFile(DataFile.MAP, "/x/a.xcm")
        core.addDataFile(DataFile.MAP, "/x/b.xcm")
        assertEquals(listOf("/x/b.xcm"), core.dataStatus().map.files)
    }

    @Test
    fun severalFilesAddedAndRemovedOneByOne() = runTest {
        val core = FakeXcsoarCore(backgroundScope)
        core.addDataFile(DataFile.WAYPOINTS, "/x/a.cup")
        core.addDataFile(DataFile.WAYPOINTS, "/x/b.cup", "/y/a.cup", "/x/c.cup")
        assertEquals(listOf("/x/b.cup", "/y/a.cup", "/x/c.cup"), core.dataStatus().waypoints.files)
        core.removeDataFile(DataFile.WAYPOINTS, "/y/a.cup")
        assertEquals(listOf("/x/b.cup", "/x/c.cup"), core.dataStatus().waypoints.files)
        core.removeDataFile(DataFile.WAYPOINTS, "/x/b.cup")
        core.removeDataFile(DataFile.WAYPOINTS, "/x/c.cup")
        assertEquals(emptyList<String>(), core.dataStatus().waypoints.files)
        // one file only: the last picked
        core.addDataFile(DataFile.MAP, "/x/a.xcm", "/x/b.xcm")
        assertEquals(listOf("/x/b.xcm"), core.dataStatus().map.files)
        core.removeDataFile(DataFile.MAP, "/x/b.xcm")
        assertEquals(emptyList<String>(), core.dataStatus().map.files)
    }

    private val area = FlightArea.of(null, GeoPosition(44.5, 6.9))!!
    private fun asp(c: String) = RepositoryFile(
        "$c-ASP-National-OpenAIP.txt", "u", "airspace", c, updated = "2026-11-20", folder = "airspace",
        bbox = listOf(-180.0, -15.0, 180.0, 90.0))
    private val repository = listOf(asp("FR"), asp("IT"), asp("US"))

    private fun airspace(dates: Map<String, String>, inUse: List<String> = dates.keys.toList(),
                         repository: List<RepositoryFile>? = this.repository,
                         grid: CountryGrid = this.grid) =
        PreflightCheck.of(area, PreflightData(
            DataStatus(MapStatus(emptyList(), true),
                       FileStatus(inUse.map { "/x/airspace/$it" }, 100),
                       FileStatus(emptyList(), 0)),
            DataCoverage(null, null, 40, 120, 25), repository, dates, null, null,
            today = java.time.LocalDate.parse("2026-11-25"), grid = grid))
            .checks.single { it.kind == DataKind.AIRSPACE }

    private val fr = "FR-ASP-National-OpenAIP.txt"
    private val italy = "IT-ASP-National-OpenAIP.txt"
    private val us = "US-ASP-National-OpenAIP.txt"
    // the grid with no US: judged by its box, which holds everything
    private val withUs = CountryGrid.parse("fr 44:3..6\nit 44:7..9\nus 39:-120..-119\n")

    @Test
    fun theCheckTellsACountryWithoutAFile() {
        val one = airspace(mapOf(fr to "2026-11-20"), grid = withUs)
        assertFalse(one.ok)
        assertEquals(listOf("it"), one.missing)
        assertEquals(listOf(italy), one.updates.map { it.name })
        // offline too
        val offline = airspace(mapOf(fr to "2026-11-20"), repository = null, grid = withUs)
        assertFalse(offline.ok)
        assertTrue(offline.updates.isEmpty())
        val both = mapOf(fr to "2026-11-20", italy to "2026-11-20")
        assertTrue(airspace(both, grid = withUs).ok)
        // in use, but not on the phone
        assertEquals(listOf("it"), airspace(mapOf(fr to "2026-11-20"), inUse = listOf(fr, italy),
                                            grid = withUs).missing)
    }

    @Test
    fun aFarCountrysFileIsLeftAlone() {
        // old, and there is a newer: neither told nor downloaded
        val check = airspace(mapOf(fr to "2026-11-20", italy to "2026-11-20", us to "2026-01-01"),
                             grid = withUs)
        assertTrue(check.ok)
        assertTrue(check.updates.isEmpty())
        assertEquals("2026-11-20", check.date)
    }

    /** The repository's index stays at the same day while OpenAIP writes its files daily. */
    @Test
    fun openAipsFilesComeAgainAfterAWeek() {
        val uri = "https://storage.openaip.net/openaip-system-exports/fr_asp_v2.txt"
        val listed = listOf(asp("FR").copy(uri = uri, updated = "2026-11-02"))
        fun updates(day: String) = airspace(mapOf(fr to day, italy to "2026-11-24"), repository = listed,
                                            grid = withUs).updates
        assertEquals(listOf(fr), updates("2026-11-18").map { it.name })
        assertTrue(updates("2026-11-19").isEmpty())
        // dated by the server, not by the index
        assertEquals(1_000L, dataMillis(uri, "2026-11-02", 1_000L))
        assertEquals(dataDayMillis("2026-11-02"), dataMillis(uri, "2026-11-02", 0))
        assertEquals(dataDayMillis("2026-11-02"),
                     dataMillis("https://download.xcsoar.org/a.cup", "2026-11-02", 1_000L))
    }

    @Test
    fun nothingIsAddedToThePilotsFile() {
        val check = airspace(mapOf("mine.txt" to "2026-11-20"))
        assertTrue(check.ok)
        assertTrue(check.missing.isEmpty())
        assertTrue(check.updates.isEmpty())
    }

    /** No route, no position: the airspace of the phone's country. */
    private fun withoutArea(inUse: List<String>, hints: List<String>) =
        PreflightCheck.of(null, PreflightData(
            DataStatus(MapStatus(emptyList(), true),
                       FileStatus(inUse.map { "/x/airspace/$it" }, 0),
                       FileStatus(emptyList(), 0)),
            null, repository, inUse.associateWith { "2026-11-20" }, null, null,
            today = java.time.LocalDate.parse("2026-11-25"), grid = grid, hints = hints))
            .checks.single { it.kind == DataKind.AIRSPACE }

    @Test
    fun withoutAPositionThePhonesCountry() {
        // the first hint the repository has
        assertEquals(listOf(italy), withoutArea(emptyList(), listOf("ch", "IT")).updates.map { it.name })
        assertTrue(withoutArea(listOf(italy), listOf("it")).updates.isEmpty())
        // nothing beside the pilot's own file
        assertTrue(withoutArea(listOf("mine.txt"), listOf("it")).updates.isEmpty())
        assertTrue(withoutArea(emptyList(), listOf("ch")).updates.isEmpty())
    }

    @Test
    fun noAirspaceKnownIsNotAClearSky() {
        val check = airspace(mapOf(fr to "2026-11-20"), repository = emptyList(),
                             grid = CountryGrid.parse("fr 10:3..5"))
        assertTrue(check.gap)
        assertFalse(check.ok)
    }
}
