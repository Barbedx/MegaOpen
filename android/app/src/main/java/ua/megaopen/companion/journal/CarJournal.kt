package ua.megaopen.companion.journal

import android.content.Context
import android.util.Base64
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.car.CarFeed
import ua.megaopen.companion.car.gfx.GfxUpload
import java.io.File

/**
 * The car journal (Journal.kt): the entries, kept in `filesDir/journal.json`; the [Detector] run
 * on the board's frames ([onFrame], from the service); the confirmed revisions to the board's
 * `PUT /api/cloud/upload?path=journal/…` (the board puts them on GitHub with its own token, as
 * it does the graphics test's files). Without a board, with the board's «logs» switch off or no
 * token, the revisions wait here ([Entry.unsent]) and go on the next way in, or [RETRY_MS] later.
 */
class CarJournal(
    ctx: Context,
    private val scope: CoroutineScope,
    private val connection: BoardConnection,
    private val say: (String) -> Unit,
) {
    /** Why sending waits (GfxUpload's reasons, the same board answers); null: it does not. */
    data class Upload(val pending: Int = 0, val why: GfxUpload.Why? = null, val code: Int = 0)

    private val file = File(ctx.applicationContext.filesDir, "journal.json")
    private val prefs = ctx.applicationContext.getSharedPreferences("journal", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    private val _entries = MutableStateFlow(Journal.sorted(Journal.decode(if (file.isFile) file.readText() else null)))
    /** Every entry, newest first. */
    val entries: StateFlow<List<Entry>> = _entries

    private val _upload = MutableStateFlow(Upload(_entries.value.count { it.unsent }))
    val upload: StateFlow<Upload> = _upload

    private val detector = Detector.load(prefs.getString("detector", null))
    private var savedAtMs = 0L

    /** A new pending entry was found: the service shows the alert window. */
    var onFound: (Entry) -> Unit = {}

    fun start() {
        scope.launch {
            connection.board.collectLatest { b ->
                if (b == null) {
                    if (_upload.value.pending > 0) _upload.value = _upload.value.copy(why = GfxUpload.Why.NoBoard)
                    return@collectLatest
                }
                while (true) {
                    val waitMs = drain(b)
                    withTimeoutOrNull(waitMs) { kicks.receive() }
                }
            }
        }
    }

    /** One car frame (the service, on each): the detector, on the board's own data only. */
    fun onFrame(f: CarFeed.Frame, nowMs: Long = System.currentTimeMillis()) {
        if (f.source != "board" || f.byHand) return
        val found = detector.step(f.values, nowMs)
        // at the stop at once and synchronously (the head unit may lose power right after it), else now and then
        val stopped = detector.takeStopped()
        if (stopped || found.isNotEmpty() || nowMs - savedAtMs >= SAVE_MS) {
            savedAtMs = nowMs
            prefs.edit(commit = stopped) { putString("detector", detector.save()) }
        }
        for (x in found) {
            val e = Detector.entry(x)
            if (_entries.value.any { it.id == e.id }) continue
            change { it + e }
            say("journal: found ${e.kind.id} (${e.id}): fuel ${x.before.fuelL}->${x.after.fuelL} L, " +
                "oil ${x.before.oil}->${x.after.oil}, service ${x.before.serviceKm}->${x.after.serviceKm} km, " +
                "parked ${x.parkedMs / 1000} s${if (x.noise) ", maybe noise" else ""}")
            onFound(e)
        }
    }

    /** «Додати вручну»: a confirmed entry now, at [odoKm] (the live odometer, if any). */
    fun addByHand(kind: Kind, odoKm: Long?, litres: Double?, pricePerL: Double?, oilMl: Int?, note: String,
                  nowMs: Long = System.currentTimeMillis()) {
        var id = Journal.id(kind, nowMs)
        if (_entries.value.any { it.id == id }) id = Journal.id(kind, nowMs + 1000)
        change { it + Entry(id, kind, nowMs, Status.Confirmed, auto = false, odoKm = odoKm, litres = litres,
            pricePerL = pricePerL, oilMl = oilMl, note = note, rev = 1) }
        say("journal: ${kind.id} added by hand ($id)")
    }

    /** A pending entry confirmed, or a confirmed one edited, with [edit] applied: the next revision. */
    fun save(id: String, edit: (Entry) -> Entry) {
        change { list -> list.map { e ->
            if (e.id != id || e.status == Status.Deleted) e
            else edit(e).copy(id = e.id, kind = e.kind, status = Status.Confirmed, rev = e.rev + 1, sentRev = e.sentRev)
        } }
        say("journal: $id saved")
    }

    /** «Не заправка» on a card, or «Видалити»: gone; a sent one leaves a «deleted» revision first. */
    fun drop(id: String) {
        change { list -> list.mapNotNull { e ->
            when {
                e.id != id -> e
                e.sentRev == 0 -> null
                else -> e.copy(status = Status.Deleted, rev = e.rev + 1)
            }
        } }
        say("journal: $id dropped")
    }

    private fun change(f: (List<Entry>) -> List<Entry>) {
        val next = Journal.sorted(f(_entries.value))
        _entries.value = next
        val text = Journal.encode(next)
        scope.launch(Dispatchers.IO) { lock.withLock { write(text) } }
        val n = next.count { it.unsent }
        // no board: say so at once (the board's flow said it only for what waited then)
        _upload.value = _upload.value.copy(pending = n,
            why = if (n > 0 && connection.board.value == null) GfxUpload.Why.NoBoard else _upload.value.why)
        kicks.trySend(Unit)
    }

    private fun write(text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    /** Sends the unsent revisions, oldest first, until none is left or the board says wait; the wait before the next try. */
    private suspend fun drain(b: Board): Long {
        while (true) {
            val e = _entries.value.filter { it.unsent }.minByOrNull { it.atMs }
            if (e == null) { _upload.value = Upload(); return IDLE_MS }
            val path = Journal.path(e)
            val (code, text) = try {
                val body = Base64.encode(Journal.upload(e).toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                val r = b.request("PUT", "/api/cloud/upload?path=$path",
                    mapOf("X-MegaOpen" to "1", "Content-Type" to "text/plain"), body, UPLOAD_MS)
                r.code to r.text().trim()
            } catch (e: CancellationException) {
                throw e
            } catch (x: Exception) {
                -1 to (x.message ?: x.javaClass.simpleName)
            }
            when (val o = outcome(code, text)) {
                GfxUpload.Queue.Outcome.Done, GfxUpload.Queue.Outcome.Drop -> {
                    if (o == GfxUpload.Queue.Outcome.Drop) say("journal: upload $path: the board refused it ($code $text): dropped")
                    else say("journal: upload $path: taken by the board")
                    sent(e.id, e.rev)
                }
                is GfxUpload.Queue.Outcome.Wait -> {
                    val n = _entries.value.count { it.unsent }
                    if (o.why != _upload.value.why || code != _upload.value.code)
                        say("journal: upload $path: waiting, ${o.why} ($code ${text.take(40)}), $n entr(ies)")
                    _upload.value = Upload(n, o.why, code)
                    return RETRY_MS
                }
            }
        }
    }

    /** The board took [rev] of [id]: a deleted entry leaves the list now. */
    private fun sent(id: String, rev: Int) {
        val next = _entries.value.mapNotNull { e ->
            when {
                e.id != id -> e
                e.status == Status.Deleted && rev >= e.rev -> null
                else -> e.copy(sentRev = maxOf(e.sentRev, rev))
            }
        }
        _entries.value = next
        val text = Journal.encode(next)
        scope.launch(Dispatchers.IO) { lock.withLock { write(text) } }
        _upload.value = _upload.value.copy(pending = next.count { it.unsent }, why = null, code = 0)
    }

    companion object {
        /**
         * The board's answer as GfxUpload's, but for one: `400 cl_up_path` is a firmware from before
         * the journal folder (1.23.3 and older), so the entry waits for an update instead of being dropped.
         */
        fun outcome(code: Int, text: String): GfxUpload.Queue.Outcome =
            if (code == 400 && text == "cl_up_path") GfxUpload.Queue.Outcome.Wait(GfxUpload.Why.OldBoard)
            else GfxUpload.Queue.outcome(code, text)

        const val UPLOAD_MS = 30_000L
        const val RETRY_MS = 60_000L
        const val IDLE_MS = 3_600_000L
        /** The detector's last reading is written this often while the engine runs. */
        const val SAVE_MS = 30_000L

    }
}
