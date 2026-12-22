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
        val r = c.report()
        val end = t - 250                                                         // the last request, not the clock
        assertEquals(end, r.toMs)
        val e = r.rows.first { it.id == "engine_watch" }
        assertEquals(81L, e.ok)
        assertEquals(21_250L, e.gapMs)
        assertEquals(Coverage.TESTER, e.gapWhy)
        assertTrue("${e.perS}", e.perS > 1.9 && e.perS < 2.0)                      // 80 intervals in 41 s: the hole counts
        val a = r.rows.first { it.id == "blk_abs" }
        assertEquals(Coverage.KEY_OFF, a.gapWhy)                                    // from its one read to the drive's end
        assertEquals(end - 1_000_500, a.gapMs)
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
        assertEquals("7F 80", c.report().rows[0].gapWhy)
        c.start(10_000)
        assertTrue(c.report().rows.isEmpty())
    }

    /**
     * Review of 084f27c8: the table must survive a head unit that sleeps before it is told, or a
     * killed app. The counts written to the disk are taken up again and go on; the drive ends at
     * its last request, so the night's parking is in no source's longest gap.
     */
    @Test fun theCountsAreKeptOverAKillAndTheParkingIsNoGap() {
        val a = Coverage()
        a.start(1_000_000)
        a.sources(listOf(Triple("engine_watch", "7E0", true)))
        var t = 1_000_000L
        repeat(20) { a.asked("engine_watch", "7E0", ok, t); t += 250 }
        val disk = a.json(a.report())                              // the periodic save
        // the app is killed; a new one takes the file up and the drive goes on
        val b = Coverage()
        b.restore(b.parse(disk)!!)
        assertTrue(b.any)
        repeat(20) { b.asked("engine_watch", "7E0", ok, t); t += 250 }
        val last = t - 250
        // the table is asked for ten hours later (the next morning's link): the drive still ends at its last request
        val r = b.report()
        val e = r.rows.single()
        assertEquals(40L, e.ok)
        assertEquals(1_000_000L, r.fromMs)
        assertEquals(last, r.toMs)
        assertEquals(250L, e.gapMs)
        assertTrue(!Coverage().any)
    }
}

class DriveEventsTest {
    private val start = DriveEvents.Do.Start
    private val arm = DriveEvents.Do.Arm
    private val rest = DriveEvents.Do.Rest
    private val none = DriveEvents.Do.None

    /** mo-4580, 17-21.12: every record began with the engine running, and the key went off 4-7 s after the stop. */
    @Test fun theBlocksAreReadOnceAtTheDrivesStartThoughTheEngineRuns() {
        val e = DriveEvents()
        e.newBoot()
        assertEquals(start, e.step(running = true, moving = false))
        assertEquals(none, e.step(running = true, moving = false))        // once
        assertEquals(rest, e.step(running = true, moving = true))         // it moves off: one not read yet is left alone
        assertEquals(none, e.step(running = true, moving = true))
        assertEquals(arm, e.step(running = false, moving = false))        // the stop
        assertEquals(none, e.step(running = false, moving = false))
        assertTrue(!e.movedAtStart)
    }

    /** The one exception: the car already moves when the reads begin. No session in the middle of the drive; the stop is next. */
    @Test fun aCarAlreadyMovingAtTheStartWaitsForTheStop() {
        val e = DriveEvents()
        e.newBoot()
        assertEquals(none, e.step(running = true, moving = true))
        assertTrue(e.movedAtStart)
        assertEquals(none, e.step(running = true, moving = false))        // a traffic light later is no start
        assertEquals(arm, e.step(running = false, moving = false))
    }

    /** Review of 8e4c0eef: a speed not known is not a standing car. The start waits for the speed; a speed lost after it rests the blocks. */
    @Test fun anUnknownSpeedIsNotStanding() {
        val e = DriveEvents()
        e.newBoot()
        assertEquals(none, e.step(running = true, moving = null))
        assertEquals(none, e.step(running = true, moving = null))
        assertEquals(start, e.step(running = true, moving = false))       // the speed came: it stands
        assertEquals(rest, e.step(running = true, moving = null))         // the speed is gone: as moving
        val m = DriveEvents().also { it.newBoot() }
        assertEquals(none, m.step(running = true, moving = null))
        assertEquals(none, m.step(running = true, moving = true))         // the speed came: it moves
        assertTrue(m.movedAtStart)
        // the engine not running needs no speed (the ignition before the start, the stop)
        val o = DriveEvents().also { it.newBoot() }
        assertEquals(arm, o.step(running = false, moving = null))
    }

