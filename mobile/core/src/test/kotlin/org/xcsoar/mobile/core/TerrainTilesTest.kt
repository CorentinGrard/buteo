// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipFile

/**
 * The terrain file joined on the phone is, byte for byte, the one
 * mobile/tools/terrain_tiles.py joins (test/data/terrain-tiles.xcm),
 * whose heights the core reads (test/src/TestTerrainFile.cpp).
 */
class TerrainTilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val fixture = File("../../test/data/terrain-tiles.xcm")
    private val day = "2026-12-02"
    private val block = TerrainBlock("block", "https://maps.example.org/block.pmtiles", date = day,
                                     x = 832, y = 192, width = 64, height = 64)
    private val here = GeoPosition(46.6, 6.5)

    private fun tile(x: Int, y: Int) = MapTile(TerrainGrid.ZOOM, 872 + x, 201 + y)
    private val corners = setOf(tile(0, 0), tile(5, 0), tile(0, 4), tile(5, 4))
    private val sea = tile(3, 4)
    private val all = (0 until 5).flatMap { y -> (0 until 6).map { x -> tile(x, y) } }.toSet()

    private fun gzip(bytes: ByteArray) =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    /** The fixture's tiles on the phone: the land's fetched, the sea's noted. */
    private fun store(tiles: Set<MapTile> = all - corners): File = runBlocking {
        val dir = folder.newFolder()
        val bytes = ByteArrayOutputStream()
        val places = ZipFile(fixture).use { zip ->
            (tiles - sea).map { t ->
                val part = gzip(zip.getInputStream(zip.getEntry("part/${t.x}-${t.y}")).readBytes())
                val place = MapPlan.Place(bytes.size().toLong(), part.size)
                bytes.write(part)
                t to place
            }
        }
        TileStore(dir, vector = false).fetch(
            MapPlan(listOf(MapPlan.Range(block.region, 0, bytes.size(), places)),
                    mapOf(day to listOf(sea).filter { it in tiles })),
            { _, _, _ -> bytes.toByteArray() })
        dir
    }

    private fun plan(wanted: Set<MapTile>) = TerrainPlan(null, wanted, here)

    @Test
    fun joinsWhatTheToolJoins() {
        val stored = OfflineMap.open(store())!!
        val file = TerrainFile.write(folder.newFolder(), plan(all), stored)
        ZipFile(file).use { ours ->
            ZipFile(fixture).use { tool ->
                for (name in listOf("terrain.j2w", "terrain.jp2"))
                    assertArrayEquals(name, tool.getInputStream(tool.getEntry(name)).readBytes(),
                                      ours.getInputStream(ours.getEntry(name)).readBytes())
            }
        }

        val contents = TerrainFile.read(file)!!
        assertEquals(day, contents.date)
        assertEquals(TerrainFile.Frame(872, 201, 6, 5), contents.frame)
        assertTrue((all - corners).all(contents::has))  // the sea, too
        assertTrue(corners.none(contents::has))
        assertFalse(contents.has(tile(6, 0)))
        // the tool's file, like XCSoar's, does not say
        assertNull(TerrainFile.read(fixture))
        assertTrue(TerrainFile.isOwn(file))

        // the same tiles: the same file; another tile: another name
        assertEquals(file, TerrainFile.write(file.parentFile!!, plan(all), stored))
        val fewer = OfflineMap.open(store(all - corners - tile(2, 2)))!!
        assertNotEquals(file.name, TerrainFile.write(file.parentFile!!, plan(all), fewer).name)
    }

    @Test
    fun whatIsButeos() {
        // a map of XCSoar's or the pilot's has more in it, whatever its name
        assertFalse(TerrainFile.isOwn(File("../../test/data/terrain-gradient.xcm").let {
            // the tool's fixture of one country: Buteo's
            assertTrue(TerrainFile.isOwn(it))
            fixture
        }))
        assertFalse(TerrainFile.isOwn(File("../../test/data/map-none.xcm")))
    }

    @Test
    fun whatToDo() = runBlocking {
        val wanted = setOf(tile(1, 1), tile(2, 2), sea)
        val noDirectory: suspend (MapRegion) -> File = { throw AssertionError("read ${it.name}") }
        suspend fun plan(stored: OfflineMap?, inUse: TerrainFile.Contents?,
                         blocks: List<TerrainBlock>? = listOf(block)) =
            TerrainPlan.of(wanted, here, stored, inUse, blocks, refresh = true, directory = noDirectory)

        // nothing stored, no network or no block there: nothing to do
        assertNull(plan(null, null, blocks = null))
        assertNull(plan(null, null, blocks = listOf(block.copy(x = 0))))

        // stored, not in a file: to join
        val stored = OfflineMap.open(store())!!
        val join = plan(stored, null)!!
        assertNull(join.tiles)
        assertEquals(0L, join.size)
        assertNotNull(plan(stored, null, blocks = null))

        // the file has them: done
        val contents = TerrainFile.read(TerrainFile.write(folder.newFolder(), join, stored))!!
        assertNull(plan(stored, contents))
        // of older data: joined again
        assertNotNull(plan(stored, TerrainFile.Contents(contents.frame, "2026-01-01", wanted)))
    }

    @Test
    fun theFrameTheCoreReads() {
        assertEquals(TerrainFile.Frame(873, 202, 4, 4), TerrainFile.frame(setOf(tile(1, 1)), here))
        // 4096 tiles at most, about the glider
        val wide = setOf(MapTile(11, 100, 500), MapTile(11, 1000, 510))
        val about = GeoPosition(90 - 505 * TerrainGrid.DEGREES, 150 * TerrainGrid.DEGREES - 180)
        val frame = TerrainFile.frame(wide, about)!!
        assertEquals(TerrainFile.Frame(100, 500, 372, 11), frame)
        val square = TerrainFile.frame(setOf(MapTile(11, 100, 100), MapTile(11, 300, 300)),
                                       GeoPosition(90 - 200.5 * TerrainGrid.DEGREES,
                                                   200.5 * TerrainGrid.DEGREES - 180))!!
        assertEquals(TerrainFile.Frame(168, 168, 64, 64), square)
    }

    @Test
    fun theTilesAround() {
        val tiles = TerrainGrid.around(here, 10_000.0)
        assertTrue(MapTile(11, 874, 203) in tiles)
        assertEquals(tiles.size, tiles.toSet().size)
        // 150 km in the Alps
        assertTrue(TerrainGrid.around(here, 150_000.0).size in 180..280)

        val held = TerrainFile.Contents(TerrainFile.Frame(872, 201, 6, 5), day, all - corners)
        assertNull(TerrainGrid.firstGap(listOf(listOf(here)), 10_000.0, held))
        assertEquals(GeoPosition(47.1, 6.1),
                     TerrainGrid.firstGap(listOf(listOf(here, GeoPosition(47.1, 6.1))), 1000.0, held)
                         ?.takeIf { it.latitude > 46.9 }?.let { GeoPosition(47.1, 6.1) })
    }

    @Test
    fun across180() {
        val half = TerrainGrid.COLUMNS / 2
        for (p in listOf(GeoPosition(-17.0, 179.95), GeoPosition(-17.0, -179.95))) {
            val tiles = TerrainGrid.around(p, 30_000.0)
            assertTrue(tiles.any { it.x == 0 } && tiles.any { it.x == TerrainGrid.COLUMNS - 1 })
            // no more than as much elsewhere, but for the half column
            assertTrue(tiles.size <= TerrainGrid.around(GeoPosition(-17.0, 10.0), 30_000.0).size + 5)
            assertTrue(tiles.size == tiles.toSet().size)
            // the side the glider is on, and not the whole world's width
            val frame = TerrainFile.frame(tiles.toSet(), p)!!
            assertTrue(frame.width < 8)
            assertEquals(p.longitude < 0, frame.x < half)
        }
        val leg = listOf(GeoPosition(-17.0, 179.5), GeoPosition(-17.0, -179.5))
        assertTrue(TerrainGrid.of(listOf(leg), 30_000.0).size < 60)
    }

    @Test
    fun theIndex() {
        val b = TerrainBlock.parseIndex(
            """{"blocks":[{"name":"terrain-tiles-13-3","url":"b.pmtiles","size":5,"sha256":"ab",""" +
                """"date":"2026-12-02","x":832,"y":192,"width":64,"height":64}]}""",
            "https://maps.example.org/x/terrain-tiles.json").single()
        assertEquals("https://maps.example.org/x/b.pmtiles", b.url)
        assertTrue(MapTile(11, 895, 255) in b)
        assertFalse(MapTile(11, 896, 255) in b)
    }
}
