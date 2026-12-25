package ua.megaopen.companion.ui.gfx

import ua.megaopen.carview.ThumbCache
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GfxParams
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Presets
import ua.megaopen.carview.gfx.Resolve
import ua.megaopen.carview.gfx.Scenes
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.carview.gfx.Thermal
import ua.megaopen.companion.car.CarLook

/**
 * What one compare tile shows (docs/design/companion-graphics.md §4): a preset, a scene and the
 * pinned keys, the parts of a [GfxConfig] the user chooses here. The backend and the small
 * windows' budget stay the stored config's.
 */
data class CompareChoice(val preset: Preset, val scene: String, val over: GfxOver = GfxOver()) {
    /** The stored config with this tile's choice: what «Застосувати» writes. */
    fun config(stored: GfxConfig): GfxConfig = stored.copy(preset = preset, scene = scene, over = over)

    /** The stored config is this choice already. */
    fun isStored(stored: GfxConfig): Boolean = stored.preset == preset && stored.scene == scene && stored.over == over

    companion object {
        /** The stored config's choice: tile A's start. */
        fun of(c: GfxConfig) = CompareChoice(c.preset, c.scene, c.over)

        /** A grid cell's choice: the bare preset in the scene. */
        fun of(cell: CompareCell) = CompareChoice(cell.preset, cell.scene)

        /** Tile B's start: [a]'s preset, bare, in the scene after the one [a] draws (scenes.json's order). */
        fun next(a: CompareChoice, scenes: Scenes, night: Boolean): CompareChoice {
            val ids = scenes.ids
            val drawn = Resolve.scene(scenes, GfxConfig(scene = a.scene), night)
            return CompareChoice(a.preset, ids[(ids.indexOf(drawn) + 1).mod(ids.size)])
        }
    }
}

/** One picture of the grid: a scene by a preset. */
data class CompareCell(val scene: String, val preset: Preset)

/**
 * The compare's pure parts: the params of a tile and of a picture, the grid, the pictures' keys.
 * Tiles are [Surface.TILE] without a governor (both are judged as they are; «Авто» at the level it
 * found on this unit); pictures also without the heat and the lamps, so a cached one stays true.
 */
object Compare {
    /** The grid's columns: the presets a user picks by hand (Auto is one of them, per device). */
    val PRESETS = listOf(Preset.LOW, Preset.MID, Preset.HIGH, Preset.ULTRA)

    /** Every scene by every preset, scene by scene. */
    fun cells(scenes: Scenes): List<CompareCell> = scenes.ids.flatMap { s -> PRESETS.map { CompareCell(s, it) } }

    fun tileParams(t: Presets, scenes: Scenes, stored: GfxConfig, c: CompareChoice, cls: GpuClass, night: Boolean, thermal: Thermal, level: Int? = null): GfxParams =
        Resolve.resolve(t, scenes, c.config(stored), cls, Surface.TILE, level, night, thermal)

    fun cellParams(t: Presets, scenes: Scenes, stored: GfxConfig, cell: CompareCell): GfxParams =
        Resolve.resolve(t, scenes, CompareChoice.of(cell).config(stored), GpuClass.UNKNOWN, Surface.TILE, null, false, Thermal.NONE)

    /** The picture's cache key: the user's car as it looks now and the params. */
    fun key(look: CarLook, p: GfxParams): String = ThumbCache.key(look.body, look.paint, look.finish.name, look.rims, p)
}
