package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.ddt.DdtDecode

/**
 * Every parameter a poll client reads, to the app's own log (owner 2026-12-16: "write all of it,
 * the misfires are one of them"): the engine watch's rotation (all the engine file's `21 xx`),
 * the climate's and the UCH's ([ReadRotation]). Each read's decoded values go to the log as one
 * line per request (cut in parts of at most [LINE_MAX], HuLog's own cut), at most every
 * [EVERY_MS], only the values that changed since that request's last line, all of them every
 * [FULL_MS]. `;`, `=` and `\` in a name or a value are escaped (`\;` `\=` `\\`). The ECUs'
 * identities ([PRIVATE]: `2180` part numbers, `2181` the VIN, `2184` traceability) follow the
 * block's switch in «Опитування блоків» (Settings.ids, off by default): off, they are neither
 * asked in a rotation nor written. A refusal or a silence ([note]) is a line when it is new, then
 * at most every [NOTE_MS]. Requests are matched whatever their case (`21a0` = `21A0`). The raw
 * replies are in the board's CAN ring as well. Pure: ParamLogTest.
 */
class ParamLog(
    private val ecu: String = "engine",
    private val everyMs: Long = EVERY_MS,
    private val fullMs: Long = FULL_MS,
    /** «Опитування блоків» › the block's identities: off (the default), the [PRIVATE] reads are not written. */
    private val readIds: () -> Boolean = { false },
    private val noteMs: Long = NOTE_MS,
) {
    private class Last(var at: Long, var fullAt: Long, val values: HashMap<String, String>)
    private class Note(val text: String, val at: Long, var more: Int = 0)

    private val last = HashMap<String, Last>()
    private val notes = HashMap<String, Note>()

    /** A new link session: the next line of each request is a full one, a refusal is said again. */
    fun reset() { last.clear(); notes.clear() }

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

    /** The lines for request [req]'s [values] at [now]: none when too soon or nothing changed. */
    fun lines(req: String, values: List<DdtDecode.Value>, now: Long): List<String> {
        if (isSecret(req)) return emptyList()
        if (isPrivate(req) && !readIds()) return emptyList()
        val key = req.uppercase()
        notes.remove(key)   // answered: its next refusal is new
        val l = last[key]
        if (l != null && now - l.at < everyMs) return emptyList()
        val full = l == null || now - l.fullAt >= fullMs
        val shown = values.filter { !it.missing && !isSecretItem(it.item.name) && (readIds() || !isIdentity(it.item.name)) }.map { it.item.name to (it.text + if (it.unit.isNotEmpty()) " " + it.unit else "") }
        val changed = if (full) shown else shown.filter { (k, v) -> l!!.values[k] != v }
        if (changed.isEmpty()) { l?.at = now; return emptyList() }
        val cur = l ?: Last(now, now, HashMap()).also { last[key] = it }
        cur.at = now
        if (full) cur.fullAt = now
        for ((k, v) in shown) cur.values[k] = v
        val head = "$ecu $req${if (full) " (all)" else ""}"
        val pairs = changed.map { (k, v) -> esc(k) + "=" + esc(v) }
        // parts of at most LINE_MAX: "<head> n/m: a=1; b=2"
        val parts = ArrayList<MutableList<String>>()
        var cur2 = ArrayList<String>(); var len = 0
        for (p in pairs) {
            val add = p.take(LINE_MAX - head.length - 12)
            if (cur2.isNotEmpty() && len + 2 + add.length > LINE_MAX - head.length - 12) { parts += cur2; cur2 = ArrayList(); len = 0 }
            cur2 += add; len += add.length + 2
        }
        if (cur2.isNotEmpty()) parts += cur2
        return parts.mapIndexed { i, p -> head + (if (parts.size > 1) " ${i + 1}/${parts.size}" else "") + ": " + p.joinToString("; ") }
    }

    companion object {
        const val EVERY_MS = 10_000L
        const val FULL_MS = 5 * 60_000L
        /** A refusal or a silence that goes on: a line at most this often ([note]). */
        const val NOTE_MS = 5 * 60_000L
        /** HuLog's line (it cuts longer ones). */
        const val LINE_MAX = 400
        /** The identities: read and written only with the block's switch on (Settings.ids). */
        val PRIVATE = setOf("2180", "2181", "2184")

        /**
         * The UCH's key badge (immobiliser): `210B` its write status, `210C` its memory blocks
         * («Badge Page N Block M»); its APV code (the immobiliser's after-sales code): `210A`
         * «Code APV», `216F` «SSPP Code apprentissage APV» (owner's call, 2026-12-17). Never
         * read in a rotation, never written, whatever the switches.
         */
        val SECRET = setOf("210A", "210B", "210C", "216F")

        /** [req] (any case) is one of the [SECRET] reads. */
        fun isSecret(req: String) = req.uppercase() in SECRET
        /** [req] (any case) is one of the [PRIVATE] reads. */
        fun isPrivate(req: String) = req.uppercase() in PRIVATE

        /**
         * Checked on the files' item names (UCH_84_J84_05_00, the climate's, the S3000's;
         * 2026-12-17): the VIN, badge numbers, SkId, série / serial, traçabilité, and the key's
         * codes: «Code APV» (2108, 210A), «SSPP Code apprentissage APV» (216F), «Ident dernier
         * transpondeur lu» (21A9), «Code verrou _84» (21AA), «VSC Code_IDE» (2108), the tyre
         * valves' «SSPP Identity roueN» (2161), the transponder's «VSC PSWTag» (2108).
         */
        private val IDENTITY = Regex("""\bvin|n°.*badge|badge.*n°|skid|secret|seri(e|al)|tracab|\bcode ?apv\b|apprentissage apv|transpond|code[ _]verrou|\bidentity\b|code_ide|pswtag""")

        /**
         * A value that names a car, a key or a part in a read that is not an identity read (the
         * UCH's «N°DuDernierBadgeAuthentifié», «N°badge_UtiliséEnML», 21 14's «PPINJSkId»): kept
         * out unless the block's identities are on.
         */
        fun isIdentity(name: String): Boolean = IDENTITY.containsMatchIn(EngineWatchClient.fold(name))

        /**
         * The key's and the immobiliser's secrets inside reads that are asked, by their DDT names
         * (folded): 2108's «Code APV» and «VSC PSWTag» (the transponder's password), 21AA's
         * «Code verrou _84» (the steering lock's code), 216F's «SSPP Code apprentissage APV».
         * Checked on every item of UCH_84_J84_05_00, the climate's and the S3000's wider than a
         * flag (2026-12-17). Their flags («Code APV_Reconnu», «Code verrou mauvais») are not
         * the code and stay; the transponder ids (2108 «Code_IDE», 21A9) are identities.
         */
        val SECRET_ITEMS = setOf("code apv", "vsc pswtag", "code verrou _84", "sspp code apprentissage apv")

        /** Never written, whatever the switches (owner's call 2026-12-17, as [SECRET]). */
        fun isSecretItem(name: String): Boolean = EngineWatchClient.fold(name) in SECRET_ITEMS

        fun esc(s: String): String = s.replace("\\", "\\\\").replace(";", "\\;").replace("=", "\\=")

        /** A line's pairs back (the site's reader): `a=1; b\;c=2` -> [a=1, b;c=2]. */
        fun pairs(line: String): List<Pair<String, String>> {
            val body = line.substringAfter(": ")
            val out = ArrayList<Pair<String, String>>()
            val k = StringBuilder(); val v = StringBuilder()
            var inV = false; var i = 0
            while (i < body.length) {
                val c = body[i]
                when {
                    c == '\\' && i + 1 < body.length -> { (if (inV) v else k).append(body[i + 1]); i++ }
                    c == '=' && !inV -> inV = true
                    c == ';' -> { out += k.toString().trim() to v.toString().trim(); k.clear(); v.clear(); inV = false }
                    else -> (if (inV) v else k).append(c)
                }
                i++
            }
            if (k.isNotEmpty()) out += k.toString().trim() to v.toString().trim()
            return out
        }
    }
}

