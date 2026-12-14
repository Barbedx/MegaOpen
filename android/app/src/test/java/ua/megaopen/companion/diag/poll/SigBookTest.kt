package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.link.Mo

/** What goes to the board as SIG_SET: on change, every 10 s while fresh, clears once, refusals kept. */
class SigBookTest {
    private fun SigBook.at(t: Long, name: String, v: Int?) { now = t; put(name, v) }
    private fun List<Mo.Sig>.names() = map { it.name }

    @Test fun aNewValueGoesOutOnceThenEveryTenSeconds() {
        val b = SigBook()
        b.at(0, "cabin_temp", 215)
        val first = b.due(0)
        assertEquals(listOf("cabin_temp"), first.names())
        assertEquals(215, first[0].value)
        assertTrue(b.due(100).isEmpty())
        b.at(5000, "cabin_temp", 215)                  // the same value: no frame
        assertTrue(b.due(5000).isEmpty())
        b.at(9000, "cabin_temp", 215)
        assertEquals(listOf("cabin_temp"), b.due(10_000).names())
    }

    @Test fun aChangeGoesOutAtOnce() {
        val b = SigBook()
        b.at(0, "clim_set", 200); b.due(0)
        b.at(300, "clim_set", 205)
        assertEquals(205, b.due(300).single().value)
    }

    @Test fun aValueNotReadAgainIsNotKeptAlive() {
        val b = SigBook()
        b.at(0, "eng_batt", 1250); b.due(0)
        assertEquals(1, b.due(10_000).size)
        assertEquals(1, b.due(20_000).size)
        assertTrue(b.due(30_000).isEmpty())            // 30 s since the poller put it: the board shows "--"
    }

    @Test fun aClearGoesOutOnceAndIsForgotten() {
        val b = SigBook()
        b.at(0, "cabin_temp", 215); b.due(0)
        b.at(100, "cabin_temp", null)
        val c = b.due(100).single()
        assertTrue(c.clear)
        assertTrue(b.due(50_000).isEmpty())
        assertTrue("cabin_temp" !in b.values())
    }

    @Test fun refusedNamesWaitForAChange() {
        val b = SigBook()
        b.at(0, "ddt_x", 1); b.at(0, "cabin_temp", 2)
        val sent = b.due(0)
        b.refused(sent, 1L, Mo.SIG_UNKNOWN)             // entry 0, ddt_x: tried once more
        assertTrue(b.refusedNames().isEmpty())
        val again = b.due(100)
        assertEquals(listOf("ddt_x"), again.names())
        b.refused(again, 1L, Mo.SIG_UNKNOWN)            // the second in a row: refused
        assertEquals(listOf("ddt_x"), b.refusedNames())
        b.at(9000, "ddt_x", 1); b.at(9000, "cabin_temp", 2)
        assertEquals(listOf("cabin_temp"), b.due(10_000).names())
        b.at(11_000, "ddt_x", 3)
        assertEquals(listOf("ddt_x"), b.due(11_000).names())
    }

    @Test fun busyIsAgainNeverRefused() {
        // `busy`: the car task's queue was full. A stable value (a DTC count of 0) must not stay
        // unsent until it changes, or the board shows "--" 30 s later.
        val b = SigBook()
        b.at(0, "eng_dtc", 0)
        repeat(3) {
            val sent = b.due(it * 100L)
            assertEquals(listOf("eng_dtc"), sent.names())
            b.refused(sent, 1L, Mo.BUSY)
        }
        assertTrue(b.refusedNames().isEmpty())
        assertEquals(listOf("eng_dtc"), b.due(400).names())
    }

    @Test fun aFailedFrameAndANewSessionSendAgain() {
        val b = SigBook()
        b.at(0, "a", 1)
        val sent = b.due(0)
        b.failed(sent)
        assertEquals(listOf("a"), b.due(100).names())
        b.resend()
        assertEquals(listOf("a"), b.due(200).names())
    }

    @Test fun atMost32InAFrame() {
        val b = SigBook()
        repeat(40) { b.at(0, "s$it", it) }
        assertEquals(32, b.due(0).size)
        assertEquals(8, b.due(0).size)
    }
}
