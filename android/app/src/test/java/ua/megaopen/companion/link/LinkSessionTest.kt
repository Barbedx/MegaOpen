package ua.megaopen.companion.link

import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.random.Random

/**
 * The session over a fake board: the board's bytes come back cut at random
 * places (as BLE notifications or USB reads may cut them), on another thread.
 */
class LinkSessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun done() = scope.cancel()

    private class FakeBoard(private val answerHello: Boolean = true, private val proto: Int = Frames.PROTO,
                            private val pong: Boolean = true, private val staleFirst: Boolean = false,
                            private val image: String = "main") : Pipe {
        private val out = Executors.newSingleThreadExecutor()
        private val rnd = Random(7)
        private val parser = Frames.Parser()
        private var rx: ((ByteArray, Int) -> Unit)? = null
        private val req = HashMap<Int, ByteArrayOutputStream>()
        val got = ArrayList<Int>()
        @Volatile var closed = false

        override fun start(rx: (ByteArray, Int) -> Unit, gone: (String) -> Unit) { this.rx = rx }

        override fun write(b: ByteArray): Boolean {
            if (closed) return false
            // The app's bytes, cut too.
            var at = 0
            while (at < b.size) {
                val n = minOf(b.size - at, 1 + rnd.nextInt(20))
                parser.feed(b.copyOfRange(at, at + n), n) { onFrame(it) }
                at += n
            }
            return true
        }

        override fun close() { closed = true; out.shutdown() }

        private fun onFrame(f: Frames.Frame) {
            synchronized(got) { got += f.type }
            when (f.type) {
                Frames.HELLO -> if (answerHello) {
                    reply(Frames.HELLO_ACK, 0, JSONObject().put("proto", proto).put("fw", "1.9.9").put("name", "MegaOpen-TEST")
                        .put("chans", 2).put("via", "ble").put("boot", 12).put("image", image).put("lw", LAST_WORDS.length)
                        .toString().toByteArray())
                    // the run before's last words, in two frames
                    val lw = LAST_WORDS.toByteArray()
                    reply(Frames.LAST_WORDS, 0, lw.copyOfRange(0, 10), fin = false)
                    reply(Frames.LAST_WORDS, 1, lw.copyOfRange(10, lw.size))
                    reply(Frames.EVENT, 0, """{"t":"alert","seq":1,"sig":"fuel"}""".toByteArray())
                }
                Frames.PING -> if (pong) reply(Frames.PONG, f.chan, f.payload)
                Frames.LEDS -> {
                    reply(Frames.RESULT, f.chan, byteArrayOf(Frames.LEDS.toByte(), 0, 0, 0, 0, 0, 0, 0))
                    // a knob frame: right knob, hold, no detents, action 9, at 1000 ms
                    reply(Frames.KNOB, 0, byteArrayOf(0, 4, 0, 9, 0xE8.toByte(), 3, 0, 0))
                }
                Frames.REBOOT -> reply(Frames.RESULT, f.chan, byteArrayOf(Frames.REBOOT.toByte(), 0, 0, 0, 0, 0, 0, 0))
                Frames.RING_PULL -> {
                    // a stale frame on another chan first, then two data frames and the end
                    reply(Frames.RING_DATA, f.chan + 1000, ByteArray(12) + "stale".toByteArray())
                    reply(Frames.RING_DATA, f.chan, ByteArray(12) + "ab".toByteArray(), fin = false)
                    reply(Frames.RING_DATA, f.chan, ByteArray(12) + "cd".toByteArray())
                }
                Frames.HTTP_REQ -> {
                    req.getOrPut(f.chan) { ByteArrayOutputStream() }.write(f.payload)
                    if (f.fin && staleFirst) {
                        // a whole answer of the request before, late: same channel, the number before
                        val old = (f.chan and 0xF) or (((f.chan ushr 4) - 1).coerceAtLeast(0) shl 4)
                        reply(Frames.HTTP_RESP, old, "HTTP/1.1 500 Old\r\nContent-Length: 0\r\n\r\n".toByteArray(), fin = false)
                    }
                    if (f.fin) {
                        val text = req.remove(f.chan)!!.toString(Charsets.ISO_8859_1.name())
                        val path = text.substringAfter(' ').substringBefore(' ')
                        val body = (if (text.startsWith("POST")) "posted " + text.substringAfter("\r\n\r\n") else "x".repeat(3000) + path)
                            .toByteArray()
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray() + body
                        var at = 0
                        while (at < resp.size) {
                            val n = minOf(Frames.MAX_PAYLOAD, resp.size - at)
                            reply(Frames.HTTP_RESP, f.chan, resp.copyOfRange(at, at + n), fin = false)   // keep-alive: the server stays open
                            at += n
                        }
                    }
                }
            }
        }

        // One frame back, in pieces of 1..60 bytes, as notifications would come.
        private fun reply(type: Int, chan: Int, p: ByteArray, fin: Boolean = true) {
            val frame = Frames.encode(type, if (fin) Frames.FIN else 0, chan, p)
            out.execute {
                var at = 0
                while (at < frame.size) {
                    val n = minOf(frame.size - at, 1 + rnd.nextInt(60))
                    rx?.invoke(frame.copyOfRange(at, at + n), n)
                    at += n
                }
            }
        }
    }

    private val mo = MutableStateFlow<MoUp?>(null)

    private val foreign = MutableStateFlow<Pair<Any, Mo.Hello>?>(null)

    private fun session(board: Pipe, ended: (String) -> Unit = {}) =
        LinkSession(scope, board, MutableStateFlow(LinkStats()), events, mo, foreign, ended)

    private val events = MutableSharedFlow<JSONObject>(replay = 4)

    @Test fun knobEventsReachTheApp() = runBlocking {
        val s = session(FakeBoard())
        assertNotNull(s.open(3_000))
        val got = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { withTimeout(3_000) { s.knobs.first() } }
        s.call(Frames.LEDS, Mo.leds(3, Mo.LED_SOLID, 1000, 0xFF0000), 3_000) { true }
        assertEquals(listOf(Mo.KnobEv(0, Mo.KNOB_HOLD, 0, 9, 1000)), got.await())
    }

    @Test fun helloRequestsAndEvents() = runBlocking {
        val board = FakeBoard()
        val s = session(board)
        val hello = s.open(3_000)
        assertNotNull(hello)
        assertEquals("MegaOpen-TEST", hello!!.getString("name"))
        assertTrue(s.up)
        assertEquals("fuel", withTimeout(3_000) { events.first() }.getString("sig"))

        val r = s.request("GET", "/api/status")
        assertEquals(200, r.code)
        assertTrue(r.text().endsWith("/api/status"))
        val p = s.request("POST", "/api/app/media", mapOf("Content-Type" to "application/json"), """{"state":"none"}""".toByteArray())
        assertEquals("""posted {"state":"none"}""", p.text())
        s.close("test")
        assertTrue(board.closed)
    }

    @Test fun protocol3CallsAndTheLastWords() = runBlocking {
        val board = FakeBoard()
        val s = session(board)
        assertNotNull(s.open(3_000))
        val up = mo.value!!
        assertEquals(12L, up.hello.boot)
        assertEquals(LAST_WORDS, withTimeout(3_000) { up.lastWords.await() })

        var res: Mo.Result? = null
        s.call(Frames.REBOOT, Mo.reboot(Mo.TO_RECOVERY), 3_000) { f -> res = Mo.result(f.payload); true }
        assertEquals(Mo.Result(Frames.REBOOT, Mo.OK, 0), res)

        val got = StringBuilder()
        s.call(Frames.RING_PULL, Mo.ringPull(Mo.RING_LOG, 0, 0), 3_000) { f ->
            got.append(String(Mo.ringData(f.payload)!!.bytes))
            f.fin
        }
        assertEquals("abcd", got.toString())
        s.close("test")
        assertNull(mo.value)
    }

    @Test fun aCallWithNoAnswerTimesOut() = runBlocking {
        val s = session(FakeBoard())
        assertNotNull(s.open(3_000))
        try {
            s.call(Frames.BB_SAVE, ByteArray(0), 300) { true }
            org.junit.Assert.fail("answered")
        } catch (e: Mo.TimedOut) {
        }
        s.close("test")
    }

    @Test fun pingsEverySecond() = runBlocking {
        val board = FakeBoard()
        val s = session(board)
        assertNotNull(s.open(3_000))
        Thread.sleep(2_300)
        assertTrue(synchronized(board.got) { board.got.count { it == Frames.PING } } >= 2)
        s.close("test")
    }

    @Test fun aLateFrameOfAnEarlierRequestIsDropped() = runBlocking {
        val s = session(FakeBoard(staleFirst = true))
        assertNotNull(s.open(3_000))
        repeat(3) { assertEquals(200, s.request("GET", "/api/status").code) }
        s.close("test")
    }

    @Test fun aBoardOnAnotherProtocolIsRefused() = runBlocking {
        var why = ""
        val board = FakeBoard(proto = 1)
        val s = session(board) { why = it }
        assertNull(s.open(3_000))
        assertTrue(why, why.contains("protocol 1"))
        assertTrue(board.closed)
        // The refused main is told (the update's confirm step reads it), until a session comes up.
        assertEquals("1.9.9", foreign.value?.second?.fw)
        assertNotNull(session(FakeBoard()).open(3_000))
        assertNull(foreign.value)
    }

    @Test fun theFrozenRecoveryIsTakenOnItsOwnProtocol() = runBlocking {
        // A main on a newer protocol is refused, but the recovery image never changes: its
        // protocol is RECOVERY_PROTO whatever PROTO becomes, and the app still talks to it.
        val s = session(FakeBoard(proto = Frames.RECOVERY_PROTO, image = Mo.IMAGE_RECOVERY))
        assertNotNull(s.open(3_000))
        assertNull(foreign.value)
        s.close("test")
        var why = ""
        val t = session(FakeBoard(proto = Frames.RECOVERY_PROTO + 7, image = Mo.IMAGE_RECOVERY)) { why = it }
        assertNull(t.open(3_000))
        assertTrue(why, why.contains("protocol"))
        assertNull(foreign.value)   // not a main
    }

    @Test fun aSilentBoardEndsTheSession() = runBlocking {
        // close() marks the session closed before it reports why: wait for the why.
        val why = java.util.concurrent.atomic.AtomicReference("")
        val s = session(FakeBoard(pong = false)) { why.set(it) }
        assertNotNull(s.open(3_000))
        withTimeout(Frames.Times.DEAD_MS + 3_000) { while (why.get().isEmpty()) delay(100) }
        assertTrue(s.closed)
        assertEquals("no answer from the board", why.get())
    }

    @Test fun noHelloEndsTheSession() = runBlocking {
        var why = ""
        val board = FakeBoard(answerHello = false)
        val s = session(board) { why = it }
        assertNull(s.open(300))
        assertEquals("no HELLO from the board", why)
        assertTrue(board.closed)
    }

    private companion object {
        const val LAST_WORDS = "E [wdt] task_wdt: car\nI [hb] up 59 s\n"
    }
}
