package ua.megaopen.companion.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.canview.Sources
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.ddt.DdtIdent
import ua.megaopen.companion.diag.poll.BlockClient
import ua.megaopen.companion.diag.poll.Blocks
import ua.megaopen.companion.diag.poll.CarReads
import ua.megaopen.companion.diag.poll.SigSink
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.ui.overview.Attention
import ua.megaopen.companion.ui.overview.BlockFaults
import ua.megaopen.companion.ui.overview.attention
import ua.megaopen.companion.ui.overview.blockFaults
import ua.megaopen.companion.update.Releases
import ua.megaopen.companion.update.UpdateState

/** Every code a block gives has its number, its name and its state: the replies of mo-4580, 16-22.12.2026 (#554). */
class FaultWordsTest {
    private val ddt = DdtCodes { DdtAsset.store.ecu(it) }
    private val sink = SigSink { _, _ -> }
    private fun bytes(hex: String) = DdtAsset.bytes(hex)
    private fun describe(tx: Int, hex: String, stopped: Boolean = false) =
        FaultWords.describe(tx, bytes(hex), { ddt.name(tx, it) }, ddt.request(tx), stopped, uk = true).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    /** The engine's block (or another) as the poller has it after [hex]; pyren's base names only 0638. */
    private var stopped = false
    private fun client(key: String = "engine"): BlockClient {
        val def = if (key == "engine") Blocks.ENGINE else Blocks.ALL.first { it.key == key }
        val b = CarFile.Block(def.tx, "x", "x", "STD_A", "INJECTION", "17FF00", "GB", mapOf("0638" to "DF079 MOTORISED THROTTLE UNIT CONTROL"))
        return BlockClient(def) { b }.also {
            it.ddtName = { c -> ddt.name(def.tx, c) }; it.engineStopped = { stopped }; it.idsOk = { false }
            it.configure(true, 10_000L, 0, sink); it.soon(0)
        }
    }
    private fun BlockClient.reply(hex: String, now: Long) = done(requireNotNull(due(now)), DiagReply.Ok(bytes(hex), 0), now, sink)
    private fun line(vararg s: Sources.Source, lamp: Boolean = false, uk: Boolean = true) = blockFaults(s.toList(), lamp, uk)

    @Test fun everyBlocksCodesFileIsInTheAsset() {
        for ((tx, f) in DdtIdent.CODES) {
            assertEquals(f, tx, DdtAsset.ecu(f).head.tx.toInt(16))
            assertTrue(f, ddt.request(tx) != null)
        }
    }

    @Test fun aStored2502HasItsNumberAndName() {
        val d = describe(0x7E0, "570125024E").single()
        assertEquals(listOf("2502", "Генератор", "збій мережі", ""), listOf("code", "name", "kind", "note").map { d.getString(it) })
        val c = client().also { it.reply("570125024E", 0) }
        assertEquals(BlockFaults("blk_engine", 1, "7E0", 0, code = "2502", name = "генератор"), line(c.view(0)))
        assertEquals("alternator", line(c.view(0), uk = false)!!.name)
    }

    /** Owner, 2026-12-22: after a stop 2502 goes to 6E by itself; the overview says it as stored, «Діагностика» its true status and why. */
    @Test fun a2502PresentWithTheEngineStoppedIsAsItShouldBe() {
        stopped = true
        val c = client().also { it.reply("570125026E", 0); it.reply("570125026E", 130_000) }
        val v = c.view(130_000)
        assertEquals(1, v.dtcNow)                                              // the poller's row tells the status as it is
        assertTrue(v.codes.single().rest)
        assertEquals(BlockFaults("blk_engine", 1, "7E0", now = 0, long = 0, code = "2502", name = "генератор"), line(v))
        assertTrue(describe(0x7E0, "570125026E", stopped = true).single().getString("note").startsWith("Мотор заглушено: так і має бути"))
        // the engine starts: present at once, and red only after two minutes of its running
        stopped = false
        assertEquals(1, line(c.view(130_001))!!.now)
        c.reply("570125026E", 140_000)
        assertEquals(0, line(c.view(140_000))!!.long)
        c.reply("570125026E", 260_000)
        assertEquals(1, line(c.view(260_000))!!.long)
    }

