package ua.megaopen.carview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** carview/models.json: every body loads, bases and fallbacks resolve (the page reads the same file). */
class CarModelTest {
    private val assets = File("src/main/assets")
    private fun load(id: String, paid: Boolean = true) = CarModel.load(
        exists = { p -> File(assets, p).exists() && (paid || p != "carview/megane_cc.glb") },
        text = { p -> File(assets, p).readText() },
        id = id,
    )

    @Test fun theCcIsInTheRepoAndIsTheCcsBody() {
        // v1.20.0-rc2's APK had no megane_cc.glb: the CC fell back to the cut sedan.
        assertTrue(File(assets, "carview/megane_cc.glb").length() > 1_000_000)
        assertEquals("cc", load("cc").id)
        assertEquals("cc_open", load("cc", paid = false).id)   // the fallback still works
    }

    @Test fun everyBodyLoadsAndItsFilesAreThere() {
        for (id in listOf("estate", "sedan", "cc_open")) {
            val m = load(id, paid = false)
            assertEquals(id, m.id)
            assertTrue(m.car, File(assets, m.car).exists())
            if (m.lamps.isNotEmpty()) assertTrue(m.lamps, File(assets, m.lamps).exists())
            assertTrue(m.doors.isNotEmpty())
        }
    }

    @Test fun theBoughtCcFallsBackWithoutItsFile() {
        assertEquals("cc_open", load("cc", paid = false).id)
        val cc = load("cc", paid = true)
        assertEquals("cc", cc.id)
        assertEquals(setOf(Door.FL, Door.FR, Door.BOOT, Door.HOOD), cc.doors.keys)
        assertTrue(cc.roof.isNotEmpty() && cc.glow.isNotEmpty())
        assertEquals(19f, cc.roofFoldSeconds, 0f)    // the car's own (CAN log 3167: 18.9 / 18.1 s)
        assertEquals(21f, cc.roofRaiseSeconds, 0f)   // (20.9 / 20.7 s)
        assertEquals("", cc.lamps)
    }

    @Test fun basesAreInherited() {
        val sedan = load("sedan", paid = false)
        assertEquals("carview/megane_lamps.glb", sedan.lamps)   // from the estate
        assertEquals(2.625f, sedan.wheelbase, 0f)                // its own
        assertEquals(1.05f, sedan.doors.getValue(Door.BOOT).maxRad, 0f)
        assertEquals("estate", load("nonsense", paid = false).id)
    }

    @Test fun lightIsRead() {
        load("estate", paid = false)
        assertEquals(2.35f, CarModel.light.headGain, 0f)
        assertEquals(3, CarModel.light.tint(LampTint.COLD).size)
        assertTrue(CarModel.lampNodes.getValue("left").isNotEmpty())
    }

    @Test fun roadStyles() {
        load("estate", paid = false)
        assertEquals(setOf("A", "B", "C", "D"), CarModel.roadStyles.keys)
        val c = CarModel.roadStyle(null)                       // the default: C, the owner's choice
        assertEquals(CarModel.roadStyles.getValue("C"), c)
        assertEquals(0f, c.move, 0f)                           // two still lines
        assertTrue(c.lanes && c.edges && !c.dashes)
        assertTrue(c.bend > 0f && c.bend < CarModel.roadStyle("A").bend)   // bend with the steering, less than before
        assertTrue(c.width < 1f && c.brightness < CarModel.roadStyle("A").brightness)   // thin and faint
        assertEquals(CarModel.roadStyle("A"), CarModel.roadStyle("A"))
        assertEquals(c, CarModel.roadStyle("nonsense"))
    }
}
