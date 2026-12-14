package ua.megaopen.companion.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo

/** Which chunk goes next: the window, the board's `ota_offset`, a lost RESULT. */
class OtaWindowTest {
    private fun ok(arg: Int) = Mo.Result(Frames.OTA_CHUNK, Mo.OK, arg.toLong())
    private fun offset(arg: Int) = Mo.Result(Frames.OTA_CHUNK, Mo.OTA_OFFSET, arg.toLong())

    @Test fun piecesOfTheChunkSizeAtMostTheWindow() {
        val w = OtaWindow(5000, chunk = 1000, window = 3)
        val sent = ArrayList<OtaWindow.Piece>()
        while (w.canSend()) sent += w.take()
        assertEquals(listOf(0, 1000, 2000), sent.map { it.offset })
        assertEquals(OtaWindow.Verdict.Go, w.onResult(sent[0], ok(1000)))
        sent += w.take()
        assertFalse(w.canSend())
        w.onResult(sent[1], ok(2000)); w.onResult(sent[2], ok(3000)); w.onResult(sent[3], ok(4000))
        val last = w.take()
        assertEquals(4000 to 1000, last.offset to last.n)
        assertFalse(w.done)
        w.onResult(last, ok(5000))
        assertTrue(w.done)
        assertEquals(5000, w.written)
    }

    @Test fun theLastPieceIsShort() {
        val w = OtaWindow(2500, chunk = 1000, window = 8)
        val p = List(3) { w.take() }
        assertEquals(listOf(1000, 1000, 500), p.map { it.n })
        assertFalse(w.canSend())
    }

    @Test fun otaOffsetStartsAgainThereAndTheStaleRefusalsAreIgnored() {
        val w = OtaWindow(6000, chunk = 1000, window = 4)
        val p = List(4) { w.take() }          // 0, 1000, 2000, 3000; the board kept only up to 1000
        w.onResult(p[0], ok(1000))
        w.onResult(p[1], ok(2000))
        assertEquals(OtaWindow.Verdict.Go, w.onResult(p[2], offset(1000)))
        assertEquals(1000, w.next)
        assertEquals(1000, w.written)
        assertEquals(1, w.resends)
        // a piece sent before the restart is refused too: stale, no second restart
        assertEquals(OtaWindow.Verdict.Go, w.onResult(p[3], offset(1000)))
        assertEquals(1, w.resends)
        assertEquals(1000, w.take().offset)
    }

    @Test fun aLostResultStartsAgainFromWhatTheBoardConfirmed() {
        val w = OtaWindow(4000, chunk = 1000, window = 4)
        val p = List(4) { w.take() }
        w.onResult(p[0], ok(1000))
        w.onLost(p[1])
        assertEquals(1000, w.next)
        // the next ones did reach the board after all: their oks still count
        w.onResult(p[2], ok(3000))
        assertEquals(3000, w.written)
        val again = w.take()
        assertEquals(1000, again.offset)
        // the board has more than that: it says where it is, and we jump there
        assertEquals(OtaWindow.Verdict.Go, w.onResult(p[3], ok(4000)))
        assertEquals(OtaWindow.Verdict.Go, w.onResult(again, offset(4000)))
        assertEquals(4000, w.next)
        assertTrue(w.done)
    }

    @Test fun anotherRefusalOrANonsenseOffsetFails() {
        val w = OtaWindow(3000, chunk = 1000)
        val p = w.take()
        assertTrue(w.onResult(p, Mo.Result(Frames.OTA_CHUNK, Mo.FLASH, 0x105)) is OtaWindow.Verdict.Fail)
        val w2 = OtaWindow(3000, chunk = 1000)
        val q = w2.take()
        assertTrue(w2.onResult(q, offset(0)) is OtaWindow.Verdict.Fail)        // it wants what we sent
        val w3 = OtaWindow(3000, chunk = 1000)
        w3.take()
        val r = w3.take()
        assertTrue(w3.onResult(r, offset(4000)) is OtaWindow.Verdict.Fail)     // past the end
    }

    @Test fun endlessResendsFail() {
        val w = OtaWindow(3000, chunk = 1000, maxResends = 3)
        repeat(3) { assertEquals(OtaWindow.Verdict.Go, w.onLost(w.take())) }
        assertTrue(w.onLost(w.take()) is OtaWindow.Verdict.Fail)
    }
}
