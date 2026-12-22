package ua.megaopen.companion.ddt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.poll.PollConfig
import ua.megaopen.companion.diag.poll.Poller
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.LinkStats
import ua.megaopen.companion.link.Pipe
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** The climate's and the UCH's reads: kept once whole, asked again after a failure. */
class DdtReadsTest {
    @Test fun aFailedOpenIsAskedAgainAndAWholeListIsKept() {
        var opens = 0
        val said = ArrayList<String>()
        val store = DdtStore { if (++opens <= 2) throw IOException("busy") else DdtAsset.file.inputStream() }
        val reads = DdtReads(said::add, store::ecu)
        assertTrue(reads.uch().isEmpty())
        assertTrue(reads.uch().isEmpty())
        assertEquals(1, said.size)                       // the same failure: one line
        val whole = reads.uch()
        assertEquals(DdtAsset.uch, whole)
        val at = opens
        assertSame(whole, reads.uch())
        assertEquals(at, opens)
    }

    @Test fun aFileNotThereIsAskedAgain() {
        var there = false
        val reads = DdtReads { f -> if (there) DdtAsset.ecu(f) else null }
        assertTrue(reads.uch().isEmpty())
        there = true
        assertEquals(DdtAsset.uch, reads.uch())
    }

    /** The panel's file failed: the cabin's reads serve meanwhile, and `2190` comes on a later pass. */
    @Test fun halfOfTheClimateIsNotKept() {
        var panel = false
        val reads = DdtReads { f -> if (f == DdtIdent.CLIMATE_PANEL && !panel) null else DdtAsset.ecu(f) }
        assertTrue(reads.climate().any { it.bytes == "21C1" })
        assertTrue(reads.climate().none { it.bytes == "2190" })
        panel = true
        assertEquals(DdtAsset.climate, reads.climate())
    }

    /**
     * The chain App.kt builds, DdtStore -> DdtReads -> Poller -> its clients, run by the poller's own
     * loop: the asset does not open at first, and the climate and the indicators still come live.
     */
    @Test fun thePollerGetsItsReadsAfterAFailedOpen() = runBlocking {
        val opens = AtomicInteger()
        val store = DdtStore { if (opens.incrementAndGet() <= 4) throw IOException("busy") else DdtAsset.file.inputStream() }
        val reads = DdtReads(ecu = store::ecu)
        val dir = java.nio.file.Files.createTempDirectory("reads").toFile()
        val t = AtomicLong()
        val poller = Poller({ q ->
            DiagReply.Ok(DdtAsset.bytes(when (q.hex) {
                "10C0" -> "50C0"
                "21C1" -> "61C1003C006E00508C0A"
                "2190" -> "61900A0000"
                "2114" -> "6114" + "00".repeat(32)
                "2115" -> "611501020304"
                else -> "7E"
            }), 0x764L)
        }, java.io.File(dir, "poll.json"), { emptyList() }, { emptyList() },
            standing = { true }, clock = { t.addAndGet(200) },
            climateReads = reads::climate, uchReads = reads::uch,
            pollOn = { mapOf(PollConfig.CLIMATE to true, PollConfig.INDICATORS to true, PollConfig.ENGINE_WATCH to false, PollConfig.ENGINE_CODES to false) })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pipe = object : Pipe {
            override fun start(rx: (ByteArray, Int) -> Unit, gone: (String) -> Unit) {}
            override fun write(b: ByteArray) = false
            override fun close() {}
        }
        val session = LinkSession(scope, pipe, MutableStateFlow(LinkStats()), MutableSharedFlow(), ended = {})
        try {
            scope.launch { poller.run(MutableStateFlow(session)) }
            withTimeout(30_000) {
                poller.sources.first { s -> listOf(PollConfig.CLIMATE, PollConfig.INDICATORS).all { id -> s.any { it.id == id && it.state == "live" } } }
            }
            assertTrue(opens.get() > 4)
        } finally { scope.cancel(); dir.deleteRecursively() }
    }
}
