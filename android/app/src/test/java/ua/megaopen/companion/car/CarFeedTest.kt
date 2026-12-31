package ua.megaopen.companion.car

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.link.HttpWire
import java.io.IOException

/** The feed's two requests: the A/C's ([Sig.FEED_AC]) never touches the main frame. Virtual time. */
@OptIn(ExperimentalCoroutinesApi::class)
class CarFeedTest {
    /** Answers the main request in 20 ms with a speed that grows by one; the A/C's by [ac]. */
    private class Fake(val now: () -> Long) : Board {
        override val label = "fake"
        override val fw = "2.0.15"
        var ac: suspend () -> String = { RUNS }
        var speed = 0
        val mainAt = ArrayList<Long>()
        val acAt = ArrayList<Long>()
        var acOut = 0
        var acMost = 0
        override suspend fun request(method: String, path: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Long): HttpWire.Response {
            val text = if (path == CarFrame.query(Sig.FEED_AC)) {
                acAt += now()
                acMost = maxOf(acMost, ++acOut)
                try { ac() } finally { acOut-- }
            } else {
                mainAt += now()
                delay(20)
                """{"t":1,"v":{"speed":[${++speed},10]}}"""
            }
            return HttpWire.Response(200, emptyMap(), text.toByteArray())
        }
    }

    private class Rig(val board: Fake, val feed: CarFeed) {
        val frame get() = feed.frames.value!!
        val comp get() = frame.values[Sig.AC_COMP]
    }

    private fun TestScope.rig(own: () -> Map<String, Double> = { emptyMap() }): Rig {
        val t0 = 1_000_000L                             // a real clock is far from 0 (Link.lastMs 0: no answer yet)
        val clock = { t0 + currentTime }
        val b = Fake { currentTime }
        val feed = CarFeed(MutableStateFlow<Board?>(b), own = own, clock = clock, parse = StandardTestDispatcher(testScheduler))
        (backgroundScope as CoroutineScope).launch { feed.run() }
        return Rig(b, feed)
    }

    /** The main request goes every round (400 ms and its 20 ms), its frame always fresh. */
    private fun TestScope.mainGoesOn(r: Rig, ms: Long) {
        val from = r.board.mainAt.size
        repeat((ms / 100).toInt()) {
            advanceTimeBy(100)
            assertEquals("at $currentTime", "board", r.frame.source)
            assertTrue("the speed stands at $currentTime", r.frame.values.getValue(Sig.SPEED) >= r.board.speed - 1)
        }
        assertTrue("${r.board.mainAt.size - from} rounds in $ms ms", r.board.mainAt.size - from >= ms / 420 - 1)
    }

    @Test fun theAcComesEveryOtherRoundBesideTheMainValues() = runTest {
        val r = rig()
        advanceTimeBy(1_000)
        assertEquals(1.0, r.comp!!, 0.0)
        assertEquals(1.0, r.frame.values[Sig.AC_REQUEST]!!, 0.0)
        mainGoesOn(r, 8_000)
        assertTrue("every other round: ${r.board.acAt}", r.board.acAt.zipWithNext { a, b -> b - a }.all { it >= 800 })
        assertTrue(r.board.acAt.size >= 9)
        r.board.ac = { STANDS }
        advanceTimeBy(1_000)
        assertEquals(0.0, r.comp!!, 0.0)
    }

    @Test fun aHungAcRequestLeavesTheMainFrameAloneAndGoesStale() = runTest {
        val r = rig()
        advanceTimeBy(1_000)
        // as the link gives up on a GET: two tries of 2 s
        r.board.ac = { delay(4_000); throw IOException("timeout") }
        val n = r.board.acAt.size
        mainGoesOn(r, 8_000)
        assertEquals("the last known stands", 1.0, r.comp!!, 0.0)
        mainGoesOn(r, 4_000)
        assertNull("nothing for 10 s: no value, not off", r.comp)
        assertNull(r.frame.values[Sig.AC_REQUEST])
        assertEquals("one at a time", 1, r.board.acMost)
        val hung = r.board.acAt.drop(n)
        assertTrue("after a hung one a pause: $hung", hung.zipWithNext { a, b -> b - a }.all { it >= 4_800 })
        r.board.ac = { RUNS }
        mainGoesOn(r, 6_000)
        assertEquals("it comes back", 1.0, r.comp!!, 0.0)
    }

