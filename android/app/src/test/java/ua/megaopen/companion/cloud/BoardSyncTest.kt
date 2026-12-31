package ua.megaopen.companion.cloud

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.link.HttpWire
import java.io.IOException

/** The board's settings and their file on GitHub, against a stand-in board that answers as src/cfg/SettingsJson.cpp does. */
class BoardSyncTest {
    private class FakeBoard(override val label: String = "MegaOpen-4580", override var fw: String = "2.1.1") : Board {
        val v = linkedMapOf<String, Any>("autoTime" to true, "huBright" to false, "ledBrightness" to 60, "mediaStyle" to "tape",
            "logTags" to "", "panelRole" to "extension", "radioCode" to "1234", "usbPage" to "https://github.com/a/b", "ledHuSleep" to 90)
        val posts = ArrayList<String>()
        var dead = false
        /** Answers after this many more POSTs stop coming (the cable out). */
        var postsLeft = Int.MAX_VALUE
        var refuse = ""
        /** Answers this to every GET / POST instead. */
        var getCode = 200
        var postCode = 200

        override suspend fun request(method: String, path: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Long): HttpWire.Response {
            if (dead) throw IOException("no link")
            if (method == "GET" && getCode != 200) return HttpWire.Response(getCode, emptyMap(), "busy".toByteArray())
            if (method == "POST" && postCode != 200) return HttpWire.Response(postCode, emptyMap(), "hu_busy".toByteArray())
            if (method == "GET") return ok(when (path) {
                "/api/settings/meta" -> META
                "/api/settings" -> JSONObject(v as Map<*, *>).put("fw", fw).put("build", "x").put("cfgVer", 15).toString()
                else -> error(path)
            })
            if (postsLeft-- <= 0) throw IOException("no link")
            val j = JSONObject(String(body!!))
            for (k in j.keys()) {
                posts += "$k=${j.get(k)}"
                if (k == refuse) return HttpWire.Response(400, emptyMap(), "$k: absent".toByteArray())
                // 1..69 is 70 on the board (SettingsRegistry.cpp ledHuSleep)
                v[k] = if (k == "ledHuSleep" && j.getInt(k) in 1..69) 70 else j.get(k)
            }
            return ok("""{"ok":true}""")
        }

        private fun ok(s: String) = HttpWire.Response(200, emptyMap(), s.toByteArray())
    }

    private val gh = FakeGitHub()
    private val store = MapStore(tok = "t", dev = "mo-4580")
    private val cloud = Cloud(store, gh)
    private val said = ArrayList<String>()
    private val board = FakeBoard()
    private val port = MutableStateFlow<Board?>(null)
    private var sync = BoardSync(port, cloud, said::add)
    private val path = "mo-4580/config/settings.json"
    private var edits = 0

    private fun text() = String(gh.files.getValue(path).bytes)
    private fun file() = JSONObject(text()).getJSONObject("settings")
    private fun put(text: String) { gh.files[path] = FakeGitHub.Stored("edit${++edits}", text.toByteArray()) }
    /** The owner's edit on GitHub. */
    private fun edit(vararg kv: Pair<String, Any>) {
        val o = JSONObject(text())
        kv.forEach { (k, v) -> o.getJSONObject("settings").put(k, v) }
        put(o.toString(2))
    }
    private fun puts() = gh.calls.count { it.startsWith("PUT") }

    @Test fun theFirstRunWritesTheBoardOverAnOldFile() = runTest {
        put("""{"v":1,"fw":"1.23.4","settings":{"autoTime":false,"ledBrightness":10,"wifiAuto":true},"meta":{"entries":{}}}""")
        sync.check(board)
        assertEquals(emptyList<String>(), board.posts)
        assertEquals(true, board.v["autoTime"])
        assertEquals(true, file().get("autoTime"))
        assertEquals(60, file().get("ledBrightness"))
        assertEquals("2.1.1", JSONObject(text()).get("fw"))
        assertFalse(file().has("wifiAuto"))
        sync.check(board)
        assertEquals(1, puts())
    }

