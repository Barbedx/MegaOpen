package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.DiagReply

/**
 * The engine's start read closely (owner, form #510, 2026-12-21): the same five reads for 10 s
 * from the first reply that says the engine runs, each a line; the stop's record takes over at a
 * stop. The car and the loop are StopRecordTest's.
 */
class StartRecordTest {
    private val t = StopRecordTest()
    private fun car() = t.Car()

    /** The board and the app come up with the engine already running (the car, 2026-12-20): recorded from the first reply. */
    @Test fun tenSecondsFromTheFirstReplyThatSaysItRuns() {
        val c = car()
        c.run(15_000)
        assertEquals(2, c.startSaid.size)
        assertTrue(c.startSaid[0], c.startSaid[0].startsWith("start-record: start (engine running, 800 rpm): 21A2 every 125 ms"))
        assertTrue(c.startSaid[1], c.startSaid[1].startsWith("start-record: end (done) after 10.0"))
        val mine = c.asked.filter { c.watch.start.owns(it.second) }
        fun n(hex: String) = mine.count { it.second.hex == hex }
        assertTrue("A2 ${n("21A2")}", n("21A2") in 76..82)
        assertTrue("A1 ${n("21A1")}", n("21A1") in 28..32)
        assertTrue("A7 ${n("21A7")}", n("21A7") in 18..22)
        assertTrue("17 ${n("17FF00")}", n("17FF00") in 9..11)
        assertEquals(mine.size + 1, c.startLines.size)              // and the reply that started it
        assertTrue(c.startLines[1], Regex("""start-record \+0\.\d{3} \d\d:\d\d:\d\d\.\d{3} 21A2 rtt 8: 61A2[0-9A-F]+""").matches(c.startLines[1]))
        // nothing else in its 10 s; after it the ordinary round and the other block again
        val last = mine.last().first
        assertTrue(c.asked.filter { it.first in mine.first().first..last }.all { c.watch.start.owns(it.second) })
        assertTrue(c.asked.any { it.first > last && it.second === c.other.req })
        assertTrue(c.asked.any { it.first > last && it.second.hex == "21A6" })
        assertTrue(c.said.isEmpty())                                 // no stop
    }

    @Test fun onceARunNotAgainUntilTheEngineStops() {
        val c = car()
        c.run(60_000)
        assertEquals(1, c.startSaid.count { it.startsWith("start-record: start") })
    }

    /** Ignition on, the engine not started: nothing; started: recorded. */
    @Test fun notBeforeTheEngineRuns() {
        val c = car().also { it.rpm = 0; it.carRpm = 0.0 }
        c.run(5_000)
        assertTrue(c.startSaid.isEmpty())
        c.rpm = 900; c.carRpm = 900.0
        c.run(7_000)
        assertTrue(c.watch.start.active)
        assertTrue(c.startSaid.single().contains("900 rpm"))
    }

    /** Stopped inside the 10 s: the start's record ends, the stop's begins and keeps its 5 s. */
    @Test fun aStopInsideItHandsOverToTheStopsRecord() {
        val c = car()
        c.run(4_000)
        assertTrue(c.watch.start.active)
        c.stopEngine()
        c.run(12_000)
        assertFalse(c.watch.start.active)
        assertTrue(c.startSaid.last(), c.startSaid.last().let { it.contains("end (ignition off)") || it.contains("end (engine stopped)") })
        assertEquals(1, c.said.count { it.startsWith("stop-record: start") })
        assertTrue(c.said.last(), c.said.last().startsWith("stop-record: end (done)"))
    }

    /** Started again after a stop: a new start record (the stop's ends at once). */
    @Test fun aRestartIsRecordedToo() {
        val c = car()
        c.run(12_000)
        c.stopEngine(); c.run(20_000)
        c.key = true; c.rpm = 850; c.carRpm = 850.0
        c.run(35_000)
        assertEquals(2, c.startSaid.count { it.startsWith("start-record: start") })
    }

    /** A new link (the head unit or the board restarted) with the engine running: recorded again. */
    @Test fun aNewLinkWithTheEngineRunningRecordsAgain() {
        val c = car()
        c.run(12_000)
        c.sched.reset(c.now)
        c.run(14_000)
        assertTrue(c.watch.start.active)
        assertEquals(2, c.startSaid.count { it.startsWith("start-record: start") })
    }

    /**
     * 21.12 19:45:19: the key off, the engine running down through 522 rpm: no start record over the
     * stop's (it started twice then). The key on again and the engine running: one.
     */
    @Test fun noStartWhileTheKeyIsOffOrTheStopIsRecorded() {
        val c = car()
        c.run(12_000)
        c.key = false
        c.run(13_000)                                    // ignition off, the engine still turning
        c.rpm = 0; c.carRpm = 0.0
        c.run(22_000)
        assertEquals(1, c.startSaid.count { it.startsWith("start-record: start") })
        assertEquals(1, c.said.count { it.startsWith("stop-record: start") })
        c.key = true; c.rpm = 800; c.carRpm = 800.0
        c.run(26_000)
        assertEquals(2, c.startSaid.count { it.startsWith("start-record: start") })
    }

    @Test fun aSilentEcuSlowsItThenEndsIt() {
        val c = car()
        c.run(1_000)
        c.reply = { DiagReply.Timeout }
        c.run(9_000)
        assertFalse(c.watch.start.active)
        assertTrue(c.startSaid.last(), c.startSaid.last().contains("in trouble (timeout)"))
    }
}
