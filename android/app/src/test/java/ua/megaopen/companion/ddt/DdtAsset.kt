package ua.megaopen.companion.ddt

import java.io.File

/** The checked-in asset (tools/gen_ddt_subset.py), opened as the app opens it; one store for all tests. */
object DdtAsset {
    val file = File("src/main/assets/" + Ddt.ASSET)
    val store by lazy { DdtStore { file.inputStream() } }

    /** The climate's and the UCH's reads as App.kt gives them to the poller. */
    val climate by lazy {
        ecu(DdtIdent.CAR.first { it.id == "climate" }.file).reads + ecu(DdtIdent.CLIMATE_PANEL).reads.filter { it.bytes == "2190" }
    }
    val uch by lazy { ecu(DdtIdent.CAR.first { it.id == "uch" }.file).reads }

    fun ecu(name: String): Ddt.Ecu = requireNotNull(store.ecu(name)) { "no $name in the asset" }

    fun req(ecu: Ddt.Ecu, bytes: String): Ddt.Request = requireNotNull(ecu.requests.firstOrNull { it.bytes == bytes }) { "no $bytes in ${ecu.head.file}" }

    fun bytes(hex: String): ByteArray = requireNotNull(DdtDecode.parseHex(hex))
}
