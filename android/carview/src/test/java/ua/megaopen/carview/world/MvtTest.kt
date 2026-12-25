package ua.megaopen.carview.world

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

/** Small protobuf fields shared by the decoder and clipping tests. */
internal fun ints(vararg values: Int): ByteArray {
    val out = ByteArrayOutputStream()
    for (value in values) {
        var v = value
        while (v ushr 7 != 0) {
            out.write((v and 127) or 128)
            v = v ushr 7
        }
        out.write(v)
    }
    return out.toByteArray()
}

internal fun field(tag: Int, bytes: ByteArray) = ints(tag, bytes.size) + bytes

internal fun layer(name: String, feature: ByteArray, tags: Map<String, ByteArray>): ByteArray {
    var bytes = field(10, name.toByteArray()) + field(18, feature) + ints(40, 4096, 120, 2)
    for ((key, value) in tags) bytes += field(26, key.toByteArray()) + field(34, value)
    return field(26, bytes)
}

class MvtTest {
    @Test fun valuesAndParts() {
        val tags = mapOf(
            "class" to field(10, "road".toByteArray()),
            "float" to byteArrayOf(21, 0, 0, -64, 63),
            "double" to byteArrayOf(25, 0, 0, 0, 0, 0, 0, 4, 64),
            "int" to ints(32, 99),
            "uint" to ints(40, 300),
            "sint" to ints(48, 9),
            "oneway" to ints(56, 1)
        )
        val geometry = ints(9, 20, 10, 10, 3, 4, 9, 2, 2, 10, 0, 8)
        val feature = ints(24, 2) + field(18, ints(*IntArray(14) { it / 2 })) + field(34, geometry)
        val tile = layer("unused", byteArrayOf(0), emptyMap()) + layer("transportation", feature, tags)
        val decoded = Mvt.decode(tile, setOf("transportation"))
        val f = decoded.values.single().features.single()
        assertEquals("road", f.str("class"))
        assertEquals(1.5, f.num("float")!!, 0.0)
        assertEquals(2.5, f.num("double")!!, 0.0)
        assertEquals(99.0, f.num("int")!!, 0.0)
        assertEquals(300.0, f.num("uint")!!, 0.0)
        assertEquals(-5.0, f.num("sint")!!, 0.0)
        assertEquals("true", f.str("oneway"))
        assertEquals(1.0, f.num("oneway")!!, 0.0)
        assertArrayEquals(floatArrayOf(10f, 5f, 8f, 7f), f.parts[0], 0f)
        assertArrayEquals(floatArrayOf(9f, 8f, 9f, 12f), f.parts[1], 0f)
        assertTrue(City.of(tile, 0, 0).roads.all { it.oneway })
        assertThrows(IllegalArgumentException::class.java) { Mvt.decode(tile, setOf("unused")) }
        assertThrows(IllegalArgumentException::class.java) { Mvt.decode(tile.copyOf(tile.size - 1), emptySet()) }
    }
}
