package ua.megaopen.companion.diag

import org.json.JSONArray
import java.io.File

/**
 * The car as RenScan scanned it (`files/car.json`, written by the «Діагностика» tab through
 * [RenScanHost]; the format is RenScan's own: its saved cars, the newest first). The one source
 * of which blocks this car has, how their faults are asked and what the codes are called
 * (docs/design/renscan-in-companion.md §3): pyren's database is read only by RenScan, and what
 * the app's poller needs of it is in this file. Pure: CarFileTest.
 */
object CarFile {
    /** The file's name in the app's files. */
    const val NAME = "car.json"

    /**
     * One block on the car's CAN. [title] its name for a person in [lang] ("ВПОРСКУВАННЯ"). [dtcReq] the faults request in hex (`17FF00`, `1902AF`), ""
     * when the block has no list of codes (pyren's FAILFLAG kind); [names] code (four hex
     * digits) -> the dealer's number and text in [lang]. [flags] the faults of a FAILFLAG block, null none.
     */
    data class Block(
        val tx: Int, val name: String, val doc: String, val std: String, val title: String,
        val dtcReq: String, val lang: String, val names: Map<String, String>,
        val flags: Flags? = null,
    )

    /** The newest car's CAN blocks by request id; null: no car (never scanned, or not a car file). */
    fun parse(text: String?): Map<Int, Block>? {
        val car = runCatching { JSONArray(text ?: return null).optJSONObject(0) }.getOrNull() ?: return null
        val ecus = car.optJSONArray("ecus") ?: return null
        val out = LinkedHashMap<Int, Block>()
        for (i in 0 until ecus.length()) {
            val e = ecus.optJSONObject(i) ?: continue
            if (e.optString("bus") != "can") continue
            val tx = e.optString("tx").toIntOrNull(16) ?: continue
            val poll = e.optJSONObject("poll")
            val names = poll?.optJSONObject("names")
            out[tx] = Block(
                tx = tx, name = e.optString("name"), doc = e.optString("doc"), std = e.optString("stdType"),
                title = poll?.optString("title").orEmpty().ifEmpty { e.optString("doc") },
                dtcReq = poll?.optString("dtcReq").orEmpty().uppercase(), lang = poll?.optString("lang").orEmpty(),
                names = names?.keys()?.asSequence()?.associate { it.uppercase() to names.optString(it) } ?: emptyMap(),
                flags = Flags.parse(poll?.optJSONObject("flags")),
            )
        }
        return out
    }
}

/** [CarFile] of [file], read again only when the file changed (a new scan, another language). */
class CarBlocks(private val file: File) {
    private var stamp = Pair(-1L, -1L)
    private var blocks: Map<Int, CarFile.Block>? = null

    /** The car's blocks by request id; null: not scanned. */
    @Synchronized
    fun get(): Map<Int, CarFile.Block>? {
        val now = Pair(file.lastModified(), file.length())
        if (now != stamp) {
            stamp = now
            blocks = CarFile.parse(runCatching { file.readText() }.getOrNull())
        }
        return blocks
    }
}
