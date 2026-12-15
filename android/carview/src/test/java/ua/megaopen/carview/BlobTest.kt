package ua.megaopen.carview

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The blob shadow's glb ([Blob]): a well-formed glTF 2.0 binary whose views fit its buffer. */
class BlobTest {
    private val glb = Blob.glb(0.1f, 0.006f, -0.2f, 2.3f, 0.95f)
    private val b = ByteBuffer.wrap(glb).order(ByteOrder.LITTLE_ENDIAN)

    @Test fun header() {
        assertEquals(0x46546C67, b.getInt(0))
        assertEquals(2, b.getInt(4))
        assertEquals(glb.size, b.getInt(8))
    }

    @Test fun chunksAndViews() {
        val jLen = b.getInt(12)
        assertEquals(0x4E4F534A, b.getInt(16))
        assertEquals(0, jLen % 4)
        val json = JSONObject(String(glb, 20, jLen, Charsets.UTF_8).trim())
        val binLen = b.getInt(20 + jLen)
        assertEquals(0x004E4942, b.getInt(24 + jLen))
        assertEquals(glb.size, 28 + jLen + binLen)
        assertEquals(binLen, json.getJSONArray("buffers").getJSONObject(0).getInt("byteLength"))

        val views = json.getJSONArray("bufferViews")
        for (i in 0 until views.length()) {
            val v = views.getJSONObject(i)
            assertTrue(v.getInt("byteOffset") + v.getInt("byteLength") <= binLen)
        }
        val acc = json.getJSONArray("accessors")
        val n = acc.getJSONObject(0).getInt("count")
        assertEquals(n * 12, views.getJSONObject(0).getInt("byteLength"))
        assertEquals(n * 16, views.getJSONObject(1).getInt("byteLength"))
        val idx = acc.getJSONObject(2).getInt("count")
        assertEquals(idx * 2, views.getJSONObject(2).getInt("byteLength"))
        assertEquals(0, idx % 3)

        // every index names a vertex; the middle is the darkest, the rim fully clear
        val bin = 28 + jLen
        val idxAt = bin + views.getJSONObject(2).getInt("byteOffset")
        for (k in 0 until idx) assertTrue(b.getShort(idxAt + 2 * k).toInt() in 0 until n)
        val colAt = bin + views.getJSONObject(1).getInt("byteOffset")
        val alphas = (0 until n).map { b.getFloat(colAt + 16 * it + 12) }
        assertEquals(alphas.max(), alphas[0], 0f)
        assertEquals(0f, alphas.last(), 0f)

        val node = json.getJSONArray("nodes").getJSONObject(0)
        assertEquals(2.3, node.getJSONArray("scale").getDouble(0), 1e-6)
        assertEquals("BLEND", json.getJSONArray("materials").getJSONObject(0).getString("alphaMode"))
    }
}
