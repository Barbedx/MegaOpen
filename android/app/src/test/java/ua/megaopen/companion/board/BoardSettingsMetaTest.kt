package ua.megaopen.companion.board

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.board.BoardSettingsMeta.Type

class BoardSettingsMetaTest {
    private val meta = JSONObject("""{"settings":[
        {"id":"system","tag":"System","type":"group","menu":true},
        {"id":"panelRole","tag":"Role","type":"enum","parent":"system","reboot":true,
         "enum":[{"v":"emulator","name":"Radio emulator"},{"v":"extension"}]},
        {"id":"radioCode","tag":"Radio code","type":"str","parent":"system","max":4,"empty":"off"},
        {"id":"display","tag":"Display","type":"group"},
        {"id":"display.popups","tag":"Popups","type":"group","parent":"display"},
        {"id":"keyPopupMs","tag":"Popup time","type":"int","parent":"display.popups","min":300,"max":10000,"step":100,"unit":"ms"},
        {"id":"keyPopup","tag":"Key popup","type":"bool","parent":"display.popups"},
        {"id":"huMessages","tag":"HU messages","type":"table","volatile":true,"rows":3,"cols":[]},
        {"id":"odd","tag":"Odd","type":"blob"},
        {"tag":"no id","type":"bool"}]}""")

    @Test fun rowsInTheBoardsOrderWithTheirGroups() {
        val rows = BoardSettingsMeta.parse(meta)
        assertEquals(listOf("system", "panelRole", "radioCode", "display", "display.popups", "keyPopupMs", "keyPopup", "huMessages"),
            rows.map { it.id })
        val role = rows[1]
        assertEquals(Type.Enum, role.type)
        assertEquals(listOf("system"), role.path)
        assertEquals(true, role.reboot)
        assertEquals(listOf("Radio emulator", "extension"), role.choices.map { it.name })
        assertEquals(4, rows[2].maxLen)
        val ms = rows[5]
        assertEquals(listOf("display", "display.popups"), ms.path)
        assertEquals(300L to 10000L, ms.min to ms.max)
        assertEquals("ms", ms.unit)
    }

    @Test fun valuesAsText() {
        val rows = BoardSettingsMeta.parse(meta).associateBy { it.id }
        val v = JSONObject("""{"panelRole":"emulator","keyPopupMs":2000,"keyPopup":true,"radioCode":""}""")
        assertEquals("Radio emulator", BoardSettingsMeta.text(v, rows.getValue("panelRole")))
        assertEquals("2000", BoardSettingsMeta.text(v, rows.getValue("keyPopupMs")))
        assertEquals("true", BoardSettingsMeta.text(v, rows.getValue("keyPopup")))
        assertEquals("", BoardSettingsMeta.text(JSONObject("{}"), rows.getValue("keyPopup")))
    }

    @Test fun anIntIsCheckedAgainstItsRange() {
        val ms = BoardSettingsMeta.parse(meta).first { it.id == "keyPopupMs" }
        assertEquals(500L, BoardSettingsMeta.intOf(ms, " 500 "))
        assertNull(BoardSettingsMeta.intOf(ms, "100"))
        assertNull(BoardSettingsMeta.intOf(ms, "fast"))
    }
}
