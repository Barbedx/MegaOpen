package ua.megaopen.companion.cloud

import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.link.UsbLink
import ua.megaopen.companion.link.UsbSeen
import java.io.File

/**
 * The app's own log (owner, 2026-12-15: the board on USB showed nothing and the app had never
 * sent a line): it goes to the head unit's own folder with no board met, survives no network
 * and a killed process, and carries no token.
 */
class HuLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val t0 = 1_765_800_000_000L   // 2025-12-15, any fixed time

    @Test fun withNoBoardTheLogGoesToTheHeadUnitsOwnFolder() = runTest {
        val gh = FakeGitHub()
        val cloud = Cloud(MapStore(tok = "t"), gh)          // no board ever met: device ""
        val out = tmp.newFolder("out")
        val outbox = Outbox(out, backgroundScope, cloud, {})
        val log = HuLog(tmp.newFolder("hu"), outbox, "hu-abc123") { t0 }

        log.write("companion 2.0.1 started")
        log.write("usb: came 303A:4002 \"MegaOpen\"")
        log.flush()

        assertEquals("", cloud.config.device)
        val rel = HuLog.remote(log.run, t0, 0)
        val queued = File(out, "logs/hu-abc123/$rel").readText()
        assertTrue(queued.contains("companion 2.0.1 started\n"))
        assertTrue(queued.contains("usb: came 303A:4002"))
        // and the Outbox sends it there, not to a board's folder
        assertEquals(null, cloud.gate(Cloud.Cat.Logs, "hu-abc123"))
    }

    @Test fun aCopyGoesOnlyWhenTheLogGrew() = runTest {
        val cloud = Cloud(MapStore(tok = "t"), FakeGitHub())
        val out = tmp.newFolder("out")
        val log = HuLog(tmp.newFolder("hu"), Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 }
        log.write("one")
        log.flush()
        val f = File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, 0))
        f.delete()                                   // sent
        log.flush()
        assertFalse(f.exists())                      // nothing new: no copy
        log.write("two")
        log.flush()
        assertTrue(f.readText().endsWith("two\n"))   // the whole part, again
    }

    @Test fun aFullPartGoesWholeAndANewOneStarts() = runTest {
        val cloud = Cloud(MapStore(tok = "t"), FakeGitHub())
        val out = tmp.newFolder("out")
        val log = HuLog(tmp.newFolder("hu"), Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 }
        val line = "x".repeat(HuLog.LINE_MAX)
        var n = 0
        while (!File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, 0)).exists()) { log.write(line); n++ }
        assertTrue(n > HuLog.PART_MAX / (HuLog.LINE_MAX + 64))
        log.flush()
        assertTrue(File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, 1)).readText().contains("xxx"))
    }

    @Test fun whatAKilledRunLeftGoesAtTheNextStart() = runTest {
        val cloud = Cloud(MapStore(tok = "t"), FakeGitHub())
        val out = tmp.newFolder("out")
        val dir = tmp.newFolder("hu")
        val before = HuLog(dir, Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 }
        before.write("the last line before the kill")
        before.crash("main", IllegalStateException("boom"))
        // never flushed: the process died

        val later = HuLog(dir, Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 + 3_600_000 }
        later.handOverOldRuns()
        val got = File(out, "logs/hu-1/" + HuLog.remote(before.run, t0, 0)).readText()
        assertTrue(got.contains("the last line before the kill"))
        assertTrue(got.contains("CRASH in main: java.lang.IllegalStateException: boom"))
        assertFalse(File(dir, before.run).exists())
    }

    @Test fun offlineTheCopyWaitsAndGoesWhenTheNetworkIsBack() = runTest {
        val gh = FakeGitHub(offline = true)
        val cloud = Cloud(MapStore(tok = "t"), gh)
        val out = tmp.newFolder("out")
        val log = HuLog(tmp.newFolder("hu"), Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 }
        log.write("no network here")
        log.flush()
        val rel = HuLog.remote(log.run, t0, 0)
        assertEquals(Cloud.Why.Offline, cloud.put(Cloud.Cat.Logs, rel, File(out, "logs/hu-1/$rel").readBytes(), "hu-1")
            .let { (it as GitHub.Outcome.Wait).why })
        assertTrue(File(out, "logs/hu-1/$rel").exists())          // kept for later
        gh.offline = false
        cloud.put(Cloud.Cat.Logs, rel, File(out, "logs/hu-1/$rel").readBytes(), "hu-1")
        assertTrue(String(gh.files["hu-1/$rel"]!!.bytes).contains("no network here"))
    }

    @Test fun noTokenOrPasswordReachesTheLog() = runTest {
        val cloud = Cloud(MapStore(tok = "t"), FakeGitHub())
        val out = tmp.newFolder("out")
        val log = HuLog(tmp.newFolder("hu"), Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 }
        log.write("cloud: Authorization: Bearer ghp_abcdefghijklmnopqrstuvwxyz0123456789 refused")
        log.write("token=github_pat_11AAAAAAA0abcdefghijklmnop_qrstu wifi pass=megaopen123")
        log.flush()
        val text = File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, 0)).readText()
        assertFalse(text, text.contains("ghp_"))
        assertFalse(text, text.contains("github_pat_"))
        assertFalse(text, text.contains("megaopen123"))
        assertTrue(text, text.contains("pass=***"))
        assertEquals("Bearer *** refused", HuLog.scrub("Bearer abc.def refused"))
    }

    @Test fun scrubLeavesOrdinaryWordsAlone() {
        assertEquals("cloud: repo a/b, a token is set, on: logs", HuLog.scrub("cloud: repo a/b, a token is set, on: logs"))
        assertEquals("ghp_short", HuLog.scrub("ghp_short"))
    }

    @Test fun theHeadUnitsFolderIsStableAndHidesItsId() {
        val d = HuLog.deviceOf("9774d56d682e549c")
        assertEquals(d, HuLog.deviceOf(" 9774D56D682E549C "))
        assertTrue(d, Regex("^hu-[0-9a-f]{6}$").matches(d))
        assertFalse(d.contains("9774"))
        assertEquals("", Cloud.deviceOf(d))                     // never mistaken for a board's folder
    }

    @Test fun theRunsNameAndPathRoundTrip() {
        val run = HuLog.runName(t0)
        assertEquals(t0 / 1000, HuLog.runTime(run) / 1000)
        assertTrue(HuLog.remote(run, t0, 2), Regex("""^\d{4}-\d{2}-\d{2}/run-\d{8}-\d{6}/log-002\.txt$""").matches(HuLog.remote(run, t0, 2)))
        assertEquals(HuLog.remote(run, t0, 2), Outbox.safe(HuLog.remote(run, t0, 2)))
    }

    // ---- the event lines ----

    @Test fun usbLinesSayWhatCameAndWhetherAndroidLetsUsOpenIt() {
        val board = UsbSeen.Dev("/dev/bus/usb/001/004", BuildConfig.USB_VID, BuildConfig.USB_PID, "MegaOpen", listOf(0xEF, 0x02, 0x0A, 0xFF))
        val rom = UsbSeen.Dev("/dev/bus/usb/001/006", 0x303A, 0x1001, "Espressif", listOf(0xEF))
        val came = HuEvents.usbLine(UsbSeen.Event(0, true, board), permitted = false)
        assertTrue(came, came.startsWith("usb: came ${board.id} \"MegaOpen\" classes EF 02 0A FF at /dev/bus/usb/001/004, the board"))
        assertTrue(came, came.endsWith("permission no"))
        assertTrue(HuEvents.usbLine(UsbSeen.Event(0, true, rom), true).contains("ROM USB"))
        assertFalse(HuEvents.usbLine(UsbSeen.Event(0, false, board), false).contains("permission"))
    }

    @Test fun linkAndConnectionLinesNameTheState() {
        assertEquals("usb link: failed: claim", HuEvents.linkLine(UsbLink.State.Failed("claim")))
        assertEquals("usb link: Android did not give the permission for the board", HuEvents.linkLine(UsbLink.State.NoPermission))
        assertEquals("usb link: up, HELLO MegaOpen-4580 fw 2.0.1 image recovery",
            HuEvents.linkLine(UsbLink.State.Up(JSONObject().put("name", "MegaOpen-4580").put("fw", "2.0.1").put("image", "recovery"))))
        assertEquals("board: on USB, MegaOpen-4580 fw 2.0.1", HuEvents.connLine(BoardConnection.State.Usb("MegaOpen-4580", "2.0.1")))
    }

    @Test fun theCloudLineNeverHoldsTheTokenAndSaysWhenThereIsNone() {
        val none = HuEvents.cloudLine(Cloud.Config("Barbedx/megaopen-logs", false, setOf(Cloud.Cat.Logs), ""))
        assertTrue(none, none.contains("NO TOKEN"))
        assertTrue(none, none.contains("none met yet"))
        assertEquals(none, HuLog.scrub(none))
        val set = HuEvents.cloudLine(Cloud.Config("Barbedx/megaopen-logs", true, setOf(Cloud.Cat.Logs), "mo-4580"))
        assertTrue(set, set.contains("a token is set"))
        assertEquals(set, HuLog.scrub(set))
    }

    @Test fun cloudWaitsAreSaidOnChangeOnly() {
        val a = mapOf(Cloud.Cat.Logs to "")
        val b = mapOf(Cloud.Cat.Logs to "NoToken")
        assertEquals(listOf("cloud: logs waits: NoToken"), HuEvents.changes(a, b))
        assertEquals(emptyList<String>(), HuEvents.changes(b, b))
        assertEquals(listOf("cloud: logs sends again"), HuEvents.changes(b, a))
        assertEquals("Refused 401 Bad credentials", HuEvents.waitText(Cloud.CatState(why = Cloud.Why.Refused, code = 401, text = "Bad credentials")))
    }

    @Test fun netLines() {
        assertEquals("net: none", HuEvents.netLine(emptyList(), false, false))
        assertEquals("net: wifi, internet works", HuEvents.netLine(listOf("wifi"), true, true))
        assertEquals("net: cellular, internet not validated", HuEvents.netLine(listOf("cellular"), true, false))
    }

    @Test fun aRetryingLinkIsSaidOncePerMinute() {
        val r = HuEvents.Repeats(60_000)
        assertTrue(r.fresh("usb link: failed: no HELLO from the board", 0))
        assertFalse(r.fresh("usb link: failed: no HELLO from the board", 30_000))
        assertTrue(r.fresh("usb link: connecting", 30_000))
        assertTrue(r.fresh("usb link: failed: no HELLO from the board", 61_000))
    }
}
