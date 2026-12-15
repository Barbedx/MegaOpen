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

    @Test fun wordsNameTheRowsAndFallBackToTheBoards() {
        val rows = BoardSettingsMeta.parse(JSONObject("""{"settings":[
            {"id":"panelRole","tag":"Role","type":"enum","dom":"role","enum":[{"v":"emulator"},{"v":"extension"}]},
            {"id":"splashMode","tag":"Splash","type":"enum","enum":[{"v":"off"},{"v":"music","name":"Music"}]},
            {"id":"keyPopupMs","tag":"Popup time","type":"int","min":300,"max":10000,"unit":"ms"},
            {"id":"odd","tag":"Odd","type":"bool"}]}""")).associateBy { it.id }
        val w = BoardSettingsMeta.Words.parse("""{"k.set.panelRole":"Роль на шині дисплея","k.set.panelRole.h":"Після перезапуску.",
            "k.role.emulator":"Емулятор магнітоли","k.set.splashMode.off":"Вимк.","k.unit.ms":"мс"}""")
        val role = rows.getValue("panelRole")
        assertEquals("role", role.dom)
        assertEquals("Роль на шині дисплея", w.label(role))
        assertEquals("Після перезапуску.", w.help(role))
        assertEquals("Емулятор магнітоли", w.choice(role, role.choices[0]))
        assertEquals("extension", w.choice(role, role.choices[1]))          // no word: the id
        val splash = rows.getValue("splashMode")
        assertEquals("Вимк.", w.choice(splash, splash.choices[0]))         // the setting's own list
        assertEquals("Music", w.choice(splash, splash.choices[1]))         // no word: the board's name
        assertEquals("мс", w.unit(rows.getValue("keyPopupMs")))
        assertEquals("Odd", w.label(rows.getValue("odd")))
        assertNull(w.help(rows.getValue("odd")))
        assertEquals("Емулятор магнітоли", BoardSettingsMeta.text(JSONObject("""{"panelRole":"emulator"}"""), role, w))
    }

    /** The packed word files: the same keys in both languages, none empty. */
    @Test fun theWordFilesAgree() {
        fun keys(path: String): Map<String, String> {
            val o = JSONObject(java.io.File(path).readText())
            return o.keys().asSequence().associateWith { o.getString(it) }
        }
        val en = keys("src/main/res/raw/board_words.json")
        val uk = keys("src/main/res/raw-uk/board_words.json")
        assertEquals(en.keys, uk.keys)
        assertEquals(emptyList<String>(), (en + uk).filterValues { it.isBlank() }.keys.toList())
        assertEquals("Роль на шині дисплея", uk["k.set.panelRole"])
        // the car rows' signals (the board's table; test_catalog checks every row)
        assertEquals("Швидкість", uk["k.sig.speed"])
        assertEquals("Engine: boost over the atmosphere (ECU)", en["k.sig.boost"])
    }

    @Test fun anIntIsCheckedAgainstItsRange() {
        val ms = BoardSettingsMeta.parse(meta).first { it.id == "keyPopupMs" }
        assertEquals(500L, BoardSettingsMeta.intOf(ms, " 500 "))
        assertNull(BoardSettingsMeta.intOf(ms, "100"))
        assertNull(BoardSettingsMeta.intOf(ms, "fast"))
    }
}
