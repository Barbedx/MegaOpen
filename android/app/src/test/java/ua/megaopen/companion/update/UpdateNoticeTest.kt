package ua.megaopen.companion.update

import org.junit.Assert.assertEquals
import org.junit.Test
import ua.megaopen.companion.R

/** The offer's notification text: what it brings, the app's and the board's versions. */
class UpdateNoticeTest {
    private val str = { id: Int, a: String ->
        when (id) {
            R.string.update_will_app -> "Апка: $a"
            R.string.update_offer_board -> "Плата: $a"
            else -> "?"
        }
    }
    private val app = Releases.Release("v2.0.2", "https://x/a.apk", "megaopen-companion-2.0.2.apk", null)
    private val fw = Releases.Firmware("v2.0.2", "2.0.2", "https://x/f.bin", "megaopen-t2can-2.0.2.bin", null)

    @Test fun bothLinesWhenBothAreNewer() {
        assertEquals("Апка: v2.0.2\nПлата: v2.0.2", UpdateNotice.lines(Releases.Plan("v2.0.2", app, fw), str))
    }

    @Test fun theAppAloneWithNoBoard() {
        assertEquals("Апка: v2.0.2", UpdateNotice.lines(Releases.Plan("v2.0.2", app, null), str))
    }
}
