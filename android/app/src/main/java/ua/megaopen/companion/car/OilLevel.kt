package ua.megaopen.companion.car

import kotlin.math.roundToInt

/**
 * `oil_level`, the level the cluster shows (0x715 byte 4 bits 2-5), by DDT (`DisplayedOilLevel_84`
 * in ddt-db/ecu.zip, the X84 matrix `v84.05` and the other CAN files): 0 = warning, 1..8 = elements of
 * the bargraph, 15 = not available; 9..14 have no meaning there. Pure: OilLevelTest.
 */
object OilLevel {
    /** The level in elements, 0 the warning; null: the cluster gives none (15, or a value DDT has no word for). */
    fun of(v: Double?): Int? = v?.roundToInt()?.takeIf { it in 0..8 }
}
