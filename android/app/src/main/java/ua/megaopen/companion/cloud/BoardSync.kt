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
 * store, and these differences:
 * - never agreed with this board in this repository yet, or an old board's file (`"v": 1`) → the
 *   board's settings go up, whatever GitHub has, and only later edits of the file come down;
 * - an edit comes down key by key ([BoardFile.edit]): only what was changed on GitHub since the
 *   agreement is written, a key changed on the board too keeps the board's value;
 * - the file is written only over the copy that was read ([Cloud.replace]): changed meanwhile, it
 *   is read and merged again;
 * - a broken file is left as it is and nothing goes either way until it is mended (the log and
 *   «Хмара» say so).
 *
 * After an edit the file is written back when it is not what the board holds now (something was
 * dropped or refused). The agreement is kept in «Хмара»'s notes, for each repository, board and
 * path apart.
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
        repeat(ROUNDS) {
            if (round(b, device)) return
            say("cloud: settings.json changed on GitHub meanwhile: not written over, read again")
        }
    }

    /** Read both sides, merge, write. False: GitHub's copy changed after it was read, nothing was written there. */
    private suspend fun round(b: Board, device: String): Boolean {
        val entries = rows?.takeIf { it.first === b }?.second
            ?: BoardSettingsMeta.parse(get(b, "/api/settings/meta")).also { rows = b to it }
        val note = "board_settings_${cloud.config.repo}/$device/$PATH"
        val a = agreed(note)
        val base = BoardFile.read(a.text)?.settings.orEmpty().toMutableMap()
        suspend fun read() = BoardFile.values(entries, get(b, "/api/settings"), base)

        var ours = read()
        if (ours.isEmpty()) return true
        val got = cloud.get(Cloud.Cat.Settings, PATH, device)
        val theirs = got?.let { BoardFile.read(String(it.bytes, Charsets.UTF_8)) }
        if (got != null && theirs == null) {
            if (broken != got.sha) say("cloud: GitHub's settings.json is broken (${got.bytes.size} B): left as it is, no board settings go either way until it is mended")
            broken = got.sha
            cloud.setBoardFileBad(true)
            return true
        }
        if (broken.isNotEmpty()) say("cloud: GitHub's settings.json can be read again")
        broken = ""
        cloud.setBoardFileBad(false)

        if (theirs != null && (a.text.isEmpty() || theirs.old)) {
            val differ = ours.keys.filter { k -> k in theirs.settings && BoardFile.value(entries.first { it.id == k }, theirs.settings[k]) != ours[k] }
            if (differ.isNotEmpty())
                say("cloud: the board's settings go over GitHub's ${if (theirs.old) "old copy" else "copy (their first meeting)"}, it differed in: ${differ.joinToString()}")
        } else {
            if (AppSync.decide(BoardFile.encode(b.fw, ours), a, got?.sha) == Action.Nothing) return true
            if (theirs != null && got.sha != a.sha) {
                val edit = BoardFile.edit(entries, base, ours, theirs.settings)
                edit.notes.forEach { say("cloud: board setting $it") }
                if (edit.take.isNotEmpty()) {
                    val took = edit.take.filter { (k, v) ->
                        set(b, k, v).also {
                            // Agreed on this key from now, on no copy yet (no sha): were the rest cut off,
                            // the next round must not take the board's new value for a change of its own.
                            if (it) { base[k] = v; keep(note, Agreed(BoardFile.encode("", base.filterValues { x -> x != null }.mapValues { x -> x.value!! }), "")) }
                        }
                    }
                    val now = read()
                    for ((k, v) in took)
                        say("cloud: board setting $k: ${ours[k]} -> ${now[k]} (GitHub${if (now[k] != v) ", asked $v" else ""})")
                    ours = now
                }
                if (theirs.settings.keys == ours.keys && BoardFile.values(entries, JSONObject(theirs.settings)) == ours) {
                    keep(note, Agreed(BoardFile.encode(b.fw, ours), got.sha))
                    return true
                }
            }
        }
        return send(note, device, BoardFile.encode(b.fw, ours), got?.sha)
    }

    /** The board's answer; anything but 200 is said and ends the check. */
    private suspend fun get(b: Board, path: String): JSONObject {
        val r = b.request("GET", path)
        if (r.code != 200) {
            say("cloud: board settings not synced: the board answered ${r.code} to $path; tried again at the next check")
            throw IOException("$path: HTTP ${r.code}")
        }
        return JSONObject(r.text())
    }

    /** One setting to the board, true when it took it. A refusal is logged and dropped; no answer or a busy board ends the check, the next one goes on. */
    private suspend fun set(b: Board, key: String, v: Any): Boolean {
        val r = b.postJson("/api/settings", JSONObject().put(key, v))
        if (r.code != 200 && r.code != 400) {
            say("cloud: board setting $key: the board answered ${r.code}, not set; tried again at the next check")
            throw IOException("$key: HTTP ${r.code}")
        }
        if (r.code == 400) say("cloud: board setting $key: the board refused $v (${BoardSettings.refusal(r.code, r.text())})")
        return r.code == 200
    }

    /** The file over the copy read as [was]; false when it is another one now. */
    private suspend fun send(note: String, device: String, text: String, was: String?): Boolean {
        val body = text.toByteArray(Charsets.UTF_8)
        when (val o = cloud.replace(Cloud.Cat.Settings, PATH, body, was, device)) {
            GitHub.CONFLICT -> return false
            is GitHub.Outcome.Done -> {
                val s = o.sha.ifEmpty { AppSync.blobSha(body) }
                keep(note, Agreed(text, s))
                say("cloud: board settings sent to GitHub (${body.size} B, ${s.take(7)})")
            }
            is GitHub.Outcome.Drop -> say("cloud: GitHub refused settings.json (${o.code} ${o.why})")
            is GitHub.Outcome.Wait -> Log.w(TAG, "board file: waits, ${o.why} ${o.code}")
        }
        return true
    }

    private fun agreed(note: String): Agreed = try {
        JSONObject(cloud.note(note)).let { Agreed(it.getString("text"), it.getString("sha")) }
    } catch (_: Exception) {
        Agreed()
    }

    private fun keep(note: String, a: Agreed) =
        cloud.setNote(note, JSONObject().put("text", a.text).put("sha", a.sha).toString())

    companion object {
        private const val TAG = "BoardSync"
        /** In the board's folder. */
        const val PATH = "config/settings.json"
        /** Reads and merges in one check while someone keeps writing the file; then the next check. */
        private const val ROUNDS = 3
        /** After a board comes up: its first answers go to the car feed and the logs. */
        const val SETTLE_MS = 10_000L
    }
}
