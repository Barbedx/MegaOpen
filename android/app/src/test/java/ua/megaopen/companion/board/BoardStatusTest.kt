package ua.megaopen.companion.board

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.link.Mo

class BoardStatusTest {
    private fun hello(j: String) = Mo.hello(JSONObject(j))

    @Test fun mainAfterPowerOnIsOk() {
        val h = hello("""{"image":"main","reset":"poweron","boot":5}""")
        assertEquals(BoardStatus.Health.Ok, BoardStatus.health(h))
        assertTrue(BoardStatus.canRestartIntoRecovery(h))
        assertFalse(BoardStatus.canStartMain(h))
    }

    @Test fun aFaultResetOrCrashCountWarns() {
        assertEquals(BoardStatus.Health.Warn, BoardStatus.health(hello("""{"image":"main","reset":"task_wdt"}""")))
        assertEquals(BoardStatus.Health.Warn, BoardStatus.health(hello("""{"image":"main","reset":"sw","crashes":2}""")))
        assertEquals(BoardStatus.Health.Ok, BoardStatus.health(hello("""{"image":"main","reset":"sw"}""")))
    }

    @Test fun recoveryIsBadAndStartsMainOnlyWithAValidOne() {
        val ok = hello("""{"image":"recovery","why":"manual","main":true}""")
        assertEquals(BoardStatus.Health.Bad, BoardStatus.health(ok))
        assertTrue(BoardStatus.canStartMain(ok))
        assertFalse(BoardStatus.canRestartIntoRecovery(ok))
        assertFalse(BoardStatus.canStartMain(hello("""{"image":"recovery","why":"crashes","main":false}""")))
    }

    @Test fun tailKeepsTheLastNonBlankLines() {
        assertEquals(listOf("b", "c"), BoardStatus.tail("a\n\nb\r\nc\n", 2))
        assertEquals(emptyList<String>(), BoardStatus.tail(""))
    }

    @Test fun uptimeInTheTwoLargestUnits() {
        assertEquals("12 s", BoardStatus.uptime(12_000))
        assertEquals("7 min 03 s", BoardStatus.uptime(423_000))
        assertEquals("2 h 05 min", BoardStatus.uptime(7_500_000))
        assertEquals("3 d 4 h", BoardStatus.uptime((3 * 86_400 + 4 * 3_600 + 60) * 1000L))
        assertEquals("0 s", BoardStatus.uptime(-5))
    }
}
