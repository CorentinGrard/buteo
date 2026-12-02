// SPDX-License-Identifier: GPL-2.0-or-later
// Copyright The XCSoar Project

package org.xcsoar.mobile.core

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TreeMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sinh

/** One tile of the vector map. */
data class MapTile(val z: Int, val x: Int, val y: Int) {
    val id get() = PmTiles.tileId(z, x, y)
}

/**
 * The tiles of the vector map a flight needs: those within a margin of
 * its lines at [ZOOM], and the ones above them.  What is downloaded and
 * what is checked are both this.
 */
object FlightTiles {
    /** The regions' deepest zoom (mobile/tools/map_regions.py). */
    const val ZOOM = 11

    /** The [ZOOM] tiles within [margin] metres of [p]. */
    internal fun around(p: GeoPosition, margin: Double, zoom: Int = ZOOM): List<MapTile> {
        val size = 1 shl zoom
        val dLat = margin / METRES_PER_DEGREE
        val north = floor(OfflineMap.tileY(p.latitude + dLat, zoom)).toInt().coerceIn(0, size - 1)
        val south = floor(OfflineMap.tileY(p.latitude - dLat, zoom)).toInt().coerceIn(0, size - 1)
        // where the tiles are narrowest
        val k = cos(Math.toRadians((abs(p.latitude) + dLat).coerceAtMost(85.0)))
        val px = OfflineMap.tileX(p.longitude, zoom)
        val py = OfflineMap.tileY(p.latitude, zoom)
        val r = ceil(dLat / k / 360 * size).toInt().coerceAtMost(size / 2)
        val tiles = mutableListOf<MapTile>()
        for (y in north..south) {
            val lat = latitude(py.coerceIn(y.toDouble(), y + 1.0), zoom)
            for (x in floor(px).toInt() - r..floor(px).toInt() + r) {
                val lon = px.coerceIn(x.toDouble(), x + 1.0) / size * 360 - 180
                if (p.metresTo(GeoPosition(lat, lon)) <= margin)
                    tiles += MapTile(zoom, Math.floorMod(x, size), y)
            }
        }
        return tiles
    }

    /** Close enough that the circles around them leave no scallop. */
    internal fun step(margin: Double) = (margin / 4).coerceAtLeast(1000.0)

    fun of(lines: List<List<GeoPosition>>, margin: Double): Set<MapTile> {
        val tiles = LinkedHashSet<MapTile>()
        for (p in sampleLines(lines, step(margin)))
            for (t in around(p, margin)) {
                var tile = t
                // its parents, up to one already there
                while (tiles.add(tile) && tile.z > 0)
                    tile = MapTile(tile.z - 1, tile.x shr 1, tile.y shr 1)
            }
        return tiles
    }

    /** The first place along [lines] with a tile of [missing] around it. */
    fun firstGap(lines: List<List<GeoPosition>>, margin: Double,
                 missing: Set<MapTile>): GeoPosition? {
        if (missing.isEmpty()) return null
        val samples = sampleLines(lines, step(margin))
        // only a tile above is missing: the map has a hole from the start
        return samples.firstOrNull { p -> around(p, margin).any { it in missing } }
            ?: samples.firstOrNull()
    }

    /** West, south, east, north. */
    internal fun box(t: MapTile): DoubleArray {
        val size = (1 shl t.z).toDouble()
        return doubleArrayOf(t.x / size * 360 - 180, latitude(t.y + 1.0, t.z),
                             (t.x + 1) / size * 360 - 180, latitude(t.y.toDouble(), t.z))
    }

    private fun latitude(y: Double, zoom: Int) =
        Math.toDegrees(atan(sinh(PI * (1 - 2 * y / (1 shl zoom)))))
}

