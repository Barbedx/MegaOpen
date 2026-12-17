package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.diag.KeySecrets

/**
 * What the poll clients say about their reads in the app's own log, besides the values: a read
 * refused or not answered ([note]), a line when it is new, then at most every [NOTE_MS]. The values
 * themselves are not written (owner 2026-12-17, #458): the requests and replies are in the board's
 * CAN ring at the rate they are asked, and the diagnostic page decodes them by DDT
 * (web/diag/js/diagring.js). The ECUs' identities ([PRIVATE]: `2180` part numbers, `2181` the VIN,
 * `2184` traceability) are asked only with the block's switch in «Опитування блоків» on
 * (Settings.ids, off by default). Requests are matched whatever their case. Pure: ReadNotesTest.
 */
class ReadNotes(private val noteMs: Long = NOTE_MS) {
    private class Note(val text: String, val at: Long, var more: Int = 0)

    private val notes = HashMap<String, Note>()

    /** A new link session: a refusal is said again. */
    fun reset() = notes.clear()

    /** [req] answered: its next refusal is new. */
    fun answered(req: String) { notes.remove(req.uppercase()) }

    /**
     * Request [req]'s refusal or silence ([text], the line) at [now]: the line when it is new (the
     * first, another word, or the read answered since), else at most every [noteMs] with the count
     * of those not written. A refused read stays in the rotation (owner: no read leaves by itself);
     * only its lines are rarer.
     */
    fun note(req: String, text: String, now: Long): List<String> {
        val k = req.uppercase()
        val n = notes[k]
        if (n != null && n.text == text && now - n.at < noteMs) { n.more++; return emptyList() }
        notes[k] = Note(text, now)
        return listOf(if (n != null && n.text == text && n.more > 0) "$text (${n.more} more since the last line)" else text)
    }

    companion object {
        /** A refusal or a silence that goes on: a line at most this often ([note]). */
        const val NOTE_MS = 5 * 60_000L
        /** The identities: asked only with the block's switch on (Settings.ids). */
        val PRIVATE = setOf("2180", "2181", "2184")

        /** [req] (any case) is one of the [PRIVATE] reads. */
        fun isPrivate(req: String) = req.uppercase() in PRIVATE
    }
}

/**
 * The rest of a block's `21 xx` reads, one each turn ([next]) beside a client's own (the climate,
 * the UCH): its DDT file's reads but [own] (the client's) and, unless [readIds], the identities
 * ([ReadNotes.PRIVATE]). Nothing leaves the rotation by itself: a silence or a refusal is a line in
 * the log, and the owner switches the block off if it bothers him (owner 2026-12-17: no crutches).
 * The replies themselves go to the board's CAN ring only. Pure: ReadRotationTest.
 */
class ReadRotation(
    private val reads: () -> List<ua.megaopen.companion.ddt.Ddt.Request>,
    private val own: Set<String>,
    private val ecu: String,
    /** «Опитування блоків» › the block's identities: off (the default), they are not in the rotation. */
    private val readIds: () -> Boolean = { false },
) {
    val log = ReadNotes()
    private var at = 0

    private val ownUp = own.map { it.uppercase() }.toSet()

    private fun list() = reads().filter {
        it.bytes.length == 4 && it.bytes.startsWith("21") && it.bytes.uppercase() !in ownUp && !KeySecrets.read(ecu, it.bytes) &&
            (readIds() || !ReadNotes.isPrivate(it.bytes))
    }

    /** The next read in turn, null when the file has none. */
    fun next(): ua.megaopen.companion.ddt.Ddt.Request? = list().takeIf { it.isNotEmpty() }?.let { it[at++ % it.size] }
        // the identities' switch can go off between list() and here: never hand one out then
        ?.takeIf { !KeySecrets.read(ecu, it.bytes) && (readIds() || !ReadNotes.isPrivate(it.bytes)) }

    /** [q]'s reply at [now]: a refusal or a silence as a line ([ReadNotes.note]: new, or every 5 min). */
    fun done(q: ua.megaopen.companion.ddt.Ddt.Request, r: ua.megaopen.companion.diag.DiagReply, now: Long): List<String> {
        if (r is ua.megaopen.companion.diag.DiagReply.Negative) return log.note(q.bytes, "$ecu ${q.bytes}: refused (7F %02X)".format(r.nrc), now)
        if (r is ua.megaopen.companion.diag.DiagReply.Timeout) return log.note(q.bytes, "$ecu ${q.bytes}: no answer", now)
        if (r is ua.megaopen.companion.diag.DiagReply.Ok) log.answered(q.bytes)
        return emptyList()
    }

    fun reset() = log.reset()
}
