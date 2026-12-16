package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagReply

/** «Опитування блоків» (owner 2026-12-17): which blocks are read, and their identities. */
class PollBlocksTest {
    private val sink = SigSink { _, _ -> }

    @Test fun theDefaultsAreTheEngineAndTheClimateOnly() {
        val c = PollConfig()
        val on = PollConfig.IDS.filter { Poller.isOn(it, c, emptyMap()) }.toSet()
        assertEquals(setOf(PollConfig.ENGINE_WATCH, PollConfig.ENGINE_CODES, PollConfig.CLIMATE), on)
    }

    @Test fun theOwnersSwitchWinsBothWays() {
        val c = PollConfig()
        assertFalse(Poller.isOn(PollConfig.CLIMATE, c, mapOf(PollConfig.CLIMATE to false)))
        assertTrue(Poller.isOn("blk_abs", c, mapOf("blk_abs" to true)))
    }

    /** A block switched off is not asked at all. */
    @Test fun aBlockSwitchedOffIsNotAsked() {
        val block = CarFile.Block(0x740, "10073", "ABS", "STD_A", "ABS", "17FF00", "GB", emptyMap())
        val abs = BlockClient(Blocks.ALL.first { it.key == "abs" }) { block }
        abs.configure(Poller.isOn("blk_abs", PollConfig(), emptyMap()), 60_000L, 0, sink)
        assertNull(abs.due(0))
        val clim = ClimateClient().also { it.configure(Poller.isOn(PollConfig.CLIMATE, PollConfig(), mapOf(PollConfig.CLIMATE to false)), 5_000L, 0, sink) }
        assertNull(clim.due(0))
    }

    /** The blocks' 21 80 (part numbers) only with their identities on; off by default. */
    @Test fun aBlocksIdentIsAskedOnlyWithItsIdentitiesOn() {
        val block = CarFile.Block(0x740, "10073", "ABS", "STD_A", "ABS", "17FF00", "GB", emptyMap())
        val off = BlockClient(Blocks.ALL.first { it.key == "abs" }) { block }.also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink) }
        assertEquals("17FF00", off.due(0)!!.hex)
        val on = BlockClient(Blocks.ALL.first { it.key == "abs" }) { block }.also { it.idsOk = { true }; it.configure(true, 60_000L, 0, sink) }
        assertEquals("2180", on.due(0)!!.hex)
        on.done(on.due(0)!!, DiagReply.Negative(0x11), 0, sink)
        assertEquals("17FF00", on.due(0)!!.hex)
    }

    @Test fun eachSourcesBlockAndWhetherItHasIdentities() {
        assertEquals("engine", Poller.blockOf(PollConfig.ENGINE_WATCH))
        assertEquals("engine", Poller.blockOf(PollConfig.ENGINE_CODES))
        assertEquals("uch", Poller.blockOf(PollConfig.INDICATORS))
        assertEquals("abs", Poller.blockOf("blk_abs"))
        assertNull(Poller.blockOf(PollConfig.DDT_WATCH))
        assertTrue(Poller.readsIds(PollConfig.ENGINE_WATCH))
        assertFalse(Poller.readsIds(PollConfig.ENGINE_CODES))                 // the engine's switch is on its watch's row
        assertFalse(Poller.readsIds(PollConfig.DDT_WATCH))
        assertTrue(Poller.readsIds("blk_abs"))
    }
}
