package ua.megaopen.companion.diag

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.poll.EngineWatchClient
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.HttpWire
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.LinkStats
import ua.megaopen.companion.link.Mo
import ua.megaopen.companion.link.Pipe
import java.util.concurrent.Executors

/** The steering lock's signs out of the UCH's `21 AA`, and the lock's code beside them, which goes nowhere. */
class LockSignsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** The reply as DDT lays it out: [set] signs, the lock's code CA FE in bytes 19-20, every other bit of the reply 1. */
    private fun raw(vararg set: Int, size: Int = LockSigns.LENGTH): ByteArray {
        val b = ByteArray(size) { 0xFF.toByte() }
        b[0] = 0x61; b[1] = 0xAA.toByte(); b[18] = 0xCA.toByte(); b[19] = 0xFE.toByte()
        LockSigns.SIGNS.forEachIndexed { i, s ->
            if (s.byte <= size && i !in set) b[s.byte - 1] = (b[s.byte - 1].toInt() and (1 shl s.bit).inv()).toByte()
        }
        return b
    }

    /** The board: HELLO, then each DIAG_REQ answered with [answer] in two frames. */
    private class Board(private val fw: String, val answer: () -> Pair<Int, ByteArray>) : Pipe {
        val asked = ArrayList<String>()
        private var rx: ((ByteArray, Int) -> Unit)? = null
        private val out = Executors.newSingleThreadExecutor()
        private val parser = Frames.Parser()
        override fun start(rx: (ByteArray, Int) -> Unit, gone: (String) -> Unit) { this.rx = rx }
        override fun close() { out.shutdown() }
        override fun write(b: ByteArray): Boolean {
            parser.feed(b, b.size) { f ->
                if (f.type == Frames.HELLO) reply(Frames.HELLO_ACK, 0, JSONObject().put("proto", Frames.PROTO).put("fw", fw).put("name", "T").put("image", "main").toString().toByteArray(), true)
                if (f.type == Frames.DIAG_REQ) {
                    asked += f.payload.copyOfRange(12, f.payload.size).joinToString("") { "%02X".format(it.toInt() and 0xFF) }
                    val (st, bytes) = answer()
                    val cut = bytes.size / 2
                    reply(Frames.DIAG_RESP, f.chan, head(st, bytes.size, 0) + bytes.copyOfRange(0, cut), false)
                    reply(Frames.DIAG_RESP, f.chan, head(st, bytes.size, cut) + bytes.copyOfRange(cut, bytes.size), true)
                }
            }
            return true
        }
        private fun head(st: Int, total: Int, off: Int) = byteArrayOf(st.toByte(), 0, total.toByte(), (total shr 8).toByte(), off.toByte(), 0, 0, 0, 0x65, 7, 0, 0)
        private fun reply(type: Int, chan: Int, p: ByteArray, fin: Boolean) {
            val frame = Frames.encode(type, if (fin) Frames.FIN else 0, chan, p)
            out.execute { rx?.invoke(frame, frame.size) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun over() = scope.cancel()

    private suspend fun port(b: Board): MoDiagPort {
        val s = LinkSession(scope, b, MutableStateFlow(LinkStats()), MutableSharedFlow(), ended = {})
        assertTrue(s.open(3_000) != null)
        return MoDiagPort { s }
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    /** The signs come out, and nothing of the rest: not in the reply, the page's JSON or the log's line. */
    @Test fun onlyTheSignsLeaveThePort() = runBlocking {
        val b = Board("2.0.15") { Mo.DIAG_OK to raw(1, 6) }
        val p = port(b)
        val r = p.request(LockSigns.REQ) as DiagReply.Ok
        assertEquals(listOf("21AA"), b.asked)
        assertEquals("61AA1A42", hex(r.bytes))   // the reply, its length, the signs' byte: four bytes in all
        assertEquals(listOf("antiscan active", "voltage out of limits"), LockSigns.read(r.bytes).set!!.map { it.en })

        val said = ArrayList<String>()
        val host = RenScanHost(DiagArbiter(p), { _, _, _ -> HttpWire.Response(200, emptyMap(), ByteArray(0)) }, { true },
            java.io.File(tmp.root, "car.json"), {}, ua.megaopen.companion.ddt.WatchStore(java.io.File(tmp.root, "w.json")), say = { said += it })
        val j = host.lockSigns()
        assertEquals(setOf("st", "length", "signs"), j.keys().asSequence().toSet())
        assertEquals(8, j.getJSONArray("signs").length())
        assertEquals(listOf(1, 6), (0..7).filter { j.getJSONArray("signs").getJSONObject(it).getBoolean("on") })
        val line = LockSigns.line(r.bytes, "")
        assertEquals("lock signs (by DDT, layout not confirmed): antiscan active, voltage out of limits", line)
        for (t in listOf(j.toString(), line) + said) assertFalse(t, t.uppercase().contains("CAFE") || t.uppercase().contains("FFFF"))
        // the page's own way to the same bytes stays shut
        assertEquals("key_secret", host.request("745", "21AA", 1000).getString("code"))
        assertEquals(2, b.asked.size)
    }

    /** The assembled reply is zeroed: whole, and when it is given up on half way. */
    @Test fun theReplysBytesAreWiped() {
        for (fin in listOf(true, false)) {
            val asm = Mo.DiagAsm()
            val bytes = raw(0)
            val got = asm.take(byteArrayOf(0, 0, bytes.size.toByte(), 0, 0, 0, 0, 0, 0, 0, 0, 0) + if (fin) bytes else bytes.copyOf(20), fin)
            asm.wipe()
            if (fin) assertArrayEquals(ByteArray(bytes.size), got!!.bytes)
            val f = Mo.DiagAsm::class.java.getDeclaredField("buf").also { it.isAccessible = true }
            assertArrayEquals(ByteArray(bytes.size), f.get(asm) as ByteArray)
        }
    }

    /** A copy of the request is not the request: every other `21 AA` is refused before the link. */
    @Test fun aCopyOfTheRequestIsRefused() = runBlocking {
        val b = Board("2.1.1") { Mo.DIAG_OK to raw() }
        val p = port(b)
        assertEquals(DiagReply.Refused(0, KeySecrets.REFUSED), p.request(DiagReq(LockSigns.REQ.tx, LockSigns.REQ.bytes, LockSigns.REQ.timeoutMs)))
        assertTrue(b.asked.isEmpty())
    }

    /** A board that would put the reply whole into its CAN ring is not asked; nor one that does not say its version. */
    @Test fun aBoardThatDoesNotBlankTheReplyIsNotAsked() = runBlocking {
        for (fw in listOf("2.0.3", "")) {
            val b = Board(fw) { Mo.DIAG_OK to raw() }
            assertEquals(DiagReply.Refused(0, LockSigns.OLD_BOARD), port(b).request(LockSigns.REQ))
            assertTrue(b.asked.isEmpty())
        }
        assertTrue(LockSigns.boardMasks("2.0.4") && LockSigns.boardMasks("2.1.1"))
    }

    @Test fun eachBitIsItsOwnSign() {
        for (i in LockSigns.SIGNS.indices) assertEquals(listOf(LockSigns.SIGNS[i]), LockSigns.read(LockSigns.cut(raw(i))!!).set)
        assertEquals(emptyList<LockSigns.Sign>(), LockSigns.read(LockSigns.cut(raw())!!).set)
        assertEquals("lock signs (by DDT, layout not confirmed): none of 8", LockSigns.line(LockSigns.cut(raw()), ""))
    }

    /** Another length is another layout: no bit of it is told, it may be the code's. */
    @Test fun aReplyOfAnotherLengthTellsOnlyItsLength() {
        for (n in listOf(25, 27, 40)) {
            val c = LockSigns.cut(raw(0, 1, size = n))!!
            assertEquals("61AA%02X".format(n), hex(c))
            assertNull(LockSigns.read(c).set)
            assertFalse(LockSigns.json(DiagReply.Ok(c, 0x765)).has("signs"))
        }
        assertNull(LockSigns.cut(byteArrayOf(0x61, 0x14, 0)))
    }

    @Test fun aRefusalAndASilenceAreSaidAsSuch() = runBlocking {
        val neg = port(Board("2.1.1") { Mo.DIAG_NEGATIVE to byteArrayOf(0x7F, 0x21, 0x12) }).request(LockSigns.REQ)
        assertEquals(DiagReply.Negative(0x12), neg)
        assertEquals("""negative""", LockSigns.json(neg).getString("st"))
        assertEquals("timeout", LockSigns.json(DiagReply.Timeout).getString("st"))
        // a positive reply to something else is not passed on either
        assertEquals(DiagReply.Bad, port(Board("2.1.1") { Mo.DIAG_OK to raw().also { it[1] = 0x08 } }).request(LockSigns.REQ))
    }

    /** The layout is DDT's: every UCH file of the app that has `21 AA` puts the signs, and only them, on these bits. */
    @Test fun theBitsAreDdts() {
        val files = DdtAsset.store.heads().filter { it.tx.toInt(16) == KeySecrets.UCH_TX }.map { DdtAsset.ecu(it.file) }
            .filter { f -> f.requests.any { it.bytes.uppercase() == LockSigns.HEX } }
        assertTrue(files.any { it.head.file.contains("UCH_84_J84_05_00") })
        for (f in files) {
            val items = f.requests.first { it.bytes.uppercase() == LockSigns.HEX }.items
            for (s in LockSigns.SIGNS) {
                val it = items.firstOrNull { EngineWatchClient.fold(it.name) == EngineWatchClient.fold(s.ddt) }
                assertEquals("${f.head.file} ${s.ddt}", s.byte to s.bit, it?.let { i -> i.byte to i.bit })
            }
            val code = items.first { EngineWatchClient.fold(it.name) == "code verrou _84" }
            assertTrue(LockSigns.SIGNS.none { it.byte in code.byte..code.byte + 1 })
        }
    }
}
