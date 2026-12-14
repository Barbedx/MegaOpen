package ua.megaopen.companion.update

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The board's /api/status `ota` as the update screen reads it (src/net/WebUiStatus.cpp). */
class BoardFlashOtaTest {
    @Test fun aRollbackSaysWhy() {
        val st = JSONObject("""{"tag":"v1.20.0-rc2","boots":358,"ota":{"state":"idle","pct":0,"trial":false,"rolledBack":{"built":"Dec 12 2026 14:27:00","why":"hung"}}}""")
        assertEquals("hung", BoardFlash.rolledBackWhy(st))
        assertNull(BoardFlash.rolledBackWhy(JSONObject("""{"ota":{"state":"idle"}}""")))
        assertNull(BoardFlash.rolledBackWhy(JSONObject("""{"tag":"v1"}""")))     // an older board: no ota object
    }

    @Test fun theBoardsPercentOnlyWhileItWrites() {
        assertEquals(37, BoardFlash.boardPercent(JSONObject("""{"ota":{"state":"running","pct":37}}""")))
        assertNull(BoardFlash.boardPercent(JSONObject("""{"ota":{"state":"ok","pct":100}}""")))
        assertNull(BoardFlash.boardPercent(JSONObject("""{}""")))
    }

    @Test fun aRollbackCountsOnlyAfterANewBoot() {
        val st = JSONObject("""{"boots":358}""")
        assertTrue(BoardFlash.rebooted(st, 357))
        assertFalse(BoardFlash.rebooted(st, 358))   // the same boot: an old rollback, not this one
        assertTrue(BoardFlash.rebooted(st, -1))     // not known before
    }

    @Test fun confirmedIsTheNewTagOffTrial() {
        val tag = "v1.20.6"
        assertFalse(BoardFlash.confirmed(JSONObject("""{"tag":"v1.20.6","ota":{"state":"idle","trial":true}}"""), tag))   // on trial
        assertTrue(BoardFlash.confirmed(JSONObject("""{"tag":"v1.20.6","ota":{"state":"idle","trial":false}}"""), tag))
        assertFalse(BoardFlash.confirmed(JSONObject("""{"tag":"v1.20.5","ota":{"state":"idle","trial":false}}"""), tag))  // another tag
        assertTrue(BoardFlash.confirmed(JSONObject("""{"tag":"v1.20.6"}"""), tag))     // no ota object: not on trial
    }

    // An image put on by the app (or built without RELEASE_TAG: 1.23.0-1.23.5) has no tag: its version tells.
    @Test fun aBoardWithoutATagIsKnownByItsVersion() {
        assertEquals("v1.23.4", BoardFlash.tagOf(JSONObject("""{"tag":"","fw":"1.23.4"}""")))
        assertEquals("v1.23.4", BoardFlash.tagOf(JSONObject("""{"fw":"1.23.4"}""")))
        assertEquals("v1.20.0-rc2", BoardFlash.tagOf(JSONObject("""{"tag":"v1.20.0-rc2","fw":"1.20.0"}""")))
        assertEquals("", BoardFlash.tagOf(JSONObject("""{"tag":"","fw":"dev"}""")))
        val tag = "v1.23.6"
        assertTrue(BoardFlash.confirmed(JSONObject("""{"tag":"","fw":"1.23.6","ota":{"state":"idle","trial":false}}"""), tag))
        assertFalse(BoardFlash.confirmed(JSONObject("""{"tag":"","fw":"1.23.6","ota":{"state":"idle","trial":true}}"""), tag))
        assertFalse(BoardFlash.confirmed(JSONObject("""{"tag":"","fw":"1.23.5","ota":{"state":"idle","trial":false}}"""), tag))
    }
}
