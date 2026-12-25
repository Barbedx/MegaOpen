package ua.megaopen.carview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.gfx.SceneDef
import ua.megaopen.carview.gfx.Scenes
import java.io.File

/** The car's lit lamps and the road's light ([CarLights]) over the real models.json and scenes.json. */
class CarLightsTest {
    private val assets = File("src/main/assets")
    private fun model(id: String) = CarModel.load({ File(assets, it).exists() }, { File(assets, it).readText() }, id)
    private fun lit(id: String, vararg on: String) = model(id).let { m -> CarLights.lit(m.flares, { it in on }, CarModel.light, CarModel.light.tint(LampTint.WARM)) }

    @Test fun everyLampOfTheStateGlowsOnEveryBody() {
        for (id in listOf("estate", "sedan", "cc_open", "cc")) {
            assertTrue(lit(id).isEmpty())
            for (what in listOf("position", "dipped", "main", "fogFront", "fogRear", "brake", "reverse", "left", "right"))
                assertTrue("$id: $what", lit(id, what).isNotEmpty())
        }
    }

    @Test fun pairsAndSides() {
        val dipped = lit("cc", "dipped")
        assertEquals(2, dipped.size)
        assertEquals(0f, dipped[0].z + dipped[1].z, 1e-6f)
        assertTrue(dipped.all { it.forward == 1 })
        assertTrue(lit("cc", "left").all { it.z < 0f } && lit("cc", "right").all { it.z > 0f })
        assertEquals(3, lit("cc", "left").size)            // front, side, rear
        assertEquals(1, lit("cc", "fogRear").size)          // the left one alone
        val brake = lit("cc", "brake")
        assertEquals("two and the high one", 3, brake.size)
        assertTrue(brake.all { it.forward == -1 && it.r > it.g * 10 })
    }

    @Test fun theRoadTakesEveryLampAtOnce() {
        val r = CarLights.Road()
        r.car(lit("cc", "position", "dipped", "main", "fogFront", "fogRear", "brake", "reverse", "left", "right"), 1f)
        assertTrue("${r.count}", r.count in 10..CarLights.MAX)
        r.clear()
        r.car(lit("cc", "dipped"), 1f)
        assertEquals(2, r.count)
        val full = r.color[0]
        assertEquals(CarLights.DIPPED, r.at[3], 0f)
        r.clear(); r.car(lit("cc", "dipped"), 0.5f)
        assertEquals("the scene's gain", full / 2, r.color[0], 1e-5f)
        r.clear()
        assertEquals(0, r.count)
        repeat(40) { r.add(0f, 1f, 0f, 0f, 1f, 1f, 1f, true) }
        assertEquals("never past the material's arrays", CarLights.MAX, r.count)
    }

    @Test fun theStreetLampsMoveWithTheRoadAndRepeatWithIt() {
        val s = SceneDef.Street(32f, 6.5f, 6.5f, floatArrayOf(1f, 1f, 1f), 40f)
        val a = FloatArray(8); val b = FloatArray(8)
        for (travel in listOf(0f, 5f, 31.9f, 40f, 63f)) {
            CarLights.near(s, travel, 0f, a)
            for (i in 0 until 4) assertTrue("${a[i * 2]}", a[i * 2] in -32.01f..32.01f)
            // one behind (or beside) and one ahead on each side
            assertTrue(a[0] <= 0f && a[2] > 0f && a[4] <= 0f && a[6] > 0f)
            assertTrue(a[1] < 0f && a[5] > 0f)
        }
        CarLights.near(s, 1f, 0f, a); CarLights.near(s, 2f, 0f, b)
        assertEquals("driving, they come closer", a[2] - 1f, b[2], 1e-4f)
        CarLights.near(s, 0f, 0f, a); CarLights.near(s, Motion.ROAD, 0f, b)
        for (i in 0 until 8) assertEquals("no jump where the road repeats", a[i], b[i], 1e-3f)
    }

    @Test fun everyScenesLampsFitTheRoadsPeriod() {
        val scenes = Scenes.parse(File(assets, "carview/scenes.json").readText())
        for (d in scenes.list) d.street?.let { assertEquals(d.id, 0f, Motion.ROAD % it.spacing, 0f) }
        assertTrue("the dark scenes have street lamps", listOf("dusk", "night", "rain").all { scenes[it].street != null })
        assertTrue(scenes["day"].lampGain < 1f)
    }
}
