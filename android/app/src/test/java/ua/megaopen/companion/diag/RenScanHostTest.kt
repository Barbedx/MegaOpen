package ua.megaopen.companion.diag

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.link.HttpWire

/** What RenScan's page gets from the app: requests as the tester, the arm, the state, the car's file. */
class RenScanHostTest {
    @get:Rule val tmp = TemporaryFolder()

    private val sent = ArrayList<DiagReq>()
    private var reply: DiagReply = DiagReply.Ok(byteArrayOf(0x61, 0x80.toByte(), 0xAA.toByte()), 0x765)
    private val arbiter = DiagArbiter({ r -> sent += r; reply }) { 0L }
    private val calls = ArrayList<String>()
    private var obd = """{"on":true,"armed":true,"armLeftS":540,"standing":true}"""
    private var postCode = 200
    private var postText = """{"ok":true}"""
    private var up = true
    private var kicked = 0
    private val board = BoardCall { method, path, body ->
        calls += "$method $path ${body ?: ""}".trim()
        if (method == "GET") HttpWire.Response(200, emptyMap(), obd.toByteArray())
        else HttpWire.Response(postCode, emptyMap(), postText.toByteArray())
    }
    private val watch by lazy { ua.megaopen.companion.ddt.WatchStore(java.io.File(tmp.root, "watch.json")) }
    private var watchOn = 0
    private fun host() = RenScanHost(arbiter, board, { up }, java.io.File(tmp.root, "car.json"), { kicked++ }, watch, { watchOn++ })
    private fun same(expected: String, o: JSONObject) = assertEquals(JSONObject(expected).toString(), o.toString())

    @Test fun aRequestGoesAsTheTesterAndItsReplyComesBackInHex() = runBlocking {
        same("""{"st":"ok","resp":"6180AA"}""", host().request("745", "21 80", 1000))
        assertEquals("745 2180", sent.single().toString())
        assertEquals(1000, sent.single().timeoutMs)
        assertTrue("the poller leaves that ECU", arbiter.skip(0x745))
    }

    @Test fun everyKindOfReply() = runBlocking {
        val h = host()
        reply = DiagReply.Negative(0x12); same("""{"st":"negative","resp":"7F2112"}""", h.request("745", "2180", 1000))
        reply = DiagReply.Timeout; same("""{"st":"timeout"}""", h.request("745", "2180", 1000))
        reply = DiagReply.Bad; same("""{"st":"bad"}""", h.request("745", "2180", 1000))
        reply = DiagReply.Refused(9, "obd_arm"); same("""{"st":"refused","code":"obd_arm"}""", h.request("745", "14FF00", 1000))
        reply = DiagReply.Lost("no_link"); same("""{"st":"lost","code":"no_link"}""", h.request("745", "2180", 1000))
    }

    @Test fun aRequestThatIsNotHexIsRefusedHereAndTheTimeoutIsKeptInTheBoardsRange() = runBlocking {
        val h = host()
        same("""{"st":"refused","code":"obd_param"}""", h.request("74Z", "2180", 1000))
        same("""{"st":"refused","code":"obd_param"}""", h.request("745", "218", 1000))
        assertTrue(sent.isEmpty())
        h.request("745", "2180", 60_000)
        h.request("745", "2180", 1)
        assertEquals(listOf(5000, 100), sent.map { it.timeoutMs })
    }

    @Test fun whileAnElmAppHoldsTheBusTheRequestIsRefusedHeldAndKickLetsItGo() = runBlocking {
        arbiter.elmOpen()
        val h = host()
        same("""{"st":"refused","code":"held"}""", h.request("745", "2180", 1000))
        assertEquals("elm", h.status().getString("holder"))
        h.kick()
        assertEquals(1, kicked)
    }

    @Test fun theStatusIsTheBoardsLastWordAndNeverWaits() = runBlocking {
        val h = host()
        same("""{"link":true,"armed":false,"armLeftS":0,"standing":null,"holder":""}""", h.status())
        h.refresh()
        same("""{"link":true,"armed":true,"armLeftS":540,"standing":true,"holder":""}""", h.status())
        obd = """{"on":false,"armed":false,"armLeftS":0,"standing":null}"""
        up = false
        h.refresh()
        same("""{"link":false,"armed":false,"armLeftS":0,"standing":null,"holder":""}""", h.status())
    }

