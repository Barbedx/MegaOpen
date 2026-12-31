package ua.megaopen.companion.cloud

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardFile
import ua.megaopen.companion.board.BoardSettings
import ua.megaopen.companion.board.BoardSettingsMeta
import ua.megaopen.companion.cloud.AppSync.Action
import ua.megaopen.companion.cloud.AppSync.Agreed
import java.io.IOException

/**
 * The board's settings kept in step with their copy on GitHub, `<repo>/<device>/config/settings.json`
 * ([BoardFile]), through the app: a board before 2.0 did it itself over WiFi. [AppSync]'s way
 * (the last agreement, [AppSync.decide]) with the board's `/api/settings` in place of the app's
 * store, and two differences:
 * - never agreed with this board yet → the board's settings go up, whatever GitHub has (the copy
 *   there may be years old), and only later edits of the file come down;
 * - an edit comes down key by key ([BoardFile.edit]): only what was changed on GitHub since the
 *   agreement is written, a key changed on the board too keeps the board's value.
 *
 * After an edit the file is written back when it is not what the board holds now (something was
 * dropped or refused). A broken file changes nothing. The agreement is kept for each board apart,
 * in «Хмара»'s notes.
 *
 * A check runs when a board comes up on USB, when «Хмара» changes, and every [AppSync.CHECK_MS].
 * With no board there is none: a change on either side is seen at the next one.
 */
class BoardSync(
    private val board: StateFlow<Board?>,
    private val cloud: Cloud,
    private val say: (String) -> Unit,
) {
    private var rows: Pair<Board, List<BoardSettingsMeta.Entry>>? = null
    /** The broken copy already told of (its sha), so the log says it once. */
    private var broken = ""

    fun start(scope: CoroutineScope) {
        scope.launch {
            combine(board, cloud.state.map { it.config }.distinctUntilChanged()) { b, _ -> b }.collectLatest { b ->
                if (b == null) return@collectLatest
                delay(SETTLE_MS)
                while (true) {
                    check(b)
                    delay(AppSync.CHECK_MS)
                }
            }
        }
    }

    internal suspend fun check(b: Board) {
        val device = Cloud.deviceOf(b.label)
        if (cloud.gate(Cloud.Cat.Settings, device) != null) return
        try {
            check(b, device)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "board file: ${e.message}")   // the link or the network went: the next check tries again
        }
    }

    private suspend fun check(b: Board, device: String) {
        val entries = rows?.takeIf { it.first === b }?.second
            ?: BoardSettingsMeta.parse(b.json("/api/settings/meta")).also { rows = b to it }
        val a = agreed(device)
        val base = BoardFile.raw(a.text).orEmpty()
        suspend fun read() = BoardFile.values(entries, b.json("/api/settings"), base)

        var ours = read()
        if (ours.isEmpty()) return
        val got = cloud.get(Cloud.Cat.Settings, PATH, device)
        if (a.text.isNotEmpty()) {
            val local = BoardFile.encode(b.fw, ours)
            val action = AppSync.decide(local, a, got?.sha)
            if (action == Action.Nothing) return
            if (got != null && got.sha != a.sha) {
                val theirs = BoardFile.raw(String(got.bytes, Charsets.UTF_8))
                if (theirs == null) {
                    if (broken != got.sha) say("cloud: GitHub's settings.json is broken (${got.bytes.size} B): not taken")
                    broken = got.sha
                    // Nothing new on the board: the owner's edit is left for them to fix.
                    if (action == Action.Take) return
                } else {
                    val edit = BoardFile.edit(entries, base, ours, theirs)
                    edit.notes.forEach { say("cloud: board setting $it") }
                    if (edit.take.isNotEmpty()) {
                        val took = edit.take.filter { (k, v) -> set(b, k, v) }
                        val now = read()
                        for ((k, v) in took)
                            say("cloud: board setting $k: ${ours[k]} -> ${now[k]} (GitHub${if (now[k] != v) ", asked $v" else ""})")
                        ours = now
                    }
                    if (theirs.keys == ours.keys && BoardFile.values(entries, JSONObject(theirs)) == ours) {
                        keep(device, Agreed(BoardFile.encode(b.fw, ours), got.sha))
                        return
                    }
                }
            }
        }
        send(device, BoardFile.encode(b.fw, ours))
    }

    /** One setting to the board, true when it took it. A refusal is logged and dropped; no answer or a busy board ends the check, the next one goes on. */
    private suspend fun set(b: Board, key: String, v: Any): Boolean {
        val r = b.postJson("/api/settings", JSONObject().put(key, v))
        if (r.code != 200 && r.code != 400) throw IOException("$key: HTTP ${r.code}")
        if (r.code == 400) say("cloud: board setting $key: the board refused $v (${BoardSettings.refusal(r.code, r.text())})")
        return r.code == 200
    }

    private suspend fun send(device: String, text: String) {
        val body = text.toByteArray(Charsets.UTF_8)
        when (val o = cloud.put(Cloud.Cat.Settings, PATH, body, device)) {
            is GitHub.Outcome.Done -> {
                val s = o.sha.ifEmpty { AppSync.blobSha(body) }
                keep(device, Agreed(text, s))
                say("cloud: board settings sent to GitHub (${body.size} B, ${s.take(7)})")
            }
            is GitHub.Outcome.Drop -> say("cloud: GitHub refused settings.json (${o.code} ${o.why})")
            is GitHub.Outcome.Wait -> Log.w(TAG, "board file: waits, ${o.why} ${o.code}")
        }
    }

    private fun agreed(device: String): Agreed = try {
        JSONObject(cloud.note(NOTE + device)).let { Agreed(it.getString("text"), it.getString("sha")) }
    } catch (_: Exception) {
        Agreed()
    }

    private fun keep(device: String, a: Agreed) =
        cloud.setNote(NOTE + device, JSONObject().put("text", a.text).put("sha", a.sha).toString())

    companion object {
        private const val TAG = "BoardSync"
        /** In the board's folder. */
        const val PATH = "config/settings.json"
        private const val NOTE = "board_settings_"
        /** After a board comes up: its first answers go to the car feed and the logs. */
        const val SETTLE_MS = 10_000L
    }
}
