package ua.megaopen.companion.service

import android.view.WindowManager.LayoutParams
import org.junit.Assert.assertEquals
import org.junit.Test

class AlertWindowTest {
    private fun has(flags: Int, f: Int) = flags and f != 0

    @Test fun onlyTheRefuelWindowTakesTouches() {
        assertEquals(true, has(AlertWindow.flags(tappable = false), LayoutParams.FLAG_NOT_TOUCHABLE))
        assertEquals(false, has(AlertWindow.flags(tappable = true), LayoutParams.FLAG_NOT_TOUCHABLE))
    }

    @Test fun aTouchBesideAnyWindowGoesToTheAppUnderIt() {
        // not focusable is not touch-modal too
        for (t in listOf(false, true)) assertEquals(true, has(AlertWindow.flags(t), LayoutParams.FLAG_NOT_FOCUSABLE))
    }

    @Test fun theRefuelGoesUnderATallerAlertOnly() {
        assertEquals(152, AlertWindow.top(152, 0, 12))       // alone
        assertEquals(152, AlertWindow.top(152, 134, 12))     // one line over it
        assertEquals(191, AlertWindow.top(152, 179, 12))     // two lines
        assertEquals(191, AlertWindow.top(191, 134, 12))     // a shorter one after it: no jump back
    }

    @Test fun theOtherAlertsKeepTheirTime() {
        assertEquals(2_500L, AlertWindow.SHOWN_MS)
        assertEquals(15_000L, AlertWindow.REFUEL_MS)
    }
}
