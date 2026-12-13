package ua.megaopen.companion.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyTest {
    @Test fun streamLines() {
        assertEquals(Ntfy.Event.Open, Ntfy.event("""{"id":"a1","time":1765600000,"event":"open","topic":"mo-x"}"""))
        assertEquals(Ntfy.Event.Keepalive, Ntfy.event("""{"id":"a2","time":1765600045,"event":"keepalive","topic":"mo-x"}"""))
        assertEquals(Ntfy.Event.Message(Incoming("b7", 1765600050, "https://waze.com/ul?ll=50.45,30.52")),
            Ntfy.event("""{"id":"b7","time":1765600050,"expires":1765643250,"event":"message","topic":"mo-x","title":"MegaOpen","tags":["round_pushpin"],"message":"https://waze.com/ul?ll=50.45,30.52"}"""))
        assertNull(Ntfy.event(""))
        assertNull(Ntfy.event("not json"))
        assertNull(Ntfy.event("""{"event":"poll_request"}"""))
    }

    @Test fun urls() {
        assertEquals("https://ntfy.sh/mo-abc/json?since=1765599700", Ntfy.streamUrl("mo-abc", 1765599700))
        assertEquals("https://ntfy.sh/mo-abc", Ntfy.publishUrl("mo-abc"))
    }

    @Test fun freshness() {
        val now = 1_765_600_000L
        assertTrue(Ntfy.fresh(now, now))
        assertTrue(Ntfy.fresh(now - 300, now))
        assertFalse(Ntfy.fresh(now - 301, now))
        assertTrue(Ntfy.fresh(now + 30, now))     // the phone's clock a little ahead
        assertFalse(Ntfy.fresh(now + 3600, now))
    }

    @Test fun backoff() {
        assertEquals(listOf(0L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L, 60_000L, 60_000L),
            (0..8).map { Ntfy.backoffMs(it) })
        assertEquals(60_000L, Ntfy.backoffMs(1000))
    }

    @Test fun topics() {
        val t = Ntfy.newTopic()
        assertTrue(t, Ntfy.valid(t))
        assertTrue(t.startsWith("mo-"))
        assertEquals(3 + 22, t.length)               // 128 bits = 22 base64 characters
        assertNotEquals(t, Ntfy.newTopic())
        assertEquals("mo-" + "A".repeat(22), Ntfy.newTopic(ByteArray(16)))
        assertEquals("mo-" + "_".repeat(21) + "w", Ntfy.newTopic(ByteArray(16) { -1 }))
        assertFalse(Ntfy.valid(""))
        assertFalse(Ntfy.valid("has space"))
        assertFalse(Ntfy.valid("a/b"))
        assertFalse(Ntfy.valid("x".repeat(65)))
    }

    @Test fun base64urlMatchesTheStandard() {
        assertEquals("Zm9vYmFy", Ntfy.base64url("foobar".toByteArray()))
        assertEquals("Zm9vYg", Ntfy.base64url("foob".toByteArray()))
        assertEquals("Zm9vYmE", Ntfy.base64url("fooba".toByteArray()))
        assertEquals("-_8", Ntfy.base64url(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
    }
}
