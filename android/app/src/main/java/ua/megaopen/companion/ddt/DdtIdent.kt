package ua.megaopen.companion.ddt

/**
 * Which DDT file an ECU is (docs/design/can-architecture.md §2.5): its `21 80` reply read as
 * DDT4all reads it (the diag version byte 8 in decimal, the supplier bytes 9-11 in ASCII, the
 * software bytes 17-18 and the version bytes 19-20 in hex; byte 1 = 0x61) and matched against the
 * files' autoidents. Pure: DdtIdentTest.
 */
object DdtIdent {
    /** The six ECUs of the owner's car (his DDT4all scan), each with the file named for it. */
    data class Slot(val id: String, val tx: String, val rx: String, val file: String)

    val CAR = listOf(
        Slot("engine", "7E0", "7E8", "S3000_A791_Can_1_X84"),
        Slot("climate", "744", "764", "Climatisation_regulee_Redesign_P0_X84_SERIE"),
        Slot("uch", "745", "765", "UCH_84_J84_05_00"),
        Slot("esp", "740", "760", "Esp_X84_Bosch8.0_F05_Vdiag_0A"),
        Slot("airbag", "752", "772", "ACU4_X84_MK2"),
        Slot("cluster", "743", "763", "Tdb_BCEKL84_serie_4emeRev"),
    )

    const val REQUEST = "2180"

    /** How the file was picked. */
    enum class How {
        /** All four ids equal one of the file's autoidents. */
        Exact,
        /** Same diag version, supplier and software; another version (DDT4all's approximate match). */
        Close,
        /** No file of this address knows the reply: the file named for the car. */
        Default,
    }

    data class Pick(val file: String, val how: How, val ident: Ddt.Ident?)

    /** The ids in a `61 80 …` reply, or null (not one, or too short). */
    fun parse(reply: ByteArray): Ddt.Ident? {
        if (reply.size < 20 || reply[0].toInt() and 0xFF != 0x61 || reply[1].toInt() and 0xFF != 0x80) return null
        val diag = (reply[7].toInt() and 0xFF).toString()
        val supplier = String(CharArray(3) { (reply[8 + it].toInt() and 0xFF).toChar() })
        val soft = DdtDecode.hex(reply.copyOfRange(16, 18), "")
        val version = DdtDecode.hex(reply.copyOfRange(18, 20), "")
        return Ddt.Ident(diag, supplier, soft, version)
    }

    /**
     * The file for [ident] among [heads] at [tx]: an exact autoident, else the closest (same diag
     * version, supplier and software; the nearest version), else [fallback].
     */
    fun pick(heads: List<Ddt.Head>, tx: String, ident: Ddt.Ident?, fallback: String): Pick {
        if (ident == null) return Pick(fallback, How.Default, null)
        val here = heads.filter { it.tx.equals(tx, true) }
        here.firstOrNull { h -> h.ids.any { it == ident } }?.let { return Pick(it.file, How.Exact, ident) }
        val close = here.flatMap { h ->
            h.ids.filter { it.diag == ident.diag && it.supplier == ident.supplier && it.soft == ident.soft }.map { h to it }
        }
        val best = close.minByOrNull { (_, id) -> distance(id.version, ident.version) }
        if (best != null) return Pick(best.first.file, How.Close, ident)
        return Pick(fallback, How.Default, ident)
    }

    private fun distance(a: String, b: String): Long {
        val x = a.toLongOrNull(16) ?: return Long.MAX_VALUE
        val y = b.toLongOrNull(16) ?: return Long.MAX_VALUE
        return kotlin.math.abs(x - y)
    }
}