    @Test fun theArmSwitchesTheAdapterOnWithIt_aRefusalIsTheBoardsWord() = runBlocking {
        val h = host()
        same("""{"st":"ok"}""", h.arm())
        assertTrue(calls.first().startsWith("POST /api/obd "))
        same("""{"on":true,"arm":true}""", JSONObject(calls.first().removePrefix("POST /api/obd ")))
        postCode = 403; postText = "obd_moving"
        same("""{"st":"refused","code":"obd_moving"}""", h.arm())
    }

    /** The app's own door: a write, a reset or an unlock does not reach the board, whatever the page asks. */
    @Test fun aChangeThisVersionDoesNotMakeIsRefusedHere() = runBlocking {
        val h = host()
        for (r in listOf(
            "7E0 3B8156", "745 3BA014FF", "74B 3B0D000000", "7E0 3B92", "752 3B10FF", "7E0 2EF19056", "7E0 2701", "7E0 1101", "7E0 1181", "7E0 11FA",
            "7E0 11", "7E0 11FF00", "745 11FF", "74B 11FF", "752 11FF", "752 30010003", "752 2F0101", "752 310100", "752 320100", "745 04", "745 080000",
            "7E0 310100", "7E0 320100", "7E0 317F00", "743 310201", "742 310100", "74B 300320", "74B 300311", "7E0 3025", "7E0 3025000500", "745 30250005",
            "7E1 14FF01", "7E1 140002", "7E1 140003", "7E1 140004", "7E1 14FF05", "7E1 14FF053BAC", "7E1 14FF07", "7E1 14FF0000", "7E1 14", "745 144000", "7E0 14FFFFFF",
            "7E0 316B0000", "7E0 316B0001", "7E0 310600", "7E0 320600", "74B 300220", "74B 30041100",
            "745 2801", "745 2901", "745 340000", "745 36", "745 37", "745 8501", "745 3D00", "745 2C01",
        )) {
            val (tx, hex) = r.split(" ")
            same("""{"st":"refused","code":"write_off"}""", h.request(tx, hex, 1000))
        }
        assertTrue(sent.isEmpty())
        val go = listOf("745 14FF00", "752 14FF00", "752 14FFFFFF", "740 144000", "7E1 14FF00", "7E0 31080002", "7E0 31080003", "7E0 11FF", "7E0 30250005", "74B 30042001", "745 3017000F", "7E0 310700", "745 2180", "7E0 10C0", "7E0 17FF00", "7E0 3E01", "743 22F190")
        for (r in go) h.request(r.substringBefore(' '), r.substringAfter(' '), 1000)
        assertEquals(go, sent.map { it.toString() })
    }

    /** The commands are in the tab (the owner, 2026-12-27); which of them: tests/release.test.ts. */
    @Test fun theCommandsAreOfferedInTheTab() = assertTrue(RenScanHost.COMMANDS)

    /** The page in the APK is one that asks the app (an older bundle would offer commands unasked). */
    @Test fun theShippedPageAsksTheAppAboutCommands() {
        val js = java.io.File("src/main/assets/renscan/assets").listFiles()!!.filter { it.name.startsWith("index-") && it.name.endsWith(".js") }
        assertEquals(1, js.size)
        assertTrue(js[0].readText().contains(".commands()"))
    }

    /** The page in the APK asks the app about the codes its base has not, and for the UCH's list. */
    @Test fun theCodesOfAReplyAreTheAppsWord() {
        val h = RenScanHost(arbiter, board, { up }, java.io.File(tmp.root, "car.json"), {}, watch, describe = { tx, b -> org.json.JSONArray().put("%X %d".format(tx, b.size)) })
        assertEquals("""["7E0 5"]""", h.codes("7E0", "570125024E"))
        assertEquals("[]", h.codes("7E0", "zz"))
        assertEquals("17FF00", h.codesRequest("745"))
        assertEquals("", h.codesRequest("7E0"))
        val js = java.io.File("src/main/assets/renscan/assets").listFiles()!!.single { it.name.startsWith("index-") && it.name.endsWith(".js") }.readText()
        assertTrue(js.contains(".codes(") && js.contains(".codesRequest("))
    }

    @Test fun theBlockToOpenIsGivenOnce() {
        val h = host()
        assertEquals("", h.takeTarget())
        h.target = "7E0"
        assertEquals("7E0", h.takeTarget())
        assertEquals("", h.takeTarget())
    }

