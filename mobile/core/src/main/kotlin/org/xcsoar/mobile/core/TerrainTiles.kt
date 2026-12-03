// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.nio.ByteBuffer
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor

/**
 * The world's grid of terrain tiles (D44, mobile/tools/terrain_tiles.py):
 * 256 samples of 3 arc seconds a side, counted from 180 W, 90 N.  They
 * are kept as [MapTile]s of zoom [ZOOM], whose numbers hold the grid's,
 * though they are not map tiles.
 */
object TerrainGrid {
    const val ZOOM = 11
    const val SAMPLES = 256
    const val PER_DEGREE = 1200
    const val DEGREES = SAMPLES.toDouble() / PER_DEGREE
    /** The last one reaches beyond 180 E, where it is 0 m and no longitude is. */
    internal const val COLUMNS = 1688
    private const val ROWS = 843

    /** The tiles within [margin] metres of [p], on both sides of 180 E. */
    fun around(p: GeoPosition, margin: Double): List<MapTile> =
        // 360 degrees are no whole number of tiles: the numbers do not go round
        listOf(0.0, 360.0, -360.0)
            .flatMap { aroundHere(GeoPosition(p.latitude, p.longitude + it), margin) }.distinct()

    private fun aroundHere(p: GeoPosition, margin: Double): List<MapTile> {
        val dLat = margin / METRES_PER_DEGREE
        // where the tiles are narrowest
        val dLon = dLat / cos(Math.toRadians((abs(p.latitude) + dLat).coerceAtMost(85.0)))
        val px = (p.longitude + 180) / DEGREES
        val py = (90 - p.latitude) / DEGREES
        val tiles = mutableListOf<MapTile>()
        for (y in floor(py - dLat / DEGREES).toInt()..floor(py + dLat / DEGREES).toInt()) {
            if (y !in 0 until ROWS) continue
            for (x in floor(px - dLon / DEGREES).toInt()..floor(px + dLon / DEGREES).toInt()) {
                if (x !in 0 until COLUMNS) continue
                val near = GeoPosition(90 - py.coerceIn(y.toDouble(), y + 1.0) * DEGREES,
                                       px.coerceIn(x.toDouble(), x + 1.0) * DEGREES - 180)
                if (p.metresTo(near) <= margin) tiles += MapTile(ZOOM, x, y)
            }
        }
        return tiles
    }

    fun of(lines: List<List<GeoPosition>>, margin: Double): Set<MapTile> =
        sampleLines(lines, FlightTiles.step(margin)).flatMapTo(LinkedHashSet()) { around(it, margin) }

    /** The first place along [lines] that [file] lacks terrain around. */
    fun firstGap(lines: List<List<GeoPosition>>, margin: Double,
                 file: TerrainFile.Contents): GeoPosition? =
        sampleLines(lines, FlightTiles.step(margin)).firstOrNull { p ->
            around(p, margin).any { !file.has(it) }
        }
}

/**
 * A block of terrain tiles on Buteo's map server: a PMTiles file listed
 * in the index terrain-tiles.json.  A tile of the block that is not in
 * the file is the sea; outside the blocks nothing is known.
 */
@Serializable
data class TerrainBlock(
    val name: String,
    /** Absolute once the index is parsed. */
    val url: String,
    val size: Long? = null,
    val sha256: String? = null,
    val date: String,
    /** Its first tile in the grid, and its tiles each way. */
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
) {
    operator fun contains(t: MapTile) =
        t.x in x until x + width && t.y in y until y + height

    /** As [MapPlan] takes the files tiles come from. */
    val region get() = MapRegion(name, url = url, size = size, sha256 = sha256, date = date,
                                 bbox = emptyList())

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        @Serializable
        private data class Index(val blocks: List<TerrainBlock>)

        fun parseIndex(text: String, base: String): List<TerrainBlock> =
            json.decodeFromString(Index.serializer(), text).blocks.map {
                it.copy(url = URI(base).resolve(it.url).toString())
            }
    }
}