    /** A new USB link in the middle of a drive is no start; the ignition on before the start arms, the start rests. */
    @Test fun aNewLinkInTheDriveIsNoStart() {
        val e = DriveEvents()
        e.newBoot()
        assertEquals(arm, e.step(running = false, moving = false))        // the ignition, the engine not started
        assertEquals(rest, e.step(running = true, moving = false))        // it starts
        e.newLink(unread = true)                                          // USB dropped and came back, the same boot
        assertEquals(none, e.step(running = true, moving = false))
        assertEquals(none, e.step(running = true, moving = true))
        e.newBoot()                                                       // the board restarted in the drive, the car moving
        assertEquals(none, e.step(running = true, moving = true))
        assertTrue(e.movedAtStart)
    }

    /** Review of 8e4c0eef: the link went before the start's read was through: the blocks not read yet get it again, standing; else not. */
    @Test fun aStartCutShortByALostLinkIsGivenAgainToTheUnreadBlocks() {
        val e = DriveEvents()
        e.newBoot()
        assertEquals(start, e.step(running = true, moving = false))
        e.newLink(unread = true)                                          // USB went in the middle of it
        assertEquals(none, e.step(running = true, moving = null))         // no speed yet on the new link: wait
        assertEquals(start, e.step(running = true, moving = false))
        e.newLink(unread = false)                                         // every block was read: nothing again
        assertEquals(none, e.step(running = true, moving = false))
        // the car moved off before the link went: the start is over, a later link gives none
        val m = DriveEvents().also { it.newBoot() }
        assertEquals(start, m.step(running = true, moving = false))
        assertEquals(rest, m.step(running = true, moving = true))
        m.newLink(unread = true)
        assertEquals(none, m.step(running = true, moving = false))
        // the link went before the start was even given (no rpm yet): it is still due
        val d = DriveEvents().also { it.newBoot() }
        d.newLink(unread = true)
        assertEquals(start, d.step(running = true, moving = false))
    }
}

class CoverageFileTest {
    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()
    private val ok = DiagReply.Ok(byteArrayOf(0x61), 0)

    /** Review of 8e4c0eef: the counts written in a drive are there after the process is killed, and the drive goes on from them. */
    @Test fun theDrivesCountsAreWrittenAndTakenUpAfterAKill() {
        val f = java.io.File(tmp.root, "sub/coverage-live.json")
        val a = Coverage()
        a.start(1_000_000)
        a.sources(listOf(Triple("engine_watch", "7E0", true), Triple("blk_abs", "740", true)))
        repeat(10) { a.asked("engine_watch", "7E0", ok, 1_000_000L + it * 250) }
        a.asked("blk_abs", "740", DiagReply.Timeout, 1_000_100)
        CoverageFile(f).save(boot = 2184, ran = true, c = a)
        assertTrue(f.isFile && !java.io.File(f.path + ".tmp").exists())
        // the process is killed here; the next one reads the file
        val s = CoverageFile(f).load()!!
        assertEquals(2184L, s.boot)
        assertTrue(s.ran)
        val b = Coverage().also { it.restore(s.report) }
        b.asked("engine_watch", "7E0", ok, 1_002_500)
        val r = b.report()
        assertEquals(11L, r.rows.first { it.id == "engine_watch" }.ok)
        assertEquals(1L, r.rows.first { it.id == "blk_abs" }.asked)
        assertEquals("timeout", r.rows.first { it.id == "blk_abs" }.why)
        assertEquals(1_000_000L, r.fromMs)
        assertEquals(1_002_500L, r.toMs)
        // a torn file is no file; a told table's file is gone
        f.writeText("{\"boot\":21")
        assertEquals(null, CoverageFile(f).load())
        CoverageFile(f).clear()
        assertTrue(!f.exists())
        assertEquals(null, CoverageFile(f).load())
    }
}
