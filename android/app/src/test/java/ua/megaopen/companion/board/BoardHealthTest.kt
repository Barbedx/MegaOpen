package ua.megaopen.companion.board

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import ua.megaopen.companion.board.BoardHealth.Chain
import ua.megaopen.companion.board.BoardHealth.State

class BoardHealthTest {
    @Test fun chainsInTheBoardsOrder() {
        val j = JSONObject("""{"fw":"2.0.1","chains":[
            {"id":"panel","state":"ok","code":"panel_ok","role":"emulator"},
            {"id":"hu","state":"idle","code":"hu_silent"},
            {"id":"lights","state":"off","code":"lights_off"},
            {"id":"knobs","state":"broken","code":"knobs_no_expander"},
            {"state":"ok","code":"nameless"},
            {"id":"app","state":"strange","code":"app_none"}]}""")
        assertEquals(listOf(
            Chain("panel", State.Ok, "panel_ok"), Chain("hu", State.Idle, "hu_silent"),
            Chain("lights", State.Off, "lights_off"), Chain("knobs", State.Broken, "knobs_no_expander"),
            Chain("app", State.Broken, "app_none"),
        ), BoardHealth.parse(j))
    }

    @Test fun noChainsIsEmpty() = assertEquals(emptyList<Chain>(), BoardHealth.parse(JSONObject("{}")))
}