    @Test fun secretsAndTheWiringStayOnTheBoard() = runTest {
        sync.check(board)
        assertEquals(setOf("autoTime", "huBright", "ledBrightness", "ledHuSleep", "logTags", "mediaStyle"), file().keySet())
        assertFalse("1234" in text())
        edit("radioCode" to "9876", "panelRole" to "emulator", "apPass" to "hunter2222")
        sync.check(board)
        assertEquals(emptyList<String>(), board.posts)
        assertFalse(file().has("radioCode") || file().has("panelRole") || file().has("apPass"))
        assertTrue(said.any { "radioCode: not set from GitHub" in it })
        assertFalse(said.any { "9876" in it || "hunter2222" in it })
    }

    @Test fun autoTimeFromGitHubReachesTheBoardAndNothingElseIsWritten() = runTest {
        board.v["autoTime"] = false
        sync.check(board)
        edit("autoTime" to true)
        sync.check(board)
        assertEquals(listOf("autoTime=true"), board.posts)
        assertEquals(true, board.v["autoTime"])
        assertTrue(said.any { "autoTime: false -> true (GitHub)" in it })
        sync.check(board)
        assertEquals(1, board.posts.size)
        assertEquals(1, puts())                 // the taken copy is not sent back
    }

    @Test fun aChangeOnTheBoardGoesUp() = runTest {
        sync.check(board)
        board.v["huBright"] = true
        sync.check(board)
        assertEquals(true, file().get("huBright"))
        assertEquals(emptyList<String>(), board.posts)
        assertEquals(2, puts())
    }

    @Test fun bothSidesChangedOtherKeysBothStand() = runTest {
        sync.check(board)
        board.v["huBright"] = true
        edit("ledBrightness" to 120)
        sync.check(board)
        assertEquals(listOf("ledBrightness=120"), board.posts)
        assertEquals(true, file().get("huBright"))
        assertEquals(120, file().get("ledBrightness"))
    }

    @Test fun bothSidesChangedOneKeyTheBoardsStays() = runTest {
        sync.check(board)
        board.v["ledBrightness"] = 30
        edit("ledBrightness" to 120)
        sync.check(board)
        assertEquals(emptyList<String>(), board.posts)
        assertEquals(30, file().get("ledBrightness"))
        assertTrue(said.any { "ledBrightness: changed on both sides, the board's 30 stays, GitHub's 120 dropped" in it })
    }

    @Test fun badValuesAreDroppedOneByOneAndTheRestIsTaken() = runTest {
        sync.check(board)
        edit("ledBrightness" to 999, "huBright" to "yes", "mediaStyle" to "nope", "noSuch" to 1, "autoTime" to false)
        sync.check(board)
        assertEquals(listOf("autoTime=false"), board.posts)
        for (k in listOf("ledBrightness", "huBright", "mediaStyle", "noSuch"))
            assertEquals(k, 1, said.count { "board setting $k: " in it && "dropped" in it })
        assertEquals(60, file().get("ledBrightness"))
        assertFalse(file().has("noSuch"))
        assertEquals(false, file().get("autoTime"))
    }

    @Test fun whatTheBoardRefusesOrBringsIntoRangeIsWrittenBackAsItIs() = runTest {
        sync.check(board)
        board.refuse = "huBright"
        edit("huBright" to true, "ledHuSleep" to 5)
        sync.check(board)
        assertEquals(false, file().get("huBright"))
        assertEquals(70, file().get("ledHuSleep"))
        assertTrue(said.any { "huBright: the board refused true (absent)" in it })
        assertTrue(said.any { "ledHuSleep: 90 -> 70 (GitHub, asked 5)" in it })
        val n = gh.calls.count { it.startsWith("PUT") }
        sync.check(board)
        assertEquals(n, puts())
    }

    @Test fun aBrokenFileIsLeftAloneUntilItIsMended() = runTest {
        sync.check(board)
        val good = text()
        for (bad in listOf("{ \"v\": 2, \"settings\": { \"autoTime\": fal", "[]", """{"v":2}""", """{"v":2,"settings":[1]}""",
            """{"settings":{"autoTime":false}}""", """{"v":3,"settings":{"autoTime":false}}""")) {
            put(bad)
            said.clear()
            board.v["huBright"] = board.v["huBright"] != true       // the board's own changes do not go over it either
            sync.check(board)
            sync.check(board)
            assertEquals(bad, 1, said.count { "is broken" in it })
            assertEquals(bad, text())
            assertTrue(cloud.state.value.boardFileBad)
        }
        assertEquals(emptyList<String>(), board.posts)
        assertEquals(1, puts())
        board.v["huBright"] = true
        put(good)
        edit("ledBrightness" to 120)
        sync.check(board)
        assertFalse(cloud.state.value.boardFileBad)
        assertEquals(listOf("ledBrightness=120"), board.posts)
        assertEquals(true, file().get("huBright"))
    }

