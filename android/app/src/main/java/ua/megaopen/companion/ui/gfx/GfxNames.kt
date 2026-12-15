package ua.megaopen.companion.ui.gfx

import androidx.annotation.StringRes
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.companion.R

/** A preset's name, as the graphics pages say it (strings_gfx.xml). */
@StringRes
fun presetName(p: Preset): Int = when (p) {
    Preset.AUTO -> R.string.gfx_preset_auto
    Preset.LOW -> R.string.gfx_preset_low
    Preset.MID -> R.string.gfx_preset_mid
    Preset.HIGH -> R.string.gfx_preset_high
    Preset.ULTRA -> R.string.gfx_preset_ultra
}
