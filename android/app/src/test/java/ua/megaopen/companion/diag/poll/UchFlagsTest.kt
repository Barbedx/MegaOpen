package ua.megaopen.companion.diag.poll

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq
import ua.megaopen.companion.diag.Flags
import ua.megaopen.companion.diag.LockSigns
import ua.megaopen.companion.ui.overview.blockFaults
import java.io.File

/**
 * The UCH's faults, which are flags of its `21 xx` replies. uch-flags.json: the replies of the car's own UCH
 * (mo-4580's CAN ring, boot 2190, 2026-12-22) and variants of them; RenScan's page is tested on the same file
 * (android/renscan/tests/faults.test.ts), so the page and the overview find the same faults.
 */
class UchFlagsTest {
    private class Case(val name: String, val replies: Map<String, String>, val faults: List<String>, val count: Int?)

    private val cases = JSONArray(File("src/test/resources/uch-flags.json").readText()).let { a ->
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val r = o.getJSONObject("replies")
            val f = o.getJSONArray("faults")
            Case(o.getString("name"), r.keys().asSequence().associateWith(r::getString), (0 until f.length()).map(f::getString), if (o.isNull("count")) null else o.getInt("count"))
        }
    }
    private val theCar = cases.first { it.name == "the car" }
    private val uch = CarFile.parse(File("src/test/resources/car-x84.json").readText())!![0x745]!!
    private val sig = HashMap<String, Int?>()
    private val sink = SigSink { n, v -> sig[n] = v }

    private fun client() = BlockClient(Blocks.ALL.first { it.key == "uch" }) { uch }.also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink) }

    /** One pass from [t], answered by [replies] (no reply: silence); the requests asked. */
    private fun pass(c: BlockClient, replies: Map<String, String>, t: Long = 0): List<String> {
        val asked = ArrayList<String>()
        while (true) {
            val q: DiagReq = c.due(t) ?: return asked
            asked += q.hex
            val hex = if (q.hex == "10C0" && replies.isNotEmpty()) "50C0" else replies[q.hex]
            c.done(q, hex?.let { DiagReply.Ok(DdtDecode.parseHex(it)!!, 0x765) } ?: DiagReply.Timeout, t, sink)
        }
    }

    private fun seen(c: BlockClient) = c.view(0).codes.map { it.code + if (it.now) "!" else "" }

    @Test fun theOverviewFindsWhatThePageShows() {
        for (k in cases) {
            val c = client()
            pass(c, k.replies)
            assertEquals(k.name, k.faults, seen(c))
            assertEquals(k.name, k.count, c.view(0).dtc)
            assertEquals(k.name, k.count, sig["dtc_uch"])
        }
    }

    /** The outside temperature sensor's circuit, stored: counted, named, stored, and last on the overview's line, not red. */
    @Test fun theCarsStoredSensorFaultIsSaidQuietly() {
        val c = client()
        // the key's secrets (21AA) are not among the flags' reads: only the lock's signs of them, after the codes
        val asked = pass(c, theCar.replies + ("21AA" to "61AA1A00"))
        assertEquals(setOf("2110", "2113", "2114", "2161", "2162"), asked.dropLast(2).toSet())
        assertEquals(7, asked.size)
        assertEquals(listOf("17FF00", "21AA"), asked.takeLast(2))
        val v = c.view(0)
        assertEquals(1, v.dtc); assertEquals(0, v.dtcNow)
        assertEquals("ЦЕПЬ ДАТЧИКА НАРУЖНОЙ ТЕМПЕРАТУРЫ", v.codes.single().name)
        assertEquals("DF027 ЦЕПЬ ДАТЧИКА НАРУЖНОЙ ТЕМПЕРАТУРЫ (40)", c.codesText())
        val f = blockFaults(listOf(v), lamp = false, uk = true)!!
        assertEquals(listOf<Any>("blk_uch", 1, 0, "745", "DF027"), listOf(f.id, f.count, f.now, f.tx, f.code))
    }

    /**
     * The steering lock's signs: once after the reset, in every pass with 9500, once after it went; always the
     * port's one request ([LockSigns.REQ]), and its failure costs the codes nothing.
     */
    @Test fun theLocksSignsAreAskedWhen9500MayBeTheirs() {
        val c = client()
        val told = ArrayList<String>()
        c.onLock = { cut, why, there -> told += LockSigns.line(cut, why).substringAfter("): ") + " $there" }
        val none = cases.first { it.name == "nothing" }.replies
        fun asks(list: String, lock: String?, t: Long): Boolean {
            val asked = ArrayList<DiagReq>()
            while (true) {
                val q = c.due(t) ?: break
                asked += q
                val hex = when (q.hex) { "10C0" -> "50C0"; "17FF00" -> list; "21AA" -> lock; else -> none[q.hex] }
                c.done(q, hex?.let { DiagReply.Ok(DdtDecode.parseHex(it)!!, 0x765) } ?: DiagReply.Negative(0x12), t, sink)
            }
            val at = asked.filter { it.hex == "21AA" }
            assertTrue(at.size <= 1 && at.all { it === LockSigns.REQ })
            assertTrue(asked.none { it.bytes[0].toInt() !in listOf(0x10, 0x17, 0x21) })
            return at.isNotEmpty()
        }
        assertTrue(asks("5700", "61AA1A00", 0))
        assertTrue(!asks("5700", "61AA1A00", 60_000))
        assertTrue(!asks("570195002F".replace("9500", "9501"), "61AA1A00", 120_000))
        assertTrue(asks("570195002F", "61AA1A40", 180_000))
        assertTrue(asks("570195002F", null, 240_000))
        assertEquals(listOf("9500"), c.codes.distinct())
        assertEquals("live", c.state)
        assertTrue(asks("5700", "61AA1A00", 300_000))
        assertTrue(!asks("5700", "61AA1A00", 360_000))
        assertEquals(listOf("none of 8 false", "voltage out of limits true", "not read, " + PollClient.whyOf(DiagReply.Negative(0x12)) + " true", "none of 8 false"), told)
        c.reset(400_000)
        assertTrue(asks("5700", "61AA1A00", 400_000))

        // not given: asked again in the next passes, three in all, and then left alone
        fun passes(from: Long, n: Int, list: String, lock: String?) = (0 until n).map { asks(list, lock, from + it * 60_000L) }
        c.reset(500_000)
        assertEquals(listOf(true, true, true, false, false, false), passes(500_000, 6, "5700", null))
        // the code comes: asked in every pass, given or not; it goes: three tries again
        assertEquals(List(5) { true }, passes(900_000, 5, "570195002F", null))
        assertEquals(listOf(true, true, true, false), passes(1_200_000, 4, "5700", null))
        // given at the second try: over
        c.reset(1_500_000)
        assertTrue(asks("5700", null, 1_500_000))
        assertEquals(listOf(true, false, false), passes(1_560_000, 3, "5700", "61AA1A00"))
        assertEquals("live", c.state)
    }

    /** A silent `21AA`: within a pass one more try after a `10 C0`, never a stream of them; the codes go on. */
    @Test fun aLockThatIsSilentIsNoStreamOfRequests() {
        val c = client()
        val none = cases.first { it.name == "nothing" }.replies - "21AA"
        val asked = (0 until 10).map { p -> pass(c, none, p * 60_000L).count { it == "21AA" } }
        assertTrue("$asked", asked.take(BlockClient.LOCK_TRIES).all { it in 1..2 } && asked.drop(BlockClient.LOCK_TRIES).all { it == 0 })
        assertEquals(10, c.reads)
        assertEquals("live", c.state)
    }

    /** One read that fails keeps what it could have told; the block's silence keeps the last faults, but no "0". */
    @Test fun whatWasNotReadIsNotGone() {
        val c = client()
        pass(c, theCar.replies)
        pass(c, theCar.replies - "2114", 60_000)
        assertEquals(listOf("DF027"), seen(c))
        assertEquals(1, c.view(0).dtc)

        val clean = client()
        pass(clean, cases.first { it.name == "nothing" }.replies)
        assertEquals(0, clean.view(0).dtc)
        pass(clean, emptyMap(), 60_000)
        assertEquals("backoff", clean.state)
        assertNull(clean.view(0).dtc)
    }

    /** A silent UCH costs two requests, not one for each of its flags. */
    @Test fun aSilentUchIsNotAskedForEachFlag() {
        assertEquals(2, pass(client(), emptyMap()).size)
    }

    /** Only `21 xx` leaves the app for a flag, whatever the car file says; what does not is said once, and its flag is not "no fault". */
    @Test fun aFlagsRequestThatIsNoReadIsNeverAsked() {
        val bad = listOf("14FFFF", "3B1401", "30", "21", "1101", "2114AA", "XY")
        val j = org.json.JSONObject().put("same", org.json.JSONObject()).put("unique", JSONArray())
            .put("list", JSONArray((bad + "2114").map { r -> org.json.JSONObject().put("code", "DF$r").put("name", "").put("in", JSONArray(listOf("$r:3:0:1"))).put("on", "1").put("state", "v0") }))
        val flags = Flags.parse(j)!!
        assertEquals(bad, flags.denied)
        assertEquals(listOf("2114"), flags.requests(0x745))
        val c = BlockClient(Blocks.ALL.first { it.key == "uch" }) { uch.copy(flags = flags) }.also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink) }
        val said = ArrayList<String>()
        c.onDenied = { said += it }
        val replies = mapOf("2114" to "6114000000000000", "17FF00" to "5700", "21AA" to "61AA1A00")
        assertEquals(listOf("2114", "17FF00", "21AA"), pass(c, replies))
        assertEquals(listOf("2114", "17FF00"), pass(c, replies, 60_000))
        assertEquals(bad, said)
        assertNull(c.view(0).dtc)
    }

    /** This car's flags by its UCH's DDT file (UCH_84_J84_05_00): each request is there, a read by `21 xx`. */
    @Test fun theCarsFlagsAreReadsByDdt() {
        val flags = uch.flags!!
        assertEquals(emptyList<String>(), flags.denied)
        val ddt = ua.megaopen.companion.ddt.DdtAsset.uch.map { it.bytes.uppercase() }.toSet()
        for (r in flags.requests(0x745)) assertTrue("$r in $ddt", r.startsWith("21") && r in ddt)
    }

    @Test fun aFormulaNotUnderstoodTellsNoFlagAtAll() {
        assertNull(Flags.parse(org.json.JSONObject("""{"list":[{"code":"DF1","name":"","in":["2114:3:0:8"],"on":"v0 2 /","state":"1"}],"same":{},"unique":[]}""")))
        assertNull(Flags.parse(null))
        assertTrue(uch.flags!!.requests(0x745).none { it == "21AA" })
    }
}
