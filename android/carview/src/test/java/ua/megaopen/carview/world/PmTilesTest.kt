package ua.megaopen.carview.world

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPOutputStream
import org.junit.Assert.*
import org.junit.Test

class PmTilesTest {
    @Test fun hilbert() {
        assertEquals(0L, PmTiles.id(0, 0, 0))
        assertEquals(1L, PmTiles.id(1, 0, 0))
        assertEquals(2L, PmTiles.id(1, 0, 1))
        assertEquals(3L, PmTiles.id(1, 1, 1))
        assertEquals(4L, PmTiles.id(1, 1, 0))
        assertEquals(5L, PmTiles.id(2, 0, 0))
        assertEquals(20L, PmTiles.id(2, 3, 0))
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    /** All directory numbers here fit in a single varint byte. */
    private fun archive(): ByteArray {
        val a = gzip("a".toByteArray())
        val b = gzip("b".toByteArray())
        val leaf = gzip(byteArrayOf(2, 1, 3, 2, 1, a.size.toByte(), b.size.toByte(), 1, 0))
        val root = gzip(byteArrayOf(1, 1, 0, leaf.size.toByte(), 1))
        val meta = gzip("{}".toByteArray())
        val data = a + b
        val h = ByteBuffer.allocate(127).order(ByteOrder.LITTLE_ENDIAN)
        h.put("PMTiles".toByteArray()).put(3)
        var at = 127L
        for (part in listOf(root, meta, leaf, data)) {
            h.putLong(at).putLong(part.size.toLong())
            at += part.size
        }
        h.putLong(3).putLong(2).putLong(2)
        h.put(byteArrayOf(1, 2, 2, 1, 0, 1))
        h.putInt(-12500000).putInt(-20000000).putInt(30000000).putInt(40000000)
        return h.array() + root + meta + leaf + data
    }

    @Test fun readAndTruncate() {
        val bytes = archive()
        val file = File.createTempFile("test", ".pmtiles")
        try {
            file.writeBytes(bytes)
            PmTiles(file).use {
                assertEquals(-1.25, it.west, 0.0)
                assertEquals(4.0, it.north, 0.0)
                assertEquals("{}", it.metadata())
                assertNull(it.tile(0, 0, 0))
                assertArrayEquals(byteArrayOf(97), it.tile(1, 0, 0))
                assertArrayEquals(byteArrayOf(97), it.tile(1, 0, 1))
                assertNull(it.tile(1, 1, 1))
                assertArrayEquals(byteArrayOf(98), it.tile(1, 1, 0))
            }
            for (size in listOf(0, 126, 128, bytes.size - 1)) {
                file.writeBytes(bytes.copyOf(size))
                assertThrows(IOException::class.java) { PmTiles(file).close() }
            }
        } finally {
            file.delete()
        }
    }
}