/** Tiles to fetch out of the region files on the server. */
class MapPlan internal constructor(
    internal val ranges: List<Range>,
    /** Tiles no region has (open sea), by the day of the data that says so. */
    internal val empty: Map<String, List<MapTile>>,
) {
    /** A part of a region's file, and the tiles in it (those of one place share it). */
    internal class Range(val region: MapRegion, val offset: Long, val length: Int,
                         val tiles: List<Pair<MapTile, Place>>)

    internal data class Place(val offset: Long, val length: Int)

    /** Bytes to download. */
    val size: Long = ranges.sumOf { it.length.toLong() }

    /** The day of the newest data. */
    val date: String? = (ranges.map { it.region.date } + empty.keys).maxOrNull()

    /** Everything to fetch is nothing: only to note what no region has. */
    val noDownload get() = ranges.isEmpty()

    companion object {
        /** For tests and previews. */
        val NOTHING = MapPlan(emptyList(), emptyMap())

        /** A request that also reads the tiles between two close ones is cheaper than two. */
        private const val MAX_GAP = 64 shl 10
        private const val MAX_RANGE = 2 shl 20
        /** A region's tiles reach a little beyond its outline. */
        private const val REGION_SLACK = 30_000.0

        /** The regions of [index] that may have tiles of a flight along [lines]. */
        fun regionsNear(index: List<MapRegion>, lines: List<List<GeoPosition>>,
                        margin: Double): List<MapRegion> {
            val samples = sampleLines(lines, (margin / 2).coerceAtLeast(1000.0))
            return index.filter { r -> samples.any { r.near(it, margin + REGION_SLACK) } }
        }

        /**
         * What to fetch for [wanted]: the tiles not in [stored], and to
         * [refresh] those older there than every one of [regions].
         *
         * @param regions the regions that may have them ([regionsNear])
         * @param directory a copy of a region file's beginning, with
         *   its directories ([PmTiles.prefixLength])
         * @return null when there is nothing to do
         */
        suspend fun of(wanted: Set<MapTile>, stored: OfflineMap?, regions: List<MapRegion>,
                       refresh: Boolean,
                       directory: suspend (MapRegion) -> File): MapPlan? {
            if (regions.isEmpty()) return null
            val oldest = regions.minOf { it.date }
            val newest = regions.maxOf { it.date }
            val todo = wanted.filter { t ->
                val holder = stored?.holder(t) ?: return@filter true
                // an undated file stays: its tiles would come again and again
                refresh && holder.date?.let { it < oldest } == true
            }
            if (todo.isEmpty()) return null

            val left = LinkedHashSet(todo)
            val ranges = mutableListOf<Range>()
            for (region in regions.sortedByDescending { it.date }) {
                if (left.isEmpty()) break
                val found = PmTiles.open(directory(region)).use { p ->
                    if (!p.tileGzip) throw IOException("${region.name}: tiles not gzip")
                    left.mapNotNull { t -> p.locate(t)?.let { t to it } }
                }
                left.removeAll(found.map { it.first }.toSet())
                ranges += ranges(region, found)
            }
            return MapPlan(ranges, if (left.isEmpty()) emptyMap() else mapOf(newest to left.toList()))
        }

        private fun ranges(region: MapRegion, tiles: List<Pair<MapTile, Place>>): List<Range> {
            val ranges = mutableListOf<Range>()
            val group = mutableListOf<Pair<MapTile, Place>>()
            var start = 0L
            var end = 0L
            fun flush() {
                if (group.isNotEmpty())
                    ranges += Range(region, start, (end - start).toInt(), group.toList())
                group.clear()
            }
            for (t in tiles.sortedBy { it.second.offset }) {
                val (offset, length) = t.second
                if (group.isEmpty() || offset - end > MAX_GAP ||
                    offset + length - start > MAX_RANGE) {
                    flush()
                    start = offset
                    end = offset
                }
                group += t
                end = maxOf(end, offset + length)
            }
            flush()
            return ranges
        }
    }
}

/**
 * The tiles fetched for flights, in the folder of the region files:
 * one PMTiles file for each day of the map's data, read by [OfflineMap]
 * like a region's.  Not safe from several threads (one download at a
 * time).
 *
 * @param vector the vector map's tiles; else the terrain's ([TerrainGrid]),
 *   in a folder of their own
 * @param flight in files of their own, small: each fetch writes its file
 *   again, and in flight that is often
 */
