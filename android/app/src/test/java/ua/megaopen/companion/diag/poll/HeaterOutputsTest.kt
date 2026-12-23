package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq

/** The heater's relay outputs (`21 12`): when they are asked, how often, and what a silence costs. */
class HeaterOutputsTest {
    private var rpm: Double? = 800.0
    private var coolant: Double? = 20.0
    private var watts: Double? = 0.0
    private var car = true
    private val sink = SigSink { _, _ -> }
    private val c = HeaterOutputsClient({ rpm }, { coolant }, { watts }) { car }.also { it.configure(true, null, 0, sink) }
    private val open = DiagReply.Ok(byteArrayOf(0x50, 0xC0.toByte()), 0x765)
    private val read = DiagReply.Ok(byteArrayOf(0x61, 0x12, 0x20, 0x01, 0x00, 0x30, 0x00), 0x765)

    /** The requests of [from]..[until], each answered in 20 ms by [answer]. */
    private fun run(from: Long, until: Long, answer: (DiagReq) -> DiagReply = { if (it === HeaterOutputsClient.OPEN) open else read }): List<Pair<Long, String>> {
        val sent = ArrayList<Pair<Long, String>>()
        var t = from
        while (t < until) {
            val q = c.due(t)
            if (q != null) { sent += t to q.hex; t += 20; c.done(q, answer(q), t, sink) } else t += 50
        }
        return sent
    }
    private fun List<Pair<Long, String>>.reads() = filter { it.second == "2112" }

    @Test fun onceASecondInItsSessionAndNothingElse() {
        val s = run(0, 60_000)
        assertEquals("10C0", s.first().second)
        assertEquals(setOf("10C0", "2112"), s.map { it.second }.toSet())
        assertTrue("${s.reads().size}", s.reads().size in 54..60)
        assertTrue("${s.size - s.reads().size}", s.size - s.reads().size in 11..15)
        assertTrue(s.reads().zipWithNext { a, b -> b.first - a.first }.all { it <= 1_100 })
        // never a read in a session older than the UCH keeps
        var opened = 0L
        for ((at, q) in s) if (q == "10C0") opened = at else assertTrue(at - opened <= 4_100)
    }

    @Test fun notBeforeTheEngineRunsNorWithoutTheUch() {
        rpm = 0.0; assertTrue(run(0, 5_000).isEmpty())
        rpm = null; assertTrue(run(5_000, 10_000).isEmpty())
        rpm = 800.0; car = false; assertTrue(run(10_000, 15_000).isEmpty())
        car = true; coolant = null; assertTrue(run(15_000, 20_000).isEmpty())
        coolant = 20.0; assertTrue(run(20_000, 25_000).isNotEmpty())
        c.configure(false, null, 25_000, sink); assertTrue(run(25_000, 30_000).isEmpty())
    }

    @Test fun aHeaterThatNeverComesOnEndsWithTheWarmthOrTheTime() {
        run(0, 10_000)
        coolant = 65.0; assertTrue(run(10_000, 20_000).isEmpty())
        coolant = 30.0
        assertTrue(run(20_000, 400_000).last().first < HeaterOutputsClient.COLD_MS)
        rpm = 0.0; run(400_000, 403_000)                       // a new start: its own five minutes
        rpm = 800.0; assertTrue(run(403_000, 410_000).isNotEmpty())
    }

    @Test fun whileItHeatsWhateverTheCoolantAndHalfAMinuteAfter() {
        coolant = 76.0; watts = 1000.0
        assertTrue(run(0, 600_000).reads().last().first > 598_000)
        watts = 0.0
        val tail = run(600_000, 700_000)
        assertTrue("${tail.last()}", tail.last().first in 628_000..630_000)
        // cold again by the word of the sensor: this start's heating is over all the same
        coolant = 30.0; assertTrue(run(700_000, 710_000).isEmpty())
        watts = 300.0; assertTrue(run(710_000, 712_000).isNotEmpty())
    }

    @Test fun aDipOfTheSpeedIsNoStop() {
        // in the tail: it goes on through the dip and ends when it would have
        watts = 600.0; run(0, 10_000)
        watts = 0.0; run(10_000, 20_000)
        rpm = 342.0; assertTrue(run(20_000, 21_500).isNotEmpty())
        rpm = 800.0; coolant = 70.0
        assertTrue(run(21_500, 60_000).last().first in 38_000..40_000)
        // in the cold window: its five minutes are not counted anew
        c.reset(100_000); coolant = 30.0; run(100_000, 300_000)
        rpm = 0.0; run(300_000, 301_000)
        rpm = 800.0; assertTrue(run(301_000, 500_000).last().first < 400_000)
        // two dips apart do not add up; a stop is one, and nothing is asked after it
        c.reset(600_000); run(600_000, 610_000)
        rpm = 342.0; run(610_000, 611_500); rpm = 800.0; run(611_500, 612_000)
        rpm = 342.0; assertTrue(run(612_000, 613_500).isNotEmpty())
        rpm = 0.0; assertTrue(run(613_500, 630_000).all { it.first < 614_100 })
    }

    @Test fun threeSilencesInARowAreHalfAMinuteOfQuiet() {
        val s = run(0, 60_000) { DiagReply.Timeout }
        assertTrue("$s", s.size <= 6 && s.all { it.second == "10C0" })
        assertEquals("backoff", c.state)
        // a dropped session is opened again before the next read
        c.reset(60_000)
        assertSame(HeaterOutputsClient.OPEN, c.due(60_000)); c.done(HeaterOutputsClient.OPEN, open, 60_020, sink)
        assertSame(HeaterOutputsClient.READ, c.due(60_020)); c.done(HeaterOutputsClient.READ, DiagReply.Negative(0x80), 60_040, sink)
        assertNull(c.due(60_500))
        assertSame(HeaterOutputsClient.OPEN, c.due(61_100))
    }
}
