package ua.megaopen.companion.cloud

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.link.HttpWire
import java.io.IOException

/** CloudClient on a made-up board that answers with the contract's examples (S1's routes). */
@OptIn(ExperimentalCoroutinesApi::class)
class CloudClientTest {
    private class FakeBoard : Board {
        override val via = Board.Via.Wifi
        override val label = "fake"
        override val fw = "1.21.0"
        val calls = mutableListOf<Triple<String, String, JSONObject?>>()
        var cloud = CloudFixtures.text("ok")
        var devices = CloudFixtures.text("devices")
        var postCode = 200
        var postText = """{"ok":true}"""
        var down = false

        override suspend fun request(method: String, path: String, headers: Map<String, String>,
                                     body: ByteArray?, timeoutMs: Long): HttpWire.Response {
            if (down) throw IOException("no way")
            calls += Triple(method, path, body?.let { JSONObject(String(it)) })
            val text = when {
                method == "POST" -> postText
                path == CloudClient.PATH -> cloud
                path.startsWith(CloudClient.DEVICES) -> devices
                else -> return HttpWire.Response(404, emptyMap(), ByteArray(0))
            }
            val code = if (method == "POST") postCode else 200
            return HttpWire.Response(code, mapOf("content-type" to "application/json"), text.toByteArray())
        }

        fun posts() = calls.filter { it.first == "POST" }.map { it.second to it.third!! }
    }

    private fun TestScope.client(b: Board?) = CloudClient(this, MutableStateFlow(b)) { testScheduler.currentTime }

    private fun ready(c: CloudClient) = c.state.value as CloudScreen.Ready

    @Test fun switchesRenameAndSyncSendPost() = runTest {
        val b = FakeBoard()
        val c = client(b)
        c.refresh(); advanceUntilIdle()
        assertEquals("Mégane CC", ready(c).view.conn.name)

        c.setCat("logs", CatChange(on = false))
        c.setCat("car", CatChange(autoPull = true))
        c.setCat("can", CatChange(limitMB = 300))
        c.rename("  Clio  ")
        c.sync()
        c.act("car", "pull")
        c.setToken("github_pat_X")
        c.setRepo("me/logs")
        advanceUntilIdle()

        val p = b.posts()
        assertEquals(listOf(CloudClient.PATH, CloudClient.PATH, CloudClient.PATH, CloudClient.PATH,
            CloudClient.ACT, CloudClient.ACT, CloudClient.PATH, CloudClient.PATH), p.map { it.first })
        val want = listOf(
            """{"cats":{"logs":{"on":false}}}""",
            """{"cats":{"car":{"autoPull":true}}}""",
            """{"cats":{"can":{"limitMB":300}}}""",
            """{"name":"Clio"}""",
            """{"what":"sync"}""",
            """{"cat":"car","what":"pull"}""",
            """{"token":"github_pat_X"}""",
            """{"repo":"me/logs"}""",
        )
        for (i in want.indices) assertTrue("post $i: ${p[i].second}", p[i].second.similar(JSONObject(want[i])))
        // each change is followed by a fresh read
        assertTrue(b.calls.last().let { it.first == "GET" && it.second == CloudClient.PATH })
        assertEquals("", ready(c).error)
        assertEquals(false, ready(c).sending)
    }

    @Test fun aSwitchShowsAtOnceAndTheBoardHasTheLastWord() = runTest {
        val b = FakeBoard()
        val c = client(b)
        c.refresh(); advanceUntilIdle()
        c.setCat("can", CatChange(on = true))
        assertTrue(ready(c).view.cat("can")!!.on)       // before the board answers
        advanceUntilIdle()
        assertEquals(false, ready(c).view.cat("can")!!.on)   // ok.json still says off
    }

    @Test fun aRefusalShowsItsCode() = runTest {
        val b = FakeBoard().apply { postCode = 400; postText = "push_can_mb" }
        val c = client(b)
        c.refresh(); advanceUntilIdle()
        c.setCat("can", CatChange(limitMB = 9000))
        advanceUntilIdle()
        assertEquals("push_can_mb", ready(c).error)
        b.postCode = 200; b.postText = """{"ok":true}"""
        c.sync(); advanceUntilIdle()
        assertEquals("", ready(c).error)
        b.down = true
        c.sync(); advanceUntilIdle()
        assertEquals(CloudClient.E_LINK, ready(c).error)
    }

    @Test fun noBoardSaysSoAndSendsNothing() = runTest {
        val c = CloudClient(backgroundScope, MutableStateFlow<Board?>(null)) { testScheduler.currentTime }
        c.open(); runCurrent()
        assertEquals(CloudScreen.NoBoard, c.state.value)
        c.sync(); runCurrent()
        assertEquals(CloudScreen.NoBoard, c.state.value)
    }

    @Test fun anOlderBoardWithoutCloudIsSaid() = runTest {
        val b = object : Board {
            override val via = Board.Via.Usb
            override val label = "old"
            override val fw = "1.20.6"
            override suspend fun request(method: String, path: String, headers: Map<String, String>,
                                         body: ByteArray?, timeoutMs: Long) = HttpWire.Response(404, emptyMap(), ByteArray(0))
        }
        val c = client(b)
        c.refresh(); advanceUntilIdle()
        assertEquals(CloudScreen.Failed(404), c.state.value)
    }

    @Test fun openingReadsTheListAfreshAndPollsUntilItIsIn() = runTest {
        val b = FakeBoard().apply { devices = """{"state":"loading","err":"","agoS":null,"list":[]}""" }
        val board = MutableStateFlow<Board?>(b)
        val c = CloudClient(backgroundScope, board) { testScheduler.currentTime }
        c.open(); runCurrent()
        assertTrue(ready(c).devices.loading)
        assertTrue(b.calls.any { it.second == "${CloudClient.DEVICES}?refresh=1" })
        b.devices = CloudFixtures.text("devices")
        advanceTimeBy(CloudClient.QUICK_MS + 1)
        val d = ready(c).devices
        assertEquals("ok", d.state)
        assertTrue(d.list.first().self)
        // only one refresh=1: the rest just read what the board knows
        assertEquals(1, b.calls.count { it.second.endsWith("refresh=1") })
        board.value = null; runCurrent()
        assertEquals(CloudScreen.NoBoard, c.state.value)
        c.close()
    }
}