class TileStore(private val dir: File, private val maxBytes: Long = MAX_BYTES,
                private val vector: Boolean = true, private val flight: Boolean = false) {
    /**
     * Fetch [plan]'s tiles with [read] (exactly the bytes of a region's
     * file) and keep them.  When it fails, or is cancelled, the tiles
     * that came are kept.
     */
    suspend fun fetch(plan: MapPlan, read: suspend (MapRegion, Long, Int) -> ByteArray,
                      progress: (Float) -> Unit = {}) {
        dir.mkdirs()
        val spool = File(dir, if (flight) "flight.part" else "tiles.part")
        val fetched = HashMap<String, HashMap<MapTile, Source>>()
        try {
            RandomAccessFile(spool, "rw").use { out ->
                out.setLength(0)
                val source = { offset: Long, length: Int -> Source(spool, offset, length) }
                try {
                    var done = 0L
                    for (range in plan.ranges) {
                        val bytes = read(range.region, range.offset, range.length)
                        if (bytes.size != range.length)
                            throw IOException("${range.region.name}: ${bytes.size} bytes " +
                                              "for ${range.length}")
                        val kept = HashMap<MapPlan.Place, Source>()
                        val tiles = fetched.getOrPut(range.region.date) { HashMap() }
                        for ((tile, place) in range.tiles)
                            tiles[tile] = kept.getOrPut(place) {
                                val from = (place.offset - range.offset).toInt()
                                check(bytes, from, place.length, "${range.region.name} $tile")
                                val at = out.filePointer
                                out.write(bytes, from, place.length)
                                source(at, place.length)
                            }
                        done += range.length
                        progress(done.toFloat() / plan.size)
                    }
                    val nothing = out.filePointer
                    out.write(EMPTY)
                    for ((date, tiles) in plan.empty) {
                        val map = fetched.getOrPut(date) { HashMap() }
                        for (t in tiles) map[t] = source(nothing, EMPTY.size)
                    }
                } finally {
                    for ((date, tiles) in fetched) merge(date, tiles)
                }
            }
            // in flight the files of before it stay
            if (!flight) prune()
        } finally {
            spool.delete()
        }
    }

    /** A gzip tile whose checksum is right: the file on the server is what the plan read. */
    private fun check(bytes: ByteArray, offset: Int, length: Int, what: String) {
        try {
            GZIPInputStream(ByteArrayInputStream(bytes, offset, length)).use { input ->
                val buffer = ByteArray(16 shl 10)
                do {
                    val n = input.read(buffer)
                } while (n >= 0)
            }
        } catch (e: IOException) {
            throw IOException("$what: damaged", e)
        }
    }

    /** Where a tile's bytes are. */
    private data class Source(val file: File, val offset: Long, val length: Int)

    /** Write the file of [date] again with [tiles] in it. */
    private fun merge(date: String, tiles: Map<MapTile, Source>) {
        if (tiles.isEmpty()) return
        // where the map starts without a position; the tiles above are of no use for it
        val boxes = tiles.keys.filter { vector && it.z == FlightTiles.ZOOM }.map(FlightTiles::box)
            .toMutableList()
        val file = File(dir, "$PREFIX$date${if (flight) "-flight" else ""}.pmtiles")
        val all = TreeMap<Long, Source>()
        if (file.exists())
            try {
                PmTiles.open(file).use { old ->
                    old.forEachTile { id, offset, length -> all[id] = Source(file, offset, length) }
                    boxes += old.bounds
                }
            } catch (e: IOException) {
                all.clear()  // damaged: the new tiles alone
            }
        for ((tile, source) in tiles) all[tile.id] = source
        val bounds = if (boxes.isEmpty()) doubleArrayOf(-180.0, -85.0, 180.0, 85.0)
                     else DoubleArray(4) { i -> if (i < 2) boxes.minOf { it[i] } else boxes.maxOf { it[i] } }
        val partial = File(dir, "${file.name}.part")
        try {
            write(partial, date, all, bounds)
            if (!partial.renameTo(file)) throw IOException("cannot write $file")
        } finally {
            partial.delete()
        }
    }

    private class Entry(val id: Long, var run: Int, val offset: Long, val length: Int)

    private fun write(file: File, date: String, tiles: TreeMap<Long, Source>,
                      bounds: DoubleArray) {
        val places = LinkedHashMap<Source, Long>()
        var size = 0L
        val entries = mutableListOf<Entry>()
        for ((id, source) in tiles) {
            val offset = places.getOrPut(source) { size.also { size += source.length } }
            val last = entries.lastOrNull()
            if (last != null && last.offset == offset && last.id + last.run == id) last.run++
            else entries += Entry(id, 1, offset, source.length)
        }

        val leaves = mutableListOf<ByteArray>()
        val root = if (entries.size <= LEAF_ENTRIES) directory(entries) else {
            var at = 0L
            directory(entries.chunked(LEAF_ENTRIES).map { chunk ->
                val leaf = directory(chunk)
                leaves += leaf
                Entry(chunk[0].id, 0, at, leaf.size).also { at += leaf.size }
            })
        }
        // the key PmTiles.date reads
        val metadata = gzip("""{"name":"Buteo","$DATE_KEY":"${date}T00:00:00Z"}""".toByteArray())
        val leafSize = leaves.sumOf { it.size.toLong() }

        val header = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
        header.put("PMTiles".toByteArray(Charsets.US_ASCII)).put(3)
        val metadataOffset = HEADER.toLong() + root.size
        val leafOffset = metadataOffset + metadata.size
        for (v in longArrayOf(HEADER.toLong(), root.size.toLong(),
                              metadataOffset, metadata.size.toLong(), leafOffset, leafSize,
                              leafOffset + leafSize, size,
                              tiles.size.toLong(), entries.size.toLong(), places.size.toLong()))
            header.putLong(v)
        // clustered, gzip twice, vector tiles or unknown ones
        header.put(1).put(2).put(2).put(if (vector) 1 else 0)
        header.put(0).put(FlightTiles.ZOOM.toByte())
        for (b in bounds) header.putInt((b * 1e7).toInt())

        file.outputStream().buffered().use { out ->
            out.write(header.array())
            out.write(root)
            out.write(metadata)
            for (leaf in leaves) out.write(leaf)
            copy(places.keys, out)
        }
    }

    private fun copy(sources: Collection<Source>, out: OutputStream) {
        val open = HashMap<File, RandomAccessFile>()
        try {
            for (s in sources) {
                val input = open.getOrPut(s.file) { RandomAccessFile(s.file, "r") }
                val bytes = ByteArray(s.length)
                input.seek(s.offset)
                input.readFully(bytes)
                out.write(bytes)
            }
        } finally {
            open.values.forEach(Closeable::close)
        }
    }

    private fun directory(entries: List<Entry>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun varint(value: Long) {
            var v = value
            while (v >= 0x80) {
                out.write(((v and 0x7F) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }
        varint(entries.size.toLong())
        var id = 0L
        for (e in entries) {
            varint(e.id - id)
            id = e.id
        }
        for (e in entries) varint(e.run.toLong())
        for (e in entries) varint(e.length.toLong())
        entries.forEachIndexed { i, e ->
            val before = entries.getOrNull(i - 1)
            varint(if (before != null && before.offset + before.length == e.offset) 0
                   else e.offset + 1)
        }
        return gzip(out.toByteArray())
    }

    /** Forget the oldest data's tiles while there are too many; never the newest's. */
    private fun prune() {
        val files = dir.listFiles { f -> isStore(f.nameWithoutExtension) && f.extension == "pmtiles" }
            .orEmpty().sortedBy { it.name }
        var total = files.sumOf { it.length() }
        for (file in files.dropLast(1)) {
            if (total <= maxBytes) break
            total -= file.length()
            file.delete()
        }
    }

    companion object {
        private const val PREFIX = "fetched-"
        private const val DATE_KEY = "planetiler:osm:osmosisreplicationtime"
        private const val HEADER = 127
        private const val LEAF_ENTRIES = 2048
        /** The most all files may take, but for the newest data's. */
        const val MAX_BYTES = 1_000_000_000L

        private val EMPTY = gzip(ByteArray(0))

        /** Whether the file of this name (without ".pmtiles") is one of fetched tiles. */
        fun isStore(name: String) = name.startsWith(PREFIX)

        private fun gzip(bytes: ByteArray): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            GZIPOutputStream(out).use { it.write(bytes) }
            return out.toByteArray()
        }
    }
}
