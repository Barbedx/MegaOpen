package ua.megaopen.companion.journal

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ua.megaopen.companion.car.CarFeed
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.cloud.Outbox
import java.io.File

/** The entry whose card is to be brought into view: once for each [ask], gone when the page did it ([done]). Pure: CardFocusTest. */
class CardFocus {
    private val _id = MutableStateFlow<String?>(null)
    val id: StateFlow<String?> = _id
    fun ask(id: String) { _id.value = id }
    /** [id]'s card was brought into view; a newer ask stays. */
    fun done(id: String) { _id.compareAndSet(id, null) }
}

/**
 * The car journal (Journal.kt): the entries, kept in `filesDir/journal.json`; the [Detector] run
 * on the board's frames ([onFrame], from the service); each confirmed revision handed to the
 * app's [Outbox] as `journal/…` in the board's folder, which takes it to GitHub with the app's
 * token ([Cloud]). A revision handed over is sent as far as the journal is concerned
 * ([Entry.sentRev]); the Outbox keeps it through a car without network.
 */
class CarJournal(
    ctx: Context,
    private val scope: CoroutineScope,
    private val outbox: Outbox,
    private val cloud: Cloud,
    private val say: (String) -> Unit,
) {
    private val file = File(ctx.applicationContext.filesDir, "journal.json")
    private val prefs = ctx.applicationContext.getSharedPreferences("journal", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val kicks = Channel<Unit>(Channel.CONFLATED)

    private val _entries = MutableStateFlow(Journal.sorted(Journal.decode(if (file.isFile) file.readText() else null)))
    /** Every entry, newest first. */
    val entries: StateFlow<List<Entry>> = _entries


    private val detector = Detector.load(prefs.getString("detector", null))
    private var savedAtMs = 0L

    /** A new pending entry was found: the service shows the alert window. */
    var onFound: (Entry) -> Unit = {}

    /** The entry whose window was tapped, for «Журнал авто». */
    val focus = CardFocus()

    fun start() {
        scope.launch {
            while (true) {
                handOver()
                kicks.receive()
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
        kicks.trySend(Unit)
    }

    private fun write(text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    /** Hands the unsent revisions to the Outbox, oldest first. */
    private suspend fun handOver() {
        while (true) {
            val e = _entries.value.filter { it.unsent }.minByOrNull { it.atMs } ?: return
            val path = Journal.path(e)
            outbox.add(Cloud.Cat.Journal, cloud.config.device, path, Journal.upload(e).toByteArray(Charsets.UTF_8))
            say("journal: $path to the cloud's queue")
            sent(e.id, e.rev)
        }
    }

    /** [rev] of [id] is in the Outbox: a deleted entry leaves the list now. */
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
    }

    companion object {
        /** The detector's last reading is written this often while the engine runs. */
        const val SAVE_MS = 30_000L

    }
}
