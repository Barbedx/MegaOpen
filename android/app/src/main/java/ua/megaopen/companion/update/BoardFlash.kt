package ua.megaopen.companion.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.WifiBoard
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.MessageDigest

/**
 * An image handed to the board the way its own page does it (web/js/10-api.js
 * `upload`): /ota/start, then /ota/upload as one multipart file. The board
 * reboots into it on trial and confirms it itself as soon as it has started
 * (src/app/OtaVerdict.h: setup done, the critical tasks round; not started in
 * START_MS = 15 s reverts). /api/status `ota.trial` is true until then.
 */
object BoardFlash {
    /** How a flash ended: the board on the new tag and confirmed; back on the old one with why; or not heard. */
    sealed class Result {
        object Ok : Result()
        /** The image did not stay (src/app/OtaTrial: hung, crashed, power_cut, low_voltage, no_start, reset). */
        data class RolledBack(val runningTag: String, val why: String) : Result()
        object Late : Result()
    }

    /** /api/status `ota.rolledBack.why`, or null. Pure (BoardFlashTest). */
    fun rolledBackWhy(status: JSONObject): String? =
        status.optJSONObject("ota")?.optJSONObject("rolledBack")?.optString("why")?.takeIf { it.isNotEmpty() }

    /**
     * The board runs [tag] and has confirmed it: /api/status `tag` is [tag] and `ota.trial`
     * is false (true while the image is on trial, src/net/WebUiStatus.cpp). A board
     * without the `ota` object is not on trial. Pure (BoardFlashOtaTest).
     */
    fun confirmed(status: JSONObject, tag: String): Boolean =
        tagOf(status) == tag && status.optJSONObject("ota")?.optBoolean("trial", false) != true

    /**
     * The release the board runs: /api/status `tag`, or, when it has none, "v" + `fw`. An image put on
     * by this app (or built without RELEASE_TAG, as 1.23.0-1.23.5 were) has no tag; without this the
     * app never saw its own update confirmed and offered the board's image again on every press.
     */
    fun tagOf(status: JSONObject): String {
        val t = status.optString("tag")
        if (t.isNotEmpty()) return t
        val fw = status.optString("fw")
        return if (Releases.order(fw) != null) "v$fw" else ""
    }

    /** The board has booted since [bootsBefore] (unknown before: assume it has). */
    fun rebooted(status: JSONObject, bootsBefore: Long): Boolean =
        bootsBefore < 0 || status.optLong("boots", -1) > bootsBefore

    /** /api/status `ota`: the board's own progress while it writes the image, 0..100, or null. */
    fun boardPercent(status: JSONObject): Int? =
        status.optJSONObject("ota")?.takeIf { it.optString("state") == "running" }?.optInt("pct")

    private val GATE = mapOf("X-MegaOpen" to "1")   // src/net/RequestGate.h: every change needs it

    fun md5(data: ByteArray): String = MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }

    fun multipart(boundary: String, fileName: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 256)
        out.write(("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n" +
            "Content-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.ISO_8859_1))
        out.write(data)
        out.write("\r\n--$boundary--\r\n".toByteArray(Charsets.ISO_8859_1))
        return out.toByteArray()
    }

    /**
     * The way to send 1.8 MB: the board's own address when it is on a network
     * this device reaches too (plain HTTP, fast, nothing of the board's
     * Bluetooth memory), else the way the app already has.
     */
    suspend fun direct(board: Board): Board {
        if (board.via == Board.Via.Wifi) return board
        return try {
            val st = board.json("/api/status")
            val ip = st.optString("ip")
            if (st.optString("mode") != "sta" || ip.isEmpty()) return board
            val w = WifiBoard(ip)
            val fw = w.probe(3_000) ?: return board
            if (w.name != st.optString("apName")) return board
            w.fw = fw
            w
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            board
        }
    }

    /**
     * Send [data] through [send] and wait until the board answers with the
     * release's tag ([Releases.Firmware.tag], /api/status `tag`) and has confirmed it
     * ([confirmed]: `ota.trial` false): Ok then; RolledBack when it came back on another tag
     * and says why; Late when it took the upload and has not confirmed that tag in
     * about two minutes. [now] is the board to ask after the reboot (the link
     * comes back as a new connection); [send] itself when it is a direct one.
     */
    suspend fun flash(send: Board, now: () -> Board?, f: Releases.Firmware, data: ByteArray,
                      onBoardPct: (Int) -> Unit = {}): Result {
        // The boot count before: a "did not stay" counts only from a boot after this upload.
        val bootsBefore = try { send.json("/api/status").optLong("boots", -1) } catch (e: CancellationException) { throw e } catch (e: Exception) { -1L }
        // Three tries: on the bench one /ota/start in a quiet hour got no answer
        // at all (docs/BACKLOG.md, 2026-11-26) and the next one did. Asking
        // twice is harmless: it only begins the update again.
        var start: ua.megaopen.companion.link.HttpWire.Response? = null
        var why: Exception? = null
        for (i in 1..3) {
            try {
                start = send.request("GET", "/ota/start?mode=fr&hash=${md5(data)}", GATE)
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                why = e
                delay(2_000)
            }
        }
        if (start == null) throw why ?: IOException("no answer to /ota/start")
        if (start.code != 200) throw IOException("HTTP ${start.code} ${start.text().take(80)}")
        val boundary = "----MegaOpen" + java.lang.Long.toHexString(System.nanoTime())
        // The board reboots right after its answer; on a link the answer may not make it,
        // so a lost answer is not a failure: the tag it comes back with tells.
        // While the upload goes, the board's own count of what it wrote (/api/status ota.pct),
        // over a direct WiFi connection a second request can ask; on a link it may not.
        val r = coroutineScope {
            val poll = launch {
                while (true) {
                    delay(1_500)
                    try {
                        val b = if (send.via == Board.Via.Wifi) send else now()
                        b?.let { boardPercent(it.json("/api/status")) }?.let(onBoardPct)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // busy with the upload
                    }
                }
            }
            try {
                send.request("POST", "/ota/upload", GATE + ("Content-Type" to "multipart/form-data; boundary=$boundary"),
                    multipart(boundary, f.name, data), 180_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } finally {
                poll.cancel()
            }
        }
        if (r != null && r.code !in 200..299) throw IOException("HTTP ${r.code} ${r.text().take(80)}")
        delay(8_000)
        var last: JSONObject? = null
        repeat(40) {
            try {
                val b = if (send.via == Board.Via.Wifi) send else now()
                val st = b?.json("/api/status")
                if (st != null) last = st
                if (st != null && confirmed(st, f.tag)) return Result.Ok
                // Back, on another tag, and it says the new one did not stay: no need to wait on.
                // (On the new tag, still on trial: wait on for its confirm.)
                if (st != null && tagOf(st) != f.tag && rebooted(st, bootsBefore) && st.optLong("uptimeMs") > 20_000)
                    rolledBackWhy(st)?.let { return Result.RolledBack(tagOf(st), it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // rebooting, or the link is coming back
            }
            delay(3_000)
        }
        val st = last
        val rbWhy = st?.takeIf { tagOf(it) != f.tag && rebooted(it, bootsBefore) }?.let { rolledBackWhy(it) }
        return if (st != null && rbWhy != null) Result.RolledBack(tagOf(st), rbWhy) else Result.Late
    }
}
