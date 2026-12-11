package ua.megaopen.companion.car

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.link.HttpWire

/** CarFeed.boardLive as the CAN view and the reminders read it instead of a GET of their own. */
class BoardLiveTest {
    private class Fake : Board {
        override val via = Board.Via.Wifi
        override val label = "fake"
        override val fw = ""
        override suspend fun request(method: String, path: String, headers: Map<String, String>,
                                     body: ByteArray?, timeoutMs: Long): HttpWire.Response = error("no network in a test")
    }

    private val meta = JSONObject("""{"meta":[["speed","km/h",0,0,0,0,250,""],["drive_handbrake","",0,1,0,0,1,""],["fuel_low","",0,1,0,0,1,""]]}""")
    private val live = JSONObject("""{"sigs":[[57,10,"c",1,0,1],[1,10,"d",0,0,0],[null,null,"o",0,0,0]]}""")

    @Test fun freshOnlyForItsBoardAndAge() {
        val a = Fake(); val b = Fake()
        val l = CarFeed.BoardLive(a, meta, live, 1_000)
        assertSame(l, CarFeed.fresh(l, a, 1_000 + CarFeed.FRESH_MS))
        assertNull(CarFeed.fresh(l, a, 1_001 + CarFeed.FRESH_MS))   // too old: ask the board
        assertNull(CarFeed.fresh(l, b, 1_100))                       // another board's answer
        assertNull(CarFeed.fresh(l, null, 1_100))
        assertNull(CarFeed.fresh(null, a, 1_100))
    }

    @Test fun onReadsLikeApiSignal() {
        val l = CarFeed.BoardLive(Fake(), meta, live, 0)
        assertTrue(CarFeed.on(l, "drive_handbrake"))
        assertTrue(CarFeed.on(l, "speed"))
        assertFalse(CarFeed.on(l, "fuel_low"))      // no value: off, as /api/signal's has=false
        assertFalse(CarFeed.on(l, "no_such"))       // unknown name: off, as its 404
    }
}