    @Test fun a2502PresentWithTheEngineRunningIsAFaultNow() {
        val c = client().also { it.reply("570125026E", 0) }
        assertEquals(1, line(c.view(0))!!.now)
        assertFalse(c.view(0).codes.single().rest)
        assertEquals("", describe(0x7E0, "570125026E").single().getString("note"))
    }

    /** The rule is 2502's alone: another code there with the engine stopped is a fault there now. */
    @Test fun anotherCodeWithTheEngineStoppedStaysPresent() {
        stopped = true
        val f = line(client().also { it.reply("57020638EE25026E", 0) }.view(0))!!
        assertEquals(listOf<Any>(2, 1, "0638", "дросельна заслінка"), listOf(f.count, f.now, f.code, f.name))
        assertFalse(FaultWords.atRest(0x744, "2502", true))
    }

    @Test fun fourRecordsAreTwoCodes_theOneThereNowFirst() {
        val hex = "57040638DE0638C10638CA25026E"
        assertEquals(listOf("0638", "0638", "0638", "2502"), describe(0x7E0, hex).map { it.getString("code") })
        val f = line(client().also { it.reply(hex, 0) }.view(0))!!
        assertEquals(listOf<Any>(2, 1, "2502"), listOf(f.count, f.now, f.code))
    }

    @Test fun anEmptyListIsNoLine_aCodeWithNoNameIsItsNumber() {
        assertNull(line(client().also { it.reply("5700", 0) }.view(0)))
        assertEquals("", describe(0x7E0, "5701F00D4E").single().getString("name"))
        val f = line(client().also { it.reply("5701F00D4E", 0) }.view(0))!!
        assertEquals(listOf("F00D", ""), listOf(f.code, f.name))
    }

    /** `920F` of the UPC (16.12 16:09:35): explained in «Діагностика», no line on the overview, not counted beside a real code. */
    @Test fun the920FOfTheFuseBoxIsNoFault() {
        val d = describe(0x74D, "5701920F47").single()
        assertEquals("Не несправність", d.getString("name"))
        assertTrue(d.getString("note").contains("bad WakeUp"))
        val upc = client("upc").also { it.reply("5701920F67", 0) }.view(0)
        assertEquals("920F", upc.codes.single().code)
        assertNull(line(upc, lamp = true))
        // the line goes to what comes after the faults
        val update = UpdateState.Available(Releases.Plan("v2.0.17", null, null), "v2.0.16")
        assertEquals(Attention.Kind.UpdateReady, attention(BoardConnection.State.Usb("mo", "2.0.15"), Permissions.Status.ALL,
            Settings.Values(loaded = true), update, false, faults = line(upc))?.kind)
        val both = line(client("upc").also { it.reply("5702920F679210" + "61", 0) }.view(0))!!
        assertEquals(listOf<Any>("blk_upc", 1, "9210"), listOf(both.id, both.count, both.code))
        val airbag = client("airbag").also { it.reply("5701903153", 0) }.view(0)
        assertEquals("blk_airbag", line(upc, airbag)!!.id)
        assertTrue(airbag.codes.single().name.isNotEmpty())
    }

    /** A block with a fault there now is said before the engine's stored code: it does not hide behind it. */
    @Test fun aFaultThereNowIsSaidBeforeTheEnginesStoredCode() {
        val eng = client().also { it.reply("570125024E", 0) }.view(0)
        val airbag = client("airbag").also { it.reply("5701903173", 0) }.view(0)
        assertEquals("blk_airbag", line(eng, airbag)!!.id)
        assertEquals("blk_engine", line(eng, client("airbag").also { it.reply("5701903153", 0) }.view(0))!!.id)
    }

    /** A broken reply is no list: never "no codes". */
    @Test fun aBrokenReplyIsNotAnEmptyList() {
        assertNull(CarReads.dtcCodes(bytes("570125")))
        assertNull(CarReads.dtcCodes(bytes("5902FF25")))
        assertEquals(emptyList<String>(), CarReads.dtcCodes(bytes("5700")))
        assertEquals(emptyList<String>(), CarReads.dtcCodes(bytes("5902FF")))
        assertEquals(listOf("2502"), CarReads.dtcCodes(bytes("570225024E06")))
        assertNull(client().also { it.reply("570125", 0) }.view(0).dtc)
    }
}
