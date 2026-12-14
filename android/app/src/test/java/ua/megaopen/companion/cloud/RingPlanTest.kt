package ua.megaopen.companion.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.cloud.RingPlan.Cursor
import ua.megaopen.companion.cloud.RingPlan.Gap
import ua.megaopen.companion.link.Mo
import java.util.zip.CRC32

/** Where a ring's pull goes on from, the gaps, the names. */
class RingPlanTest {
    private fun info(oldest: Long, newest: Long, newestLen: Long = 100, acked: Long = 0) =
        Mo.RingInfo(Mo.RING_LOG, false, oldest, newest, newestLen, 0, 0, acked)

    @Test fun aFirstLookStartsAtWhatIsNotAckedYet() {
        assertEquals(Cursor(7, 0, 0) to null, RingPlan.resume(null, 7, info(0, 3)))
        assertEquals(Cursor(7, 2, 0) to null, RingPlan.resume(null, 7, info(0, 3, acked = 2)))
        assertEquals(Cursor(7, 5, 0) to null, RingPlan.resume(null, 7, info(5, 9, acked = 2)))
    }

    @Test fun theSameBootGoesOnWhereItWas() {
        val c = Cursor(7, 2, 500)
        assertEquals(c to null, RingPlan.resume(c, 7, info(0, 3)))
        assertEquals(2L to 500L, RingPlan.next(c, info(0, 3)))
        assertEquals(3L to 0L, RingPlan.next(Cursor(7, 3, 0), info(0, 3, newestLen = 10)))
        assertNull(RingPlan.next(Cursor(7, 3, 10), info(0, 3, newestLen = 10)))
        assertNull(RingPlan.next(Cursor(7, 4, 0), info(0, 3)))
    }

    @Test fun aRingThatWentPastLeavesAGap() {
        assertEquals(Cursor(7, 6, 0) to Gap(7, 2, 6, newBoot = false), RingPlan.resume(Cursor(7, 2, 40), 7, info(6, 9)))
    }

    @Test fun aNewBootLeavesTheOldOnesEndAsAGap() {
        assertEquals(Cursor(8, 0, 0) to Gap(7, 4, null, newBoot = true), RingPlan.resume(Cursor(7, 4, 10), 8, info(0, 0)))
    }

    @Test fun aCursorFromNowhereStartsOver() {
        assertEquals(Cursor(7, 1, 0) to null, RingPlan.resume(Cursor(7, 40, 0), 7, info(1, 3, acked = 1)))
    }

    @Test fun cursorText() {
        assertEquals("7:2:500", Cursor(7, 2, 500).text())
        assertEquals(Cursor(7, 2, 500), Cursor.parse("7:2:500"))
        assertNull(Cursor.parse(""))
        assertNull(Cursor.parse("7:x:1"))
    }

    @Test fun names() {
        assertEquals("boot-00012/log-000003.txt", RingPlan.name(Mo.RING_LOG, 12, 3))
        assertEquals("boot-00012/can-000003.bin", RingPlan.name(Mo.RING_CAN, 12, 3))
        val s = Mo.BbSlot(1, Mo.BB_DUMPED, 1, 11, 42, 0, 0, 10, 0)
        assertEquals("bb/000011-eng181-boot00042.bin", RingPlan.bbName(s))
        val (rel, text) = RingPlan.gapNote(Mo.RING_CAN, Gap(7, 2, 6, false), "panic", 7)
        assertEquals("boot-00007/can-gap-000002.txt", rel)
        assertTrue(text.contains("2..5"))
        assertEquals("boot-00007/log-end.txt", RingPlan.gapNote(Mo.RING_LOG, Gap(7, 4, null, true), "panic", 8).first)
    }

    @Test fun theLogHeaderIsTheBoards() {
        val seg = "MOLG".toByteArray() + ByteArray(12) + "I [hb] up\n".toByteArray()
        assertEquals("I [hb] up\n", String(RingPlan.logText(seg)))
        assertEquals("tail\n", String(RingPlan.logText("tail\n".toByteArray())))
    }

    @Test fun aBlackboxSlotIsCheckedWhole() {
        val data = ByteArray(300) { it.toByte() }
        val crc = CRC32().apply { update(data) }.value
        val head = "MOBB1".toByteArray() + ByteArray(59)
        val s = Mo.BbSlot(0, Mo.BB_DUMPED, 4, 3, 1, 0, 0, data.size.toLong(), crc)
        assertNull(RingPlan.bbCheck(s, head + data))
        assertTrue(RingPlan.bbCheck(s, head + data.copyOf(299))!!.startsWith("length"))
        val bad = data.copyOf().also { it[5] = 0 }
        assertTrue(RingPlan.bbCheck(s, head + bad)!!.startsWith("crc"))
        assertTrue(RingPlan.bbCheck(s, ByteArray(64) + data)!!.startsWith("magic"))
    }
}
