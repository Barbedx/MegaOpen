package ua.megaopen.companion.capture

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import ua.megaopen.companion.cloud.BoardLogs
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.cloud.RingPlan
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.link.MoUp
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The app's CAN record (megaopen-2.0.md §13, §17.4-5 of mo-protocol-2.0.md), kept in [dir]:
 *
 *  - the board's CAN ring, every closed segment [BoardLogs] pulls ([segment], «Архів»):
 *    `<device>/boot-NNNNN/can-SSSSSS.cap2`, the v2 bytes as the board wrote them;
 *  - the live stream (CAN_START / CAN_FRAMES, «Живий потік», off by default: every frame,
 *    ~15 kB/s): `<device>/boot-NNNNN/live-<ms>.cap`, a v1 capture of CAN A, GAP records where
 *    frames were lost;
 *  - the holes ([CanGaps]) in `gaps.json`, the last data per board in `marks.json`, the two
 *    switches in `capture.json`.
 *
 * `tools/can_dump.py` reads both kinds of file. The oldest files go past [capBytes].
 */
class CanCapture(private val dir: File, private val say: (String) -> Unit, private val capBytes: Long = CAP_BYTES) : BoardLogs.CanSink {
    data class Switches(val ring: Boolean = true, val live: Boolean = false)

    /** What the CAN page shows. */
    data class View(
        val switches: Switches = Switches(),
        /** CAN_START answered ok and the stream runs on this session. */
        val streaming: Boolean = false,
        val batches: Long = 0, val frames: Long = 0,
        /** The board's `dropped` since START, and batches this app missed (seq jumps, its queue full). */
        val dropped: Long = 0, val missed: Long = 0,
        val segments: Long = 0, val bytes: Long = 0,
        val gaps: List<CanGaps.Gap> = emptyList(),
        val error: String = "",
    )

    private val lock = Mutex()
    private val _switches = MutableStateFlow(loadSwitches())
    private val _view = MutableStateFlow(View(switches = _switches.value, gaps = CanGaps.decode(read("gaps.json")), bytes = total()))
    val view: StateFlow<View> = _view
    private val marks = HashMap<String, CanGaps.Mark>().apply { putAll(loadMarks()) }

    fun setRing(on: Boolean) = setSwitches(_switches.value.copy(ring = on))
    fun setLive(on: Boolean) = setSwitches(_switches.value.copy(live = on))

    private fun setSwitches(s: Switches) {
        _switches.value = s
        _view.value = _view.value.copy(switches = s)
        write("capture.json", JSONObject().put("ring", s.ring).put("live", s.live).toString())
        // nothing is recorded now: the next data is not "after a hole"
        if (!s.ring && !s.live) synchronized(marks) { marks.clear(); write("marks.json", "{}") }
    }

