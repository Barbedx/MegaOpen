package ua.megaopen.companion.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** KNOB and LEDS payloads (mo-protocol-2.0.md §14). */
class MoKnobTest {
    private fun rec(knob: Int, kind: Int, det: Int, act: Int, t: Long) =
        byteArrayOf(knob.toByte(), kind.toByte(), det.toByte(), act.toByte(),
            t.toByte(), (t shr 8).toByte(), (t shr 16).toByte(), (t shr 24).toByte())

    @Test fun knobRecordsInOrderWithSignedDetents() {
        val p = rec(0, Mo.KNOB_TURN, -2, 7, 70_000) + rec(1, Mo.KNOB_HOLD, 0, 0, 5)
        val k = Mo.knobs(p)!!
        assertEquals(2, k.size)
        assertEquals(Mo.KnobEv(0, Mo.KNOB_TURN, -2, 7, 70_000), k[0])
        assertEquals(Mo.KnobEv(1, Mo.KNOB_HOLD, 0, 0, 5), k[1])
    }

    @Test fun knobPayloadMustBeWholeRecordsOneToSixteen() {
        assertNull(Mo.knobs(ByteArray(0)))
        assertNull(Mo.knobs(ByteArray(12)))
        assertEquals(16, Mo.knobs(ByteArray(8 * 16))!!.size)
        assertNull(Mo.knobs(ByteArray(8 * 17)))
    }

    @Test fun ledsSolidBlinkPulseTakeOneColour() {
        assertArrayEquals(byteArrayOf(3, 1, 0x70, 0x17, 1, 0xFF.toByte(), 0x90.toByte(), 0),
            Mo.leds(Mo.LEDS_RIGHT or Mo.LEDS_LEFT, Mo.LED_SOLID, 6000, 0xFF9000))
        assertEquals(8, Mo.leds(1, Mo.LED_BLINK, 1000, 0x112233).size)
        assertTrue(runCatching { Mo.leds(1, Mo.LED_PULSE, 1000) }.isFailure)
        assertTrue(runCatching { Mo.leds(1, Mo.LED_SOLID, 1000, 1, 2) }.isFailure)
    }

    @Test fun ledsPerLedTakesOneToEight() {
        val p = Mo.leds(2, Mo.LED_PER_LED, 500, 1, 2, 3)
        assertEquals(5 + 9, p.size)
        assertEquals(3, p[4].toInt())
        assertTrue(runCatching { Mo.leds(2, Mo.LED_PER_LED, 500) }.isFailure)
        assertTrue(runCatching { Mo.leds(2, Mo.LED_PER_LED, 500, *IntArray(9)) }.isFailure)
    }

    @Test fun ledsHandBackHasNoDurationOrColours() {
        assertArrayEquals(byteArrayOf(3, 0, 0, 0, 0), Mo.leds(3, Mo.LED_HAND_BACK, 5000))
        assertTrue(runCatching { Mo.leds(3, Mo.LED_HAND_BACK, 0, 1) }.isFailure)
    }

    @Test fun ledsDurationIsClampedAndBadArgumentsRefused() {
        assertEquals(100, Mo.leds(1, Mo.LED_SOLID, 1, 0)[2].toInt() and 0xFF)
        val big = Mo.leds(1, Mo.LED_SOLID, 1_000_000, 0)
        assertEquals(60_000, (big[2].toInt() and 0xFF) or ((big[3].toInt() and 0xFF) shl 8))
        assertTrue(runCatching { Mo.leds(0, Mo.LED_SOLID, 1000, 0) }.isFailure)
        assertTrue(runCatching { Mo.leds(1, 9, 1000, 0) }.isFailure)
    }
}
