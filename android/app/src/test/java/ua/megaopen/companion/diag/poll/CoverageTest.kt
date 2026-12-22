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
     * The table must survive a head unit that sleeps before it is told, or a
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
    private val arm = DriveEvents.Do.Arm
    private val rest = DriveEvents.Do.Rest
    private val none = DriveEvents.Do.None

    /** [rpm] every 50 ms for [ms] from [from]: what came of it, and when. */
    private fun DriveEvents.run(from: Long, ms: Long, rpm: Double?) =
        (from until from + ms step 50).mapNotNull { t -> step(rpm, t).takeIf { it != none }?.let { it to t } }

    @Test fun onceBeforeTheStartOnceAfterTheStopNothingWhileItRuns() {
        val e = DriveEvents().also { it.newBoot() }
        assertEquals(listOf(arm to 1_000L), e.run(0, 5_000, 0.0))        // the ignition
        assertTrue(e.stands && e.stood)
        assertEquals(rest, e.step(210.0, 5_000))                         // the starter already
        assertTrue(!e.stands)
        assertEquals(emptyList<Any>(), e.run(5_050, 60_000, 800.0))
        assertEquals(listOf(arm to 101_000L), e.run(100_000, 30_000, 0.0))   // the stop
    }

    /** Boots 2155-2194: the record begins with the engine running, the car standing or not. */
    @Test fun anEngineAlreadyRunningGivesNoReadBeforeTheStop() {
        val e = DriveEvents().also { it.newBoot() }
        assertEquals(emptyList<Any>(), e.run(0, 60_000, 800.0))
        assertTrue(!e.stands && !e.stood)
        assertEquals(listOf(arm to 61_000L), e.run(60_000, 5_000, 0.0))
    }

    /** 20:57:57.7-58.2, boot 2190: 386, 0 for 0.1 s, 325, 435, with the engine going on. */
    @Test fun aDipIsNoStop() {
        val e = DriveEvents().also { it.newBoot() }
        e.run(0, 10_000, 750.0)
        for ((k, r) in listOf(386.0, 200.0, 0.0, 0.0, 325.0, 435.0, 1390.0).withIndex()) assertEquals("$r", none, e.step(r, 10_000L + 50 * k))
        assertTrue(!e.stands)
    }

    /** A new link while it runs gives nothing; while it stands, the poller's clients started over and are armed again. */
    @Test fun aNewLinkArmsOnlyAnEngineThatStands() {
        val e = DriveEvents().also { it.newBoot() }
        e.run(0, 5_000, 0.0); e.step(800.0, 5_000)
        e.newLink()
        assertEquals(emptyList<Any>(), e.run(6_000, 30_000, 800.0))
        e.run(40_000, 5_000, 0.0)
        e.newLink()
        assertTrue(!e.stands)
        assertEquals(listOf(arm to 51_000L), e.run(50_000, 5_000, 0.0))
    }

    /** A speed not known is not a standing engine: nothing may be asked, and it is no second event either. */
    @Test fun anUnknownSpeedHoldsTheBlocks() {
        val e = DriveEvents().also { it.newBoot() }
        assertEquals(emptyList<Any>(), e.run(0, 5_000, null))
        assertEquals(listOf(arm to 6_000L), e.run(5_000, 3_000, 0.0))
        assertEquals(none, e.step(null, 8_000)); assertTrue(!e.stands)
        assertEquals(emptyList<Any>(), e.run(9_000, 3_000, 0.0)); assertTrue(e.stands)
        assertEquals(none, e.step(null, 12_000))
        assertEquals(rest, e.step(800.0, 13_000))
    }
}

class EventTurnsTest {
    @Test fun whoHadNoTurnGoesFirstNextTimeInAnotherRunToo() {
        var kept = ""
        val a = EventTurns(null) { kept = it }
        a.arm(listOf("upc", "roof", "abs", "dae"))
        a.had("upc"); a.had("roof"); a.had("cluster")
        assertEquals("abs dae", kept)
        val b = EventTurns(kept) { kept = it }                            // the next drive, the app started again
        assertEquals(listOf("abs", "dae"), b.waiting)
        b.arm(listOf("upc", "roof", "abs"))                              // the steering is switched off since
        assertEquals(listOf("abs", "upc", "roof"), b.waiting)
        for (id in b.waiting) b.had(id)
        assertEquals("", kept)
    }
}

class CoverageFileTest {
    @get:org.junit.Rule val tmp = org.junit.rules.TemporaryFolder()
    private val ok = DiagReply.Ok(byteArrayOf(0x61), 0)

    /** The counts written in a drive are there after the process is killed, and the drive goes on from them. */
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
