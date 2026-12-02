// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreflightTest {
    private val montelimar = MapPoint("Montélimar", GeoPosition(44.58, 4.74))
    private val vienne = MapPoint("Vienne", GeoPosition(45.52, 4.87))
    private val sagy = MapPoint("Sagy", GeoPosition(46.62, 4.94))
    private val task = TaskOutline(listOf(montelimar, vienne, sagy),
                                   listOf(listOf(montelimar.position, vienne.position),
                                          listOf(vienne.position, sagy.position)))
    private val area = FlightArea.of(task, null)!!

    private fun file(name: String, type: String, updated: String, vararg bbox: Double,
                     folder: String = if (type == "map") "maps" else type) =
        RepositoryFile(name, "https://example.org/$name", type, "fr", updated = updated,
                       bbox = bbox.toList(), folder = folder)

    private val repository = listOf(
        file("FRA_ALPS.xcm", "map", "2019-05-01", 3.5, 43.5, 9.0, 47.5),
        file("FRA_FULL.xcm", "map", "2019-05-01", -5.0, 42.0, 9.0, 51.5),
        file("ALPS.xcm", "map", "2019-05-01", 4.5, 43.4, 16.5, 49.0),
        file("FR-ASP-National-OpenAIP.txt", "airspace", "2026-11-20", -8.0, 39.0, 10.7, 51.18),
        file("FR-WPT-National-XCSoar.cup", "waypoint", "2026-03-01", -61.5, -0.35, 55.7, 51.2,
             folder = "waypoints"),
    )

    private val status = DataStatus(
        MapStatus(listOf("/x/XCSoarData/maps/FRA_ALPS.xcm"), terrain = true),
        FileStatus(listOf("/x/XCSoarData/airspace/FR-ASP-National-OpenAIP.txt"), 812),
        FileStatus(listOf("/x/XCSoarData/waypoints/FR-WPT-National-XCSoar.cup"), 400))

    private val dates = mapOf("FRA_ALPS.xcm" to "2026-11-01",
                              "FR-ASP-National-OpenAIP.txt" to "2026-11-20",
                              "FR-WPT-National-XCSoar.cup" to "2026-10-01")

    private fun data(coverage: DataCoverage? = DataCoverage(listOf(3.5, 43.5, 9.0, 47.5),
                                                            null, 40, 120, 25),
                     status: DataStatus = this.status, fileDates: Map<String, String> = dates,
                     regions: StoredRegions? = null, index: List<MapRegion>? = null) =
        PreflightData(status, coverage, repository, fileDates, regions, index,
                      today = java.time.LocalDate.parse("2026-11-25"))

    @Test
    fun coverageAsTheCoreWritesIt() {
        val c = DataCoverage.parse(
            """{"terrain":{"bounds":[1.43E2,-3.73E1,1.47E2,-3.36E1],"gap":[1.468E2,-3.727E1]},""" +
                """"airspace":18,"waypoints":10,"landables":1}""")
        assertEquals(listOf(143.0, -37.3, 147.0, -33.6), c.terrainBounds)
        assertEquals(GeoPosition(-37.27, 146.8), c.terrainGap)
        assertEquals(18, c.airspace)
        assertEquals(1, c.landables)
        val none = DataCoverage.parse("""{"terrain":null,"airspace":0,"waypoints":0,"landables":0}""")
        assertNull(none.terrainBounds)
        assertNull(none.terrainGap)
        assertEquals("[[[4.74,44.58],[4.87,45.52]],[[4.94,46.62]]]",
                     DataCoverage.encode(listOf(listOf(montelimar.position, vienne.position),
                                                listOf(sagy.position))))
    }

    @Test
    fun regionsOfTheIndex() {
        val regions = MapRegion.parseIndex(
            """{"regions":[{"name":"rhone-alpes","title":"Rhône-Alpes","url":"rhone-alpes.pmtiles",""" +
                """"size":17283615,"date":"2026-11-24","bbox":[4.0,44.0,7.2,46.5],""" +
                """"outlines":[[[4.0,44.0],[7.2,44.0],[7.2,46.5],[4.0,44.0]],""" +
                """[[8.5,41.4],[9.6,41.4],[9.6,43.0]]],"extra":1}]}""",
            "https://maps.example.org/fr/regions.json")
        val r = regions.single()
        assertEquals("https://maps.example.org/fr/rhone-alpes.pmtiles", r.url)
        assertEquals("rhone-alpes.pmtiles", r.fileName)
        // the outline is a triangle: south-east of its diagonal
        assertTrue(r.near(GeoPosition(44.5, 6.5), 0.0))
        assertFalse(r.near(GeoPosition(45.0, 4.8), 0.0))       // in the box, beyond the diagonal
        assertTrue(r.near(GeoPosition(45.0, 4.8), 40_000.0))   // ... 28 km from it
        assertFalse(r.near(GeoPosition(45.0, 4.8), 20_000.0))
        assertFalse(r.near(GeoPosition(48.85, 2.35), 50_000.0))  // Paris
        // an island: its own ring (Corsica's corner here), outside the box
        assertFalse(r.near(GeoPosition(41.6, 9.4), 0.0))
        assertTrue(r.copy(bbox = listOf(4.0, 41.4, 9.6, 46.5)).near(GeoPosition(41.6, 9.4), 0.0))
        // without an outline, its box
        assertTrue(r.copy(outlines = null).near(GeoPosition(45.0, 4.8), 0.0))
    }

    @Test
    fun theChartsOfTheAirportsAlongTheTask() {
        val cycle = java.time.LocalDate.parse("2026-11-26")
        val coverage = DataCoverage(listOf(3.5, 43.5, 9.0, 47.5), null, 40, 120, 25,
                                    airports = listOf("LFLQ", "LFLU", "LFLQ", "LSGG", "LF3852"))
        // only French codes, once; one there, one SIA has none, one to get
        val check = PreflightCheck.of(area, data(coverage).copy(
            charts = setOf(Vac.fileName("LFLQ", cycle), Vac.noneName("LFLU", cycle)),
            chartCycle = cycle))
        val charts = check.checks.single { it.kind == DataKind.CHARTS }
        assertTrue(charts.ok)
        assertEquals(listOf("LFLQ"), charts.files)
        assertEquals(2, charts.count)

        val missing = PreflightCheck.of(area, data(coverage).copy(charts = emptySet(),
                                                                   chartCycle = cycle))
        val get = missing.checks.single { it.kind == DataKind.CHARTS }
        assertFalse(get.ok)
        assertEquals(listOf("AD-2.LFLQ.2026-11-26.pdf", "AD-2.LFLU.2026-11-26.pdf"),
                     get.updates.map { it.name })
        assertTrue(missing.automatic.any { it.folder == Vac.FOLDER })
        // without the chart folder read (or no French airport): no line
        assertTrue(PreflightCheck.of(area, data(coverage)).checks.none { it.kind == DataKind.CHARTS })
        assertEquals(listOf("LFLQ"), DataCoverage.parse(
            """{"terrain":null,"airspace":0,"waypoints":1,"landables":1,"airports":["LFLQ"]}""").airports)
    }

    @Test
    fun theAreaOfTheFlight() {
        assertTrue(area.isTask)
        assertEquals(FlightArea.TASK_MARGIN, area.margin, 0.0)
        assertEquals("Vienne", area.nearest(GeoPosition(45.4, 4.8)))
        // legs every 5 km: Montélimar to Sagy is about 230 km
        assertTrue(area.samples.size in 45..60)

        val around = FlightArea.of(TaskOutline(emptyList(), emptyList()), montelimar.position)!!
        assertFalse(around.isTask)
        assertEquals(FlightArea.AROUND_MARGIN, around.margin, 0.0)
        assertNull(around.nearest(vienne.position))
        assertNull(FlightArea.of(null, null))
    }

    @Test
    fun allThereForTheFlight() {
        val check = PreflightCheck.of(area, data())
        assertTrue(check.ok)
        assertEquals(listOf(DataKind.TERRAIN, DataKind.AIRSPACE, DataKind.WAYPOINTS),
                     check.checks.map { it.kind })
        val airspace = check.checks[1]
        assertEquals(listOf("FR-ASP-National-OpenAIP.txt"), airspace.files)
        assertEquals(40, airspace.count)
        assertEquals("2026-11-20", airspace.date)
        assertEquals(25, check.checks[2].count)
        assertTrue(check.automatic.isEmpty())
        assertTrue(check.checks.all { it.suggestion == null })
    }

    @Test
    fun theTerrainEndsBeforeTheTask() {
        val coverage = DataCoverage(listOf(3.5, 43.5, 9.0, 46.5), GeoPosition(46.4, 4.92), 40, 120, 25)
        val terrain = PreflightCheck.of(area, data(coverage)).checks.first()
        assertFalse(terrain.ok)
        assertEquals("Sagy", terrain.gapNear)
        // the smallest map covering the whole task, not the one in use
        assertEquals("ALPS.xcm", terrain.suggestion?.name)
        assertEquals(DataFile.MAP, terrain.suggestion?.use)
        assertEquals("maps", terrain.suggestion?.folder)
        assertTrue(terrain.updates.isEmpty())
    }

    @Test
    fun nothingNearTheTask() {
        val check = PreflightCheck.of(area, data(DataCoverage(listOf(3.5, 43.5, 9.0, 47.5),
                                                              null, 0, 3, 0)))
        assertFalse(check.ok)
        assertFalse(check.checks[1].ok)
        assertFalse(check.checks[2].ok)
        // the national files are those in use: nothing else to offer
        assertNull(check.checks[1].suggestion)
    }

    @Test
    fun noFilesAtAll() {
        val empty = DataStatus(MapStatus(emptyList(), false), FileStatus(emptyList(), 0),
                               FileStatus(emptyList(), 0))
        val check = PreflightCheck.of(area, data(DataCoverage(null), status = empty))
        assertFalse(check.ok)
        // the smallest map covering the task: the French Alps' reaches Sagy
        assertEquals(listOf("FRA_ALPS.xcm", "FR-ASP-National-OpenAIP.txt",
                            "FR-WPT-National-XCSoar.cup"),
                     check.checks.map { it.suggestion?.name })
        assertEquals(DataFile.WAYPOINTS, check.checks[2].suggestion?.use)
        // the map's own airspace and waypoints count as files
        val fromMap = empty.copy(airspace = FileStatus(emptyList(), 30))
        assertTrue(PreflightCheck.of(area, data(status = fromMap)).checks[1].ok)
        // without a task or a position: the files alone
        val alone = PreflightCheck.of(null, data(DataCoverage(null), status = empty))
        assertNull(alone.area)
        assertTrue(alone.checks.all { it.suggestion == null && it.count == null })
    }

    @Test
    fun newerFilesDownloadOnTheirOwn() {
        val older = dates + ("FR-ASP-National-OpenAIP.txt" to "2026-11-02")
        val check = PreflightCheck.of(area, data(fileDates = older))
        val airspace = check.checks[1]
        assertTrue(airspace.ok)  // an update is not a problem
        assertEquals(listOf("FR-ASP-National-OpenAIP.txt"), airspace.updates.map { it.name })
        assertEquals(DataFile.AIRSPACE, airspace.updates.single().use)
        assertEquals("2026-11-20", airspace.updates.single().date)
        assertEquals(listOf("FR-ASP-National-OpenAIP.txt"), check.automatic.map { it.name })
        // a file the phone has not dated (not in the repository's names): left alone
        assertTrue(PreflightCheck.of(area, data(fileDates = emptyMap())).automatic.isEmpty())
    }

    @Test
    fun oldAirspaceIsToldWithoutANetwork() {
        // 46 days old on 2026-11-25, and the repository could not be read
        val old = dates + ("FR-ASP-National-OpenAIP.txt" to "2026-10-10")
        val check = PreflightCheck.of(area, data(fileDates = old).copy(repository = null))
        val airspace = check.checks[1]
        assertTrue(airspace.outdated)
        assertEquals(46L, airspace.ageDays)
        assertFalse(airspace.ok)
        assertFalse(check.ok)
        // the phone's day, not the repository's: there is none
        assertEquals("2026-10-10", airspace.date)
        assertTrue(airspace.updates.isEmpty())
        // the age of the waypoints is not checked, nor the terrain's
        assertTrue(check.checks.filter { it.kind != DataKind.AIRSPACE }.none { it.outdated })

        // an AIRAC cycle old is good, a day more is not
        fun airspace(day: String) = PreflightCheck.of(area, data(fileDates = dates + (
            "FR-ASP-National-OpenAIP.txt" to day))).checks[1]
        assertFalse(airspace("2026-10-28").outdated)
        assertEquals(28L, airspace("2026-10-28").ageDays)
        assertTrue(airspace("2026-10-28").ok)
        assertTrue(airspace("2026-10-27").outdated)

        // the oldest of several files; an airspace in the map file alone has no day
        val two = status.copy(airspace = FileStatus(listOf(
            "/x/XCSoarData/airspace/FR-ASP-National-OpenAIP.txt", "/x/XCSoarData/airspace/ch.txt"), 900))
        assertTrue(PreflightCheck.of(area, data(status = two, fileDates = dates + (
            "ch.txt" to "2026-09-01"))).checks[1].outdated)
        val none = status.copy(airspace = FileStatus(emptyList(), 30))
        assertNull(PreflightCheck.of(area, data(status = none)).checks[1].ageDays)
    }

    @Test
    fun withoutAPositionTheMapOfThePhonesCountry() {
        val france = index.map { it.copy(countries = listOf("fr")) } +
            region("valais", "2026-11-24", 6.8, 45.8, 8.5, 46.6).copy(countries = listOf("ch"))
        val stored = StoredRegions(mapOf("ra-nord" to "2026-11-24"), gap = null)
        fun regionsFor(hints: List<String>, index: List<MapRegion>, area: FlightArea? = null) =
            PreflightCheck.of(area, data(regions = stored, index = index).copy(regionHints = hints))
                .checks.single { it.kind == DataKind.VECTOR_MAP }.updates.map { it.name }

        // no route and no position: France's regions, but not the one on the phone, nor Switzerland's
        assertEquals(listOf("ra-sud.pmtiles", "bourgogne.pmtiles", "bretagne.pmtiles"),
                     regionsFor(listOf("fr"), france))
        // the best hint only, in any case
        assertEquals(listOf("valais.pmtiles"), regionsFor(listOf("CH", "fr"), france))
        // no hint, or an index that names no country (before this was added): none
        assertTrue(regionsFor(emptyList(), france).isEmpty())
        assertTrue(regionsFor(listOf("fr"), index).isEmpty())
        // a country of many regions (200 MB each, over the limit): the position decides
        assertTrue(regionsFor(listOf("fr"), france.map { it.copy(size = 200_000_000) }).isEmpty())
        // with a route the hint does nothing
        assertTrue(regionsFor(listOf("fr"), france, area).isEmpty())

        val parsed = MapRegion.parseIndex(
            """{"regions":[{"name":"valais","url":"valais.pmtiles","date":"2026-11-24",""" +
                """"bbox":[6.8,45.8,8.5,46.6],"countries":["ch"]},""" +
                """{"name":"old","url":"old.pmtiles","date":"2026-11-24","bbox":[0,0,1,1]}]}""",
            "https://maps.example.org/regions.json")
        assertEquals(listOf("ch"), parsed[0].countries)
        assertTrue(parsed[1].countries.isEmpty())
    }

    @Test
    fun aFileTakesTheDayOfItsData() {
        val millis = dataDayMillis("2026-11-20")!!
        for (zone in listOf("Pacific/Honolulu", "Europe/Paris", "Asia/Tokyo"))
            assertEquals("2026-11-20", java.time.Instant.ofEpochMilli(millis)
                .atZone(java.time.ZoneId.of(zone)).toLocalDate().toString())
        assertNull(dataDayMillis(null))
        assertNull(dataDayMillis("last week"))
    }

    private fun region(name: String, date: String, vararg bbox: Double) =
        MapRegion(name, name.uppercase(), "https://maps.example.org/$name.pmtiles",
                  size = 10_000_000, date = date, bbox = bbox.toList())

    private val index = listOf(
        region("ra-nord", "2026-11-24", 3.6, 45.2, 7.3, 46.6),
        region("ra-sud", "2026-11-24", 3.6, 44.0, 7.3, 45.5),
        region("bourgogne", "2026-11-24", 2.8, 46.15, 5.5, 48.4),
        region("bretagne", "2026-11-24", -5.2, 47.2, -1.0, 48.9),
    )

    @Test
    fun theVectorMapsRegions() {
        val stored = StoredRegions(mapOf("ra-nord" to "2026-11-24"), gap = sagy.position)
        val check = PreflightCheck.of(area, data(regions = stored, index = index))
        val map = check.checks.single { it.kind == DataKind.VECTOR_MAP }
        assertFalse(map.ok)
        assertEquals("Sagy", map.gapNear)
        assertEquals(listOf("RA-NORD"), map.files)  // the index's title
        // no plan (no network): the gap alone
        assertTrue(map.updates.isEmpty())

        // the tiles to fetch, by themselves on Wi-Fi
        val plan = MapPlan(listOf(MapPlan.Range(index[0], 0, 1200, emptyList())), emptyMap())
        val planned = PreflightCheck.of(area, data(regions = stored.copy(plan = plan), index = index))
        val update = planned.automatic.single()
        assertEquals(plan, update.map)
        assertEquals(1200L, update.size)
        assertEquals("2026-11-24", update.date)

        // none on the phone: not ok
        val none = PreflightCheck.of(area, data(regions = StoredRegions(emptyMap(), null),
                                                index = index))
            .checks.single { it.kind == DataKind.VECTOR_MAP }
        assertFalse(none.ok)
        // the vector map not used: no check, no download
        assertTrue(PreflightCheck.of(area, data(index = index)).checks.none {
            it.kind == DataKind.VECTOR_MAP
        })
    }

    private val noMap = DataStatus(MapStatus(emptyList(), false), status.airspace, status.waypoints)

    private fun terrainCheck(data: PreflightData, area: FlightArea? = this.area) =
        PreflightCheck.of(area, data).checks.first { it.kind == DataKind.TERRAIN }

    private val tiles = TerrainPlan(MapPlan(listOf(MapPlan.Range(
        TerrainBlock("b", "u", date = "2026-12-02", x = 0, y = 0, width = 1, height = 1).region,
        0, 1200, emptyList())), emptyMap()), emptySet(), montelimar.position)

    private fun DataStatus.using(name: String, terrain: Boolean = true) =
        DataStatus(MapStatus(listOf("/x/XCSoarData/maps/$name"), terrain), airspace, waypoints)

    @Test
    fun buteosTerrainWhereThereIsNone() {
        val check = terrainCheck(data(DataCoverage(null), status = noMap)
                                     .copy(terrain = StoredTerrain(emptySet(), null, tiles)))
        assertFalse(check.ok)
        val file = check.updates.single()
        assertEquals(tiles, file.terrain)
        assertEquals(1200L, file.size)
        assertEquals("2026-12-02", file.date)
        assertTrue(file.isTiles)
        assertNull(check.suggestion)
    }

    @Test
    fun withoutButeosTilesTheRepositorysMaps() {
        val check = terrainCheck(data(DataCoverage(null), status = noMap)
                                     .copy(terrain = StoredTerrain(emptySet(), null, null)))
        assertTrue(check.updates.isEmpty())
        assertEquals("FRA_ALPS.xcm", check.suggestion?.name)
    }

    @Test
    fun thePilotsFileIsNotReplaced() {
        // it covers: nothing; it may hold waypoints
        val covers = terrainCheck(data().copy(terrain = StoredTerrain(emptySet(), null, tiles)))
        assertTrue(covers.ok)
        assertTrue(covers.updates.isEmpty())
        assertNull(covers.suggestion)
        // it falls short: the pilot's choice
        val gap = DataCoverage(listOf(3.5, 43.5, 9.0, 46.5), GeoPosition(46.4, 4.92), 40, 120, 25)
        val check = terrainCheck(data(gap).copy(terrain = StoredTerrain(emptySet(), null, tiles)))
        assertFalse(check.ok)
        assertTrue(check.updates.isEmpty())
        assertEquals(tiles, check.suggestion?.terrain)
    }

    @Test
    fun theTilesOfButeosFileAreChecked() {
        val name = "terrain-tiles-00000000.xcm"
        val dates = dates + (name to "2026-12-02")
        val all = TerrainGrid.of(area.lines, area.margin)
        fun check(held: Set<MapTile>, plan: TerrainPlan?) = terrainCheck(
            // the core sees the file's box alone: no gap
            data(status = status.using(name), fileDates = dates).copy(
                terrain = StoredTerrain(setOf(name), TerrainFile.Contents(
                    TerrainFile.frame(all, montelimar.position)!!, "2026-12-02", held), plan)))
        val ok = check(all, null)
        assertTrue(ok.ok)
        assertEquals("2026-12-02", ok.date)
        val hole = check(all - TerrainGrid.around(montelimar.position, 1.0).toSet(), tiles)
        assertFalse(hole.ok)
        assertEquals("Montélimar", hole.gapNear)
        assertEquals(tiles, hole.updates.single().terrain)
    }

    @Test
    fun aCountrysFileIsReplaced() {
        val name = "terrain-france.xcm"
        val check = terrainCheck(
            data(status = status.using(name), fileDates = dates + (name to "2026-12-02"))
                .copy(terrain = StoredTerrain(setOf(name), null, tiles)))
        assertTrue(check.ok)
        assertEquals(tiles, check.updates.single().terrain)
    }

    @Test
    fun theDistanceAround() {
        val near = FlightArea.of(null, montelimar.position, 50_000.0)!!
        val far = FlightArea.of(null, montelimar.position, 400_000.0)!!
        assertTrue(far.mapTiles.size > 4 * near.mapTiles.size)
        assertTrue(far.terrainTiles.size > 20 * near.terrainTiles.size)
        // the checks of the rest stay
        assertEquals(near.margin, far.margin, 0.0)
        // a route has its own
        assertEquals(FlightArea.MAP_TASK_MARGIN, area.copy(around = 400_000.0).mapMargin, 0.0)
    }
}
