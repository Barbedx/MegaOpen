package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.DiagReply

class CoverageTest {
    private val ok = DiagReply.Ok(byteArrayOf(0x61), 0)

    /** The engine at 4 a second with a 21 s hole (a tester), the ABS read once and then the key is off, the roof silent, the airbag off. */
    @Test fun theDrivesTableCountsAnswersRateAndTheLongestGapWithItsWhy() {
        val c = Coverage()
        c.start(1_000_000)
        c.sources(listOf(Triple("engine_watch", "7E0", true), Triple("blk_abs", "740", true), Triple("blk_roof", "74B", true), Triple("blk_airbag", "752", false)))
        var t = 1_000_000L
        repeat(41) { c.asked("engine_watch", "7E0", ok, t); t += 250 }           // 10 s
        c.idle("engine_watch", "7E0", Coverage.TESTER)
        t += 21_000
        repeat(40) { c.asked("engine_watch", "7E0", ok, t); t += 250 }
        c.asked("blk_abs", "740", ok, 1_000_500)
        c.idle("blk_abs", "740", Coverage.KEY_OFF)
        repeat(3) { c.asked("blk_roof", "74B", DiagReply.Timeout, 1_001_000L + it) }
        val r = c.report(t)
        val e = r.rows.first { it.id == "engine_watch" }
        assertEquals(81L, e.ok)
        assertEquals(21_250L, e.gapMs)
        assertEquals(Coverage.TESTER, e.gapWhy)
        assertTrue("${e.perS}", e.perS > 1.9 && e.perS < 2.0)                      // 80 intervals in 41 s: the hole counts
        val a = r.rows.first { it.id == "blk_abs" }
        assertEquals(Coverage.KEY_OFF, a.gapWhy)                                    // from its one read to the drive's end
        assertEquals(t - 1_000_500, a.gapMs)
        val lines = r.lines()
        assertTrue(lines[0], lines[0].startsWith("coverage: drive ") && lines[0].contains("not recorded"))
        assertTrue(lines.toString(), lines.any { it == "coverage: blk_roof 74B no answer, 3 asked (timeout)" })
        assertTrue(lines.toString(), lines.any { it == "coverage: blk_airbag 752 off" })
        assertTrue(lines.toString(), lines.any { it.startsWith("coverage: engine_watch 7E0 81 answers of 81, ") && it.endsWith("(a tester has the block)") })
        // the file's text and back
        val back = c.parse(c.json(r))!!
        assertEquals(r.lines(), back.lines())
    }

    /** A failure's word stands over "not asked"; a new drive starts from zero. */
    @Test fun aFailureIsTheGapsWhyAndADriveStartsOver() {
        val c = Coverage()
        c.asked("climate", "744", ok, 1000)
        c.asked("climate", "744", DiagReply.Negative(0x80), 2000)
        c.idle("climate", "744", Coverage.KEY_OFF)
        c.asked("climate", "744", ok, 9000)
        assertEquals("7F 80", c.report(9000).rows[0].gapWhy)
        c.start(10_000)
        assertTrue(c.report(11_000).rows.isEmpty())
    }
}