    @Test fun aFailedAcRequestLeavesTheMainFrameAlone() = runTest {
        val r = rig()
        r.board.ac = { throw IOException("HTTP 503") }
        advanceTimeBy(1_000)
        mainGoesOn(r, 4_000)
        assertNull(r.comp)
        assertTrue("not oftener than when it answers", r.board.acAt.zipWithNext { a, b -> b - a }.all { it >= 800 })
        r.board.ac = { "not json" }
        mainGoesOn(r, 2_000)
        assertNull(r.comp)
    }

    /** The evaporator's age goes on while its answer is kept: 6 s old at the answer, it has 4 s left; the rest of the row keeps its own hold. */
    @Test fun theEvaporatorGoesOnceItIsTenSecondsOldThoughItsAnswerIsHeld() = runTest {
        val r = rig(own = { mapOf(Sig.AC_PRESS to 5.0) })
        r.board.ac = { """{"t":1,"v":{"clim_evap":[3.0,6000],"ac_comp_upc":[1,6000]}}""" }
        advanceTimeBy(500)
        assertEquals(3.0, r.frame.values[Sig.CLIM_EVAP])
        r.board.ac = { throw IOException("no answer") }
        val from = currentTime
        while (currentTime - from < 9_000) {
            advanceTimeBy(100)
            val evap = r.frame.values[Sig.CLIM_EVAP]
            if (currentTime - from <= 3_000) assertEquals("at ${currentTime - from}", 3.0, evap)
            if (currentTime - from >= 4_100) assertNull("at ${currentTime - from}", evap)
            assertEquals("the compressor at ${currentTime - from}", 1.0, r.comp)
            assertEquals("the pressure at ${currentTime - from}", 5.0, r.frame.values[Sig.AC_PRESS])
        }
        r.board.ac = { """{"t":1,"v":{"clim_evap":[4.0,50],"ac_comp_upc":[1,50]}}""" }
        advanceTimeBy(1_500)
        assertEquals("a new one comes back", 4.0, r.frame.values[Sig.CLIM_EVAP])
    }

    @Test fun theAppsOwnPressureIsInTheFrameOnlyWithABoard() = runTest {
        var bar: Double? = 12.4
        val r = rig(own = { bar?.let { mapOf(Sig.AC_PRESS to it) } ?: emptyMap() })
        advanceTimeBy(50)
        assertEquals("none", r.frame.source)            // the first frame, before an answer
        assertNull(r.frame.values[Sig.AC_PRESS])
        advanceTimeBy(1_000)
        assertEquals(12.4, r.frame.values[Sig.AC_PRESS]!!, 0.0)
        assertEquals(1.0, r.comp!!, 0.0)
        assertTrue(Sig.SPEED in r.frame.values)
        r.board.ac = { delay(4_000); throw IOException("timeout") }
        bar = 5.4                                       // a hung A/C request does not hold the pressure either
        advanceTimeBy(1_000)
        assertEquals(5.4, r.frame.values[Sig.AC_PRESS]!!, 0.0)
        bar = null
        advanceTimeBy(200)
        assertNull(r.frame.values[Sig.AC_PRESS])
    }

    private companion object {
        const val RUNS = """{"t":1,"v":{"ac_request":[1,10],"clim_ac_sel":[1,10],"ac_comp_upc":[1,10]}}"""
        const val STANDS = """{"t":1,"v":{"ac_request":[1,10],"clim_ac_sel":[1,10],"ac_comp_upc":[0,10]}}"""
    }
}
