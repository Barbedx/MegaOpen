package ua.megaopen.companion.latest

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
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.link.MoUp

/**
 * The page a PC offers when the board is plugged in (owner, 2026-12-16, #449): the car's
 * LATEST.md when this app has a GitHub token for a private logs repository with the logs on,
 * else the project's page as before. Only the address goes to the board (its setting
 * `usbPage`, src/link/UsbPage.h), never the token. Set at each session and when the cloud's
 * settings change; the board serves it from the host's next enumeration.
 */
class UsbPagePublisher(
    private val mo: StateFlow<MoUp?>,
    private val board: StateFlow<Board?>,
    private val cloud: Cloud,
    private val say: (String) -> Unit,
) {
    fun start(scope: CoroutineScope) {
        scope.launch {
            combine(mo.map { it?.let { u -> u.session to u.hello.name } }.distinctUntilChanged { a, b -> a?.first === b?.first },
                cloud.state.map { it.config }.distinctUntilChanged()) { s, c -> s to c }
                .collectLatest { (s, c) ->
                    if (s == null) return@collectLatest
                    delay(SETTLE_MS)
                    try {
                        val b = board.value ?: return@collectLatest
                        val device = Cloud.deviceOf(s.second)
                        val private = if (c.hasToken && Cloud.Cat.Logs in c.on) cloud.repoPrivate() else null
                        val want = url(c.repo, device, c.hasToken, Cloud.Cat.Logs in c.on, private)
                        val now = b.json("/api/settings").optString(KEY)
                        if (now == want) return@collectLatest
                        val r = b.postJson("/api/settings", JSONObject().put(KEY, want))
                        say(if (r.code != 200) "usb page: the board refused it (${r.code})"
                            else if (want.isEmpty()) "usb page: the project's page (${why(c.hasToken, Cloud.Cat.Logs in c.on, private)})"
                            else "usb page: $device's LATEST.md, from the next plug-in")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        say("usb page: not set: ${e.javaClass.simpleName}")
                    }
                }
        }
    }

    companion object {
        const val KEY = "usbPage"
        /** The longest address the board keeps (src/link/UsbPage.h MAX). */
        const val MAX = 120
        /** After a session comes up: the board's first answers go to the car feed and the logs. */
        const val SETTLE_MS = 5_000L

        /**
         * The board's address for its folder's LATEST.md (`blob/HEAD`: the default branch), or ""
         * (the project's page) when there is no token, the logs are off, GitHub did not say the
         * repository is private, no board folder, or the address is longer than the board keeps
         * ([MAX], src/link/UsbPage.h). Pure.
         */
        fun url(repo: String, device: String, hasToken: Boolean, logsOn: Boolean, private: Boolean?): String =
            if (hasToken && logsOn && private == true && device.isNotEmpty() && Cloud.validRepo(repo))
                "https://github.com/$repo/blob/HEAD/$device/LATEST.md".takeIf { it.length <= MAX } ?: ""
            else ""

        private fun why(hasToken: Boolean, logsOn: Boolean, private: Boolean?) = when {
            !hasToken -> "no token"
            !logsOn -> "logs off"
            private == false -> "the repository is public"
            else -> "could not check the repository"
        }
    }
}
