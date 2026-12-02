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
        // with a route the hint does nothing: the task's regions
        assertEquals(listOf("ra-sud.pmtiles", "bourgogne.pmtiles"),
                     regionsFor(listOf("ch"), france, area))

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
        // the task reaches the south and Burgundy, not Brittany
        assertEquals(listOf("ra-sud.pmtiles", "bourgogne.pmtiles"), map.updates.map { it.name })
        assertEquals(listOf("RA-SUD", "BOURGOGNE"), map.updates.map { it.title })
        assertTrue(map.updates.all { it.use == null && it.folder == "maps" && it.size == 10_000_000L })
        assertEquals(map.updates, check.automatic)

        // a newer build of a stored region; an undated one is left alone
        val newer = index.map { if (it.name == "ra-nord") it.copy(date = "2026-12-20") else it }
        val all = StoredRegions(mapOf("ra-nord" to "2026-11-24", "ra-sud" to null,
                                      "bourgogne" to "2026-11-24"), gap = null)
        val updated = PreflightCheck.of(area, data(regions = all, index = newer))
            .checks.single { it.kind == DataKind.VECTOR_MAP }
        assertTrue(updated.ok)
        assertEquals("2026-11-24", updated.date)
        assertEquals(listOf("ra-nord.pmtiles"), updated.updates.map { it.name })

        // the glider elsewhere (at home in Brittany): its region too, the check the task's
        val home = FlightArea.of(task, GeoPosition(48.1, -1.7))!!
        val withHome = PreflightCheck.of(home, data(regions = all, index = index))
            .checks.single { it.kind == DataKind.VECTOR_MAP }
        assertTrue(withHome.ok)
        assertEquals(listOf("bretagne.pmtiles"), withHome.updates.map { it.name })

        // none on the phone: not ok, all the task's regions to download
        val none = PreflightCheck.of(area, data(regions = StoredRegions(emptyMap(), null),
                                                index = index))
            .checks.single { it.kind == DataKind.VECTOR_MAP }
        assertFalse(none.ok)
        assertEquals(3, none.updates.size)
        // the vector map not used: no check, no download
        assertTrue(PreflightCheck.of(area, data(index = index)).checks.none {
            it.kind == DataKind.VECTOR_MAP
        })
    }

    private fun terrain(name: String, vararg bbox: Double, main: Boolean = true,
                        countries: List<String> = listOf("fr"), date: String = "2026-12-02") =
        TerrainRegion(name, name, "https://maps.example.org/$name.xcm", size = 40_000_000,
                      sha256 = "ab12", date = date, bbox = bbox.toList(),
                      countries = countries, main = main)

    private val france = terrain("terrain-france", -7.0, 40.0, 11.0, 52.0)
    private val switzerland = terrain("terrain-switzerland", 5.0, 45.0, 11.0, 49.0,
                                      countries = listOf("ch"))
    private val buteoIndex = listOf(france, switzerland)

    private val noMap = DataStatus(MapStatus(emptyList(), false), status.airspace, status.waypoints)

    private fun terrainCheck(data: PreflightData, area: FlightArea? = this.area) =
        PreflightCheck.of(area, data).checks.first { it.kind == DataKind.TERRAIN }

    @Test
    fun buteosTerrainWhereThereIsNone() {
        val check = terrainCheck(data(DataCoverage(null), status = noMap)
                                     .copy(terrainIndex = buteoIndex))
        assertFalse(check.ok)
        // the smallest file holding the task and its margin: Switzerland starts at 5 E
        val file = check.updates.single()
        assertEquals("terrain-france.xcm", file.name)
        assertEquals(DataFile.MAP, file.use)
        assertEquals("maps", file.folder)
        assertEquals("https://maps.example.org/terrain-france.xcm", file.url)
        assertEquals("ab12", file.sha256)
        assertEquals("2026-12-02", file.date)
        assertTrue(file.supersedes.isEmpty())
        // by itself, on Wi-Fi, and on the page's button; nothing left to choose
        assertNull(check.suggestion)
        val all = PreflightCheck.of(area, data(DataCoverage(null), status = noMap)
                                        .copy(terrainIndex = buteoIndex))
        assertTrue(file in all.automatic)

        // a file on the phone's record but gone from the disk is no file
        val gone = DataStatus(MapStatus(listOf("/x/XCSoarData/maps/FRA_ALPS.xcm"), false),
                              status.airspace, status.waypoints)
        val missing = terrainCheck(data(DataCoverage(null), status = gone, fileDates = emptyMap())
                                       .copy(terrainIndex = buteoIndex))
        assertEquals(listOf("terrain-france.xcm"), missing.updates.map { it.name })
    }

    @Test
    fun withoutButeosIndexTheRepositorysMaps() {
        // not published yet, or no network: as before
        val unread = terrainCheck(data(DataCoverage(null), status = noMap))
        assertTrue(unread.updates.isEmpty())
        assertEquals("FRA_ALPS.xcm", unread.suggestion?.name)
        // an index with no file for the task: the same
        val none = terrainCheck(data(DataCoverage(null), status = noMap)
                                    .copy(terrainIndex = listOf(switzerland)))
        assertTrue(none.updates.isEmpty())
        assertEquals("FRA_ALPS.xcm", none.suggestion?.name)
    }

    @Test
    fun theFileThatCoversStays() {
        // XCSoar's map reaching the whole task: no switch, however small Buteo's would be
        val check = terrainCheck(data().copy(terrainIndex = buteoIndex))
        assertTrue(check.ok)
        assertTrue(check.updates.isEmpty())
        assertNull(check.suggestion)
    }

    @Test
    fun thePilotsFileIsOnlySuggestedReplaced() {
        // it may hold waypoints: Buteo's file is the pilot's choice, before the repository's
        val gap = DataCoverage(listOf(3.5, 43.5, 9.0, 46.5), GeoPosition(46.4, 4.92), 40, 120, 25)
        val check = terrainCheck(data(gap).copy(terrainIndex = buteoIndex))
        assertFalse(check.ok)
        assertTrue(check.updates.isEmpty())
        assertEquals("terrain-france.xcm", check.suggestion?.name)
        assertEquals(DataFile.MAP, check.suggestion?.use)
    }

    @Test
    fun buteosFileIsSwitchedAndTheOldOneGoes() {
        val own = DataStatus(MapStatus(listOf("/x/XCSoarData/maps/terrain-switzerland.xcm"), true),
                             status.airspace, status.waypoints)
        val dates = dates + ("terrain-switzerland.xcm" to "2026-12-02")
        // the task leaves Switzerland's file
        val gap = DataCoverage(listOf(5.0, 45.0, 11.0, 49.0), GeoPosition(44.6, 4.74), 40, 120, 25)
        val check = terrainCheck(data(gap, status = own, fileDates = dates)
                                     .copy(terrainIndex = buteoIndex))
        assertFalse(check.ok)
        val file = check.updates.single()
        assertEquals("terrain-france.xcm", file.name)
        assertEquals(listOf("terrain-switzerland.xcm"), file.supersedes)
        assertNull(check.suggestion)

        // a newer build of the file in use: the same name, nothing to delete
        val ownFrance = DataStatus(MapStatus(listOf("/x/XCSoarData/maps/terrain-france.xcm"), true),
                                   status.airspace, status.waypoints)
        val index = listOf(france.copy(date = "2027-01-10"), switzerland)
        val newer = terrainCheck(data(status = ownFrance,
                                      fileDates = dates + ("terrain-france.xcm" to "2026-12-02"))
                                     .copy(terrainIndex = index))
        assertTrue(newer.ok)
        val update = newer.updates.single()
        assertEquals("terrain-france.xcm", update.name)
        assertEquals("2027-01-10", update.date)
        assertTrue(update.supersedes.isEmpty())
        // the same day: up to date
        assertTrue(terrainCheck(data(status = ownFrance,
                                     fileDates = dates + ("terrain-france.xcm" to "2026-12-02"))
                                    .copy(terrainIndex = buteoIndex)).updates.isEmpty())
    }

    @Test
    fun aButeoFileThatFailsIsNotSwappedForAnother() {
        val own = DataStatus(MapStatus(listOf("/x/XCSoarData/maps/terrain-switzerland.xcm"), false),
                             status.airspace, status.waypoints)
        val dates = dates + ("terrain-switzerland.xcm" to "2026-12-02")
        // Italy holds the Alps too, and is the next smallest
        val italy = terrain("terrain-italy", 5.0, 40.0, 14.0, 48.0, countries = listOf("it"))
        val index = listOf(italy, switzerland, france)
        val alps = FlightArea.of(TaskOutline(emptyList(), emptyList()), GeoPosition(45.5, 6.5))!!
        assertTrue(switzerland.holds(GeoPosition(45.5, 6.5), alps.margin))

        // no terrain from a file the index says holds the flight (it did not load): the
        // file is at fault, not its place; nothing to download, nothing to delete, again
        val failed = terrainCheck(data(DataCoverage(null), status = own, fileDates = dates)
                                      .copy(terrainIndex = index), alps)
        assertFalse(failed.ok)
        assertTrue(failed.updates.isEmpty())
        // the core's gap, the same
        val gap = DataCoverage(listOf(5.0, 45.0, 11.0, 49.0), GeoPosition(45.0, 6.5), 40, 120, 25)
        val gapped = terrainCheck(data(gap, status = own, fileDates = dates)
                                      .copy(terrainIndex = index), alps)
        assertFalse(gapped.ok)
        assertTrue(gapped.updates.isEmpty())
        // without a position or a task, the same
        assertTrue(terrainCheck(data(DataCoverage(null), status = own, fileDates = dates)
                                    .copy(terrainIndex = index, regionHints = listOf("it")),
                                area = null).updates.isEmpty())

        // gone from the disk: it comes again, as it was, with nothing to delete
        val gone = terrainCheck(data(DataCoverage(null), status = own)
                                    .copy(terrainIndex = index), alps)
        assertEquals(listOf("terrain-switzerland.xcm"), gone.updates.map { it.name })
        assertTrue(gone.updates.single().supersedes.isEmpty())
    }

    @Test
    fun aFileMustHoldTheMarginAroundTheTask() {
        // holds the points of the task, not 10 km around Montélimar: the core would show a gap
        val tight = terrain("terrain-tight", 4.7, 44.5, 5.0, 46.7)
        assertTrue(tight.holds(montelimar.position, 0.0))
        assertFalse(tight.holds(montelimar.position, FlightArea.TASK_MARGIN))
        val check = terrainCheck(data(DataCoverage(null), status = noMap)
                                     .copy(terrainIndex = listOf(tight, france)))
        assertEquals("terrain-france.xcm", check.updates.single().name)
        // a degree of longitude is shorter in the north: the margin grows in degrees
        val box = terrain("terrain-box", 5.0, 60.0, 6.0, 61.0)
        assertTrue(box.holds(GeoPosition(60.5, 5.5), 20_000.0))
        assertFalse(box.holds(GeoPosition(60.5, 5.2), 20_000.0))
        assertTrue(box.holds(GeoPosition(60.5, 5.2), 10_000.0))
    }

    @Test
    fun withoutAPositionTheCountrysOwnTerrain() {
        val guyane = terrain("terrain-france-guyane", -56.0, 1.0, -50.0, 7.0, main = false,
                             countries = listOf("gf"))
        val index = buteoIndex + guyane
        fun files(hints: List<String>) = terrainCheck(
            data(DataCoverage(null), status = noMap).copy(terrainIndex = index, regionHints = hints),
            area = null).updates.map { it.name }
        assertEquals(listOf("terrain-france.xcm"), files(listOf("FR", "ch")))
        assertEquals(listOf("terrain-switzerland.xcm"), files(listOf("ch")))
        // none for a country without a file of its own, or without a hint: a position will say
        assertTrue(files(listOf("gf")).isEmpty())
        assertTrue(files(listOf("de")).isEmpty())
        assertTrue(files(emptyList()).isEmpty())
        // terrain already there: nothing
        assertTrue(terrainCheck(data(DataCoverage(null)).copy(terrainIndex = index,
                                                               regionHints = listOf("ch")),
                                area = null).updates.isEmpty())
    }

    @Test
    fun theTerrainIndex() {
        val files = TerrainRegion.parseIndex(
            """{"terrain":[{"name":"terrain-france","title":"France","url":"terrain-france.xcm",""" +
                """"size":78000000,"sha256":"ab","date":"2026-12-02","bbox":[-7,40,11,52],""" +
                """"resolution":6,"countries":["fr"],"main":true},""" +
                """{"name":"terrain-x","url":"x.xcm","date":"2026-12-02","bbox":[0,0,1,1]}]}""",
            "https://maps.example.org/fr/terrain.json")
        assertEquals("https://maps.example.org/fr/terrain-france.xcm", files[0].url)
        assertEquals("terrain-france.xcm", files[0].fileName)
        assertEquals(listOf(-7.0, 40.0, 11.0, 52.0), files[0].bbox)
        assertTrue(files[0].main)
        // an entry without the optional fields
        assertFalse(files[1].main)
        assertTrue(files[1].countries.isEmpty())
        assertEquals("terrain-x", files[1].title)
    }
}
