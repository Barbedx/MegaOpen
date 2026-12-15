package ua.megaopen.companion.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * A made-up board behind [BoardFlash.Port], as mo-protocol-2.0.md §4-6 has it: a main image
 * that restarts into recovery on `REBOOT 1`, a recovery image that takes OTA_BEGIN / CHUNK /
 * END and boots what it wrote. Restarts take [rebootMs] of [scope]'s (virtual) time, with no
 * session meanwhile. [after] says how the written image behaves.
 */
class FakeMoBoard(private val scope: CoroutineScope, var fw: String, var image: String = Mo.IMAGE_MAIN,
                  val slot: Int = 3 shl 20, val rebootMs: Long = 4_000) : BoardFlash.Port {
    enum class After { Starts, DoesNotStart, OtherVersion, NeverBack, NewProto }

    var after = After.Starts
    /** The version the written image says it is. */
    var newFw = ""
    /** The release tags: the running main's, and the written image's. */
    var tag = ""
    var newTag = ""
    var why = ""
    var mainValid = true
    private var token: Any? = Any()
    /** The session up speaks another protocol: the app closed it, [foreign] says what it was. */
    private var otherProto = false

    val asked = ArrayList<Int>()
    /** Chunk offsets to drop once each, as if the frame never arrived: no RESULT. */
    val lose = HashSet<Int>()
    /** Chunk offsets to answer once each with a refusal of this code. */
    val refuse = HashMap<Int, Int>()
    /** REBOOT 1 answered with this instead of ok. */
    var rebootCode = Mo.OK
    var beginBusyOnce = false
    /** REBOOT 1 done, its answer lost on the way (a busy host missed it). */
    var loseRebootAnswer = false
    /** Chunk offsets where the USB link breaks (once each): the call fails, the recovery restarts. */
    val breakAt = ArrayList<Int>()
    var breaks = 0
    var badShaAtEnd = false
    var inFlight = 0
    var maxInFlight = 0
    var chunks = 0

    private var open = false
    private var size = 0
    private var sha = ByteArray(0)
    private val got = ByteArrayOutputStream()
    val written: ByteArray get() = got.toByteArray()

    override fun current(): Pair<Any, Mo.Hello>? = if (otherProto) null else token?.let { it to hello() }
    override fun foreign(): Pair<Any, Mo.Hello>? = if (otherProto) token?.let { it to hello() } else null

    fun hello(): Mo.Hello = Mo.hello(JSONObject().put("proto", Frames.PROTO).put("fw", fw).put("tag", if (image == Mo.IMAGE_RECOVERY) "" else tag).put("image", image)
        .put("why", if (image == Mo.IMAGE_RECOVERY) why else "").put("main", mainValid)
        .put("caps", JSONArray(if (image == Mo.IMAGE_RECOVERY) listOf("ota") else listOf("can", "ring", "bb", "diag"))))

    private fun restart(then: () -> Unit) {
        token = null
        open = false
        scope.launch {
            delay(rebootMs)
            then()
            token = Any()
        }
    }

    private fun r(type: Int, code: Int, arg: Long = 0) = Mo.Result(type, code, arg)

    /**
     * Each write takes its own time before its bytes reach the board (as `LinkSession`'s writes
     * from the IO threads do): 0..4 ms, varying from one request to the next. Requests written
     * concurrently then arrive in another order than they were asked in.
     */
    var writeJitter = false
    private var writes = 0
    /** The chunk offsets in the order they reached the board. */
    val arrivals = ArrayList<Int>()
    /** Chunks refused `ota_offset` because another one arrived first. */
    var outOfOrder = 0

    private suspend fun write() {
        val n = writes++
        if (writeJitter) delay(longArrayOf(4, 0, 3, 1, 2)[n % 5])
    }

    private fun arrive(type: Int, payload: ByteArray): Boolean {
        if (type != Frames.OTA_CHUNK) return false
        val off = (0 until 4).fold(0) { a, i -> a or ((payload[i].toInt() and 0xFF) shl (8 * i)) }
        if (breakAt.remove(off)) {
            // The link breaks under this chunk; the recovery restarts itself (its deaf-link or
            // OTA timeout) and comes back, the half-written slot invalid.
            breaks++
            restart { image = Mo.IMAGE_RECOVERY; why = "manual"; mainValid = false }
            throw java.io.IOException("link gone")
        }
        arrivals += off
        return lose.remove(off)
    }

    override suspend fun result(type: Int, payload: ByteArray, timeoutMs: Long): Mo.Result {
        if (token == null) throw java.io.IOException("no link")
        asked += type
        inFlight++
        maxInFlight = maxOf(maxInFlight, inFlight)
        try {
            write()
            if (arrive(type, payload)) { chunks++; delay(timeoutMs); throw Mo.TimedOut() }
            val r = answer(type, payload)
            if (type == Frames.REBOOT && loseRebootAnswer) { delay(timeoutMs); throw Mo.TimedOut() }
            delay(5)          // the answer back
            return r
        } finally {
            inFlight--
        }
    }

    override suspend fun post(type: Int, payload: ByteArray, timeoutMs: Long): BoardFlash.Sent {
        if (token == null) throw java.io.IOException("no link")
        asked += type
        inFlight++
        maxInFlight = maxOf(maxInFlight, inFlight)
        write()                // written when post returns: in the order posted
        val lost = arrive(type, payload)
        if (lost) chunks++
        val r = if (lost) null else answer(type, payload)
        var counted = true
        fun done() { if (counted) { counted = false; inFlight-- } }
        return object : BoardFlash.Sent {
            override suspend fun result(): Mo.Result {
                try {
                    if (r == null) { delay(timeoutMs); throw Mo.TimedOut() }
                    delay(5)
                    return r
                } finally {
                    done()
                }
            }
            override fun cancel() = done()
        }
    }

    private fun answer(type: Int, p: ByteArray): Mo.Result {
        val recovery = image == Mo.IMAGE_RECOVERY
        when (type) {
            Frames.REBOOT -> {
                val to = p[0].toInt()
                return when {
                    to == Mo.TO_RECOVERY && !recovery -> {
                        if (rebootCode != Mo.OK) return r(type, rebootCode)
                        restart { image = Mo.IMAGE_RECOVERY; why = "manual" }
                        r(type, Mo.OK)
                    }
                    to == Mo.TO_MAIN && recovery -> {
                        if (!mainValid) return r(type, Mo.NO_MAIN)
                        restart { image = Mo.IMAGE_MAIN; why = "" }
                        r(type, Mo.OK)
                    }
                    else -> r(type, Mo.STATE)
                }
            }
            Frames.OTA_BEGIN, Frames.OTA_CHUNK, Frames.OTA_END, Frames.OTA_ABORT -> if (!recovery) return r(type, Mo.NO_CAP)
        }
        val u32 = { at: Int -> (0 until 4).fold(0L) { a, i -> a or ((p[at + i].toLong() and 0xFF) shl (8 * i)) } }
        return when (type) {
            Frames.OTA_BEGIN -> {
                if (open && beginBusyOnce) { beginBusyOnce = false; return r(type, Mo.BUSY) }
                beginBusyOnce = false
                val n = u32(0)
                if (n == 0L || n > slot) return r(type, Mo.OTA_SIZE, slot.toLong())
                open = true
                size = n.toInt()
                sha = p.copyOfRange(4, 36)
                got.reset()
                mainValid = false            // the slot is being overwritten
                r(type, Mo.OK, slot.toLong())
            }
            Frames.OTA_CHUNK -> {
                chunks++
                val off = u32(0).toInt()
                refuse.remove(off)?.let { return r(type, it) }
                if (!open) return r(type, Mo.STATE)
                if (off != got.size()) { outOfOrder++; return r(type, Mo.OTA_OFFSET, got.size().toLong()) }
                if (off + p.size - 4 > size) return r(type, Mo.OTA_SIZE, slot.toLong())
                got.write(p, 4, p.size - 4)
                r(type, Mo.OK, got.size().toLong())
            }
            Frames.OTA_END -> {
                if (!open) return r(type, Mo.STATE)
                open = false
                if (got.size() != size) return r(type, Mo.OTA_SHORT, got.size().toLong())
                val have = MessageDigest.getInstance("SHA-256").digest(got.toByteArray())
                if (badShaAtEnd || !have.contentEquals(sha)) return r(type, Mo.OTA_SHA)
                when (after) {
                    After.Starts -> restart { image = Mo.IMAGE_MAIN; fw = newFw; tag = newTag; mainValid = true; why = "" }
                    After.OtherVersion -> restart { image = Mo.IMAGE_MAIN; mainValid = true; why = "" }
                    After.DoesNotStart -> restart { image = Mo.IMAGE_RECOVERY; why = "crashes"; mainValid = true }
                    After.NeverBack -> { token = null }
                    After.NewProto -> restart { image = Mo.IMAGE_MAIN; fw = newFw; mainValid = true; why = ""; otherProto = true }
                }
                r(type, Mo.OK)
            }
            Frames.OTA_ABORT -> { open = false; r(type, Mo.OK) }
            else -> r(type, Mo.NO_CAP)
        }
    }
}
