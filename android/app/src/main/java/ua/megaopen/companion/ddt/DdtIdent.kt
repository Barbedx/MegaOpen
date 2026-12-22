package ua.megaopen.companion.ddt

/**
 * The DDT files of the owner's car (his DDT4all scan): the poller's reads and the engine's code
 * names come from them (App.kt), and `tools/gen_webdiag_ddt.py` reads this list. DdtIdentTest.
 */
object DdtIdent {
    /** The six ECUs of the owner's car, each with the file named for it. */
    data class Slot(val id: String, val tx: String, val rx: String, val file: String)

    val CAR = listOf(
        Slot("engine", "7E0", "7E8", "S3000_A791_Can_1_X84"),
        Slot("climate", "744", "764", "Climatisation_regulee_Redesign_P0_X84_SERIE"),
        Slot("uch", "745", "765", "UCH_84_J84_05_00"),
        Slot("esp", "740", "760", "Esp_X84_Bosch8.0_F05_Vdiag_0A"),
        Slot("airbag", "752", "772", "ACU4_X84_MK2"),
        Slot("cluster", "743", "763", "Tdb_BCEKL84_serie_4emeRev"),
    )

    /**
     * The climate panel's `21 90`: the car's climate answers it in its `10 C0` session
     * (2026-10-28), but its own file ([CAR]) does not list it; the X84 file that does.
     */
    const val CLIMATE_PANEL = "Clim_X84_SERIE"

    /** The CC's roof (UCT, 74B/76B): the base's only file for it (diag/poll/Roof). */
    const val ROOF = "UCT_E84_SERIE_3"

    /**
     * The file that names each block's codes: [CAR]'s, the roof's, and the ones of the other blocks
     * this car has (diag/poll/Blocks). The UPC is `UPC_84_(v4.1)`: its ident is supplier 001, soft
     * 0202, version 0600 (pyren 10014), the USM file's is 414.
     */
    val CODES: Map<Int, String> = CAR.associate { it.tx.toInt(16) to it.file } + mapOf(
        0x742 to "DAE_X84_Serie_V1", 0x74B to ROOF, 0x74D to "UPC_84_(v4.1)", 0x751 to "Coslad_X84_2_APVU_2256",
    )
}