/** The terrain to fetch for a flight, and the tiles of the file to make of it. */
class TerrainPlan(
    /** Null when the tiles are on the phone and only the file is to make. */
    val tiles: MapPlan?,
    internal val wanted: Set<MapTile>,
    /** Where the file is about, when it cannot hold all of [wanted]. */
    internal val focus: GeoPosition,
) {
    val size get() = tiles?.size ?: 0

    companion object {
        /** For tests and previews. */
        val NOTHING = TerrainPlan(MapPlan.NOTHING, emptySet(), GeoPosition(0.0, 0.0))

        /**
         * @param stored the tiles on the phone
         * @param inUse Buteo's terrain file the core reads, null without
         * @param blocks null when the index could not be read
         * @return null when there is nothing to do
         */
        suspend fun of(wanted: Set<MapTile>, focus: GeoPosition, stored: OfflineMap?,
                       inUse: TerrainFile.Contents?, blocks: List<TerrainBlock>?,
                       refresh: Boolean, directory: suspend (MapRegion) -> File): TerrainPlan? {
            val near = blocks.orEmpty().filter { b -> wanted.any { it in b } }
            // elsewhere the server knows nothing: not the sea
            val known = wanted.filterTo(LinkedHashSet()) { t -> near.any { t in it } }
            val fetch = MapPlan.of(known, stored, near.map { it.region }, refresh, directory)
            if (fetch != null) return TerrainPlan(fetch, wanted, focus)
            if (stored == null) return null
            // the file, should tiles on the phone be missing from it
            val here = TerrainFile.frame(wanted, focus) ?: return null
            val lacks = wanted.any { it in here && stored.holder(it) != null && inUse?.has(it) != true }
            val newer = inUse != null &&
                (TerrainFile.newest(stored, here) ?: "") > inUse.date
            return if (lacks || newer) TerrainPlan(null, wanted, focus) else null
        }
    }
}

/**
 * Buteo's terrain file: an .xcm the core reads, joined from tiles on the
 * phone.  The tiles are the tile parts of a JPEG2000 stream, each with
 * its number changed; a part is there for every tile of the frame, as
 * the core reads one left out as 0 m or worse.  `join` of
 * mobile/tools/terrain_tiles.py writes the same bytes.
 */
object TerrainFile {
    private const val PREFIX = "terrain-"
    /** The core's most tiles (RasterTileCache::MAX_RTC_TILES). */
    private const val MAX_TILES = 4096
    /** The core does not cache a smaller terrain. */
    private const val MIN_SIDE = 4
    /** The zip's entry of what the file holds. */
    private const val CONTENTS = "buteo-tiles"
    private val ENTRIES = setOf("terrain.jp2", "terrain.j2w", CONTENTS)

    // as the server's encoder has them
    private val COD = hex("ff52000c00000001000504040001")
    private val QCD = hex("ff5c00134080888890888890888890888890888890")
    /** All samples 32768: "no terrain" for the core. */
    internal val VOID = hex("ff90000a0000000000140001ff93808080808080")
    /** All samples 0 m. */
    internal val SEA = hex("ff90000a00000000001c0001ff93dff89028115054a3718080808080")
    private const val HEAD = 12

    /** Whether the file of this name is one [write] made. */
    fun isTiles(name: String) = name.startsWith("${PREFIX}tiles-")

    /**
     * Whether [file] is one of Buteo's: made here, or a country's (D41).
     * XCSoar's maps, and the pilot's, hold more than the terrain.
     */
    fun isOwn(file: File): Boolean = file.name.startsWith(PREFIX) && file.extension == "xcm" && try {
        ZipFile(file).use { zip ->
            zip.entries().asSequence().all { it.name in ENTRIES }
        }
    } catch (_: IOException) {
        false
    }

    /** A rectangle of tiles. */
    data class Frame(val x: Int, val y: Int, val width: Int, val height: Int) {
        operator fun contains(t: MapTile) =
            t.x in x until x + width && t.y in y until y + height

