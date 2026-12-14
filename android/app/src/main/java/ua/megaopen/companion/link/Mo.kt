package ua.megaopen.companion.link

import org.json.JSONObject

/**
 * The payloads of link protocol 3 (docs/design/mo-protocol-2.0.md) that this app sends and
 * reads for the board's update, its rings and its blackbox: byte for byte as the contract,
 * little-endian, no padding. Pure: unit-tested in MoTest against the contract's §18 vectors.
 * The frame around them is [Frames].
 */
object Mo {
    /** A request with no answer in its time ([LinkSession.call]): the board may not have seen it. */
    class TimedOut : java.io.IOException("timeout")

    // ---- RESULT codes (§15) ---------------------------------------------------------------
    const val OK = 0
    const val BAD = 1
    const val BUSY = 2
    const val NO_CAP = 3
    const val RANGE = 4
    const val GONE = 5
    const val STATE = 6
    const val OTA_OFFSET = 7
    const val OTA_SIZE = 8
    const val OTA_SHA = 9
    const val OTA_IMAGE = 10
    const val OTA_SHORT = 11
    const val FLASH = 12
    const val SIG_UNKNOWN = 13
    const val NO_MAIN = 14
    const val NO_SLOT = 15

    private val NAMES = arrayOf("ok", "bad", "busy", "no_cap", "range", "gone", "state", "ota_offset", "ota_size",
        "ota_sha", "ota_image", "ota_short", "flash", "sig_unknown", "no_main", "no_slot")

    /** The code's name, as the app's strings say it (`e.mo_<name>`); an unknown one "code_N". */
    fun codeName(code: Int): String = NAMES.getOrNull(code) ?: "code_$code"

    // ---- REBOOT (§4) ----------------------------------------------------------------------
    const val TO_NORMAL = 0
    const val TO_RECOVERY = 1
    const val TO_MAIN = 2

    fun reboot(to: Int): ByteArray = byteArrayOf(to.toByte())

    // ---- OTA into recovery (§6) -----------------------------------------------------------
    /** The most data bytes in one OTA_CHUNK (1024 less the offset). */
    const val OTA_CHUNK_MAX = 1020
    /** Chunks the app may have out without their RESULT. */
    const val OTA_WINDOW = 8

    fun otaBegin(size: Int, sha256: ByteArray): ByteArray {
        require(sha256.size == 32) { "sha256 ${sha256.size}" }
        return W(36).u32(size.toLong()).bytes(sha256).done()
    }

    fun otaChunk(offset: Int, data: ByteArray, from: Int = 0, n: Int = data.size - from): ByteArray {
        require(n in 1..OTA_CHUNK_MAX) { "chunk $n" }
        return W(4 + n).u32(offset.toLong()).bytes(data, from, n).done()
    }

    // ---- rings (§8) -----------------------------------------------------------------------
    const val RING_CAN = 0
    const val RING_LOG = 1

    fun ringStat(ring: Int): ByteArray = byteArrayOf(ring.toByte())

    fun ringPull(ring: Int, seg: Long, offset: Long, maxBytes: Long = 0): ByteArray =
        W(16).u8(ring).u8(0).u16(0).u32(seg).u32(offset).u32(maxBytes).done()

    fun ringAck(ring: Int, seg: Long): ByteArray = W(8).u8(ring).u8(0).u16(0).u32(seg).done()

    // ---- blackbox (§9) --------------------------------------------------------------------
    fun bbPull(slot: Int, seq: Long, offset: Long, maxBytes: Long = 0): ByteArray =
        W(16).u8(slot).u8(0).u16(0).u32(seq).u32(offset).u32(maxBytes).done()

    fun bbAck(slot: Int, seq: Long): ByteArray = W(8).u8(slot).u8(0).u16(0).u32(seq).done()

    // ---- SIG_SET (§13), here for the contract's vector ------------------------------------
    class Sig(val name: String, val clear: Boolean = false, val value: Int = 0)

    fun sigSet(entries: List<Sig>): ByteArray {
        require(entries.size in 1..32) { "entries ${entries.size}" }
        val parts = entries.map { it.name.toByteArray(Charsets.UTF_8).also { n -> require(n.size in 1..31) { "name ${it.name}" } } }
        val w = W(parts.sumOf { 1 + it.size + 5 })
        entries.forEachIndexed { i, e ->
            w.u8(parts[i].size).bytes(parts[i]).u8(if (e.clear) 1 else 0).u32(e.value.toLong() and 0xFFFFFFFFL)
        }
        return w.done()
    }

    // ---- what the board sends -------------------------------------------------------------

    /** RESULT `8F`: [type] of the request answered, [code] (§15), [arg]. */
    data class Result(val type: Int, val code: Int, val arg: Long) {
        val ok: Boolean get() = code == OK
        val name: String get() = codeName(code)
    }

    fun result(p: ByteArray): Result? {
        if (p.size < 8) return null
        val r = R(p)
        val type = r.u8()
        val code = r.u8()
        r.u16()
        return Result(type, code, r.u32())
    }

    /** RING_INFO `E2`. */
    data class RingInfo(val ring: Int, val small: Boolean, val oldest: Long, val newest: Long, val newestLen: Long,
                        val lost: Long, val lostFrames: Long, val ackedUpTo: Long)

    fun ringInfo(p: ByteArray): RingInfo? {
        if (p.size < 28) return null
        val r = R(p)
        val ring = r.u8()
        val flags = r.u8()
        r.u16()
        return RingInfo(ring, flags and 1 != 0, r.u32(), r.u32(), r.u32(), r.u32(), r.u32(), r.u32())
    }