    /** Every session (the USB link's, [ua.megaopen.companion.link.Link.mo]): the boot checked, the live stream while «Живий потік» is on. */
    fun start(scope: CoroutineScope, sessions: Flow<MoUp?>) {
        scope.launch {
            sessions.distinctUntilChanged { a, b -> a?.session === b?.session }.collectLatest { up ->
                if (up == null) { _view.value = _view.value.copy(streaming = false); return@collectLatest }
                val bootWall = System.currentTimeMillis() - up.hello.upMs
                try {
                    if (_switches.value.ring || _switches.value.live) seen(Cloud.deviceOf(up.hello.name), up.hello, System.currentTimeMillis())
                    _switches.map { it.live }.distinctUntilChanged().collectLatest { on ->
                        if (on) live({ t, p, ms, take -> up.session.call(t, p, ms, take) }, up.session.can, up.hello, bootWall)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _view.value = _view.value.copy(streaming = false, error = e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    // ---- the ring (BoardLogs) -----------------------------------------------------------

    override fun wanted(): Boolean = _switches.value.ring

    override suspend fun kept(device: String, boot: Long): Map<Long, suspend () -> ByteArray?> = withContext(Dispatchers.IO) {
        val d = File(dir, "$device/${RingPlan.bootDir(boot)}")
        (d.listFiles() ?: emptyArray()).mapNotNull { f ->
            KEPT.matchEntire(f.name)?.let { m ->
                m.groupValues[1].toLong() to suspend { withContext(Dispatchers.IO) { runCatching { f.readBytes() }.getOrNull() } }
            }
        }.toMap()
    }

    override suspend fun segment(device: String, h: Mo.Hello, seg: Long, bytes: ByteArray) {
        val now = System.currentTimeMillis()
        seen(device, h, now)
        val bootWall = now - h.upMs
        val segs = Cap.segments(bytes)
        if (segs.isEmpty()) say("capture: CAN ring segment $seg of boot ${h.boot} is not a v2 segment (${bytes.size} B): kept as it is")
        withContext(Dispatchers.IO) {
            val f = File(dir, "$device/${RingPlan.bootDir(h.boot)}/can-%06d.cap2".format(seg))
            f.parentFile?.mkdirs()
            f.writeBytes(bytes)
        }
        lock.withLock {
            var gaps = _view.value.gaps
            var lastWall: Long? = null
            for (s in segs) {
                val wall = { t: Long -> s.header.wallMs(t) ?: (bootWall + t) }
                for (g in CanGaps.inSegment(device, h.boot, s, wall)) gaps = CanGaps.add(gaps, g)
                s.recs.lastOrNull()?.let { lastWall = wall(it.t) }
            }
            mark(device, h.boot, lastWall ?: now)
            publishGaps(gaps)
            _view.value = _view.value.copy(segments = _view.value.segments + 1)
        }
        prune()
    }

    override suspend fun gap(device: String, h: Mo.Hello, g: RingPlan.Gap) {
        if (g.newBoot) return                     // the boot's own hole, with its time, is [seen]'s
        val now = System.currentTimeMillis()
        lock.withLock {
            publishGaps(CanGaps.add(_view.value.gaps,
                CanGaps.Gap(device, CanGaps.Kind.Overwritten, g.boot, now, now, segments = (g.until ?: g.from) - g.from)))
        }
    }

    // ---- the live stream ----------------------------------------------------------------

    /**
     * The live stream on one session until cancelled (the switch off, the session gone):
     * [batches] collected first, then CAN_START (CAN A, every frame); each batch into the
     * boot's live file; CAN_STOP at the end when the session still stands.
     */
    suspend fun live(port: BoardLogs.Call, batches: Flow<Mo.CanBatch>, h: Mo.Hello, bootWall: Long,
                     now: () -> Long = System::currentTimeMillis) {
        if (h.recovery || "can" !in h.caps) return
        val device = Cloud.deviceOf(h.name)
        if (device.isEmpty()) return
        val f = File(dir, "$device/${RingPlan.bootDir(h.boot)}/live-${now()}.cap")
        val out = withContext(Dispatchers.IO) {
            f.parentFile?.mkdirs()
            BufferedOutputStream(FileOutputStream(f)).also {
                it.write(Cap.encodeHeader1(Cap.Header(mode = Cap.MODE_FULL, boot = h.boot, wallSec = bootWall / 1000,
                    wallAtMs = 0, build = h.build.take(23))))
                it.flush()
            }
        }
        _view.value = _view.value.copy(batches = 0, frames = 0, dropped = 0, missed = 0)
        var prevSeq: Int? = null
        var dropped = 0L
        try {
            coroutineScope {
                val rx = launch(start = CoroutineStart.UNDISPATCHED) {
                    batches.collect { b ->
                        val missed = CanGaps.missed(prevSeq, b.seq)
                        prevSeq = b.seq
                        val before = dropped
                        dropped = maxOf(dropped, b.dropped)
                        val wallMs = bootWall + b.baseUs / 1000
                        withContext(Dispatchers.IO) { write(out, b, b.dropped - before) }
                        lock.withLock {
                            val g = CanGaps.live(device, h.boot, before, b.dropped, missed, wallMs)
                            if (g != null) publishGaps(CanGaps.add(_view.value.gaps, g))
                            if (b.recs.isNotEmpty()) mark(device, h.boot, bootWall + b.recs.last().tUs / 1000)
                            val v = _view.value
                            _view.value = v.copy(batches = v.batches + 1, frames = v.frames + b.recs.size,
                                dropped = b.dropped, missed = v.missed + missed)
                        }
                    }
                }
                val code = result(port, Frames.CAN_START, Mo.canStart(Mo.BUS_CAN_A))
                if (code != Mo.OK) {
                    rx.cancel()
                    _view.value = _view.value.copy(streaming = false, error = "CAN_START: ${Mo.codeName(code)}")
                    say("capture: the board refused the live CAN stream (${Mo.codeName(code)})")
                    return@coroutineScope
                }
                _view.value = _view.value.copy(streaming = true, error = "")
                say("capture: live CAN stream on, into ${f.name}")
            }
        } finally {
            _view.value = _view.value.copy(streaming = false)
            withContext(NonCancellable + Dispatchers.IO) {
                try { out.close() } catch (e: IOException) {}
                withTimeoutOrNull(BoardLogs.ASK_MS) { try { result(port, Frames.CAN_STOP, ByteArray(0)) } catch (e: Exception) {} }
            }
            if (f.length() <= Cap.HEADER_SIZE) f.delete()
        }
    }

    /** One batch as v1 records; a GAP record first for [lost] frames the board did not send. */
    private fun write(out: BufferedOutputStream, b: Mo.CanBatch, lost: Long) {
        val n = b.recs.size + if (lost > 0) 1 else 0
        val buf = ByteArray(n * Cap.REC_SIZE)
        var at = 0
        if (lost > 0) {
            val d = ByteArray(8).also { x -> for (i in 0 until 4) x[i] = (lost shr (8 * i)).toByte() }
            Cap.encodeRec1(Cap.Rec((b.baseUs / 1000) and 0xFFFFFFFFL, 0, 4, Cap.GAP, d), buf, at)
            at += Cap.REC_SIZE
        }
        for (r in b.recs) {
            Cap.encodeRec1(Cap.Rec((r.tUs / 1000) and 0xFFFFFFFFL, r.w, r.len, Cap.FRAME, r.data), buf, at)
            at += Cap.REC_SIZE
        }
        out.write(buf)
        out.flush()                 // the head unit may lose power with the car
    }

    private suspend fun result(port: BoardLogs.Call, type: Int, payload: ByteArray): Int {
        var code = Mo.BAD
        port.call(type, payload, BoardLogs.ASK_MS) { fr ->
            if (fr.type != Frames.RESULT) return@call false
            code = Mo.result(fr.payload)?.code ?: Mo.BAD
            true
        }
        return code
    }

    // ---- the holes ------------------------------------------------------------------------

    /** A board met in [h]'s boot: a hole when the app's last data of it is of another boot. */
    suspend fun seen(device: String, h: Mo.Hello, nowMs: Long) {
        if (device.isEmpty()) return
        lock.withLock {
            val last = synchronized(marks) { marks[device] }
            val g = CanGaps.onBoot(device, last, h.boot, h.upMs, h.reset, nowMs) ?: run {
                if (last == null) mark(device, h.boot, nowMs - h.upMs)
                return
            }
            publishGaps(CanGaps.add(_view.value.gaps, g))
            mark(device, h.boot, g.untilMs)
            say("capture: board ${h.name} ${if (g.kind == CanGaps.Kind.Power) "lost power" else "restarted (${h.reset})"}: " +
                "${g.seconds} s of boot ${g.boot}'s CAN not received")
        }
    }

    private fun mark(device: String, boot: Long, wallMs: Long) {
        val m = synchronized(marks) {
            val old = marks[device]
            if (old != null && old.boot == boot && old.wallMs >= wallMs) return
            marks[device] = CanGaps.Mark(boot, wallMs)
            JSONObject().apply { marks.forEach { (k, v) -> put(k, JSONObject().put("boot", v.boot).put("wall", v.wallMs)) } }.toString()
        }
        write("marks.json", m)
    }

    private fun publishGaps(gaps: List<CanGaps.Gap>) {
        if (gaps == _view.value.gaps) return
        _view.value = _view.value.copy(gaps = gaps)
        write("gaps.json", CanGaps.encode(gaps))
    }

    /** «Очистити» on the page: the list of holes only (the files stay). */
    fun clearGaps() { _view.value = _view.value.copy(gaps = emptyList()); write("gaps.json", "[]") }

    // ---- files ----------------------------------------------------------------------------

    private fun captures(): List<File> = dir.walkTopDown().filter { it.isFile && (it.name.endsWith(".cap2") || it.name.endsWith(".cap")) }.toList()

    private fun total(): Long = captures().sumOf { it.length() }

    /** The oldest files go until the rest fits [capBytes]. */
    private suspend fun prune() = withContext(Dispatchers.IO) {
        val files = captures().sortedBy { it.lastModified() }
        var sum = files.sumOf { it.length() }
        for (f in files) {
            if (sum <= capBytes) break
            sum -= f.length()
            f.delete()
        }
        _view.value = _view.value.copy(bytes = sum)
    }

    private fun loadSwitches(): Switches {
        val j = try { JSONObject(read("capture.json") ?: return Switches()) } catch (e: Exception) { return Switches() }
        return Switches(ring = j.optBoolean("ring", true), live = j.optBoolean("live", false))
    }

    private fun loadMarks(): Map<String, CanGaps.Mark> {
        val j = try { JSONObject(read("marks.json") ?: return emptyMap()) } catch (e: Exception) { return emptyMap() }
        return j.keys().asSequence().mapNotNull { k -> j.optJSONObject(k)?.let { k to CanGaps.Mark(it.optLong("boot"), it.optLong("wall")) } }.toMap()
    }

    private fun read(name: String): String? = File(dir, name).takeIf { it.isFile }?.readText()

    private fun write(name: String, text: String) {
        dir.mkdirs()
        val f = File(dir, name)
        val tmp = File(dir, "$name.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    companion object {
        private val KEPT = Regex("""can-(\d{6})\.cap2""")
        /** The app's CAN files at most: ~5 h of the ring's change-only record, or ~9 h of live stream. */
        const val CAP_BYTES = 512L * 1024 * 1024
    }
}
