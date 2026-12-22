package ua.megaopen.companion.canview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.poll.ClimateClient
import ua.megaopen.companion.diag.poll.EngineWatchClient
import ua.megaopen.companion.diag.poll.PollConfig
import ua.megaopen.companion.diag.poll.SigSink

/** «Фонове читання»'s rows as the app's poller makes them: ids, tones, the interval chips in ms. */
class SourcesTest {
    private val sink = SigSink { _, _ -> }

    @Test fun aClientsRowCarriesItsIntervalInMsAndItsChips() {
        val c = ClimateClient(DdtAsset::climate).also { it.configure(true, 5_000L, 0, sink) }
        val v = c.view(0)
        assertEquals("climate", v.id); assertEquals("0x744", v.ecuText); assertTrue(v.switchable)
        assertEquals(5_000L, v.intervalMs)
        assertEquals(PollConfig.pace(PollConfig.CLIMATE)!!.offered, v.intervals)
        assertNull(v.reqPerS); assertNull(v.replyMs)                     // only the engine watch counts its rate
        val e = EngineWatchClient { emptyList() }.also { it.configure(true, 150L, 0, sink) }.view(0)
        assertEquals(150L, e.intervalMs)
        assertEquals(listOf(150L, 250L, 500L), e.intervals.take(3))
        assertEquals(0.0, e.reqPerS!!, 0.0)
    }

    @Test fun intervalChipsKeepAnOtherValue() {
        val off = PollConfig.pace(PollConfig.CLIMATE)!!.offered
        assertEquals(off, Sources.intervals(5_000, off))
        assertEquals(off, Sources.intervals(null, off))
        assertEquals((off + 7_000L).sorted(), Sources.intervals(7_000, off))
    }

    @Test fun tonesAndIds() {
        assertEquals(Sources.Tone.Ok, Sources.tone("live"))
        assertEquals(Sources.Tone.Bad, Sources.tone("refused"))
        assertEquals(Sources.Tone.Idle, Sources.tone("warming"))
        assertTrue("blk_cluster" in Sources.KNOWN)
        assertFalse(Sources.Source("broadcast", null, true, null, state = "live", agoMs = null, fps = 1, signals = emptyList()).switchable)
    }
}