    @Test fun aBrokenFileAtTheFirstRunIsLeftToo() = runTest {
        put("{ nope")
        sync.check(board)
        assertEquals("{ nope", text())
        assertEquals(0, puts())
    }

    @Test fun anEditWhileTheFileIsBeingWrittenIsMergedNotOverwritten() = runTest {
        sync.check(board)
        board.v["huBright"] = true
        gh.beforePut = { edit("autoTime" to false) }
        sync.check(board)
        assertEquals(listOf("autoTime=false"), board.posts)
        assertEquals(false, file().get("autoTime"))
        assertEquals(true, file().get("huBright"))
        assertTrue(said.any { "changed on GitHub meanwhile" in it })
    }

    @Test fun anEditTakenBackWhileTheFileIsBeingWrittenIsTakenBackOnTheBoard() = runTest {
        sync.check(board)
        board.v["huBright"] = true                                  // so there is something to write
        edit("autoTime" to false)
        gh.beforePut = { edit("autoTime" to true) }
        sync.check(board)
        assertEquals(listOf("autoTime=false", "autoTime=true"), board.posts)
        assertEquals(true, file().get("autoTime"))
        assertEquals(true, file().get("huBright"))
    }

    @Test fun aFileMadeBeforeOurFirstWriteIsNotOverwrittenUnread() = runTest {
        gh.beforePut = { put("{ nope") }
        sync.check(board)
        assertEquals("{ nope", text())
        assertTrue(cloud.state.value.boardFileBad)
    }

    @Test fun aFileThatNeverStopsChangingWaitsForTheNextCheck() = runTest {
        sync.check(board)
        val was = text()
        board.v["huBright"] = true
        gh.conflicts = 100
        sync.check(board)
        assertEquals(was, text())
        assertEquals(97, gh.conflicts)
        gh.conflicts = 0
        sync.check(board)
        assertEquals(true, file().get("huBright"))
    }

    @Test fun anOldCopyPutBackIsNeverApplied() = runTest {
        sync.check(board)
        put("""{"v":1,"fw":"1.23.4","settings":{"autoTime":false,"ledBrightness":10}}""")
        sync.check(board)
        assertEquals(emptyList<String>(), board.posts)
        assertEquals(true, file().get("autoTime"))
        assertEquals(2, JSONObject(text()).get("v"))
        assertTrue(said.any { "old copy, it differed in: autoTime, ledBrightness" in it })
    }

    @Test fun anotherRepositoryIsAFirstMeetingAndTheFirstKeepsItsAgreement() = runTest {
        // one GitHub for each repository: the made-up one keeps files by path only
        val second = FakeGitHub()
        val two = Cloud(store) { m, url, h, b -> (if ("/repos/o/second/" in url) second else gh).call(m, url, h, b) }
        val s = BoardSync(port, two, said::add)
        s.check(board)
        second.files[path] = FakeGitHub.Stored("other", """{"v":2,"fw":"x","settings":{"autoTime":false}}""".toByteArray())
        two.setRepo("o/second")
        s.check(board)
        assertEquals(emptyList<String>(), board.posts)
        assertEquals(true, JSONObject(String(second.files.getValue(path).bytes)).getJSONObject("settings").get("autoTime"))
        assertTrue(said.any { "first meeting), it differed in: autoTime" in it })
        two.setRepo(Cloud.DEFAULT_REPO)
        edit("huBright" to true)
        s.check(board)
        assertEquals(listOf("huBright=true"), board.posts)
    }

    @Test fun anEditWaitsForTheBoardAcrossARestartOfTheApp() = runTest {
        sync.check(board)
        board.dead = true
        edit("autoTime" to false)
        sync.check(board)
        assertEquals(false, file().get("autoTime"))
        board.dead = false
        sync = BoardSync(port, cloud, said::add)
        sync.check(board)
        assertEquals(false, board.v["autoTime"])
    }

