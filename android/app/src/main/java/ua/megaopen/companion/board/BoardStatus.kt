package ua.megaopen.companion.board

import ua.megaopen.companion.link.Mo

/** What the board's status card says of its HELLO_ACK (docs/design/mo-protocol-2.0.md §3). Pure: BoardStatusTest. */
object BoardStatus {
    enum class Health { Ok, Warn, Bad }

    /** Resets that are a fault, not a power-up or a restart someone asked for. */
    private val FAULT_RESETS = setOf("panic", "task_wdt", "int_wdt", "wdt", "brownout")

    /** Recovery is bad (the car's features are off); a fault reset or a crash count is a warning. */
    fun health(h: Mo.Hello): Health = when {
        h.recovery -> Health.Bad
        h.reset in FAULT_RESETS || h.crashes > 0 -> Health.Warn
        else -> Health.Ok
    }

    /** `REBOOT 1`: only the main image can go to recovery. */
    fun canRestartIntoRecovery(h: Mo.Hello) = !h.recovery

    /** `REBOOT 2`: only recovery can start main, and only with a valid main image. */
    fun canStartMain(h: Mo.Hello) = h.recovery && h.mainValid

    /** The last [n] non-blank lines of the last words, newest last. */
    fun tail(lastWords: String, n: Int = 12): List<String> =
        lastWords.lineSequence().map { it.trimEnd() }.filter { it.isNotBlank() }.toList().takeLast(n)

    /** "3 d 4 h", "2 h 05 min", "7 min 03 s", "12 s". */
    fun uptime(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        val d = s / 86_400
        val h = s % 86_400 / 3_600
        val m = s % 3_600 / 60
        return when {
            d > 0 -> "$d d $h h"
            h > 0 -> "$h h ${"%02d".format(m)} min"
            m > 0 -> "$m min ${"%02d".format(s % 60)} s"
            else -> "$s s"
        }
    }
}
