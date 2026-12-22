package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagReply

/** «Фонове читання» (owner 2026-12-17): which blocks are read, and their identities. */
class PollBlocksTest {
    private val sink = SigSink { _, _ -> }

    /** Owner, 2026-12-22: every block's codes by default, but the cluster's (its polling restarted it) and the airbag's (his word awaited). */
    @Test fun theDefaultsAreEveryBlockButTheClusterAndTheAirbag() {
        val c = PollConfig()
        val off = PollConfig.IDS.filter { !Poller.isOn(it, c, emptyMap()) }.toSet()
        assertEquals(setOf(PollConfig.INDICATORS, PollConfig.DDT_WATCH, "blk_cluster", "blk_airbag"), off)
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
        abs.configure(Poller.isOn("blk_abs", PollConfig(), mapOf("blk_abs" to false)), 60_000L, 0, sink)
        assertNull(abs.due(0))
        val clim = ClimateClient(DdtAsset::climate).also { it.configure(Poller.isOn(PollConfig.CLIMATE, PollConfig(), mapOf(PollConfig.CLIMATE to false)), 5_000L, 0, sink) }
        assertNull(clim.due(0))
    }

    /** The blocks' 21 80 (part numbers) only with their identities on; off by default. */
    @Test fun aBlocksIdentIsAskedOnlyWithItsIdentitiesOn() {
        val block = CarFile.Block(0x740, "10073", "ABS", "STD_A", "ABS", "17FF00", "GB", emptyMap())
        val off = BlockClient(Blocks.ALL.first { it.key == "abs" }) { block }.also { it.idsOk = { false }; it.configure(true, 60_000L, 0, sink); it.soon(0) }
        assertEquals("17FF00", off.due(0)!!.hex)
        val on = BlockClient(Blocks.ALL.first { it.key == "abs" }) { block }.also { it.idsOk = { true }; it.configure(true, 60_000L, 0, sink); it.soon(0) }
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

    /** poll.json's old «on» moves to the settings once: what they lack, and the file loses it. */
    @Test fun theFilesOldSwitchesMoveToTheSettingsOnce() {
        val file = PollConfig(on = mapOf("indicators" to true, "engine_watch" to false))
        val (all, rest) = PollConfig.moveOn(file, emptyMap())!!
        assertEquals(mapOf("indicators" to true, "engine_watch" to false), all)
        assertTrue(rest.on.isEmpty())
        val (some, _) = PollConfig.moveOn(file, mapOf("indicators" to false))!!          // the owner's newer choice stays
        assertEquals(mapOf("engine_watch" to false), some)
        assertNull(PollConfig.moveOn(PollConfig(), emptyMap()))
        // the poller does it once the settings are read, and rewrites poll.json without «on»
        val dir = java.nio.file.Files.createTempDirectory("poll").toFile()
        val f = java.io.File(dir, "poll.json").also { it.writeText(file.json().toString()) }
        val moved = HashMap<String, Boolean>()
        var loaded = false
        val p = Poller({ DiagReply.Timeout }, f, { emptyList() }, { emptyList() },
            pollOn = { moved }, setPollOn = { id, v -> moved[id] = v }, settingsLoaded = { loaded })
        p.moveOn()
        assertTrue(moved.isEmpty())                                                       // not before the settings are read
        loaded = true
        p.moveOn()
        assertEquals(mapOf("indicators" to true, "engine_watch" to false), moved)
        assertTrue(PollConfig.parse(f.readText()).on.isEmpty())
        moved.clear(); p.moveOn()
        assertTrue(moved.isEmpty())                                                       // once
        dir.deleteRecursively()
    }

    /**
     * The settings store asynchronously: poll.json keeps its «on» until they show every switch
     * moved, so an app stopped in between loses nothing (review 2026-12-17).
     */
    @Test fun theFileKeepsItsSwitchesUntilTheSettingsHoldThem() {
        val file = PollConfig(on = mapOf("indicators" to true, "engine_watch" to false))
        val dir = java.nio.file.Files.createTempDirectory("poll").toFile()
        val f = java.io.File(dir, "poll.json").also { it.writeText(file.json().toString()) }
        val stored = HashMap<String, Boolean>()
        val pending = HashMap<String, Boolean>()                                          // asked, not stored yet
        val p = Poller({ DiagReply.Timeout }, f, { emptyList() }, { emptyList() },
            pollOn = { stored }, setPollOn = { id, v -> pending[id] = v })
        p.moveOn()
        assertEquals(mapOf("indicators" to true, "engine_watch" to false), pending)
        assertEquals(file.on, PollConfig.parse(f.readText()).on)                          // not stored: the file keeps them
        // the app stops here: the next start moves them again
        val again = HashMap<String, Boolean>()
        Poller({ DiagReply.Timeout }, f, { emptyList() }, { emptyList() }, pollOn = { stored }, setPollOn = { id, v -> again[id] = v }).moveOn()
        assertEquals(pending, again)
        stored["indicators"] = true; p.dropMovedOn()
        assertEquals(file.on, PollConfig.parse(f.readText()).on)                          // one of two stored: still kept
        stored.putAll(pending); p.dropMovedOn()
        assertTrue(PollConfig.parse(f.readText()).on.isEmpty())                           // both stored: dropped
        dir.deleteRecursively()
    }

    /** The identities' switch acts at once: switched on, the block's 21 80 is asked at its next turn. */
    @Test fun theIdentitiesSwitchActsAtOnce() {
        val block = CarFile.Block(0x740, "10073", "ABS", "STD_A", "ABS", "17FF00", "GB", emptyMap())
        var ids = false
        val c = BlockClient(Blocks.ALL.first { it.key == "abs" }) { block }.also { it.idsOk = { ids }; it.configure(true, 10_000L, 0, sink); it.soon(0) }
        val q0 = c.due(0)!!
        assertEquals("17FF00", q0.hex)
        c.done(q0, DiagReply.Ok(byteArrayOf(0x57, 0), 0x760), 0, sink)
        ids = true
        c.soon(10_000)                                                                    // the block's next event
        val q1 = c.due(10_000)!!
        assertEquals("2180", q1.hex)
        c.done(q1, DiagReply.Ok(byteArrayOf(0x61, 0x80.toByte()) + ByteArray(20), 0x760), 10_000, sink)
        assertEquals("17FF00", c.due(10_000)!!.hex)                                      // once a session, as before
    }
}
