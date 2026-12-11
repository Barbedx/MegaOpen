package ua.megaopen.companion.canview

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Lamps
import ua.megaopen.companion.car.CarFrame

class CanDataTest {
    private val meta = JSONObject("""{"meta":[["speed","km/h",0,0,1,0,300,""],["door_fl","",0,1,2,0,1,""],["heater_w","W",0,0,3,0,3000,""]]}""")

    @Test fun liveJoinsTheMetaByOrder() {
        val m = CanData.metas(meta)
        val l = CanData.live(m, JSONObject("""{"sigs":[[42,120,"c",1,0,1],[null,null,"o",0,0,0],[600,5,"c",0,1,1]]}"""))
        assertEquals(listOf("speed", "door_fl", "heater_w"), l.keys.toList())
        assertEquals(42.0, l["speed"]!!.value!!, 0.0); assertEquals(120L, l["speed"]!!.ageMs)
        assertNull(l["door_fl"]!!.value); assertNull(l["door_fl"]!!.ageMs)
        assertEquals("km/h", m[0].unit); assertTrue(m[1].boolean)
    }

    @Test fun bindingKeepsTheIdAndMarksAnExtendedOne() {
        val b = CanData.binding(JSONObject("""{"rows":[{"id":"x","can":{"id":"0x35D","byte":2,"len":2,"shift":0,"mask":"FFFF"}}]}"""))!!
        assertEquals(0x35DL, b.key); assertEquals(2, b.byte); assertEquals(2, b.len)
        val e = CanData.binding(JSONObject("""{"rows":[{"can":{"id":"0x18DAF110","byte":0,"len":1,"mask":"FF"}}]}"""))!!
        assertEquals(0x18DAF110L or CanData.EXT, e.key)
        assertNull(CanData.binding(JSONObject("""{"rows":[{"can":null}]}""")))
    }

    @Test fun framesByKey() {
        val f = CanData.frames(JSONObject("""{"ids":[{"id":861,"count":7,"len":8,"data":"0102030405060708"}]}"""))
        assertEquals("0102030405060708", f[861L]!!.data); assertEquals(7L, f[861L]!!.count)
        assertEquals("01 02 03", CanData.spaced("010203"))
    }

    @Test fun sentAndUartParse() {
        val s = CanData.sent(JSONObject("""{"messages":[{"id":0,"name":"Speed","cmd":33,"interval":100,"enabled":true,"ready":true,"bytes":"2E21"}]}"""))
        assertEquals("Speed", s[0].name); assertEquals(0x21, s[0].cmd); assertTrue(s[0].ready)
        val u = CanData.uart(JSONObject("""{"total":9,"frames":[{"dir":"T","cmd":"21","len":2,"total":1,"ageMs":40,"data":"2E21","ascii":".!"}]}"""))
        assertEquals('T', u[0].dir); assertEquals(40L, u[0].ageMs)
    }

    @Test fun ageTrackerCountsFromTheLastMove() {
        val t = CanData.AgeTracker()
        fun f(c: Long) = mapOf(1L to RawFrame(1, c, 8, "00"))
        t.update(f(5), 1_000); assertEquals(0L, t.ageMs(1, 1_000))
        t.update(f(5), 3_000); assertEquals(2_000L, t.ageMs(1, 3_000))   // no new frame: it ages
        t.update(f(6), 4_000); assertEquals(0L, t.ageMs(1, 4_000))       // moved: back to 0
        assertNull(t.ageMs(9, 4_000))
    }

    private fun state(v: Map<String, Double>) = CarFrame.state(v, false, false)

    @Test fun iconAgreesWithItsValue() {
        val v = mapOf("door_fl" to 1.0, "light_dipped" to 1.0)
        val s = state(v)
        assertEquals(UiCell("open", true), CanData.ui("door_fl", v, s, null))
        assertEquals(UiCell("on", true), CanData.ui("light_dipped", v, s, null))
        assertNull(CanData.ui("coolant", v, s, null))
    }

    @Test fun iconAgainstADifferentValueIsAMismatch() {
        // the view shows the door shut while the value the row carries says open
        val shut = CarState()
        assertEquals(UiCell("shut", false), CanData.ui("door_fl", mapOf("door_fl" to 1.0), shut, null))
        assertEquals(UiCell("off", false), CanData.ui("light_main", mapOf("light_main" to 1.0), CarState(lamps = Lamps()), null))
    }

    @Test fun heaterChipOnlyWithinItsRange() {
        val v = mapOf("heater_w" to 600.0)
        assertEquals(UiCell("ТЕН 600 W", true), CanData.ui("heater_w", v, state(v), null))
        assertEquals(UiCell("no chip", false), CanData.ui("heater_w", mapOf("heater_w" to 9000.0), CarState(), null))   // 9000 W: out of the chip's range
    }

    @Test fun roofFollowsRoofPos() {
        val v = mapOf("roof_pos" to 0.0)
        assertEquals(UiCell("roof up", true), CanData.ui("roof_pos", v, state(v), null))
        assertEquals(UiCell("unknown", true), CanData.ui("roof_pos", mapOf("roof_pos" to 7.0), CarState(), null))
    }

    private fun row(name: String, id: String = "", board: Double? = null, app: Double? = null, ui: UiCell? = null) =
        CanData.Row(name, "", "c", board, app, null, if (id.isEmpty()) null else Binding(id, 0, 0, 1, 0, "FF"), null, null, ui)

    @Test fun mismatchIsBoardVersusAppOrIcon() {
        assertFalse(row("a", board = 1.0, app = 1.0).mismatch)
        assertTrue(row("a", board = 1.0, app = 0.0).mismatch)
        assertFalse(row("a", board = 1.0, app = null).mismatch)
        assertTrue(row("a", board = 1.0, app = 1.0, ui = UiCell("shut", false)).mismatch)
    }

    @Test fun filterByNameOrId() {
        val r = row("door_fl", "0x354")
        assertTrue(CanData.matches(r, ""))
        assertTrue(CanData.matches(r, "DOOR"))
        assertTrue(CanData.matches(r, "354"))
        assertTrue(CanData.matches(r, "0x35"))
        assertFalse(CanData.matches(r, "heater"))
        assertFalse(CanData.matches(row("speed"), "354"))
    }
}