    /** RING_DATA `E3`: [bytes] at [offset] of segment [seg]; [closed]: the segment will not grow. */
    class RingData(val ring: Int, val closed: Boolean, val seg: Long, val offset: Long, val bytes: ByteArray)

    fun ringData(p: ByteArray): RingData? {
        if (p.size < 12) return null
        val r = R(p)
        val ring = r.u8()
        val flags = r.u8()
        r.u16()
        val seg = r.u32()
        val off = r.u32()
        return RingData(ring, flags and 1 != 0, seg, off, p.copyOfRange(12, p.size))
    }

    /** One BB_INFO slot. [state]: 0 empty, 1 erasing, 2 writing, 3 dumped, 4 taken. */
    data class BbSlot(val slot: Int, val state: Int, val event: Int, val seq: Long, val boot: Long, val wall: Long,
                      val upMs: Long, val dataLen: Long, val crc32: Long) {
        val dumped: Boolean get() = state == BB_DUMPED
        /** The event's name: eng181, eng551, menu, app. */
        val eventName: String get() = when (event) { 1 -> "eng181"; 2 -> "eng551"; 3 -> "menu"; 4 -> "app"; else -> "ev$event" }
        /** Bytes BB_PULL returns: the 64-byte header, then the data. */
        val pullLen: Long get() = BB_HEADER + dataLen
    }

    const val BB_DUMPED = 3
    const val BB_TAKEN = 4
    const val BB_HEADER = 64L

    fun bbInfo(p: ByteArray): List<BbSlot>? {
        if (p.size < 4) return null
        val n = p[0].toInt() and 0xFF
        if (p.size < 4 + 28 * n) return null
        val r = R(p, 4)
        return List(n) {
            val slot = r.u8()
            val state = r.u8()
            val event = r.u8()
            r.u8()
            BbSlot(slot, state, event, r.u32(), r.u32(), r.u32(), r.u32(), r.u32(), r.u32())
        }
    }

    /** BB_DATA `E6`. */
    class BbData(val slot: Int, val offset: Long, val bytes: ByteArray)

    fun bbData(p: ByteArray): BbData? {
        if (p.size < 8) return null
        val r = R(p)
        val slot = r.u8()
        r.u8()
        r.u16()
        return BbData(slot, r.u32(), p.copyOfRange(8, p.size))
    }

    /**
     * The board's HELLO_ACK in protocol 3 (§3): the keys the app acts on. Forgiving: a key
     * left out reads as its "nothing".
     */
    data class Hello(
        val proto: Int, val fw: String, val build: String, val name: String,
        val boot: Long, val reset: String, val image: String, val why: String, val crashes: Int,
        val mainValid: Boolean, val caps: Set<String>, val rings: List<Ring>, val bbDumped: Int, val lastWords: Int,
    ) {
        val recovery: Boolean get() = image == IMAGE_RECOVERY
        fun ring(id: Int): Ring? = rings.firstOrNull { it.id == id }
    }

    data class Ring(val id: Int, val name: String, val seg: Long, val size: Long, val small: Boolean,
                    val oldest: Long, val newest: Long, val lost: Long, val lostFrames: Long)

    const val IMAGE_MAIN = "main"
    const val IMAGE_RECOVERY = "recovery"

    fun hello(j: JSONObject): Hello {
        val caps = j.optJSONArray("caps")
        val rings = j.optJSONArray("rings")
        return Hello(
            proto = j.optInt("proto"), fw = j.optString("fw"), build = j.optString("build"), name = j.optString("name"),
            boot = j.optLong("boot"), reset = j.optString("reset"), image = j.optString("image", IMAGE_MAIN),
            why = j.optString("why"), crashes = j.optInt("crashes"), mainValid = j.optBoolean("main", true),
            caps = (0 until (caps?.length() ?: 0)).map { caps!!.optString(it) }.toSet(),
            rings = (0 until (rings?.length() ?: 0)).mapNotNull { rings!!.optJSONObject(it) }.map {
                Ring(it.optInt("id"), it.optString("name"), it.optLong("seg"), it.optLong("size"), it.optBoolean("small"),
                    it.optLong("oldest"), it.optLong("newest"), it.optLong("lost"), it.optLong("lostFrames"))
            },
            bbDumped = j.optJSONObject("bb")?.optInt("dumped") ?: 0,
            lastWords = j.optInt("lw"),
        )
    }

    // ---- little-endian writer / reader ----------------------------------------------------

    private class W(n: Int) {
        private val b = ByteArray(n)
        private var at = 0
        fun u8(v: Int) = apply { b[at++] = v.toByte() }
        fun u16(v: Int) = apply { u8(v); u8(v shr 8) }
        fun u32(v: Long) = apply { u8(v.toInt()); u8((v shr 8).toInt()); u8((v shr 16).toInt()); u8((v shr 24).toInt()) }
        fun bytes(d: ByteArray, from: Int = 0, n: Int = d.size - from) = apply { System.arraycopy(d, from, b, at, n); at += n }
        fun done(): ByteArray { check(at == b.size) { "wrote $at of ${b.size}" }; return b }
    }

    private class R(private val b: ByteArray, private var at: Int = 0) {
        fun u8(): Int = b[at++].toInt() and 0xFF
        fun u16(): Int = u8() or (u8() shl 8)
        fun u32(): Long = (u16().toLong()) or (u16().toLong() shl 16)
    }
}