    @Test fun theCableOutHalfwayTheRestGoesNextTime() = runTest {
        sync.check(board)
        edit("autoTime" to false, "huBright" to true)
        board.postsLeft = 1
        sync.check(board)
        assertEquals(1, board.posts.size)
        board.postsLeft = Int.MAX_VALUE
        sync.check(board)
        assertEquals(listOf("autoTime=false", "huBright=true"), board.posts)
        assertFalse(said.any { "both sides" in it })
    }

    @Test fun aBusyBoardIsSaidAndTheEditGoesNextTime() = runTest {
        sync.check(board)
        edit("autoTime" to false)
        board.postCode = 503
        sync.check(board)
        assertEquals(1, said.count { "autoTime: the board answered 503, not set" in it })
        assertEquals(true, board.v["autoTime"])
        assertEquals(false, file().get("autoTime"))         // the edit is still there
        board.postCode = 200
        board.getCode = 500
        sync.check(board)
        assertEquals(1, said.count { "the board answered 500 to /api/settings;" in it })
        board.getCode = 200
        sync.check(board)
        assertEquals(false, board.v["autoTime"])
    }

    @Test fun offlineNothingIsLost() = runTest {
        sync.check(board)
        gh.offline = true
        board.v["huBright"] = true
        sync.check(board)
        assertEquals(false, file().get("huBright"))
        gh.offline = false
        sync.check(board)
        assertEquals(true, file().get("huBright"))
    }

    @Test fun aSettingOfANewerBoardGoesUpAndCanBeEditedAtOnce() = runTest {
        board.v.remove("huBright")
        sync.check(board)
        board.v["huBright"] = false
        edit("huBright" to true)
        sync.check(board)
        assertEquals(true, board.v["huBright"])
    }

    @Test fun eachBoardHasItsOwnFile() = runTest {
        sync.check(board)
        val other = FakeBoard("MegaOpen-8428").also { it.v["autoTime"] = false }
        sync.check(other)
        assertEquals(true, file().get("autoTime"))
        assertTrue("mo-8428/config/settings.json" in gh.files)
        assertEquals(emptyList<String>(), board.posts + other.posts)
    }

    @Test fun switchedOffNothingGoes() = runTest {
        store.on -= Cloud.Cat.Settings
        BoardSync(port, Cloud(store, gh), said::add).check(board)
        assertEquals(emptyList<String>(), gh.calls)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun aBoardThatComesUpIsCheckedAndThenEveryTenMinutes() = runTest {
        sync.start(backgroundScope)
        advanceTimeBy(AppSync.CHECK_MS * 2)
        assertEquals(emptyList<String>(), gh.calls)          // no board: nothing is asked
        port.value = board
        advanceTimeBy(BoardSync.SETTLE_MS + 1)
        // GitHub is called on Dispatchers.IO: real time for it, the test's clock for the rest
        fun until(stepMs: Long, done: () -> Boolean) {
            val end = System.currentTimeMillis() + 10_000
            while (!done() && System.currentTimeMillis() < end) { advanceTimeBy(stepMs); Thread.sleep(5) }
            assertTrue(done())
        }
        until(1) { store.notes.isNotEmpty() }
        edit("autoTime" to false)
        until(AppSync.CHECK_MS / 10) { board.v["autoTime"] == false }
        assertEquals(listOf("autoTime=false"), board.posts)
    }

    private companion object {
        const val META = """{"settings":[
            {"id":"sources","tag":"Sources","type":"group"},
            {"id":"autoTime","tag":"Clock from HU","type":"bool","parent":"sources"},
            {"id":"huBright","tag":"Screen by dash","type":"bool"},
            {"id":"ledBrightness","tag":"Brightness","type":"int","min":0,"max":255,"step":15},
            {"id":"ledHuSleep","tag":"Radio asleep","type":"int","min":0,"max":3600,"step":10},
            {"id":"mediaStyle","tag":"Text style","type":"enum","enum":[{"v":"classic"},{"v":"tape"}]},
            {"id":"logTags","tag":"Log per tag","type":"str","max":160},
            {"id":"panelRole","tag":"Role","type":"enum","reboot":true,"enum":[{"v":"emulator"},{"v":"extension"}]},
            {"id":"radioCode","tag":"Radio code","type":"str","max":4},
            {"id":"usbPage","tag":"USB page","type":"str","max":120},
            {"id":"huMessages","tag":"HU messages","type":"table","volatile":true,"rows":3,"cols":[]}]}"""
    }
}
