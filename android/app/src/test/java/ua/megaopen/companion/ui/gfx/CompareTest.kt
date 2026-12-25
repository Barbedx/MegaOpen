package ua.megaopen.companion.ui.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.carview.gfx.Resolve
import ua.megaopen.companion.car.CarLook
import java.io.File

/** The compare's choices, grid, params and picture keys (CompareModel.kt, §4). */
class CompareTest {
    private val dir = File("../carview/src/main/assets/carview")
    private val presets = Presets.parse(dir.resolve("gfx.json").readText())
    private val scenes = Scenes.parse(dir.resolve("scenes.json").readText())

    @Test fun gridIsEveryScenebyEveryPreset() {
        val cells = Compare.cells(scenes)
        assertEquals(scenes.ids.size * 4, cells.size)   // every scene × 4 presets (§4)
        assertEquals(cells.size, cells.toSet().size)
        assertTrue(cells.none { it.preset == Preset.AUTO })
        assertEquals(scenes.ids, cells.map { it.scene }.distinct())
    }

    @Test fun tileAIsTheStoredConfigAndBTheNextScene() {
        val stored = GfxConfig(preset = Preset.HIGH, scene = "studio", over = GfxOver(aa = Aa.TAA))
        val a = CompareChoice.of(stored)
        assertTrue(a.isStored(stored))
        assertEquals(stored, a.config(stored))
        val b = CompareChoice.next(a, scenes, night = false)
        assertEquals(Preset.HIGH, b.preset)
        assertEquals(scenes.ids[1], b.scene)
        assertEquals(GfxOver(), b.over)
        assertFalse(b.isStored(stored))
        // «Як надворі» draws day or night: B is the scene after that one; the last wraps to the first
        assertEquals(scenes.ids[(scenes.ids.indexOf("night") + 1) % scenes.ids.size],
            CompareChoice.next(CompareChoice(Preset.MID, GfxConfig.AUTO_SCENE), scenes, night = true).scene)
        assertEquals(scenes.ids.first(), CompareChoice.next(CompareChoice(Preset.MID, scenes.ids.last()), scenes, false).scene)
    }

    @Test fun applyKeepsTheBackendAndSmallBudget() {
        val stored = GfxConfig(preset = Preset.AUTO, backend = Backend.VULKAN, over = GfxOver(ev = 1f))
        val c = CompareChoice.of(CompareCell("dusk", Preset.LOW)).config(stored)
        assertEquals(GfxConfig(preset = Preset.LOW, scene = "dusk", backend = Backend.VULKAN), c)
    }

    @Test fun tileParamsAreTheResolvedTile() {
        val stored = GfxConfig(preset = Preset.HIGH)
        val p = Compare.tileParams(presets, scenes, stored, CompareChoice(Preset.ULTRA, "garage"), GpuClass.B, false, Thermal.NONE)
        assertEquals(Resolve.resolve(presets, scenes, GfxConfig(preset = Preset.ULTRA, scene = "garage"), GpuClass.B, Surface.TILE), p)
        assertEquals("garage", p.scene)
    }

    @Test fun pictureKeysDoNotDependOnTheDeviceOrHeat() {
        val stored = GfxConfig(preset = Preset.AUTO)
        val cell = CompareCell("day", Preset.MID)
        val p = Compare.cellParams(presets, scenes, stored, cell)
        assertEquals(Compare.tileParams(presets, scenes, stored, CompareChoice.of(cell), GpuClass.D, false, Thermal.NONE), p)
        val look = CarLook()
        assertEquals(Compare.key(look, p), Compare.key(look.copy(), p))
        assertNotEquals(Compare.key(look, p), Compare.key(look, Compare.cellParams(presets, scenes, stored, cell.copy(preset = Preset.HIGH))))
        assertNotEquals(Compare.key(look, p), Compare.key(look.copy(paint = look.paint xor 0x10), p))
    }
}
