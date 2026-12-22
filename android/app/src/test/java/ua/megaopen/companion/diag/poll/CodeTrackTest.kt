package ua.megaopen.companion.diag.poll

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeTrackTest {
    private class Mem : CodeTrack.Store {
        var text: String? = null
        override fun load() = text
        override fun save(text: String) { this.text = text }
    }

    private fun rec(code: String, st: Int) = CodeTrack.Rec(code, "name $code", listOf(st), st and 0x20 != 0)

    /** mo-4580, 21.12: `2502` 4E at 19:26:44, 6E at 19:29:39, 4E at 19:40:34; `0638` there all along. */
    @Test fun aCodeComesChangesItsStateAndGoes() {
        val t = CodeTrack()
        assertTrue("the first read only learns", t.read("blk_engine", 1000, listOf(rec("0638", 0xDE), rec("2502", 0x4E))).isEmpty())
        assertTrue(t.read("blk_engine", 2000, listOf(rec("0638", 0xDE), rec("2502", 0x4E))).isEmpty())
        val now = t.read("blk_engine", 3000, listOf(rec("0638", 0xDE), rec("2502", 0x6E)))
        assertEquals(listOf(CodeTrack.Kind.Present), now.map { it.kind })
        assertEquals("poll: blk_engine code 2502 name 2502 present now (6E)", now[0].line())
        assertEquals(2000L, now[0].beforeMs)
        assertEquals(listOf(CodeTrack.Kind.Stored), t.read("blk_engine", 4000, listOf(rec("0638", 0xDE), rec("2502", 0x4E))).map { it.kind })
        val ch = t.read("blk_engine", 5000, listOf(rec("0638", 0xDE), rec("0300", 0xFF)))
        assertEquals(listOf("0300" to CodeTrack.Kind.Appeared, "2502" to CodeTrack.Kind.Gone), ch.map { it.rec.code to it.kind })
        assertEquals("poll: blk_engine code 2502 gone", ch[1].line())
        // another block's codes are its own
        assertTrue(t.read("blk_abs", 6000, emptyList()).isEmpty())
        assertEquals(listOf(CodeTrack.Kind.Appeared), t.read("blk_abs", 7000, listOf(rec("5013", 0xE1))).map { it.kind })
    }

    /** A code that came while the app or the board was away is news at the next read, with the read before it. */
    @Test fun theLastReadIsKeptOverARestart() {
        val mem = Mem()
        CodeTrack(mem).read("blk_upc", 1000, listOf(rec("920F", 0x47)))
        val ev = CodeTrack(mem).read("blk_upc", 90_000_000, listOf(rec("920F", 0x47), rec("9210", 0x61)))
        assertEquals(1, ev.size)
        assertEquals(CodeTrack.Kind.Appeared, ev[0].kind)
        assertEquals(1000L, ev[0].beforeMs)
        assertTrue("a file that is no JSON is an empty one", CodeTrack(Mem().also { it.text = "x" }).read("blk_upc", 1, emptyList()).isEmpty())
    }
}
