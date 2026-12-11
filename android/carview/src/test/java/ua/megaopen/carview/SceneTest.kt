package ua.megaopen.carview

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * models.json "scene" (the WebView page's numbers) against Motion (Filament's): one change, both
 * engines, or this fails.
 */
class SceneTest {
    private val s = JSONObject(File("src/main/assets/carview/models.json").readText()).getJSONObject("scene")
    private fun f(k: String) = s.getDouble(k).toFloat()

    @Test fun motionConstants() {
        assertEquals(Motion.STEERING_RATIO, f("steeringRatio"), 0f)
        assertEquals(Motion.DASH_SPACING, f("dashSpacing"), 0f)
        assertEquals(Motion.DASHES, s.getInt("dashes"))
        assertEquals(Motion.LANE_HALF, f("laneHalf"), 0f)
        assertEquals(Motion.WIDE_ASPECT, s.getDouble("wideAspect"), 0.0)
        assertEquals(Motion.spinStep(10f), f("spinCap"), 0f)
    }

    @Test fun blinkAndDriveMode() {
        val period = s.getDouble("blinkPeriod")
        assertEquals(true, Motion.blinkOn(period * 0.49))
        assertEquals(false, Motion.blinkOn(period * 0.51))
        // the driving view starts above driveSpeed and takes driveIn seconds to come in
        assertEquals(0f, Motion.driveMode(0f, f("driveSpeed"), 0f, 0.1f), 0f)
        assertEquals(1f, Motion.driveMode(0f, f("driveSpeed") + 1f, 0f, f("driveIn")), 1e-4f)
        // stopped, it holds until driveOut
        assertEquals(1f, Motion.driveMode(1f, 0f, f("driveOut") - 0.01f, 0f), 0f)
    }
}
