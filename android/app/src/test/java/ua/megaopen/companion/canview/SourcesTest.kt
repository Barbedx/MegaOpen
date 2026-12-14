package ua.megaopen.companion.canview

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesTest {
    private val full = JSONObject("""{"sources":[
        {"id":"broadcast","ecu":null,"on":true,"state":"live","agoMs":40,"fps":312,"signals":["speed","rpm"]},
        {"id":"climate","ecu":"744","on":true,"interval":5,"state":"waiting","agoMs":12000,"signals":["cabin_temp","clim_sun"]},
        {"id":"ddt_watch","ecu":null,"on":false,"state":"off","signals":[]}
    ]}""")

    @Test fun parsesEveryField() {
        val s = Sources.parse(full)
        assertEquals(listOf("broadcast", "climate", "ddt_watch"), s.map { it.id })
        val b = s[0]
        assertNull(b.ecu); assertNull(b.ecuText); assertTrue(b.on); assertEquals("live", b.state)
        assertEquals(40L, b.agoMs); assertEquals(312, b.fps); assertNull(b.intervalS)
        assertEquals(listOf("speed", "rpm"), b.signals); assertFalse(b.switchable)
        val c = s[1]
        assertEquals("744", c.ecu); assertEquals("0x744", c.ecuText); assertEquals(5, c.intervalS)
        assertEquals("waiting", c.state); assertEquals(12000L, c.agoMs); assertNull(c.fps)
        assertEquals(listOf("cabin_temp", "clim_sun"), c.signals); assertTrue(c.switchable)
    }

    @Test fun missingOptionalFieldsAreNull() {
        val s = Sources.parse(JSONObject("""{"sources":[{"id":"indicators","on":false,"state":"idle"}]}""")).single()
        assertNull(s.ecu); assertNull(s.intervalS); assertNull(s.agoMs); assertNull(s.fps)
        assertEquals(emptyList<String>(), s.signals); assertEquals("idle", s.state)
        // no state at all reads as off; no sources at all is an empty list
        assertEquals("off", Sources.parse(JSONObject("""{"sources":[{"id":"x"}]}""")).single().state)
        assertEquals(emptyList<Sources.Source>(), Sources.parse(JSONObject("{}")))
    }

    @Test fun unknownIdAndStateAreKeptRaw() {
        val s = Sources.parse(JSONObject("""{"sources":[{"id":"abs_watch","ecu":"0x740","on":true,"state":"warming","signals":["abs"]},{"on":true}]}"""))
        assertEquals(1, s.size)   // a row without an id is skipped
        assertEquals("abs_watch", s[0].id); assertEquals("warming", s[0].state); assertEquals("0x740", s[0].ecuText)
        assertTrue(s[0].switchable); assertEquals(Sources.Tone.Idle, Sources.tone("warming"))
    }

    /** The body as a map: org.json on the JVM does not keep the keys' order. */
    private fun m(j: JSONObject?) = j?.toMap()

    @Test fun postBody() {
        assertEquals(mapOf("id" to "climate", "on" to true, "intervalS" to 5), m(Sources.body("climate", true, 5)))
        assertEquals(mapOf("id" to "climate", "on" to false), m(Sources.body("climate", false)))
        // the interval is the climate's only, clamped to 2..60
        assertEquals(60, Sources.body("climate", true, 600)!!.getInt("intervalS"))
        assertEquals(2, Sources.body("climate", true, 0)!!.getInt("intervalS"))
        assertEquals(mapOf("id" to "indicators", "on" to true), m(Sources.body("indicators", true, 5)))   // no range given
        assertEquals(mapOf("id" to "indicators", "on" to true, "intervalS" to 600), m(Sources.body("indicators", true, 900, 5, 600)))
        assertEquals(mapOf("id" to "engine_watch", "on" to true, "intervalS" to 1), m(Sources.body("engine_watch", true, 0, 1, 60)))
        // the broadcast has no switch
        assertNull(Sources.body("broadcast", true))
    }

    @Test fun intervalChipsKeepTheBoardsValue() {
        assertEquals(Sources.INTERVALS, Sources.intervals(5))
        assertEquals(Sources.INTERVALS, Sources.intervals(null))
        assertEquals(listOf(2, 5, 7, 10, 20, 30, 60), Sources.intervals(7))
        assertEquals(Sources.INTERVALS, Sources.intervals(600))
        assertEquals(listOf(5, 10, 20, 30, 60, 120, 300, 600), Sources.intervals(30, 5, 600))
        assertEquals(listOf(1, 2, 5, 10, 20, 30, 60), Sources.intervals(1, 1, 60))
    }

    @Test fun parsesABlockRowWithItsRangeWarningAndCodes() {
        val j = org.json.JSONObject("""{"sources":[{"id":"blk_cluster","ecu":"743","on":false,"interval":60,
            "intervalMin":10,"intervalMax":3600,"warn":"cluster_reboot","state":"off","dtc":2,"signals":["dtc_cluster"]}]}""")
        val s = Sources.parse(j).single()
        assertEquals("blk_cluster", s.id)
        assertEquals(60, s.intervalS)
        assertEquals(10, s.intervalMin)
        assertEquals(3600, s.intervalMax)
        assertEquals("cluster_reboot", s.warn)
        assertEquals(2, s.dtc)
        assertEquals("0x743", s.ecuText)
        assertEquals(3600, Sources.body(s.copy(on = true, intervalS = 9000))!!.getInt("intervalS"))
        assertEquals(listOf(10, 20, 30, 60, 120, 300, 600, 1800, 3600), Sources.intervals(60, 10, 3600))
        assertEquals(true, "blk_cluster" in Sources.KNOWN)
    }
}
