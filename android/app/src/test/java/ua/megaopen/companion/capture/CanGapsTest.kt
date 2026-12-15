package ua.megaopen.companion.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The holes in the app's CAN record: a new boot, ring GAP records, the live stream's losses, joining, storage. */
class CanGapsTest {
    @Test fun aNewBootAfterPowerOnIsTheTimeNotReceived() {
        val g = CanGaps.onBoot("mo-1", CanGaps.Mark(5, 1_000_000), boot = 6, upMs = 20_000, reset = "poweron", nowMs = 1_100_000)!!
        assertEquals(CanGaps.Kind.Power, g.kind)
        assertEquals(5L, g.boot)
        assertEquals(1_000_000L, g.fromMs)
        assertEquals(1_080_000L, g.untilMs)          // the new boot started 20 s before now
        assertEquals(80L, g.seconds)
    }

    @Test fun aCrashIsARestartAndTheSameBootIsNoGap() {
        assertEquals(CanGaps.Kind.Restart, CanGaps.onBoot("d", CanGaps.Mark(5, 0), 6, 0, "panic", 10)!!.kind)
        assertEquals(CanGaps.Kind.Power, CanGaps.onBoot("d", CanGaps.Mark(5, 0), 6, 0, "brownout", 10)!!.kind)
        assertNull(CanGaps.onBoot("d", CanGaps.Mark(6, 0), 6, 0, "poweron", 10))
        assertNull(CanGaps.onBoot("d", null, 6, 0, "poweron", 10))    // the first meeting
        // a clock that says the board started before the last data: no negative hole
        assertEquals(0L, CanGaps.onBoot("d", CanGaps.Mark(5, 1000), 6, 5000, "sw", 2000)!!.seconds)
    }

    @Test fun gapRecordsInASegmentAreTheBoardsLosses() {
        val seg = Cap.segment(goldenBytes())!!
        val g = CanGaps.inSegment("d", 3, seg) { t -> 1_000_000 + t }
        assertEquals(2, g.size)
        assertEquals(listOf(3L, 1200L), g.map { it.frames })
        assertEquals(1_006_003L, g[0].fromMs)
        assertEquals(CanGaps.Kind.BoardDropped, g[0].kind)
    }

    @Test fun theLiveStreamsLosses() {
        assertNull(CanGaps.live("d", 1, before = 5, dropped = 5, missed = 0, atMs = 0))
        assertEquals(3L, CanGaps.live("d", 1, 5, 8, 0, 0)!!.frames)
        assertEquals(2L, CanGaps.live("d", 1, 5, 5, 2, 0)!!.batches)
        assertEquals(0L, CanGaps.missed(null, 7))
        assertEquals(0L, CanGaps.missed(7, 8))
        assertEquals(2L, CanGaps.missed(7, 10))
        assertEquals(0L, CanGaps.missed(65535, 0))      // wraps
        assertEquals(1L, CanGaps.missed(65534, 0))
    }

    @Test fun closeSmallLossesJoinAndTheListIsCapped() {
        var l = emptyList<CanGaps.Gap>()
        l = CanGaps.add(l, CanGaps.Gap("d", CanGaps.Kind.Live, 1, 1000, 1000, frames = 2))
        l = CanGaps.add(l, CanGaps.Gap("d", CanGaps.Kind.Live, 1, 5000, 5000, frames = 3, batches = 1))
        assertEquals(1, l.size)
        assertEquals(CanGaps.Gap("d", CanGaps.Kind.Live, 1, 1000, 5000, frames = 5, batches = 1), l[0])
        l = CanGaps.add(l, CanGaps.Gap("d", CanGaps.Kind.Live, 1, 60_000, 60_000, frames = 1))
        assertEquals(2, l.size)
        // a power loss never joins
        l = CanGaps.add(l, CanGaps.Gap("d", CanGaps.Kind.Power, 1, 61_000, 70_000))
        l = CanGaps.add(l, CanGaps.Gap("d", CanGaps.Kind.Power, 1, 71_000, 80_000))
        assertEquals(4, l.size)
        repeat(300) { l = CanGaps.add(l, CanGaps.Gap("d", CanGaps.Kind.Restart, it.toLong(), 0, 0)) }
        assertEquals(CanGaps.KEEP, l.size)
        assertEquals(299L, l.last().boot)
    }

    @Test fun storedAndReadBack() {
        val l = listOf(CanGaps.Gap("mo-1", CanGaps.Kind.Power, 4, 10, 20, reset = "poweron"),
            CanGaps.Gap("mo-1", CanGaps.Kind.Overwritten, 5, 30, 30, segments = 3))
        assertEquals(l, CanGaps.decode(CanGaps.encode(l)))
        assertEquals(emptyList<CanGaps.Gap>(), CanGaps.decode("not json"))
        assertEquals(emptyList<CanGaps.Gap>(), CanGaps.decode(null))
    }

    companion object {
        fun goldenBytes(): ByteArray = ("4D4F434150325000050000000700000020A10700000000000300000000000000" +
            "000000008813E803676F6C64656E000000000000000000000000000000000000" +
            "E80300009D000000070000000D0000000008FF2301000003010203A0000209F1" +
            "904E00000B001401E80798FF10F1DAB801AA2800020109220109000868692074" +
            "6865726502010901012124030CB009250190A10F0601F3D20F00AC0200").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