        internal val tiles get() = sequence {
            for (ty in y until y + height)
                for (tx in x until x + width)
                    yield(MapTile(TerrainGrid.ZOOM, tx, ty))
        }
    }

    /** What a file holds. */
    class Contents(val frame: Frame, val date: String, private val held: Set<MapTile>) {
        fun has(t: MapTile) = t in held
    }

    /**
     * The frame of [wanted]; about [focus] when it is too large for the core.
     * Across 180 E, [focus]' side: the tiles of the two do not join (the
     * grid's columns are no whole number), nor does the core read across.
     */
    fun frame(wanted: Set<MapTile>, focus: GeoPosition): Frame? {
        if (wanted.isEmpty()) return null
        val fx = floor((onGlobe(focus.longitude) + 180) / TerrainGrid.DEGREES).toInt()
        val half = TerrainGrid.COLUMNS / 2
        // a part in each of the grid's outer quarters
        val across = wanted.minOf { it.x } < half / 2 && wanted.maxOf { it.x } >= half + half / 2
        val side = if (across) wanted.filter { (it.x < half) == (fx < half) } else wanted
        if (side.isEmpty()) return null
        var left = side.minOf { it.x }
        var top = side.minOf { it.y }
        var width = side.maxOf { it.x } - left + 1
        var height = side.maxOf { it.y } - top + 1
        if (width * height > MAX_TILES) {
            // the shorter side as it is, if that leaves the other a square's
            val square = floor(Math.sqrt(MAX_TILES.toDouble())).toInt()
            val w = if (height < square) MAX_TILES / height else minOf(width, square)
            val h = minOf(height, MAX_TILES / w)
            val fy = floor((90 - focus.latitude) / TerrainGrid.DEGREES).toInt()
            left = (fx - w / 2).coerceIn(left, left + maxOf(0, width - w))
            top = (fy - h / 2).coerceIn(top, top + maxOf(0, height - h))
            width = minOf(width, w)
            height = h
        }
        return Frame(left, top, maxOf(width, MIN_SIDE), maxOf(height, MIN_SIDE))
    }

    /** The day of the newest data in [frame]. */
    internal fun newest(stored: OfflineMap, frame: Frame): String? =
        frame.tiles.mapNotNull { stored.holder(it)?.date }.maxOrNull()

    private fun part(stored: OfflineMap, t: MapTile): ByteArray {
        if (stored.holder(t) == null) return VOID
        // kept as empty: in a block, not in its file
        val part = stored.tile(t.z, t.x, t.y) ?: return SEA
        if (part.size <= HEAD || part[0] != 0xff.toByte() || part[1] != 0x90.toByte() ||
            ByteBuffer.wrap(part).getInt(6) != part.size)
            throw IOException("terrain tile ${t.x}/${t.y}: not a tile part")
        return part
    }

    /** The JP2 file of [frame], written to [out]: [part] gives each tile's part. */
    internal fun join(frame: Frame, out: OutputStream, lengths: (MapTile) -> Int,
                      part: (MapTile) -> ByteArray) {
        val w = frame.width * TerrainGrid.SAMPLES
        val h = frame.height * TerrainGrid.SAMPLES
        val siz = ByteBuffer.allocate(43).putShort(0xff51.toShort()).putShort(41).putShort(0)
            .putInt(w).putInt(h).putInt(0).putInt(0)
            .putInt(TerrainGrid.SAMPLES).putInt(TerrainGrid.SAMPLES).putInt(0).putInt(0)
            .putShort(1).put(15).put(1).put(1).array()
        val parts = frame.tiles.sumOf { lengths(it).toLong() }
        val code = 2L + siz.size + COD.size + QCD.size + parts + 2
        val header = ByteBuffer.allocate(37)
            .putInt(22).put("ihdr".toByteArray()).putInt(h).putInt(w).putShort(1)
            .put(15).put(7).put(0).put(0)
            .putInt(15).put("colr".toByteArray()).put(1).put(0).put(0).putInt(17).array()
        out.write(hex("0000000c6a5020200d0a870a"))
        out.write(ByteBuffer.allocate(20).putInt(20).put("ftypjp2 ".toByteArray()).putInt(0)
                      .put("jp2 ".toByteArray()).array())
        out.write(ByteBuffer.allocate(8).putInt(8 + header.size).put("jp2h".toByteArray()).array())
        out.write(header)
        if (code + 8 > Int.MAX_VALUE) throw IOException("terrain of $code bytes")
        out.write(ByteBuffer.allocate(8).putInt((code + 8).toInt()).put("jp2c".toByteArray()).array())
        out.write(hex("ff4f"))
        out.write(siz)
        out.write(COD)
        out.write(QCD)
        frame.tiles.forEachIndexed { i, t ->
            val bytes = part(t).copyOf()
            ByteBuffer.wrap(bytes).putShort(4, i.toShort())
            out.write(bytes)
        }
        out.write(hex("ffd9"))
    }

