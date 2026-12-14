package ua.megaopen.companion.ddt

import java.io.InputStream

/**
 * The asset opened on demand (§2.5: "opened one ECU at a time"): the list of files is kept once
 * read, one ECU's requests are kept for the ECU last asked; the whole document is never held.
 * Call off the main thread (a parse is ~0.5 s on a head unit).
 */
class DdtStore(private val open: () -> InputStream) {
    @Volatile private var heads: List<Ddt.Head>? = null
    @Volatile private var last: Ddt.Ecu? = null

    @Synchronized
    fun heads(): List<Ddt.Head> = heads ?: open().use { Ddt.heads(Ddt.root(it)) }.also { heads = it }

    @Synchronized
    fun ecu(file: String): Ddt.Ecu? {
        last?.takeIf { it.head.file == file }?.let { return it }
        return open().use { Ddt.ecu(Ddt.root(it), file) }?.also { last = it }
    }
}
