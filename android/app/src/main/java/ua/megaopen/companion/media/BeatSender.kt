package ua.megaopen.companion.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.board.BoardConnection

/**
 * The music's beat to the board (1.20.4, the street screen's picture in time
 * with it): while a board is reached and something plays, Android's
 * Visualizer on the output mix ([VisualizerProbe]), its level and 8 bands
 * sent ~15 a second on USB/BLE (the link's BEAT frame) and ~8 on WiFi
 * (`POST /api/app/beat`). Nothing is sent without RECORD_AUDIO (the Home
 * check asks it), while the Visualizer refuses (tried again a minute later),
 * or in silence: the board then falls back by itself a second later.
 */
class BeatSender(private val ctx: Context, private val scope: CoroutineScope, private val watch: MediaWatch,
                 private val connection: BoardConnection, private val say: (String) -> Unit) {
    private var job: Job? = null
    private val probe = VisualizerProbe()

    fun start() {
        if (job != null) return
        job = scope.launch {
            var retryAt = 0L
            var lastFrames = -1
            var loudAt = 0L
            var sent = 0L
            var sentAt = 0L
            var state = "idle"
            try {
                while (isActive) {
                    val b = connection.board.value
                    val now = SystemClock.elapsedRealtime()
                    val want = b != null && watch.now.value?.playing == true && allowed() && now >= retryAt
                    if (want && !probe.state.value.running) {
                        probe.start()
                        val err = probe.state.value.error
                        if (err.isNotEmpty()) retryAt = now + RETRY_MS
                    } else if (!want && probe.state.value.running) {
                        probe.stop()
                    }
                    val s = probe.state.value
                    var failed = false
                    if (b != null && s.running && s.frames != lastFrames) {
                        lastFrames = s.frames
                        val p = payload(s)
                        if (p.any { (it.toInt() and 0xFF) > QUIET }) loudAt = now
                        // Silence (a pause the session has not said, a muted stream): nothing, the board falls back.
                        if (now - loudAt < SILENCE_MS) {
                            val ok = runCatching { b.beat(p) }.getOrElse { if (it is CancellationException) throw it; false }
                            if (ok) { sent++; sentAt = now } else failed = true
                        }
                    }
                    // Why there is a beat or not, into the board's log on each change
                    // (the car, 1.20.4: the Home check heard the music, the board saw no beat, nothing said why).
                    val playing = watch.now.value?.playing == true
                    val why = when {
                        sentAt != 0L && now - sentAt < SILENCE_MS -> "sending via ${b?.via}"
                        b == null || !playing -> "idle"
                        !allowed() -> "no RECORD_AUDIO (the Home check asks it)"
                        now < retryAt -> "visualizer refused: ${s.error} (again in a minute)"
                        failed -> "the board did not take it (${b.via})"
                        s.running && s.frames >= 40 && now - loudAt >= SILENCE_MS ->
                            "only silence from the Visualizer (the music muted, or no background microphone access)"
                        else -> state
                    }
                    if (why != state) {
                        state = why
                        if (why != "idle" || sent > 0) say("beat: $why" + if (why == "idle") " ($sent sent)" else "")
                    }
                    delay(if (b?.via == Board.Via.Wifi) WIFI_MS else LINK_MS)
                }
            } finally {
                probe.stop()
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
    }

    private fun allowed() =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    companion object {
        const val LINK_MS = 66L
        const val WIFI_MS = 125L
        const val RETRY_MS = 60_000L
        const val SILENCE_MS = 1_500L
        // A byte at or under this is silence (the 8-bit FFT's noise floor).
        const val QUIET = 8

        /**
         * Level, then the 8 bands, a byte each (0..255). The level from the
         * mix's RMS (-50..0 dB) when measured, else the loudest band. Pure.
         */
        fun payload(s: VisualizerProbe.State): ByteArray {
            val p = ByteArray(1 + VisualizerProbe.BANDS)
            val loudest = s.bands.maxOrNull() ?: 0f
            val level = s.rmsMb?.let { ((it / 100f + 50f) / 50f).coerceIn(0f, 1f) } ?: loudest
            p[0] = (level * 255).toInt().toByte()
            for (i in 0 until VisualizerProbe.BANDS) p[1 + i] = (s.bands[i].coerceIn(0f, 1f) * 255).toInt().toByte()
            return p
        }
    }
}
