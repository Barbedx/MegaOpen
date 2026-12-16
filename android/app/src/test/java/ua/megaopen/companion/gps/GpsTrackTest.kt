package ua.megaopen.companion.gps

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.cloud.Cloud
import ua.megaopen.companion.cloud.HuLog
import ua.megaopen.companion.cloud.MapStore
import ua.megaopen.companion.cloud.Outbox
import ua.megaopen.companion.perm.Permissions
import java.io.File

/**
 * The GPS track (owner, 2026-12-16: "which stretch of road it happened on, and how the car
 * went"): a row a second while moving, one in 15 s on a stop, next to the run's log in the
 * head unit's own folder, and the permission asked once.
 */
class GpsTrackTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_765_800_000_000L
    private val lat = 50.450100
    private val lon = 30.523400

    private fun fix(dtMs: Long, dLatM: Double = 0.0, spd: Float? = null, acc: Float? = 5f) =
        GpsTrack.Fix(t0 + dtMs, lat + dLatM / 111_195.0, lon, acc = acc, spd = spd)

    @Test fun movingKeepsARowASecond() {
        val a = fix(0, spd = 14f)
        assertTrue(GpsTrack.Pace.keep(a, null))
        assertTrue(GpsTrack.Pace.keep(fix(1000, 14.0, spd = 14f), a))
        assertTrue(GpsTrack.Pace.keep(fix(950, 13.0, spd = 14f), a))     // a fix a little early still counts
        assertFalse(GpsTrack.Pace.keep(fix(400, 6.0, spd = 14f), a))      // two in one second: one
    }

    @Test fun standingKeepsARowIn15s() {
        val a = fix(0, spd = 0f)
        assertFalse(GpsTrack.Pace.keep(fix(1000, 2.0, spd = 0.2f), a))   // jitter is not moving
        assertFalse(GpsTrack.Pace.keep(fix(14_000, 3.0, spd = 0f), a))
        assertTrue(GpsTrack.Pace.keep(fix(15_000, 3.0, spd = 0f), a))
    }

    @Test fun movedWithNoSpeedCountsAsMoving() {
        val a = fix(0, spd = null)
        assertTrue(GpsTrack.Pace.keep(fix(1000, 12.0, spd = null), a))
        // within the fix's own accuracy: not a move
        assertFalse(GpsTrack.Pace.keep(fix(1000, 12.0, spd = null, acc = 30f), a))
    }

    @Test fun aClockGoingBackKeepsTheRow() {
        assertTrue(GpsTrack.Pace.keep(fix(-5000), fix(0)))
    }

    @Test fun rowFormat() {
        val f = GpsTrack.Fix(t0, 50.4501234, 30.5234567, acc = 4.26f, spd = 13.88f, brg = 359.7f, alt = 171.4, gpsT = t0 + 120)
        assertEquals("$t0,50.450123,30.523457,4.3,13.9,0,171,120", GpsTrack.line(f))
        // nothing but the place: empty fields, the comma count kept
        val bare = GpsTrack.line(GpsTrack.Fix(t0, -1.5, -0.25))
        assertEquals("$t0,-1.500000,-0.250000,,,,,", bare)
        assertEquals(GpsTrack.HEADER.count { it == ',' }, bare.count { it == ',' })
    }

    @Test fun piecesGoNextToTheRunsLogWithAHeader() = runTest {
        val out = tmp.newFolder("out")
        val run = HuLog.runName(t0)
        // no token: the Outbox holds the files, the test reads them
        val track = GpsTrack(tmp.newFolder("gps"), Outbox(out, backgroundScope, Cloud(MapStore(), FakeGitHubNone), {}), "hu-abc123", run)
        track.write(fix(0, spd = 10f))
        track.write(fix(1000, 10.0, spd = 10f))
        track.write(fix(1300, 13.0, spd = 10f))      // thinned
        track.flush()

        val rel = GpsTrack.remote(run, 0)
        assertEquals(HuLog.remote(run, t0, 0).substringBeforeLast('/') + "/gps-000.csv", rel)
        val rows = File(out, "logs/hu-abc123/$rel").readLines()
        assertEquals(GpsTrack.HEADER, rows[0])
        assertEquals(3, rows.size)
        assertTrue(rows[1].startsWith("$t0,"))
        assertEquals(2L, track.kept)

        track.flush()
        assertFalse(File(out, "logs/hu-abc123/" + GpsTrack.remote(run, 1)).exists())   // nothing new: no piece
        track.write(fix(2000, 20.0, spd = 10f))
        track.flush()
        val second = File(out, "logs/hu-abc123/" + GpsTrack.remote(run, 1)).readLines()
        assertEquals(GpsTrack.HEADER, second[0])                                         // each piece reads alone
        assertEquals(2, second.size)
    }

    @Test fun aKilledRunsRowsGoAtTheNextStart() = runTest {
        val out = tmp.newFolder("out")
        val dir = tmp.newFolder("gps")
        val outbox = Outbox(out, backgroundScope, Cloud(MapStore(), FakeGitHubNone), {})
        val oldRun = HuLog.runName(t0)
        GpsTrack(dir, outbox, "hu-1", oldRun).write(fix(0))          // never flushed: killed
        val next = GpsTrack(dir, outbox, "hu-1", HuLog.runName(t0 + 3_600_000))
        next.handOverOldRuns()
        assertTrue(File(out, "logs/hu-1/" + GpsTrack.remote(oldRun, 0)).readText().startsWith(GpsTrack.HEADER))
        assertFalse(File(dir, oldRun).exists())
    }

    @Test fun locationIsAskedOnceNotificationsUntilGiven() {
        val loc = Permissions.LOCATION
        assertArrayEquals(arrayOf("android.permission.POST_NOTIFICATIONS") + loc, Permissions.firstAsk(true, true, false))
        assertArrayEquals(loc, Permissions.firstAsk(false, true, false))
        assertArrayEquals(arrayOf("android.permission.POST_NOTIFICATIONS"), Permissions.firstAsk(true, true, true))
        assertEquals(0, Permissions.firstAsk(false, true, true).size)     // asked before: never again at start
        assertEquals(0, Permissions.firstAsk(false, false, false).size)   // given
    }
}

/** No network calls expected: the Outbox has no token and holds everything. */
private val FakeGitHubNone = ua.megaopen.companion.cloud.FakeGitHub(offline = true)
