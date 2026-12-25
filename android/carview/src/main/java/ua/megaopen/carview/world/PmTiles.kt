package ua.megaopen.carview.world

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/** Keep only the index near the car in memory. All seeks and cache changes share one lock. */
class PmTiles(file: File) : Closeable {
    companion object {
        private const val DIR = 16 * 1024 * 1024
        private const val TILE = DIR / 2

        fun id(z: Int, x: Int, y: Int): Long {
            require(z in 0..31 && x >= 0 && y >= 0 && x < (1L shl z) && y < (1L shl z))
            var d = ((1L shl (2 * z)) - 1) / 3
            var a = x
            var b = y
            for (i in z - 1 downTo 0) {
                val rx = (a ushr i) and 1
                val ry = (b ushr i) and 1
                d += ((3 * rx) xor ry).toLong() shl (2 * i)
                if (ry == 0) {
                    val old = a
                    a = if (rx == 0) b else b.inv()
                    b = if (rx == 0) old else old.inv()
                }
            }
            return d
        }

        private fun checkFile(ok: Boolean) {
            if (!ok) throw IOException("Invalid PMTiles data")
        }
    }

    val minZoom: Int
    val maxZoom: Int
    val west: Double
    val south: Double
    val east: Double
    val north: Double

    private val input = RandomAccessFile(file, "r")
    private val internalCodec: Int
    private val tileCodec: Int
    private val meta: Section
    private val leaves: Section
    private val tiles: Section
    private val root: Directory
    private val cache = LinkedHashMap<Section, Directory>(16, 0.75f, true)

    private data class Section(val start: Long, val size: Long) {
        fun slice(offset: Long, length: Long): Section {
            checkFile(offset >= 0 && length >= 0 && offset <= size - length)
            return Section(start + offset, length)
        }
    }

    init {
        try {
            val archive = Section(0, input.length())
            checkFile(archive.size >= 127)
            val bytes = ByteArray(127)
            input.readFully(bytes)
            val h = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            checkFile(String(bytes, 0, 7, Charsets.US_ASCII) == "PMTiles" && h.get(7).toInt() == 3)
            fun section(i: Int) = archive.slice(h.getLong(i), h.getLong(i + 8))
            val index = section(8)
            meta = section(24)
            leaves = section(40)
            tiles = section(56)
            internalCodec = h.get(97).toInt()
            tileCodec = h.get(98).toInt()
            minZoom = h.get(100).toInt()
            maxZoom = h.get(101).toInt()
            checkFile(meta.size <= DIR && internalCodec in 1..2 && tileCodec in 1..2 && minZoom in 0..maxZoom && maxZoom <= 31)
            west = h.getInt(102) / 1e7
            south = h.getInt(106) / 1e7
            east = h.getInt(110) / 1e7
            north = h.getInt(114) / 1e7
            root = Directory(read(index, internalCodec, DIR))
        } catch (e: Exception) {
            input.close()
            throw IOException("Bad PMTiles archive", e)
        }
    }

    private fun read(section: Section, codec: Int, limit: Int): ByteArray {
        checkFile(section.size <= limit)
        val data = ByteArray(section.size.toInt())
        input.seek(section.start)
        input.readFully(data)
        if (codec == 1) return data
        GZIPInputStream(data.inputStream()).use { stream ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) return out.toByteArray()
                checkFile(out.size() + n <= limit)
                out.write(buffer, 0, n)
            }
        }
    }

    private inner class Directory(data: ByteArray) {
        val ids: LongArray
        val runs: LongArray
        val lengths: IntArray
        val offsets: LongArray

        init {
            var p = 0
            fun number(): Long {
                var value = 0L
                for (shift in 0..56 step 7) {
                    checkFile(p < data.size)
                    val b = data[p++].toInt()
                    value = value or ((b and 127).toLong() shl shift)
                    if (b >= 0) return value
                }
                throw IOException("Bad directory integer")
            }
            val count = number()
            checkFile(count <= (data.size - p) / 4)
            val n = count.toInt()
            var id = 0L
            ids = LongArray(n) {
                val delta = number()
                checkFile((it == 0 || delta > 0) && delta <= Long.MAX_VALUE - id)
                id += delta
                id
            }
            runs = LongArray(n) { number() }
            lengths = IntArray(n) {
                val length = number()
                checkFile(length in 1L..(if (runs[it] == 0L) DIR else TILE).toLong())
                length.toInt()
            }
            offsets = LongArray(n)
            for (i in ids.indices) {
                val code = number()
                checkFile(i > 0 || code > 0)
                val offset = if (code == 0L) offsets[i - 1] + lengths[i - 1] else code - 1
                val section = if (runs[i] == 0L) leaves else tiles
                checkFile(offset <= section.size - lengths[i])
                offsets[i] = offset
            }
            checkFile(p == data.size)
        }
    }

    @Synchronized fun metadata() = String(read(meta, internalCodec, DIR), Charsets.UTF_8)

    @Synchronized fun tile(z: Int, x: Int, y: Int): ByteArray? {
        if (z !in minZoom..maxZoom) return null
        val key = id(z, x, y)
        var dir = root
        repeat(4) {
            val found = dir.ids.binarySearch(key)
            val i = if (found >= 0) found else -found - 2
            if (i < 0) return null
            val offset = dir.offsets[i]
            val length = dir.lengths[i].toLong()
            if (dir.runs[i] != 0L) {
                if (key - dir.ids[i] >= dir.runs[i]) return null
                return read(tiles.slice(offset, length), tileCodec, TILE)
            }
            val leaf = leaves.slice(offset, length)
            dir = cache.getOrPut(leaf) { Directory(read(leaf, internalCodec, DIR)) }
            if (cache.size > 16) cache.remove(cache.keys.first())
        }
        throw IOException("Too many directory levels")
    }

    @Synchronized override fun close() = input.close()
}
