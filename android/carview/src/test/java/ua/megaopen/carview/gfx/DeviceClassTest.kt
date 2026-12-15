package ua.megaopen.carview.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** GL_RENDERER strings as head units and phones report them, against gfx.json's table. */
class DeviceClassTest {
    private val t = Presets.parse(File("src/main/assets/carview/gfx.json").readText()).classes
    private fun cls(gl: String, ram: Long = 4096, low: Boolean = false) = DeviceClass.classify(DeviceClass.Probe(gl, ram, low), t)

    @Test fun weakGpusAreD() {
        assertEquals(GpuClass.D, cls("PowerVR Rogue GE8300"))
        assertEquals(GpuClass.D, cls("PowerVR Rogue GE8322"))
        assertEquals(GpuClass.D, cls("Mali-T720"))
        assertEquals(GpuClass.D, cls("Mali-G31 MP2"))
        assertEquals(GpuClass.D, cls("Mali-G51 MP4"))
        assertEquals(GpuClass.D, cls("Adreno (TM) 306"))
        assertEquals(GpuClass.D, cls("Adreno (TM) 506"))
        assertEquals(GpuClass.D, cls("llvmpipe (LLVM 15.0.7, 256 bits)"))
        assertEquals(GpuClass.D, cls("Google SwiftShader"))
    }

    @Test fun midGpusAreC() {
        assertEquals(GpuClass.C, cls("Mali-G52 MC2"))
        assertEquals(GpuClass.C, cls("Mali-G57 MC2"))
        assertEquals(GpuClass.C, cls("Adreno (TM) 610"))
        assertEquals(GpuClass.C, cls("Adreno (TM) 619"))
    }

    @Test fun strongGpusAreB() {
        assertEquals(GpuClass.B, cls("Mali-G76 MC4"))
        assertEquals(GpuClass.B, cls("Mali-G78 MP14"))
        assertEquals(GpuClass.B, cls("Mali-G710 MC10"))
        assertEquals(GpuClass.B, cls("Adreno (TM) 630"))
        assertEquals(GpuClass.B, cls("Adreno (TM) 740"))
    }

    @Test fun lookAlikesDoNotMatch() {
        assertEquals(GpuClass.UNKNOWN, cls("Adreno (TM) 5060"))       // \b: not 506
        assertEquals(GpuClass.UNKNOWN, cls("Adreno (TM) 509"))        // between D's 506 and C's 610
        assertEquals(GpuClass.UNKNOWN, cls("Adreno (TM) 620"))
        assertEquals(GpuClass.UNKNOWN, cls("Mali-G68 MC4"))
        assertEquals(GpuClass.UNKNOWN, cls("Android Emulator OpenGL ES Translator (ANGLE)"))
        assertEquals(GpuClass.UNKNOWN, cls(""))
    }

    @Test fun lowRamIsDWhateverTheGpu() {
        assertEquals(GpuClass.D, cls("Adreno (TM) 740", low = true))
        assertEquals(GpuClass.D, cls("Mali-G78 MP14", ram = 1024))
        assertEquals(GpuClass.B, cls("Mali-G78 MP14", ram = 0))         // RAM not known: the GPU decides
    }

    @Test fun eachClassStartsWhereTheDocSays() {
        assertEquals(Preset.LOW, t.start(GpuClass.D))
        assertEquals(Preset.MID, t.start(GpuClass.C))
        assertEquals(Preset.HIGH, t.start(GpuClass.B))
        assertEquals(Preset.MID, t.start(GpuClass.UNKNOWN))
    }

    @Test fun storedRoundTripsAndChecksTheBuild() {
        val s = DeviceClass.Stored(GpuClass.C, "vendor/dudu7:10/QP1A/123:user/release-keys", "Mali-G52 MC2")
        assertEquals(s, DeviceClass.Stored.decode(s.encode()))
        assertTrue(s.validFor("vendor/dudu7:10/QP1A/123:user/release-keys"))
        assertFalse(s.validFor("vendor/dudu7:10/QP1A/124:user/release-keys"))
        assertNull(DeviceClass.Stored.decode(null))
        assertNull(DeviceClass.Stored.decode("C"))
        assertNull(DeviceClass.Stored.decode("""{"cls":"Z"}"""))
    }
}
