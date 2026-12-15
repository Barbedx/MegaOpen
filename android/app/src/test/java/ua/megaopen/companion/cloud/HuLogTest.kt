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

    @Test fun eachFlushSendsOnlyTheNewLinesAsTheNextPiece() = runTest {
        val cloud = Cloud(MapStore(tok = "t"), FakeGitHub())
        val out = tmp.newFolder("out")
        val log = HuLog(tmp.newFolder("hu"), Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 }
        fun piece(n: Int) = File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, n))
        log.write("one")
        log.flush()
        assertTrue(piece(0).readText().endsWith("one\n"))
        log.flush()
        assertFalse(piece(1).exists())               // nothing new: no piece, no commit
        log.write("two")
        log.flush()
        val second = piece(1).readText()
        assertTrue(second.endsWith("two\n"))
        assertFalse(second, second.contains("one"))  // never sent again
        assertEquals(1, second.lines().count { it.isNotEmpty() })
    }

    /** The whole way: HuLog → Outbox's own drain → GitHub's contents API, under hu-…, no board met. */
    @Test fun endToEndThePiecesReachGitHubUnderTheHeadUnitsFolder() = runTest {
        val gh = FakeGitHub()
        val cloud = Cloud(MapStore(tok = "t"), gh)
        val outbox = Outbox(tmp.newFolder("out"), backgroundScope, cloud, {})
        outbox.start()
        val log = HuLog(tmp.newFolder("hu"), outbox, "hu-abc123") { t0 }
        log.write("companion started")
        log.write("usb: came 303A:4002 \"MegaOpen\"")
        log.flush()
        log.write("usb link: failed: claim")
        log.flush()
        val p0 = "hu-abc123/" + HuLog.remote(log.run, t0, 0)
        val p1 = "hu-abc123/" + HuLog.remote(log.run, t0, 1)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(10_000) { while (gh.files[p1] == null) kotlinx.coroutines.delay(20) }
        }
        assertEquals("", cloud.config.device)                          // no board was ever met
        assertTrue(String(gh.files[p0]!!.bytes).contains("usb: came 303A:4002"))
        assertEquals(1, String(gh.files[p1]!!.bytes).lines().count { it.isNotEmpty() })
        // one PUT per piece: each flush is one commit, nothing rewritten
        assertEquals(2, gh.calls.count { it.startsWith("PUT ") })
        assertTrue(gh.calls.all { it.substringAfter(' ').startsWith("hu-abc123/") })
    }

    @Test fun aFullPartGoesWholeAndANewOneStarts() = runTest {
        val cloud = Cloud(MapStore(tok = "t"), FakeGitHub())
        val out = tmp.newFolder("out")
        val log = HuLog(tmp.newFolder("hu"), Outbox(out, backgroundScope, cloud, {}), "hu-1") { t0 }
        val line = "x".repeat(HuLog.LINE_MAX)
        var n = 0
        while (!File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, 0)).exists()) { log.write(line); n++ }
        assertTrue(n > HuLog.PART_MAX / (HuLog.LINE_MAX + 64))
        assertFalse(File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, 1)).exists())
        log.write(line)
        log.flush()
        assertEquals(1, File(out, "logs/hu-1/" + HuLog.remote(log.run, t0, 1)).readText().lines().count { it.isNotEmpty() })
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

    @Test fun wifiNamesAddressesAndHostsAreMasked() {
        assertEquals("wifi ssid=*** up", HuLog.scrub("wifi ssid=HomeNet-5G up"))
        assertEquals("SSID: *** joined", HuLog.scrub("SSID: \"My Flat\" joined"))
        assertEquals("board: lost (x.x.x.x:80)", HuLog.scrub("board: lost (192.168.100.97:80)"))
        assertEquals("on WiFi, x.x.x.x fw 2.0.1", HuLog.scrub("on WiFi, 10.0.0.5 fw 2.0.1"))
        assertEquals("route from https://<host>/topic/abc", HuLog.scrub("route from https://ntfy.example.org/topic/abc"))
        assertEquals("api at <host>:8443 down", HuLog.scrub("api at my-server.example.com:8443 down"))
        assertEquals("board <host> found", HuLog.scrub("board megaopen.local found"))
        assertEquals("ble xx:xx:xx:xx:xx:xx paired", HuLog.scrub("ble AC:67:B2:3C:54:0E paired"))
        assertEquals("v6 x::x up", HuLog.scrub("v6 fe80::1c2b:3cff:fe4d:5e6f up"))
        assertEquals("mail ***@*** set", HuLog.scrub("mail someone@example.com set"))
        // what is no one's: the board's own AP, loopback, GitHub
        assertEquals("AP 192.168.4.1, bench 127.0.0.1:18080, https://api.github.com/repos",
            HuLog.scrub("AP 192.168.4.1, bench 127.0.0.1:18080, https://api.github.com/repos"))
    }

    @Test fun scrubLeavesTimesVersionsAndPackagesAlone() {
        val s = "at 18:49:42 fw 2.0.1 build UE1A.230829.050, com.syu.ms 1.2 (12), usb 303A:4002, ua.megaopen.companion.dev"
        assertEquals(s, HuLog.scrub(s))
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

    @Test fun eachStartHasItsOwnCloudWaits() {
        val noToken = mapOf(Cloud.Cat.Logs to "NoToken")
        val first = HuEvents.Waits()
        assertEquals(listOf("cloud: logs waits: NoToken"), first.next(noToken))
        assertEquals(emptyList<String>(), first.next(noToken))
        // a new start (the process again, another test) says it again: nothing kept from the one before
        assertEquals(listOf("cloud: logs waits: NoToken"), HuEvents.Waits().next(noToken))
    }

    @Test fun aRetryingLinkIsSaidOncePerMinute() {
        val r = HuEvents.Repeats(60_000)
        assertTrue(r.fresh("usb link: failed: no HELLO from the board", 0))
        assertFalse(r.fresh("usb link: failed: no HELLO from the board", 30_000))
        assertTrue(r.fresh("usb link: connecting", 30_000))
        assertTrue(r.fresh("usb link: failed: no HELLO from the board", 61_000))
    }
}
