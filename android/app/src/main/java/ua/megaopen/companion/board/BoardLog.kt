package ua.megaopen.companion.board

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lines into the board's log (`POST /api/app/info`, one `[app]` line each):
 * the board's log push is the only record that leaves the car. One queue for
 * every writer (what this head unit is, the settings snapshot, the screen
 * brightness), because the board takes one line every 300 ms and drops the
 * rest. A line said while no board is connected is dropped; so are the
 * oldest when the queue is full.
 */
class BoardLog(scope: CoroutineScope, private val connection: BoardConnection) {
    private val queue = Channel<String>(QUEUE, BufferOverflow.DROP_OLDEST)

    init {
        scope.launch(Dispatchers.IO) {
            for (line in queue) {
                val b = connection.board.value ?: continue
                try {
                    val r = b.request("POST", "/api/app/info",
                        mapOf("X-MegaOpen" to "1", "Content-Type" to "application/x-www-form-urlencoded"), form(line))
                    if (r.code != 200) Log.w(TAG, "board said ${r.code} to a log line")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // the link went away: this line is lost, the next connection says its own
                }
                delay(GAP_MS)
            }
        }
    }

    /** Every line said, board or none: the app's own log (cloud/HuLog). */
    @Volatile var tee: (String) -> Unit = {}

    /**
     * Queue one line, cut to what the board keeps, the head unit's wall clock in front ([line]):
     * the board's own stamp is its uptime only, so an `[app]` line could not be put on a day.
     */
    fun say(text: String) {
        tee(text)
        queue.trySend(line(text, System.currentTimeMillis()))
    }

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
        private const val QUEUE = 256
        private const val GAP_MS = 400L     // the board takes one line every 300 ms
        private const val TAG = "BoardLog"

        // A form, as the page posts to the board's plain routes (web/js/10-api.js formBody).
        fun form(msg: String): ByteArray = ("msg=" + java.net.URLEncoder.encode(msg, "UTF-8")).toByteArray(Charsets.US_ASCII)
    }
}
