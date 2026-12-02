// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

class OfflineMapTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun tileIdsAsTheSpecification() {
        assertEquals(0L, PmTiles.tileId(0, 0, 0))
        assertEquals(1L, PmTiles.tileId(1, 0, 0))
        assertEquals(2L, PmTiles.tileId(1, 0, 1))
        assertEquals(3L, PmTiles.tileId(1, 1, 1))
        assertEquals(4L, PmTiles.tileId(1, 1, 0))
        assertEquals(5L, PmTiles.tileId(2, 0, 0))
        assertEquals(19078479L, PmTiles.tileId(12, 3423, 1763))
        // checked against a Planetiler file: Rhone-Alpes at zoom 11
        assertEquals(4959632L, PmTiles.tileId(11, 1055, 730))
    }

    @Test
    fun readsTilesRunsAndLeaves() {
        for (gzip in listOf(false, true))
            for (leaves in listOf(false, true)) {
                val tiles = mapOf(
                    Tile(0, 0, 0) to "world".toByteArray(),
                    Tile(1, 0, 0) to "sea".toByteArray(),
                    Tile(1, 0, 1) to "sea".toByteArray(),  // a run of two
                    Tile(1, 1, 1) to "land".toByteArray(),
                    Tile(2, 3, 1) to "east".toByteArray(),
                )
                val file = pmtiles("t-$gzip-$leaves", tiles, gzip = gzip, leaves = leaves,
                                   metadata = """{"name":"Test","planetiler:osm:osmosisreplicationtime":"2026-11-24T21:21:44Z"}""")
                PmTiles.open(file).use { p ->
                    for ((t, data) in tiles)
                        assertArrayEquals("$gzip $leaves $t", data, p.tile(t.z, t.x, t.y))
                    assertNull(p.tile(1, 1, 0))
                    assertNull(p.tile(2, 0, 0))
                    assertNull(p.tile(3, 0, 0))  // beyond its zooms
                    assertTrue(p.has(2, 3, 1))
                    assertFalse(p.has(2, 3, 2))
                    assertEquals(0, p.minZoom)
                    assertEquals(2, p.maxZoom)
                    assertEquals("t-$gzip-$leaves", p.name)  // not the metadata's
                    assertEquals("2026-11-24", p.date)
                    assertEquals(4.5, p.bounds[0], 1e-7)
                    assertEquals(46.6, p.bounds[3], 1e-7)
                }
            }
    }

    /** As the overview is in the APK: other files before and after it. */
    @Test
    fun readsAFileWithinAnother() {
        val tiles = mapOf(Tile(0, 0, 0) to "world".toByteArray(), Tile(1, 0, 0) to "a".toByteArray(),
                          Tile(1, 1, 1) to "b".toByteArray(), Tile(2, 3, 1) to "c".toByteArray())
        val inner = pmtiles("inner", tiles, leaves = true)
        val apk = folder.newFile("app.apk")
        apk.writeBytes(ByteArray(1003) { 7 } + inner.readBytes() + ByteArray(50) { 9 })
        PmTiles.open(File("overview.pmtiles"), java.io.FileInputStream(apk).channel, 1003).use { p ->
            for ((t, data) in tiles) assertArrayEquals("$t", data, p.tile(t.z, t.x, t.y))
            assertNull(p.tile(1, 1, 0))
        }
    }

    @Test
    fun refusesWhatIsNotPmTiles() {
        val file = folder.newFile("other.pmtiles").apply { writeText("SQLite format 3") }
        assertTrue(runCatching { PmTiles.open(file) }.exceptionOrNull() is IOException)

        val dir = folder.newFolder("maps")
        file.copyTo(File(dir, "bad.pmtiles"))
        assertNull(OfflineMap.open(dir))
        pmtiles("good", mapOf(Tile(0, 0, 0) to byteArrayOf(1)), dir = dir)
        val errors = mutableListOf<String>()
        OfflineMap.open(dir) { f, _ -> errors += f.name }!!.use { map ->
            assertEquals(listOf("good"), map.regions.map { it.name })
        }
        assertEquals(listOf("bad.pmtiles"), errors)
        assertNull(OfflineMap.open(folder.newFolder("empty")))
        assertNull(OfflineMap.open(null))
    }

    @Test
    fun regionsTogether() {
        val dir = folder.newFolder("two")
        pmtiles("b-south", mapOf(Tile(1, 0, 1) to "south".toByteArray(),
                                 Tile(1, 1, 1) to "border".toByteArray()),
                dir = dir, maxZoom = 1, bounds = doubleArrayOf(4.0, 44.0, 7.0, 45.5),
                metadata = """{"planetiler:osm:osmosisreplicationtime":"2026-11-20T00:00:00Z"}""")
        pmtiles("a-north", mapOf(Tile(1, 0, 0) to "north".toByteArray(),
                                 Tile(1, 1, 1) to "border".toByteArray(),
                                 Tile(2, 0, 0) to "deeper".toByteArray()),
                dir = dir, maxZoom = 2, bounds = doubleArrayOf(3.5, 45.3, 7.3, 46.6),
                metadata = """{"planetiler:osm:osmosisreplicationtime":"2026-11-24T00:00:00Z"}""")
        OfflineMap.open(dir)!!.use { map ->
            assertEquals(listOf("a-north", "b-south"), map.regions.map { it.name })
            assertEquals("north", String(map.tile(1, 0, 0)!!))
            assertEquals("south", String(map.tile(1, 0, 1)!!))
            assertEquals("border", String(map.tile(1, 1, 1)!!))
            assertNull(map.tile(1, 1, 0))
            // as deep as both go
            assertEquals(1, map.maxZoom)
            assertArrayEquals(doubleArrayOf(3.5, 44.0, 7.3, 46.6), map.bounds, 1e-7)
            assertEquals("2026-11-20", map.date)
        }
    }

    /** Zoom 6, every tile of a block but one: x 28..42, y 18..28, without 35/23. */
    private fun holed(): OfflineMap {
        val tiles = mutableMapOf<Tile, ByteArray>()
        for (x in 28..42) for (y in 18..28)
            if (x != 35 || y != 23) tiles[Tile(6, x, y)] = byteArrayOf(x.toByte(), y.toByte())
        return OfflineMap(listOf(PmTiles.open(pmtiles("holed", tiles, minZoom = 6, maxZoom = 6))))
    }

    @Test
    fun findsTheFirstGapAlongTheTask() {
        holed().use { map ->
            // along row 23, west to east: the hole shows from tile 34 on (one tile around)
            val west = at(6, 31.5, 23.5)
            val east = at(6, 39.5, 23.5)
            val gap = map.firstGap(listOf(listOf(west, east)), margin = 0.0)
            assertNotNull(gap)
            assertEquals(34.0, OfflineMap.tileX(gap!!.longitude, 6), 0.26)
            // east to west: from 36
            val back = map.firstGap(listOf(listOf(east, west)), margin = 0.0)!!
            assertEquals(37.0, OfflineMap.tileX(back.longitude, 6), 0.26)
            // a row away from the hole: one tile around misses it
            assertNull(map.firstGap(listOf(listOf(at(6, 31.5, 21.5), at(6, 39.5, 21.5))),
                                    margin = 0.0))
            // ... but a margin wider than a tile there (about 400 km) reaches it
            val wide = map.firstGap(listOf(listOf(at(6, 31.5, 21.5), at(6, 39.5, 21.5))),
                                    margin = 600_000.0)!!
            assertEquals(33.0, OfflineMap.tileX(wide.longitude, 6), 0.26)
            // the edge of the block is a gap too
            assertNotNull(map.firstGap(listOf(listOf(at(6, 28.5, 21.5))), margin = 0.0))
            assertTrue(map.covers(at(6, 32.5, 21.5), margin = 0.0))
            assertFalse(map.covers(at(6, 34.5, 22.5), margin = 0.0))
        }
    }

    @Test
    fun coverageOfTheFlight() {
        holed().use { map ->
            val task = TaskOutline(
                listOf(MapPoint("Start", at(6, 31.5, 23.5)), MapPoint("Turn", at(6, 39.5, 23.5)),
                       MapPoint("Finish", at(6, 39.5, 21.5))),
                listOf(listOf(at(6, 31.5, 23.5), at(6, 39.5, 23.5)),
                       listOf(at(6, 39.5, 23.5), at(6, 39.5, 21.5))))
            val c = MapCoverage.of(map, task, glider = at(6, 32.5, 21.5))
            assertEquals(listOf("holed"), c.regions)
            // the hole is at x 35, nearer the start (31.5) than the turn (39.5)
            assertEquals("Start", c.gapNear)
            assertFalse(c.gliderOutside)
            assertFalse(c.complete)

            val north = TaskOutline(listOf(MapPoint("A", at(6, 32.5, 21.5))),
                                    listOf(listOf(at(6, 32.5, 21.5), at(6, 38.5, 21.5))))
            assertTrue(MapCoverage.of(map, north, null).complete)
            assertTrue(MapCoverage.of(map, null, at(6, 45.5, 21.5)).gliderOutside)
        }
        val none = MapCoverage.of(null, null, null)
        assertTrue(none.regions.isEmpty())
        assertFalse(none.complete)
    }

    @Test
    fun parsesTheTaskAsTheCoreWritesIt() {
        val geojson = """{"type":"FeatureCollection","features":[""" +
            """{"type":"Feature","geometry":{"type":"LineString","coordinates":[[4.1,44.2],[4.2,44.3],[4.1,44.2]]},"properties":{"layer":"zone","index":0,"active":false}},""" +
            """{"type":"Feature","geometry":{"type":"Point","coordinates":[4.15,44.25]},"properties":{"layer":"point","index":0,"active":false,"name":"Montélimar"}},""" +
            """{"type":"Feature","geometry":{"type":"Point","coordinates":[4.7,46.62]},"properties":{"layer":"point","index":1,"active":true,"name":"Sagy"}},""" +
            """{"type":"Feature","geometry":{"type":"LineString","coordinates":[[4.15,44.25],[4.7,46.62]]},"properties":{"layer":"leg","index":1,"active":true,"done":false}}""" +
            """]}"""
        val task = TaskOutline.parse(geojson)
        assertEquals(listOf("Montélimar", "Sagy"), task.points.map { it.name })
        assertEquals(GeoPosition(46.62, 4.7), task.points[1].position)
        assertEquals(2, task.lines.size)
        assertEquals(3, task.lines[0].size)
        assertEquals(GeoPosition(44.25, 4.15), task.lines[1][0])
        assertTrue(TaskOutline.parse("""{"type":"FeatureCollection","features":[]}""").points.isEmpty())
    }

    /** A region file as the server's index lists it. */
    private fun served(file: File, date: String, west: Double, east: Double) = MapRegion(
        file.nameWithoutExtension, url = file.path, size = file.length(), date = date,
        bbox = listOf(west, 44.0, east, 46.6))

    private suspend fun prefix(region: MapRegion): File {
        val all = File(region.url).readBytes()
        val length = PmTiles.prefixLength(all.copyOf(PmTiles.HEADER_LENGTH))
        return File(folder.root, "${region.name}-${region.date}.dir")
            .apply { writeBytes(all.copyOf(length)) }
    }

    private suspend fun slice(region: MapRegion, offset: Long, length: Int): ByteArray =
        File(region.url).readBytes().copyOfRange(offset.toInt(), offset.toInt() + length)

    @Test
    fun aFlightsTilesReachTheWholeMargin() {
        // 150 km at 60 degrees is over 15 tiles: more than firstGap's ring
        val here = GeoPosition(60.0, 10.0)
        val tiles = FlightTiles.around(here, 150_000.0).toSet()
        fun tileAt(p: GeoPosition) = MapTile(11, OfflineMap.tileX(p.longitude, 11).toInt(),
                                             OfflineMap.tileY(p.latitude, 11).toInt())
        for (d in listOf(0.0, 80_000.0, 148_000.0)) {
            val lat = d / METRES_PER_DEGREE
            val lon = lat / kotlin.math.cos(Math.toRadians(60.0))
            for (p in listOf(GeoPosition(60 + lat, 10.0), GeoPosition(60 - lat, 10.0),
                             GeoPosition(60.0, 10 + lon), GeoPosition(60.0, 10 - lon)))
                assertTrue("$d $p", tileAt(p) in tiles)
        }
        assertFalse(tileAt(GeoPosition(61.6, 10.0)) in tiles)
        // across the antimeridian
        val fiji = FlightTiles.around(GeoPosition(-17.0, 179.9), 50_000.0)
        assertTrue(fiji.any { it.x < 4 } && fiji.any { it.x > 2043 })
        // with every tile above
        val all = FlightTiles.of(listOf(listOf(here)), 50_000.0)
        for (t in all) if (t.z > 0) assertTrue(MapTile(t.z - 1, t.x / 2, t.y / 2) in all)
        assertTrue(MapTile(0, 0, 0) in all)
    }

    @Test
    fun fetchesAFlightsTiles() = kotlinx.coroutines.runBlocking {
        val lines = listOf(listOf(GeoPosition(45.2, 5.7), GeoPosition(45.2, 6.3)))
        val wanted = FlightTiles.of(lines, 20_000.0)
        val middle = OfflineMap.tileX(6.0, 11).toInt()
        fun data(t: MapTile) = "$t ".repeat(40).toByteArray()
        // two regions that share a column and the tiles above; one tile in neither
        val sea = wanted.last { it.z == 11 }
        val west = wanted.filter { it != sea && (it.z < 11 || it.x <= middle) }
        val east = wanted.filter { it != sea && (it.z < 11 || it.x >= middle) }
        fun region(name: String, tiles: List<MapTile>, leaves: Boolean, w: Double, e: Double): MapRegion {
            val file = pmtiles(name, tiles.associate { Tile(it.z, it.x, it.y) to data(it) },
                               leaves = leaves, maxZoom = 11, dir = folder.newFolder())
            return served(file, "2026-11-24", w, e)
        }
        val regions = listOf(region("west", west, true, 4.5, 6.0), region("east", east, false, 6.0, 7.3))
        assertEquals(regions, MapPlan.regionsNear(regions, lines, 20_000.0))

        val dir = folder.newFolder("phone")
        val plan = MapPlan.of(wanted, null, regions, true) { prefix(it) }!!
        // no more than the files, and the tiles of both only once
        assertTrue(plan.size <= regions.sumOf { it.size!! })
        // the network goes after the first range: what came is kept
        var requests = 0
        val failed = runCatching {
            TileStore(dir).fetch(plan, { r, o, l ->
                if (++requests > 1) throw IOException("gone")
                slice(r, o, l)
            })
        }
        assertTrue(failed.isFailure)
        OfflineMap.open(dir)!!.use { assertTrue(it.missing(wanted).size < wanted.size) }
        val rest = OfflineMap.open(dir)!!.use { MapPlan.of(wanted, it, regions, true) { r -> prefix(r) }!! }
        assertTrue(rest.size < plan.size)
        TileStore(dir).fetch(rest, { r, o, l -> slice(r, o, l) })

        assertEquals(listOf("fetched-2026-11-24.pmtiles"), dir.list()!!.toList())
        OfflineMap.open(dir)!!.use { map ->
            assertEquals(0, map.minZoom)
            assertEquals(11, map.maxZoom)
            assertEquals("2026-11-24", map.date)
            assertTrue(map.bounds[0] in 5.0..5.7 && map.bounds[2] in 6.3..7.0)
            for (t in wanted)
                if (t == sea) assertNull(map.tile(t.z, t.x, t.y))
                else assertArrayEquals("$t", data(t), map.tile(t.z, t.x, t.y))
            // the sea is no hole
            assertTrue(map.missing(wanted).isEmpty())
            assertNull(MapPlan.of(wanted, map, regions, true) { error("not read") })
        }

        // another flight joins, the first stays
        val other = FlightTiles.of(listOf(listOf(GeoPosition(44.5, 5.7))), 10_000.0)
        val south = listOf(region("south", other.toList(), false, 4.5, 7.3))
        val more = OfflineMap.open(dir)!!.use { MapPlan.of(other, it, south, true) { r -> prefix(r) }!! }
        TileStore(dir).fetch(more, { r, o, l -> slice(r, o, l) })
        OfflineMap.open(dir)!!.use { assertTrue(it.missing(wanted + other).isEmpty()) }

        // a month later: all of it again on Wi-Fi, nothing on mobile data
        val newer = regions.map { it.copy(date = "2026-12-24") }
        val gap = FlightTiles.firstGap(lines, 20_000.0, emptySet())
        assertNull(gap)
        val refresh = OfflineMap.open(dir)!!.use { map ->
            assertNull(MapPlan.of(wanted, map, newer, false) { error("not read") })
            MapPlan.of(wanted, map, newer, true) { r -> prefix(r) }!!
        }
        TileStore(dir, maxBytes = 1).fetch(refresh, { r, o, l -> slice(r, o, l) })
        // the older data's tiles went: too many
        assertEquals(listOf("fetched-2026-12-24.pmtiles"), dir.list()!!.toList())
        OfflineMap.open(dir)!!.use { map ->
            assertNull(MapPlan.of(wanted, map, newer, true) { error("not read") })
            assertNotNull(FlightTiles.firstGap(listOf(listOf(GeoPosition(44.5, 5.7))), 10_000.0,
                                               map.missing(other)))
        }
    }

    @Test
    fun aFlightsHolesLeaveTheFilesOfBefore() = kotlinx.coroutines.runBlocking {
        val dir = folder.newFolder("holes")
        val before = FlightTiles.of(listOf(listOf(GeoPosition(45.2, 5.7))), 10_000.0)
        val ahead = FlightTiles.of(listOf(listOf(GeoPosition(45.2, 6.8))), 10_000.0)
        val region = served(pmtiles("r", (before + ahead).associate {
                                        Tile(it.z, it.x, it.y) to "$it".toByteArray()
                                    }, maxZoom = 11, dir = folder.newFolder()), "2026-11-24", 4.5, 7.3)
        val plan = MapPlan.of(before, null, listOf(region), true) { prefix(it) }!!
        TileStore(dir).fetch(plan, { r, o, l -> slice(r, o, l) })
        val file = dir.listFiles()!!.single()
        val bytes = file.readBytes()

        val holes = OfflineMap.open(dir)!!.use {
            MapPlan.of(ahead, it, listOf(region), false) { r -> prefix(r) }!!
        }
        TileStore(dir, maxBytes = 1, flight = true).fetch(holes, { r, o, l -> slice(r, o, l) })
        assertEquals(2, dir.list()!!.size)
        assertArrayEquals(bytes, file.readBytes())
        OfflineMap.open(dir)!!.use { assertTrue(it.missing(before + ahead).isEmpty()) }
    }

    @Test
    fun aDamagedTileIsNotKept() = kotlinx.coroutines.runBlocking {
        val wanted = FlightTiles.of(listOf(listOf(GeoPosition(45.2, 5.7))), 10_000.0)
        val region = served(pmtiles("r", wanted.associate { Tile(it.z, it.x, it.y) to "$it".toByteArray() },
                                    maxZoom = 11, dir = folder.newFolder()), "2026-11-24", 4.5, 7.3)
        val plan = MapPlan.of(wanted, null, listOf(region), true) { prefix(it) }!!
        val dir = folder.newFolder("damaged")
        // the file on the server changed under the plan
        assertTrue(runCatching {
            TileStore(dir).fetch(plan, { _, _, l -> ByteArray(l) { 7 } })
        }.exceptionOrNull() is IOException)
        assertTrue(dir.list()!!.isEmpty())
        // and an answer too short
        assertTrue(runCatching {
            TileStore(dir).fetch(plan, { _, _, l -> ByteArray(l - 1) })
        }.exceptionOrNull() is IOException)
    }

    private data class Tile(val z: Int, val x: Int, val y: Int) {
        val id get() = PmTiles.tileId(z, x, y)
    }

    /** The position at tile coordinates [x], [y] of zoom [z]. */
    private fun at(z: Int, x: Double, y: Double): GeoPosition {
        val n = (1 shl z).toDouble()
        return GeoPosition(Math.toDegrees(atan(sinh(PI * (1 - 2 * y / n)))), x / n * 360 - 180)
    }

    /**
     * A PMTiles file as the specification lays it out: identical
     * neighbours as one run, offsets of 0 for data right after the
     * entry before; with [leaves], two entries per leaf directory.
     */
    private fun pmtiles(
        name: String, tiles: Map<Tile, ByteArray>, gzip: Boolean = true, leaves: Boolean = false,
        minZoom: Int = 0, maxZoom: Int = tiles.keys.maxOf { it.z },
        bounds: DoubleArray = doubleArrayOf(4.5, 44.0, 7.3, 46.6),
        metadata: String = "{}", dir: File = folder.root,
    ): File {
        class Entry(val id: Long, var run: Int, val offset: Long, val length: Int)
        val data = ByteArrayOutputStream()
        val entries = mutableListOf<Entry>()
        var last: ByteArray? = null
        for ((tile, bytes) in tiles.entries.sortedBy { it.key.id }) {
            val previous = entries.lastOrNull()
            if (previous != null && last.contentEquals(bytes) && previous.id + previous.run == tile.id) {
                previous.run++
                continue
            }
            val stored = if (gzip) gzip(bytes) else bytes
            entries += Entry(tile.id, 1, data.size().toLong(), stored.size)
            data.write(stored)
            last = bytes
        }
        fun directory(list: List<Entry>): ByteArray {
            val out = ByteArrayOutputStream()
            fun varint(value: Long) {
                var v = value
                while (v >= 0x80) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
                out.write(v.toInt())
            }
            varint(list.size.toLong())
            var id = 0L
            for (e in list) { varint(e.id - id); id = e.id }
            for (e in list) varint(e.run.toLong())
            for (e in list) varint(e.length.toLong())
            list.forEachIndexed { i, e ->
                val before = list.getOrNull(i - 1)
                varint(if (before != null && before.offset + before.length == e.offset) 0 else e.offset + 1)
            }
            val bytes = out.toByteArray()
            return if (gzip) gzip(bytes) else bytes
        }
        val leafBytes = ByteArrayOutputStream()
        val root = if (!leaves) directory(entries) else directory(entries.chunked(2).map { chunk ->
            val leaf = directory(chunk)
            Entry(chunk[0].id, 0, leafBytes.size().toLong(), leaf.size).also { leafBytes.write(leaf) }
        })
        val meta = metadata.toByteArray().let { if (gzip) gzip(it) else it }

        val header = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
        header.put("PMTiles".toByteArray()).put(3)
        val rootOffset = 127L
        val metaOffset = rootOffset + root.size
        val leafOffset = metaOffset + meta.size
        val dataOffset = leafOffset + leafBytes.size()
        for (v in listOf(rootOffset, root.size.toLong(), metaOffset, meta.size.toLong(),
                         leafOffset, leafBytes.size().toLong(), dataOffset, data.size().toLong(),
                         tiles.size.toLong(), entries.size.toLong(), entries.size.toLong()))
            header.putLong(v)
        val compression: Byte = if (gzip) 2 else 1
        header.put(1).put(compression).put(compression).put(1)
        header.put(minZoom.toByte()).put(maxZoom.toByte())
        for (b in bounds) header.putInt(Math.round(b * 1e7).toInt())
        val file = File(dir, "$name.pmtiles")
        file.outputStream().use {
            it.write(header.array())
            it.write(root)
            it.write(meta)
            leafBytes.writeTo(it)
            data.writeTo(it)
        }
        return file
    }

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }
}
