package ua.megaopen.carview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/** The glTF materials the app dresses in its own (CarBody.kt), read from every body it ships. */
class CarBodyTest {
    private fun read(name: String) = GltfMaterial.read(ByteBuffer.wrap(File("src/main/assets/carview/$name.glb").readBytes()))

    @Test fun everyBodyHasItsPaintAndGlass() {
        for (n in listOf("megane", "megane_sedan", "megane_cc", "megane_cc_open")) {
            val m = read(n)
            val paint = m.values.single { it.kind == "paint" }
            assertEquals(n, 1f, paint.coat, 0f)
            assertFalse(n, paint.blend)
            assertTrue(n, m.values.any { it.kind == "glass" && it.blend && it.color[3] < 1f })
        }
    }

    @Test fun thePlatesKeepTheirPicture() = assertTrue(read("megane_cc").values.any { it.textured })
}