    @Test fun theScanIsKnownFromTheFile() {
        val h = host()
        assertFalse(h.scanned.value)
        h.saveCar("""[{"id":"a","ecus":[]}]""")
        assertTrue(h.scanned.value)
        assertTrue(host().scanned.value)
        h.saveCar("[]")
        assertFalse(h.scanned.value)
    }

    @Test fun theCarIsKeptInItsFile() {
        val h = host()
        assertEquals("", h.loadCar())
        h.saveCar("""[{"id":"a"}]""")
        assertEquals("""[{"id":"a"}]""", host().loadCar())
        h.saveCar("[]")
        assertEquals("[]", h.loadCar())
        assertFalse(java.io.File(tmp.root, "car.json.tmp").exists())
    }

    @Test fun whatBlocksHadIsKeptInItsFile() {
        assertEquals("", host().loadKept())
        assertTrue(host().saveKept("""{"k":"1"}"""))
        assertEquals("""{"k":"1"}""", host().loadKept())
        assertFalse(java.io.File(tmp.root, "kept.json.tmp").exists())
        // no room for it: the page is told, and what was there stays
        java.io.File(tmp.root, "kept.json.tmp").mkdir()
        assertFalse(host().saveKept("{}"))
        assertEquals("""{"k":"1"}""", host().loadKept())
    }

    @Test fun aFailedSaveLeavesTheOldCopiesAndTheFolderIsSyncedAfterEach() {
        val synced = mutableListOf<java.io.File>()
        val h = RenScanHost(arbiter, board, { up }, java.io.File(tmp.root, "car.json"), {}, watch, syncDir = { synced += it })
        assertTrue(h.saveKept("{}"))
        assertTrue(h.saveKept("""{"k":"2"}"""))
        assertEquals(listOf(tmp.root, tmp.root), synced)
        // the power went between the two renames: the old copies are found
        val kept = java.io.File(tmp.root, "kept.json")
        val old = java.io.File(tmp.root, "kept.json.old")
        assertTrue(kept.renameTo(old))
        assertEquals("""{"k":"2"}""", h.loadKept())
        assertTrue(old.delete())
        // no rename works (folders that are not empty in the way): what is there is not deleted
        for (d in listOf(kept, old)) assertTrue(d.mkdir() && java.io.File(d, "x").createNewFile())
        assertFalse(h.saveKept("{}"))
        assertTrue(java.io.File(kept, "x").exists())
        assertEquals(2, synced.size)
    }

    private val temp = """{"tx":"744","req":"21C1","byte":9,"bit":0,"len":8,"signed":false,"mul":5,"div":1,"add":-400,"dec":1,"code":"PR001","label":"Температура в салоні","unit":"°C"}"""

    @Test fun readConstantlyKeepsTheValueSwitchesTheReadingOnAndNothingGoesToTheCar() {
        val h = host()
        same("""{"st":"ok","name":"rs_744_pr001"}""", h.watch(temp))
        assertEquals(1, watchOn)
        assertEquals("Температура в салоні", watch.rows().single().label)
        same("""{"st":"already"}""", h.watch(temp))
        assertEquals(1, watchOn)
        same("""{"name":"rs_744_pr001","tx":"744","req":"21C1","byte":9,"bit":0,"len":8}""", org.json.JSONArray(h.watched()).getJSONObject(0))
        assertTrue(h.unwatch("rs_744_pr001"))
        assertFalse(h.unwatch("rs_744_pr001"))
        assertEquals("[]", h.watched())
        assertTrue("asking for a value sends nothing", sent.isEmpty() && calls.isEmpty())
    }

    @Test fun onlyAReadIsEverReadConstantly() {
        val h = host()
        for (req in listOf("14FF00", "3B8101", "2E0101", "10C0", "17FF00"))
            same("""{"st":"not_read"}""", h.watch(temp.replace("21C1", req)))
        same("""{"st":"bad"}""", h.watch("not json"))
        same("""{"st":"bad"}""", h.watch(temp.replace("\"byte\":9", "\"byte\":1")))
        assertTrue(watch.rows().isEmpty())
        assertEquals(0, watchOn)
    }

    @Test fun theSeventhValueIsRefused() {
        val h = host()
        for (i in 1..6) same("""{"st":"ok","name":"rs_744_pr00$i"}""", h.watch(temp.replace("PR001", "PR00$i").replace("\"byte\":9", "\"byte\":${9 + i}")))
        same("""{"st":"full"}""", h.watch(temp.replace("PR001", "PR099").replace("\"byte\":9", "\"byte\":40")))
    }
}
