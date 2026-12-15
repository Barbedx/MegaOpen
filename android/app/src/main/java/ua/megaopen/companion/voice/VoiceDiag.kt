package ua.megaopen.companion.voice

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import ua.megaopen.companion.board.BoardLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Service › «Мікрофон і голос»: runs the microphone tests ([MicDiag]) and the voice-assistant
 * snapshot ([VoiceSnapshot]) off the main thread and keeps one readable report of what ran.
 * The report is a text file in the app's external files (`voice-diag/`, with the recorded
 * clips; `adb pull` or the file manager reach it) and its lines go to the board's log, which
 * the cloud carries to GitHub. One job at a time.
 */
class VoiceDiag(private val ctx: Context, private val log: BoardLog, private val scope: CoroutineScope) {
    val mic = MicDiag(ctx)
    private val snap = VoiceSnapshot(ctx)
    val dir: File = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "voice-diag")

    private val _report = MutableStateFlow("")
    /** Everything that ran since the last clear, as text. */
    val report: StateFlow<String> = _report

    private val _busy = MutableStateFlow("")
    /** What runs now ("" when nothing). */
    val busy: StateFlow<String> = _busy

    private val _devices = MutableStateFlow<List<String>>(emptyList())
    /** The input devices and who records now, one line each. */
    val devices: StateFlow<List<String>> = _devices

    private val _lastRun = MutableStateFlow<List<String>>(emptyList())
    /** The last test's lines. */
    val lastRun: StateFlow<List<String>> = _lastRun

    private val _clip = MutableStateFlow<File?>(null)
    /** The last recorded clip, for playback. */
    val clip: StateFlow<File?> = _clip

    private var file: File? = null

    /** Where the report is written, or null before the first section. */
    val path: String? get() = file?.absolutePath

    private fun job(what: String, body: suspend () -> Unit) {
        if (_busy.value.isNotEmpty()) return
        _busy.value = what
        scope.launch(Dispatchers.IO) {
            try { body() } catch (e: Exception) { append(what, listOf("failed: ${e.javaClass.simpleName}: ${e.message}")) }
            finally { _busy.value = "" }
        }
    }

    /** The list of inputs and the system's audio facts, into the report and the page. */
    fun scan() = job("inputs") { scanNow(true) }

    /** The page's own refresh when it opens: not a report section. */
    fun peek() { if (_busy.value.isEmpty()) scope.launch(Dispatchers.IO) { scanNow(false) } }

    private fun scanNow(into: Boolean) {
        val devs = mic.inputs().map { it.line }
        val rec = mic.recordingsNow()
        _devices.value = devs.ifEmpty { listOf("no input device listed") } + listOf("recording now: " + (rec.joinToString("; ").ifEmpty { "nobody" }))
        if (into) append("Inputs", mic.facts() + "inputs (${devs.size}):" + devs.map { "  $it" } + "recording now (${rec.size}): " + rec.map { "  $it" })
    }

    /** [seconds] from one source; the clip is kept for [play]. */
    fun record(source: Int, seconds: Double = 5.0) = job("record") {
        val name = "clip-" + SimpleDateFormat("HHmmss", Locale.US).format(Date())
        val r = mic.record("Record ${seconds.toInt()} s", source, seconds, dir = dir, name = name)
        r.wav?.let { _clip.value = it }
        done("Record ${MicDiag.sourceName(source)}", r.lines())
    }

    /** Every audio source, [seconds] each: the sources sometimes take different paths. */
    fun allSources(seconds: Double = 2.0) = job("sources") {
        val lines = ArrayList<String>()
        for (s in MicDiag.SOURCES) lines += mic.record("Source", s, seconds).lines()
        done("All sources, ${seconds.toInt()} s each", lines)
    }

    /**
     * Each listed input in turn: ask for it (setPreferredDevice), record, and say whether the
     * system really routed the recording there. This is the «does not switch to the outside
     * microphone» check.
     */
    fun eachInput(seconds: Double = 2.0) = job("each input") {
        val lines = ArrayList<String>()
        val devs = mic.inputs()
        if (devs.isEmpty()) lines.add("no input device listed")
        for (d in devs) {
            val r = mic.record("Input #${d.id} ${d.type}", android.media.MediaRecorder.AudioSource.MIC, seconds, prefer = d.info)
            val switched = r.routed.startsWith("#${d.id} ")
            lines += r.lines()
            lines += "  => asked #${d.id} ${d.type}: accepted=${r.preferredAccepted}, routed=${r.routed.ifEmpty { "?" }}, " +
                (if (r.error.isNotEmpty()) "ERROR" else if (switched) "SWITCHED" else "NOT SWITCHED")
        }
        done("Every input, ${seconds.toInt()} s each", lines)
    }

    /** Plays the last clip. */
    fun play() { val f = _clip.value ?: return; job("play") { mic.play(f) } }

    /** The voice-assistant snapshot, one press. */
    fun snapshot() = job("snapshot") {
        val sections = snap.collect()
        for ((t, lines) in sections) append(t, lines)
        log.say("voice snapshot done: ${sections.size} sections, ${path ?: "-"}")
    }

    fun clear() { _report.value = ""; _lastRun.value = emptyList(); file = null }

    private fun done(title: String, lines: List<String>) {
        _lastRun.value = lines
        append(title, lines)
    }

    /** One section into the report, the file and the board's log. */
    private fun append(title: String, lines: List<String>) {
        val head = if (_report.value.isEmpty()) header() else ""
        val text = "$head== $title ==\n" + lines.joinToString("\n") + "\n\n"
        _report.value += text
        try {
            if (file == null) { dir.mkdirs(); file = File(dir, "voice-diag-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt") }
            file?.writeText(_report.value)
        } catch (e: Exception) { log.say("voice: report file not written: ${e.javaClass.simpleName}") }
        // Short lines to the board: the file keeps all; the board takes one every 300 ms.
        log.say("voice == $title")
        for (l in lines.take(MAX_LOG)) log.say("voice " + l.trim())
        if (lines.size > MAX_LOG) log.say("voice ... ${lines.size - MAX_LOG} more lines in the file")
    }

    private fun header(): String {
        val v = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (e: Exception) { "?" }
        return "MegaOpen Companion $v, voice diagnostics, " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + "\n\n"
    }

    private companion object { const val MAX_LOG = 30 }
}