/**
 * The rest of a block's `21 xx` reads, one each turn ([next]) beside a client's own (the climate,
 * the UCH): its DDT file's reads but [own] (the client's) and, unless [readIds], the identities
 * ([ParamLog.PRIVATE]). Nothing leaves the rotation by itself: a silence or a refusal is a line in
 * the log, and the owner switches the block off if it bothers him (owner 2026-12-17: no crutches).
 * Each reply decoded into [log]. Pure: ReadRotationTest.
 */
class ReadRotation(
    private val reads: () -> List<ua.megaopen.companion.ddt.Ddt.Request>,
    private val own: Set<String>,
    private val ecu: String,
    /** «Опитування блоків» › the block's identities: off (the default), they are not in the rotation. */
    private val readIds: () -> Boolean = { false },
) {
    val log = ParamLog(ecu, readIds = readIds)
    private var at = 0

    private val ownUp = own.map { it.uppercase() }.toSet()

    private fun list() = reads().filter {
        it.bytes.length == 4 && it.bytes.startsWith("21") && it.bytes.uppercase() !in ownUp && !ParamLog.isSecret(it.bytes) &&
            (readIds() || !ParamLog.isPrivate(it.bytes))
    }

    /** The next read in turn, null when the file has none. */
    fun next(): ua.megaopen.companion.ddt.Ddt.Request? = list().takeIf { it.isNotEmpty() }?.let { it[at++ % it.size] }
        // the identities' switch can go off between list() and here: never hand one out then
        ?.takeIf { !ParamLog.isSecret(it.bytes) && (readIds() || !ParamLog.isPrivate(it.bytes)) }

    /** [q]'s reply at [now]: its lines for the log (a refusal or a silence too, [ParamLog.note]: new, or every 5 min). */
    fun done(q: ua.megaopen.companion.ddt.Ddt.Request, r: ua.megaopen.companion.diag.DiagReply, now: Long): List<String> {
        if (r is ua.megaopen.companion.diag.DiagReply.Negative) return log.note(q.bytes, "$ecu ${q.bytes}: refused (7F %02X)".format(r.nrc), now)
        if (r is ua.megaopen.companion.diag.DiagReply.Timeout) return log.note(q.bytes, "$ecu ${q.bytes}: no answer", now)
        val b = (r as? ua.megaopen.companion.diag.DiagReply.Ok)?.bytes ?: return emptyList()
        if (b.size < 2 || b[0].toInt() and 0xFF != 0x61 || b[1].toInt() and 0xFF != q.bytes.substring(2).toInt(16)) return emptyList()
        return log.lines(q.bytes, DdtDecode.decode(b, q), now)
    }

    /** The client's own read [reqHex] (decoded by the file when it has it) to [log] as well. */
    fun own(reqHex: String, r: ua.megaopen.companion.diag.DiagReply, now: Long): List<String> {
        val q = reads().firstOrNull { it.bytes.equals(reqHex, ignoreCase = true) } ?: return emptyList()
        val b = (r as? ua.megaopen.companion.diag.DiagReply.Ok)?.bytes ?: return emptyList()
        return log.lines(reqHex, DdtDecode.decode(b, q), now)
    }

    fun reset() = log.reset()
}
