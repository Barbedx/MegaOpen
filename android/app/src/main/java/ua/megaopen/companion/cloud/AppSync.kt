package ua.megaopen.companion.cloud

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.settings.SettingsFile
import java.security.MessageDigest

/**
 * The app's settings file kept in step with the board (docs/design/cloud-sync.md §2.4, §5): the
 * app hands `app.json` to the board (`PUT /api/cloud/file/app`) and takes the board's copy
 * (`GET`); the board alone talks to GitHub. Without a board nothing syncs.
 *
 * The rule. AppSync remembers the last point both sides agreed on ([Agreed]: the file text as
 * this app wrote it, and the git blob sha of the board's copy then), kept across restarts in
 * SharedPreferences `app_sync`. A check compares the app's text now (`local`) and the board's
 * sha with it ([decide]):
 * - the board has no file → send ours;
 * - the board's copy is the agreed one → send ours if ours changed, else nothing;
 * - the board's copy changed → take it, unless ours changed too since an agreement (the app's
 *   own change wins: the owner made it in front of the screen). Never agreed yet (a fresh
 *   install) → the board's copy wins, so a new head unit gets the car's settings.
 *
 * A check runs on each new way in to the board, every [CHECK_MS] while it lasts, and [DEBOUNCE_MS]
 * after the last change in the app (so a change reaches the board within about 60 s plus one
 * request). The board's `/api/cloud` `cats.app.sha` saves the file's GET when it equals the
 * agreed sha (it is the board's last checked copy and can be stale, so a mismatch only means
 * "look"). A taken copy is checked whole first ([SettingsFile.decode]); a broken one changes no
 * setting. No loop: after a copy is taken, the agreed text is the taken values' own encoding,
 * so the store's change that follows is "not changed" and sends nothing; after a send, the
 * agreed sha is the sha of the bytes sent, which is what the board then holds (it stores them
 * byte for byte, and a copy from GitHub comes back as-is).
 */
class AppSync(
    ctx: Context,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val connection: BoardConnection,
    private val say: (String) -> Unit,
) {
    /** The last agreement: [text] as this app encoded it, [sha] of the board's copy then. */
    data class Agreed(val text: String = "", val sha: String = "")

    enum class Action { Nothing, Send, Take }

    private val prefs = ctx.applicationContext.getSharedPreferences("app_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var agreed = Agreed(prefs.getString("text", "") ?: "", prefs.getString("sha", "") ?: "")

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            connection.board.collectLatest { b ->
                if (b == null) return@collectLatest
                while (true) {
                    check(b)
                    delay(CHECK_MS)
                }
            }
        }
        scope.launch {
            settings.values.filter { it.loaded }.map { SettingsFile.encode(it) }.distinctUntilChanged()
                .drop(1)                                    // the first read is no change
                .debounce(DEBOUNCE_MS)
                .collect { connection.board.value?.let { check(it) } }
        }
    }

    private suspend fun check(b: Board): Unit = lock.withLock {
        try {
            withContext(Dispatchers.IO) { checkLocked(b) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "app file: ${e.message}")   // the link went away; the next check tries again
        }
    }

    private suspend fun checkLocked(b: Board) {
        val now = settings.values.first { it.loaded }
        val local = SettingsFile.encode(now)
        val hint = runCatching { boardSha(b) }.getOrNull()
        if (!hint.isNullOrEmpty() && hint == agreed.sha) {
            if (decide(local, agreed, hint) == Action.Send) send(b, local)
            return
        }
        val r = b.request("GET", PATH)
        val boardSha = when (r.code) {
            200 -> blobSha(r.body)
            404 -> null
            else -> { Log.w(TAG, "app file: GET ${r.code} ${r.text().take(40)}"); return }
        }
        when (decide(local, agreed, boardSha)) {
            Action.Nothing -> {}
            Action.Send -> send(b, local)
            Action.Take -> {
                val got = SettingsFile.decode(r.text(), now)
                if (got == null) {
                    say("cloud: the board's app.json is broken (${r.body.size} B): not taken")
                    // Never agreed and ours is there: ours mends it. Agreed before: leave the
                    // owner's GitHub edit for him to fix, ours goes up on the next change.
                    if (agreed.text.isEmpty()) send(b, local)
                    return
                }
                settings.replace(got)
                keep(Agreed(SettingsFile.encode(got), boardSha!!))
                say("cloud: app settings taken from the board (${r.body.size} B, ${boardSha.take(7)})")
            }
        }
    }

    private suspend fun send(b: Board, text: String) {
        val body = text.toByteArray(Charsets.UTF_8)
        val r = b.request("PUT", PATH, mapOf("X-MegaOpen" to "1", "Content-Type" to "application/json"), body)
        if (r.code != 200) {
            say("cloud: the board refused app.json (${body.size} B): ${r.code} ${r.text().take(40)}")
            return
        }
        val sha = blobSha(body)
        keep(Agreed(text, sha))
        say("cloud: app settings sent to the board (${body.size} B, ${sha.take(7)})")
    }

    private fun keep(a: Agreed) {
        agreed = a
        prefs.edit { putString("text", a.text); putString("sha", a.sha) }
    }

    /** `cats[id=app].sha` of `/api/cloud`, "" when the board has none. */
    private suspend fun boardSha(b: Board): String {
        val cats = b.json("/api/cloud").optJSONArray("cats") ?: return ""
        for (i in 0 until cats.length()) {
            val c = cats.optJSONObject(i) ?: continue
            if (c.optString("id") == "app") return c.optString("sha")
        }
        return ""
    }

    companion object {
        private const val TAG = "AppSync"
        const val PATH = "/api/cloud/file/app"
        const val DEBOUNCE_MS = 60_000L
        const val CHECK_MS = 10 * 60_000L

        /**
         * What a check does: [local] the app's file now, [a] the last agreement, [boardSha] the
         * board's copy's sha (null: the board has no file). The rule is in the class KDoc.
         */
        fun decide(local: String, a: Agreed, boardSha: String?): Action = when {
            boardSha == null -> Action.Send
            boardSha == a.sha -> if (local != a.text) Action.Send else Action.Nothing
            a.text.isNotEmpty() && local != a.text -> Action.Send
            else -> Action.Take
        }

        /** The git blob sha of [bytes] (what GitHub and the board call the file's sha). */
        fun blobSha(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-1")
            md.update("blob ${bytes.size}\u0000".toByteArray(Charsets.US_ASCII))
            md.update(bytes)
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
