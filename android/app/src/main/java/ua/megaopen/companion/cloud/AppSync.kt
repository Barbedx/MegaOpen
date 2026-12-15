package ua.megaopen.companion.cloud

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.settings.SettingsFile
import java.security.MessageDigest

/**
 * The app's settings file kept in step with its copy on GitHub, `<repo>/<device>/config/app.json`
 * (the board's folder, as before 2.0), straight from the app through [Cloud] (megaopen-2.0.md §0:
 * GitHub only from Android; the board holds no token and no file).
 *
 * The rule. AppSync remembers the last point both sides agreed on ([Agreed]: the file text as
 * this app wrote it, and the git blob sha of GitHub's copy then), kept across restarts in
 * SharedPreferences `app_sync`. A check compares the app's text now (`local`) and GitHub's sha
 * with it ([decide]):
 * - GitHub has no file → send ours;
 * - GitHub's copy is the agreed one → send ours if ours changed, else nothing;
 * - GitHub's copy changed → take it, unless ours changed too since an agreement (the app's
 *   own change wins: the owner made it in front of the screen). Never agreed yet (a fresh
 *   install) → GitHub's copy wins, so a new head unit gets the car's settings.
 *
 * A check runs at start, when «Хмара» changes (a token, the folder of a new board), every
 * [CHECK_MS], and [DEBOUNCE_MS] after the last change in the app. A taken copy is checked
 * whole first ([SettingsFile.decode]); a broken one changes no setting. No loop: after a copy
 * is taken, the agreed text is the taken values' own encoding; after a send, the agreed sha is
 * the one GitHub gave the bytes sent.
 */
class AppSync(
    ctx: Context,
    private val scope: CoroutineScope,
    private val settings: Settings,
    private val cloud: Cloud,
    private val say: (String) -> Unit,
) {
    /** The last agreement: [text] as this app encoded it, [sha] of GitHub's copy then. */
    data class Agreed(val text: String = "", val sha: String = "")

    enum class Action { Nothing, Send, Take }

    private val prefs = ctx.applicationContext.getSharedPreferences("app_sync", Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var agreed = Agreed(prefs.getString("text", "") ?: "", prefs.getString("sha", "") ?: "")

    @OptIn(FlowPreview::class)
    fun start() {
        scope.launch {
            cloud.state.map { it.config }.distinctUntilChanged().collectLatest {
                while (true) {
                    check()
                    delay(CHECK_MS)
                }
            }
        }
        scope.launch {
            settings.values.filter { it.loaded }.map { SettingsFile.encode(it) }.distinctUntilChanged()
                .drop(1)                                    // the first read is no change
                .debounce(DEBOUNCE_MS)
                .collect { check() }
        }
    }

    private suspend fun check(): Unit = lock.withLock {
        if (cloud.gate(Cloud.Cat.Settings) != null) return@withLock
        try {
            checkLocked()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "app file: ${e.message}")   // offline, refused: the next check tries again
        }
    }

    private suspend fun checkLocked() {
        val now = settings.values.first { it.loaded }
        val local = SettingsFile.encode(now)
        val got = cloud.get(Cloud.Cat.Settings, PATH)
        when (decide(local, agreed, got?.sha)) {
            Action.Nothing -> {}
            Action.Send -> send(local, got?.sha)
            Action.Take -> {
                val text = String(got!!.bytes, Charsets.UTF_8)
                val taken = SettingsFile.decode(text, now)
                if (taken == null) {
                    say("cloud: GitHub's app.json is broken (${got.bytes.size} B): not taken")
                    // Never agreed and ours is there: ours mends it. Agreed before: leave the
                    // owner's GitHub edit for him to fix, ours goes up on the next change.
                    if (agreed.text.isEmpty()) send(local, got.sha)
                    return
                }
                settings.replace(taken)
                keep(Agreed(SettingsFile.encode(taken), got.sha))
                say("cloud: app settings taken from GitHub (${got.bytes.size} B, ${got.sha.take(7)})")
            }
        }
    }

    private suspend fun send(text: String, sha: String?) {
        val body = text.toByteArray(Charsets.UTF_8)
        when (val o = cloud.put(Cloud.Cat.Settings, PATH, body)) {
            is GitHub.Outcome.Done -> {
                val s = o.sha.ifEmpty { blobSha(body) }
                keep(Agreed(text, s))
                say("cloud: app settings sent to GitHub (${body.size} B, ${s.take(7)}${if (sha == null) ", new" else ""})")
            }
            is GitHub.Outcome.Drop -> say("cloud: GitHub refused app.json (${o.code} ${o.why})")
            is GitHub.Outcome.Wait -> Log.w(TAG, "app file: waits, ${o.why} ${o.code}")
        }
    }

    private fun keep(a: Agreed) {
        agreed = a
        prefs.edit { putString("text", a.text); putString("sha", a.sha) }
    }

    companion object {
        private const val TAG = "AppSync"
        /** In the board's folder, where the board kept it before 2.0 (src/net/CfgSync.cpp). */
        const val PATH = "config/app.json"
        const val DEBOUNCE_MS = 60_000L
        const val CHECK_MS = 10 * 60_000L

        /**
         * What a check does: [local] the app's file now, [a] the last agreement, [remoteSha]
         * GitHub's copy's sha (null: no file there). The rule is in the class KDoc.
         */
        fun decide(local: String, a: Agreed, remoteSha: String?): Action = when {
            remoteSha == null -> Action.Send
            remoteSha == a.sha -> if (local != a.text) Action.Send else Action.Nothing
            a.text.isNotEmpty() && local != a.text -> Action.Send
            else -> Action.Take
        }

        /** The git blob sha of [bytes] (what GitHub calls the file's sha). */
        fun blobSha(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-1")
            md.update("blob ${bytes.size}\u0000".toByteArray(Charsets.US_ASCII))
            md.update(bytes)
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
