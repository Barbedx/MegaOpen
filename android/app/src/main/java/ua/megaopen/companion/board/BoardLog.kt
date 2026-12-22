package ua.megaopen.companion.board

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * The app's lines go to its own log only ([tee], cloud/HuLog: `hu-XXXXXX/<day>/<run>/`), whole and
 * stamped to the millisecond. The board's log gets one `[app]` line a connection (`POST
 * /api/app/info`): which app it is and where its log is ([hello]), so a reader of the board's log
 * finds the other half. Lines are not copied into the board's log: each would be written twice,
 * and the board cuts them to 200 characters.
 */
class BoardLog(scope: CoroutineScope, private val connection: BoardConnection) {
    /** Every line said, board or none: the app's own log (cloud/HuLog). */
    @Volatile var tee: (String) -> Unit = {}

    /** The connection's one line for the board: the app and its log's folder. */
    @Volatile var hello: () -> String = { "companion" }

    init {
        scope.launch(Dispatchers.IO) {
            connection.board.distinctUntilChanged { a, b -> a === b }.collect { b ->
                if (b == null) return@collect
                try {
                    val r = b.request("POST", "/api/app/info",
                        mapOf("X-MegaOpen" to "1", "Content-Type" to "application/x-www-form-urlencoded"), form(line(hello(), System.currentTimeMillis())))
                    if (r.code != 200) Log.w(TAG, "board said ${r.code} to the hello line")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // the link went away: the next connection says it again
                }
            }
        }
    }

    /** One line to the app's own log (any thread, never blocks). */
    fun say(text: String) = tee(text)

    companion object {
        const val MAX = 200
        /** The wall clock in front of each line: `MM-dd HH:mm:ss ` (local time). */
        const val STAMP_LEN = 15
        /** What is left of [MAX] for the text after the stamp. */
        const val TEXT_MAX = MAX - STAMP_LEN

        /** The line as the board gets it: the local time, then the text on one line, cut to [MAX]. Pure but for the zone. */
        fun line(text: String, nowMs: Long): String =
            java.text.SimpleDateFormat("MM-dd HH:mm:ss ", java.util.Locale.ROOT).format(java.util.Date(nowMs)) +
                text.replace('\n', ' ').take(TEXT_MAX)
        private const val TAG = "BoardLog"

        // A form, as the board's plain routes take it (application/x-www-form-urlencoded).
        fun form(msg: String): ByteArray = ("msg=" + java.net.URLEncoder.encode(msg, "UTF-8")).toByteArray(Charsets.US_ASCII)
    }
}
