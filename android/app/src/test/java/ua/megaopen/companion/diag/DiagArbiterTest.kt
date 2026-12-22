package ua.megaopen.companion.diag

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who has the bus in the app: one tester, the poller around its ECU, the scan. */
class DiagArbiterTest {
    private var now = 0L
    private val sent = ArrayList<String>()
    private val ok = DiagReply.Ok(byteArrayOf(0x61), 0x765)
    private val port = DiagPort { r -> sent += r.toString(); ok }
    private val arb = DiagArbiter(port) { now }
    private fun req(tx: Int) = DiagReq(tx, byteArrayOf(0x21, 0x80.toByte()))

    /** mo-4580, 21.12 19:37:24: the tab opened on the move cut 21 s out of the engine's record. */
    @Test fun onTheMoveTheEngineIsReadBesideTheTabAndItsScan() = runBlocking {
        assertTrue(arb.tab(req(0x7E0)) is DiagReply.Ok)
        assertTrue(arb.skip(0x7E0))                          // standing: the tab's ECU is its own
        assertFalse(arb.skip(0x7E0, moving = true))
        arb.scan(true)
        assertFalse(arb.skip(0x7E0, moving = true))
        assertTrue("the other blocks still wait for the scan", arb.skip(0x744, moving = true))
        arb.scan(false)
        assertTrue(arb.tab(req(0x745)) is DiagReply.Ok)
        assertTrue("only the engine", arb.skip(0x745, moving = true))
    }

    @Test fun nobodyAroundEveryPollGoes() {
        for (ecu in listOf(0x744, 0x745, 0x7E0, 0x740, null)) assertFalse("$ecu", arb.skip(ecu))
        assertEquals("", arb.holder)
    }

    @Test fun thePollerSkipsOnlyTheTabsEcuForTenSecondsAfterItsLastRequest() = runBlocking {
        assertTrue(arb.tab(req(0x745)) is DiagReply.Ok)
        assertTrue(arb.skip(0x745))
        assertFalse(arb.skip(0x744))
        assertFalse(arb.skip(0x7E0))
        assertTrue("a client of several ECUs waits for any tester", arb.skip(null))
        now = DiagArbiter.HOLD_MS - 1
        assertTrue(arb.skip(0x745))
        now = DiagArbiter.HOLD_MS
        assertFalse(arb.skip(0x745))
        assertFalse(arb.skip(null))
    }

    @Test fun theTabsNextEcuTakesTheHold() = runBlocking {
        arb.tab(req(0x745))
        arb.tab(req(0x7E0))
        assertTrue(arb.skip(0x7E0))
        assertFalse(arb.skip(0x745))
    }

    @Test fun aScanStopsEveryPollUntilItEnds() {
        arb.scan(true)
        for (ecu in listOf(0x744, 0x7E0, null)) assertTrue("$ecu", arb.skip(ecu))
        now = 60_000
        assertTrue(arb.skip(0x744))
        arb.scan(false)
        assertFalse(arb.skip(0x744))
    }

    @Test fun oneTester_theElmAppIsRefusedWhileTheTabWorks() = runBlocking {
        arb.tab(req(0x745))
        assertFalse(arb.elmOpen())
        now = DiagArbiter.HOLD_MS
        assertTrue(arb.elmOpen())
        assertEquals("elm", arb.holder)
    }

    @Test fun oneTester_theElmAppIsRefusedDuringAScan() {
        arb.scan(true)
        assertFalse(arb.elmOpen())
    }

    @Test fun oneTester_theTabIsRefusedWhileAnElmAppIsOn_nothingIsSent() = runBlocking {
        assertTrue(arb.elmOpen())
        val r = arb.tab(req(0x745))
        assertEquals(DiagReply.Refused(0, DiagArbiter.HELD), r)
        assertTrue(sent.isEmpty())
        arb.elmClose()
        assertTrue(arb.tab(req(0x745)) is DiagReply.Ok)
    }

    @Test fun thePollerSkipsTheElmAppsEcu_theEngineUntilItSetsAHeader() {
        arb.elmOpen()
        assertTrue(arb.skip(0x7E0))
        assertFalse(arb.skip(0x744))
        arb.elmEcu(0x744)
        assertTrue(arb.skip(0x744))
        assertFalse(arb.skip(0x7E0))
        arb.elmEcu(DiagArbiter.FUNCTIONAL)
        assertTrue(arb.skip(0x7E0))
        arb.elmClose()
        assertTrue("held a while after it went", arb.skip(0x7E0))
        now += DiagArbiter.HOLD_MS
        assertFalse(arb.skip(0x7E0))
    }

    @Test fun thePollersRequestWaitsWhileTheTabsIsInFlight() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val order = ArrayList<String>()
        val slow = DiagPort { r -> if (r.tx == 0x745) gate.await(); order += "%03X".format(r.tx); ok }
        val a = DiagArbiter(slow) { now }
        val tab = async { a.tab(req(0x745)) }
        kotlinx.coroutines.yield()
        val poll = async { a.poller.request(req(0x744)) }
        kotlinx.coroutines.delay(100)
        assertTrue("the poll has not gone ahead of the tab", order.isEmpty())
        gate.complete(Unit)
        withTimeout(2000) { tab.await(); poll.await() }
        assertEquals(listOf("745", "744"), order)
    }

    @Test fun theElmHeaderIsReadFromTheBytesAsTheyCome() {
        val seen = ArrayList<Int>()
        val h = ElmHeader { seen += it }
        fun feed(s: String) = s.toByteArray().let { h.feed(it, 0, it.size) }
        feed("ATZ\rAT SH 7")
        feed("45\r21 80\ratsh7e0\r\nATCRA 7E8\rATSH 18DAF110\rATD\r")
        assertEquals(listOf(0x7DF, 0x745, 0x7E0, 0x7DF), seen)
    }
}
