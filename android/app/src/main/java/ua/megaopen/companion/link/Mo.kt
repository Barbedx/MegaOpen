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

    // ---- FACTORY (§4b) --------------------------------------------------------------------
    /** FACTORY's payload: the word itself, so no stray frame wipes a board. */
    val FACTORY_WORD: ByteArray = "factory".toByteArray(Charsets.US_ASCII)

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

    // ---- CAN live stream (§7) -------------------------------------------------------------
    const val BUS_CAN_A = 1
    const val BUS_PANEL = 2
    /** CAN_START flags bit 0: the frames the board itself sent on CAN A too (flagged TX). */
    const val CAN_WITH_TX = 1
    /** Records in one CAN_FRAMES batch at most. */
    const val CAN_BATCH_MAX = 56

    fun canStart(buses: Int, flags: Int = 0, batchMs: Int = 0): ByteArray {
        require(buses in 1..3) { "buses $buses" }
        require(batchMs == 0 || batchMs in 5..100) { "batchMs $batchMs" }
        return W(4).u8(buses).u8(flags).u16(batchMs).done()
    }

    /**
     * One CAN_FRAMES record: [w] the id word (`id | bus<<29 | ext<<31`, as CapFormat.h), [tUs] the
     * board's uptime in µs, [tx] sent by the board, [rtr], [len] and [data] (8 bytes, unused 0).
     */
    class CanRec(val tUs: Long, val w: Long, val len: Int, val tx: Boolean, val rtr: Boolean, val data: ByteArray) {
        val id: Long get() = w and 0x1FFFFFFFL
        val bus: Int get() = (w shr 29 and 3).toInt()
        val ext: Boolean get() = w and 0x80000000L != 0L
    }

    /** CAN_FRAMES `E0`: batch [seq] (the frame's chan), [dropped] since START (cumulative), the records. */
    class CanBatch(val seq: Int, val baseUs: Long, val dropped: Long, val recs: List<CanRec>)

    fun canFrames(seq: Int, p: ByteArray): CanBatch? {
        if (p.size < 16) return null
        val r = R(p)
        val base = r.u32() or (r.u32() shl 32)
        val dropped = r.u32()
        val n = r.u16()
        r.u16()
        if (n > CAN_BATCH_MAX || p.size < 16 + 18 * n) return null
        val recs = List(n) {
            val dt = r.u32()
            val w = r.u32()
            val len = r.u8()
            val flags = r.u8()
            val data = p.copyOfRange(16 + 18 * it + 10, 16 + 18 * it + 18)
            r.skip(8)
            CanRec(base + dt, w, minOf(len, 8), flags and 1 != 0, flags and 2 != 0, data)
        }
        return CanBatch(seq, base, dropped, recs)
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

    // ---- diagnostic request (§10) ---------------------------------------------------------
    /** DIAG_RESP status. */
    const val DIAG_OK = 0
    const val DIAG_NEGATIVE = 1
    const val DIAG_TIMEOUT = 2
    const val DIAG_REFUSED = 3
    const val DIAG_BAD = 4
    /** Request bytes in one DIAG_REQ at most; reply bytes in all DIAG_RESP frames at most. */
    const val DIAG_REQ_MAX = 1012
    const val DIAG_REPLY_MAX = 4095
    const val DIAG_TIMEOUT_MIN = 100
    const val DIAG_TIMEOUT_MAX = 5000

    /** The refusal codes of DIAG_RESP `refused` (§10), the app's text `e.<name>`. */
    const val OBD_BUSY = 1
    const val OBD_QUIET = 2
    const val OBD_FAULT = 3
    const val OBD_TX = 4
    const val OBD_PARAM = 6
    const val OBD_ADDR = 7
    const val OBD_NEVER = 8
    const val OBD_ARM = 9
    const val OBD_MOVING = 10
    const val OBD_OFF = 11
    const val OBD_MEM = 12
    const val OBD_KEY_OFF = 13

    private val OBD_NAMES = arrayOf("", "obd_busy", "obd_quiet", "obd_fault", "obd_tx", "obd_trial", "obd_param",
        "obd_addr", "obd_never", "obd_arm", "obd_moving", "obd_off", "obd_mem", "obd_key_off")

    /** A refusal's name (`obd_busy`, ...); an unknown one "obd_N". */
    fun obdName(code: Int): String = OBD_NAMES.getOrNull(code)?.takeIf { it.isNotEmpty() } ?: "obd_$code"

    /**
     * DIAG_REQ `70`: [req] (SID first, no PCI) to [tx]; [rx] 0 = the pair table's; [timeoutMs] 0 =
     * the board's 1000, else 100..5000.
     */
    fun diagReq(tx: Int, req: ByteArray, rx: Int = 0, timeoutMs: Int = 0): ByteArray {
        require(req.size in 1..DIAG_REQ_MAX) { "request ${req.size}" }
        require(timeoutMs == 0 || timeoutMs in DIAG_TIMEOUT_MIN..DIAG_TIMEOUT_MAX) { "timeout $timeoutMs" }
        return W(12 + req.size).u32(tx.toLong()).u32(rx.toLong()).u16(timeoutMs).u16(req.size).bytes(req).done()
    }

    /** A whole DIAG_RESP: [status], [code] (the NRC or the refusal), [respId] (0 none), [bytes] the reply. */
    class DiagResp(val status: Int, val code: Int, val respId: Long, val bytes: ByteArray)

    /**
     * The DIAG_RESP frames of one request, put together: [take] each frame's payload in order;
     * it returns the whole reply on the `FIN` frame, null before. A frame that does not fit
     * (short, offset or total out of range, total changed) throws IllegalStateException.
     */
    class DiagAsm {
        private var buf: ByteArray? = null
        private var got = 0

        fun take(p: ByteArray, fin: Boolean): DiagResp? {
            check(p.size >= 12) { "DIAG_RESP ${p.size}" }
            val r = R(p)
            val status = r.u8()
            val code = r.u8()
            val total = r.u16()
            val off = r.u16()
            r.u16()
            val respId = r.u32()
            val n = p.size - 12
            check(total <= DIAG_REPLY_MAX) { "total $total" }
            val b = buf ?: ByteArray(total).also { buf = it }
            check(b.size == total) { "total changed" }
            check(off == got && off + n <= total) { "offset $off" }
            System.arraycopy(p, 12, b, off, n)
            got += n
            if (!fin) return null
            check(got == total) { "short: $got of $total" }
            return DiagResp(status, code, respId, b)
        }

        /** The reply's bytes zeroed, whole or not (LockSigns: a key secret is among them). */
        fun wipe() { buf?.fill(0) }
    }

    // ---- ELM channel (§11) ----------------------------------------------------------------
    /** The client's bytes in one ELM_IN frame at most. */
    const val ELM_IN_MAX = 1024

    // ---- SIG_SET (§13) --------------------------------------------------------------------
    /** Entries in one SIG_SET at most. */
    const val SIG_MAX = 32
    /** A signal name's bytes at most. */
    const val SIG_NAME_MAX = 31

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
        /** The event's name: eng181, eng551, menu, app, sleep (the car went to sleep: the ring before the power goes). */
        val eventName: String get() = when (event) { 1 -> "eng181"; 2 -> "eng551"; 3 -> "menu"; 4 -> "app"; 5 -> "sleep"; else -> "ev$event" }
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
        /** The release tag the main was built for ("v2.0.0-rc2"); "" for a local build and in recovery. */
        val tag: String = "",
        val boot: Long, val upMs: Long, val reset: String, val image: String, val why: String, val crashes: Int,
        val mainValid: Boolean, val caps: Set<String>, val rings: List<Ring>, val bbDumped: Int, val lastWords: Int,
    ) {
        val recovery: Boolean get() = image == IMAGE_RECOVERY
        fun ring(id: Int): Ring? = rings.firstOrNull { it.id == id }
    }

    data class Ring(val id: Int, val name: String, val seg: Long, val size: Long, val small: Boolean,
                    val oldest: Long, val newest: Long, val lost: Long, val lostFrames: Long)

    const val IMAGE_MAIN = "main"
    const val IMAGE_RECOVERY = "recovery"

    /**
     * HELLO_ACK's payload as JSON: UTF-8 with bad bytes replaced (a board's name is its own
     * bytes), and an empty object for a payload that is no JSON.
     */
    fun helloJson(p: ByteArray): JSONObject =
        try { JSONObject(String(p, Charsets.UTF_8)) } catch (e: Exception) { JSONObject() }

    fun hello(j: JSONObject): Hello {
        val caps = j.optJSONArray("caps")
        val rings = j.optJSONArray("rings")
        return Hello(
            proto = j.optInt("proto"), fw = j.optString("fw"), build = j.optString("build"), name = j.optString("name"),
            tag = j.optString("tag"),
            boot = j.optLong("boot"), upMs = j.optLong("upMs"), reset = j.optString("reset"), image = j.optString("image", IMAGE_MAIN),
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

    // ---- KNOB (§14) and LEDS (§14) --------------------------------------------------------
    const val KNOB_RIGHT = 0
    const val KNOB_LEFT = 1
    const val KNOB_TURN = 0
    const val KNOB_PRESS = 1
    const val KNOB_RELEASE = 2
    const val KNOB_CLICK = 3
    const val KNOB_HOLD = 4
    const val KNOB_REC = 8
    const val KNOB_MAX = 16

    /**
     * One knob event: [knob] 0 right / 1 left, [kind] (KNOB_*), [detents] (turns: + clockwise),
     * [action] the board's `Keys::Action` it fired (0 none: the board did nothing for it), [tMs] the board's uptime.
     */
    data class KnobEv(val knob: Int, val kind: Int, val detents: Int, val action: Int, val tMs: Long)

    /** A KNOB frame's records, oldest first; null for a payload that is not 1..16 whole records. */
    fun knobs(p: ByteArray): List<KnobEv>? {
        if (p.isEmpty() || p.size % KNOB_REC != 0 || p.size / KNOB_REC > KNOB_MAX) return null
        val r = R(p)
        return List(p.size / KNOB_REC) { KnobEv(r.u8(), r.u8(), r.u8().toByte().toInt(), r.u8(), r.u32()) }
    }

    const val LEDS_RIGHT = 1
    const val LEDS_LEFT = 2
    const val LED_HAND_BACK = 0
    const val LED_SOLID = 1
    const val LED_PER_LED = 2
    const val LED_BLINK = 3
    const val LED_PULSE = 4
    const val LED_ZONE_MAX = 8
    const val LED_MS_MIN = 100
    const val LED_MS_MAX = 60_000

    /** LEDS (§14); colours as 0xRRGGBB: none for a hand-back, one for solid / blink / pulse, 1..8 for per-LED. */
    fun leds(knobs: Int, mode: Int, durationMs: Int, vararg rgb: Int): ByteArray {
        require(knobs in 1..3) { "knobs $knobs" }
        when (mode) {
            LED_HAND_BACK -> require(rgb.isEmpty()) { "a hand-back takes no colours" }
            LED_SOLID, LED_BLINK, LED_PULSE -> require(rgb.size == 1) { "mode $mode takes one colour" }
            LED_PER_LED -> require(rgb.size in 1..LED_ZONE_MAX) { "colours ${rgb.size}" }
            else -> throw IllegalArgumentException("mode $mode")
        }
        val ms = if (mode == LED_HAND_BACK) 0 else durationMs.coerceIn(LED_MS_MIN, LED_MS_MAX)
        val w = W(5 + 3 * rgb.size).u8(knobs).u8(mode).u16(ms).u8(rgb.size)
        for (c in rgb) w.u8(c shr 16).u8(c shr 8).u8(c)
        return w.done()
    }

    // ---- the fog test (§14b) ----------------------------------------------------------------
    const val FOG_STOP = 0
    const val FOG_START = 1
    /** The app is still here; the board ends the test after 3 s without a word. */
    const val FOG_KEEP = 2
    const val FOG_IDLE = 0
    const val FOG_RUNNING = 1

    /**
     * FOG_STAT `F7`: [state] (FOG_IDLE, FOG_RUNNING, 2 starting), [why] the board's `Diag::FogTest::Why`,
     * [periodMs], [tecNow] the CAN controller's transmit errors now, [tec] / [rec] the most in the test,
     * [leftMs], [sent] the board's frames, [uch] the UCH's own, [upc] the UPC's, [upcOn] of them with the
     * front fogs on, [changes] of that bit.
     */
    data class FogStat(val state: Int, val why: Int, val periodMs: Int, val tecNow: Int, val tec: Int, val rec: Int, val leftMs: Int,
                       val sent: Long, val uch: Int, val upc: Int, val upcOn: Int, val changes: Int)

    fun fogStat(p: ByteArray): FogStat? {
        if (p.size < 20) return null
        val r = R(p)
        return FogStat(r.u8(), r.u8(), r.u8(), r.u8(), r.u8(), r.u8(), r.u16(), r.u32(), r.u16(), r.u16(), r.u16(), r.u16())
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
        fun skip(n: Int) { at += n }
    }
}
