package ua.megaopen.companion.diag

import org.json.JSONArray
import org.json.JSONObject

/**
 * The faults of a block pyren reads by flags, not by a list of codes (FAILFLAG: the UCH), as RenScan wrote
 * them in the car file (`poll.flags`, android/renscan/src/diag/flags.ts): bits of the block's `21 xx` replies
 * and two formulas over them. RenScan's page counts by the same formulas, so the numbers are the same.
 * Pure: UchFlagsTest.
 */
class Flags(private val list: List<Flag>, private val same: Map<String, List<String>>, private val unique: List<String>) {
    /** [bits]: the values [on] (the fault is there at all) and [state] (1 now, 2 stored) are over, both postfix. */
    class Flag(val code: String, val name: String, val bits: List<Bits>, val on: List<String>, val state: List<String>)

    /** [len] bits of the reply to [req] from byte [byte] (1 = the reply's service byte), bit [bit] from the MSB. */
    class Bits(val req: String, val byte: Int, val bit: Int, val len: Int) {
        fun of(r: ByteArray): Long? {
            val last = byte - 1 + (bit + len - 1) / 8
            if (last >= r.size) return null
            var v = 0L
            for (i in byte - 1..last) v = v shl 8 or (r[i].toLong() and 0xFF)
            return v shr (7 - (bit + len - 1) % 8) and ((1L shl len) - 1)
        }
    }

    /** One flag that is set: there [now], or only stored. */
    data class Hit(val code: String, val now: Boolean)

    /** [hits], and the flags not set as far as was read, with a reply of theirs missing. */
    class Read(val hits: List<Hit>, val unknown: Set<String>)

    private val all = list.flatMap { f -> f.bits.map { it.req } }.distinct()

    /** Not a read by a local identifier (`21 xx`, all that DDT's UCH files have for these bits): a broken or foreign file. Never asked. */
    val denied: List<String> = all.filterNot(::readsById)

    /** The requests to ask: reads only, and not those the app never lets out (the key's secrets, [KeySecrets]). */
    fun requests(tx: Int): List<String> = all.filter { readsById(it) && !secret(tx, it) }

    private fun readsById(req: String) = ObdReq.hexBytes(req)?.let { it.size == 2 && it[0].toInt() == 0x21 } ?: false

    private fun secret(tx: Int, req: String) = ObdReq.hexBytes(req)?.let { KeySecrets.read(tx, it) } ?: false

    /** The flags by the positive [replies] (request -> reply). A bit not read counts as 0, as on RenScan's page. */
    fun read(tx: Int, replies: Map<String, ByteArray>): Read {
        val hits = ArrayList<Hit>()
        val unknown = HashSet<String>()
        for (f in list) {
            val v = f.bits.map { b -> replies[b.req]?.let(b::of) }
            val at = v.map { it ?: 0L }
            val state = if (eval(f.on, at) == 0L) 0L else eval(f.state, at)
            if (state != 0L) hits += Hit(f.code, state == 1L)
            else if (f.bits.indices.any { v[it] == null && !secret(tx, f.bits[it].req) }) unknown += f.code
        }
        return Read(hits, unknown)
    }

    fun name(code: String): String? = list.firstOrNull { it.code == code }?.name

    /**
     * [code] of the block's list ([codes]: all of it) tells a fault [flags] already show. One there now with its
     * flags only stored is another fault, and stays (RenScan's `repeats`).
     */
    fun repeats(code: String, now: Boolean, codes: List<String>, flags: List<Hit>): Boolean {
        val of = if (codes.all { it == "9500" }) unique else same[code].orEmpty()
        return flags.any { it.code in of && (it.now || !now) }
    }

    companion object {
        /** `poll.flags`; null: none, or one of its formulas is not understood (then no flag is told, rather than a wrong one). */
        fun parse(j: JSONObject?): Flags? = runCatching {
            fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }
            val l = (j ?: return null).getJSONArray("list")
            val same = j.getJSONObject("same")
            val flags = (0 until l.length()).map { i ->
                val f = l.getJSONObject(i)
                val bits = strings(f.getJSONArray("in")).map { b -> b.split(":").let { Bits(it[0], it[1].toInt(), it[2].toInt(), it[3].toInt()) } }
                Flag(f.getString("code"), f.getString("name"), bits, f.getString("on").split(" "), f.getString("state").split(" "))
                    .also { val zero = bits.map { 0L }; eval(it.on, zero); eval(it.state, zero) }
            }
            Flags(flags, same.keys().asSequence().associateWith { strings(same.getJSONArray(it)) }, strings(j.getJSONArray("unique")))
        }.getOrNull()

        /** A formula in postfix: integers, `v0`.. ([v]), the operators, `c a b ?`. */
        internal fun eval(tokens: List<String>, v: List<Long>): Long {
            val st = ArrayDeque<Long>()
            for (t in tokens) {
                if (t[0] == 'v') { st.addLast(v[t.substring(1).toInt()]); continue }
                val n = t.toLongOrNull()
                if (n != null) { st.addLast(n); continue }
                val b = st.removeLast()
                val a = st.removeLast()
                st.addLast(when (t) {
                    "?" -> if (st.removeLast() != 0L) a else b
                    "||" -> if (a != 0L || b != 0L) 1 else 0
                    "&&" -> if (a != 0L && b != 0L) 1 else 0
                    "==" -> if (a == b) 1 else 0
                    "!=" -> if (a != b) 1 else 0
                    "&" -> a and b
                    "#" -> a shr b.toInt() and 1
                    else -> throw IllegalArgumentException(t)
                })
            }
            return st.single()
        }
    }
}