    /** XCSoar's world file: the size of a sample, the north-west corner. */
    internal fun worldFile(frame: Frame): String {
        val scale = String.format(Locale.ROOT, "%.12f", 1.0 / TerrainGrid.PER_DEGREE)
        val west = frame.x * TerrainGrid.DEGREES - 180
        val north = 90 - frame.y * TerrainGrid.DEGREES
        return String.format(Locale.ROOT, "%s\n0\n0\n-%s\n%.12f\n%.12f\n", scale, scale, west, north)
    }

    /**
     * Make the file of [plan] in [dir] from the tiles in [stored], all
     * of its frame.  A new name each time what is in it changes: the
     * core reads the file in use in flight, and caches by name.
     */
    fun write(dir: File, plan: TerrainPlan, stored: OfflineMap): File {
        val frame = frame(plan.wanted, plan.focus) ?: throw IOException("no terrain tiles")
        val held = frame.tiles.filter { stored.holder(it) != null }.toSet()
        if (held.isEmpty()) throw IOException("no terrain tiles on the phone")
        val date = newest(stored, frame).orEmpty()
        val contents = "${frame.x} ${frame.y} ${frame.width} ${frame.height} $date\n" +
            frame.tiles.joinToString("") { if (it in held) "1" else "0" } + "\n"
        val name = CRC32().apply { update(contents.toByteArray()) }.value
        val file = File(dir, String.format(Locale.ROOT, "%stiles-%08x.xcm", PREFIX, name))
        if (file.exists()) return file
        dir.mkdirs()

        val lengths = HashMap<MapTile, Int>()
        fun length(t: MapTile) = lengths.getOrPut(t) { part(stored, t).size }
        // stored, not deflated (the core reads it by offsets): its CRC comes first
        val crc = CRC32()
        var size = 0L
        join(frame, object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()))
            override fun write(b: ByteArray, off: Int, len: Int) {
                crc.update(b, off, len)
                size += len
            }
        }, ::length) { part(stored, it) }

        val partial = File(dir, "${file.name}.part")
        try {
            ZipOutputStream(partial.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("terrain.jp2").apply {
                    method = ZipEntry.STORED
                    this.size = size
                    compressedSize = size
                    this.crc = crc.value
                })
                join(frame, zip, ::length) { part(stored, it) }
                zip.closeEntry()
                for ((entry, text) in listOf("terrain.j2w" to worldFile(frame), CONTENTS to contents)) {
                    zip.putNextEntry(ZipEntry(entry))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
            if (!partial.renameTo(file)) throw IOException("cannot write $file")
        } finally {
            partial.delete()
        }
        return file
    }

    /** What [file] holds; null when it is not a file [write] made. */
    fun read(file: File): Contents? = try {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry(CONTENTS) ?: return null
            val (head, bits) = zip.getInputStream(entry).use { String(it.readBytes()) }.split('\n')
            val words = head.split(' ')
            val (x, y, width, height) = words.take(4).map { it.toInt() }
            val frame = Frame(x, y, width, height)
            Contents(frame, words[4], frame.tiles.filterIndexed { i, _ -> bits[i] == '1' }.toSet())
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
