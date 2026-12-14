package ua.megaopen.companion.board

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.link.HttpWire

class BoardSettingsTest {
    private class Fake(val code: Int = 200, val reply: String = "{}") : Board {
        override val via = Board.Via.Usb
        override val label = "fake"
        override val fw = "2.0.0"
        val sent = ArrayList<Triple<String, String, String>>()
        override suspend fun request(method: String, path: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Long): HttpWire.Response {
            sent += Triple(method, path, body?.toString(Charsets.UTF_8).orEmpty())
            return HttpWire.Response(code, mapOf("content-type" to "application/json"), reply.toByteArray())
        }
    }

    @Test fun readsTheFlatKeysAndLeavesMissingOnesNull() = runBlocking {
        val v = BoardSettings(Fake(reply = """{"ledEnabled":true,"ledBrightness":90,"fw":"x"}""")).read()
        assertEquals(true, v.lightsOn)
        assertEquals(90, v.brightness)
        assertNull(BoardSettings.parse(JSONObject("{}")).brightness)
    }

    @Test fun brightnessIsClampedAndPostedAsOneKey() = runBlocking {
        val f = Fake()
        BoardSettings(f).setBrightness(300)
        assertEquals(Triple("POST", "/api/settings", """{"ledBrightness":255}"""), f.sent.single())
    }

    @Test fun aRefusalCarriesTheKeyAndTheBoardsReason() {
        val f = Fake(code = 400, reply = "ledEnabled: range")
        val e = runCatching { runBlocking { BoardSettings(f).setLights(true) } }.exceptionOrNull() as BoardSettings.Refused
        assertEquals("ledEnabled", e.key)
        assertEquals("range", e.reason)
    }

    @Test fun anUnreadableRefusalIsTheStatus() {
        assertEquals("http_503", BoardSettings.refusal(503, "no_memory"))
        assertEquals("http_400", BoardSettings.refusal(400, "<html>no no no no no no no no no no no no no no no</html>"))
        assertTrue(BoardSettings.refusal(400, "bad_json") == "bad_json")
    }
}
