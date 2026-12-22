package ua.megaopen.companion.ddt

/**
 * The climate's and the UCH's reads as App.kt gives them to the poller, each kept once it is whole
 * (the store keeps one file open, and these are asked every pass). A file that did not open, or was
 * not there, is not kept: the next pass asks again. [ecu] is [DdtStore.ecu]. DdtReadsTest.
 */
class DdtReads(private val say: (String) -> Unit = {}, private val ecu: (String) -> Ddt.Ecu?) {
    private var climate: List<Ddt.Request>? = null
    private var uch: List<Ddt.Request>? = null
    private var said: String? = null

    /** The car's own climate file, and the panel's `21 90` from the file that lists it ([DdtIdent.CLIMATE_PANEL]). */
    @Synchronized
    fun climate(): List<Ddt.Request> = climate ?: run {
        val own = reads(CLIMATE)
        val panel = reads(DdtIdent.CLIMATE_PANEL).filter { it.bytes == "2190" }
        (own + panel).also { if (own.isNotEmpty() && panel.isNotEmpty()) climate = it }
    }

    @Synchronized
    fun uch(): List<Ddt.Request> = uch ?: reads(UCH).also { if (it.isNotEmpty()) uch = it }

    private fun reads(file: String): List<Ddt.Request> {
        val e = try { ecu(file) } catch (e: Exception) { return none("$file: ${e.message ?: e.javaClass.simpleName}") }
        return e?.reads?.takeIf { it.isNotEmpty() } ?: none("$file: no reads in the asset")
    }

    /** Said when it is another failure than the last one, not every pass. */
    private fun none(why: String): List<Ddt.Request> {
        if (why != said) { said = why; say("ddt: $why; asked again on the next pass") }
        return emptyList()
    }

    private companion object {
        val CLIMATE = DdtIdent.CAR.first { it.id == "climate" }.file
        val UCH = DdtIdent.CAR.first { it.id == "uch" }.file
    }
}
