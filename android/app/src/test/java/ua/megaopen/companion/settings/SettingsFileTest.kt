package ua.megaopen.companion.settings

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Plate
import ua.megaopen.carview.gfx.Aa
import ua.megaopen.carview.gfx.Backend
import ua.megaopen.carview.gfx.DeviceClass
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GfxOver
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Learned
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Small
import ua.megaopen.carview.gfx.Tone
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.itpms.ItpmsConfig

class SettingsFileTest {
    private val base = Settings.Values(loaded = true)
    private val car = CarLook()

    /** One change per field the file carries, each away from the default. */
    private val oneField: Map<String, Settings.Values> = mapOf(
        "voiceOn" to base.copy(voiceOn = false),
        "autostart" to base.copy(autostart = false),
        "voiceLang" to base.copy(voiceLang = "en"),
        "volume" to base.copy(volume = 42),
        "others" to base.copy(others = true),
        "pre" to base.copy(pre = true),
        "off" to base.copy(off = setOf("tyre", "door")),
        "phrases" to base.copy(phrases = mapOf("door" to "Двері!", "oil" to "Масло \"5W\"")),
        "repeat" to base.copy(repeat = mapOf("door" to 30, "oil" to 0)),
        "notify" to base.copy(notify = false),
        "window" to base.copy(window = false),
        "screenAuto" to base.copy(screenAuto = false),
        "poll" to base.copy(pollOn = mapOf("indicators" to true, "engine_watch" to false)),
        "ids" to base.copy(ids = setOf("engine", "uch")),
        "car.paint" to base.copy(car = car.copy(paint = -15132391)),
        "car.finish" to base.copy(car = car.copy(finish = Finish.PEARL)),
        "car.rims" to base.copy(car = car.copy(rims = 12345)),
        "car.head" to base.copy(car = car.copy(head = LampTint.COLD)),
        "car.position" to base.copy(car = car.copy(position = LampTint.COLD)),
        "car.autoPip" to base.copy(car = car.copy(autoPip = false)),
        "car.demo" to base.copy(car = car.copy(demo = true)),
        "car.body" to base.copy(car = car.copy(body = "cc")),
        "car.doorWhen" to base.copy(car = car.copy(doorWhen = "auto")),
        "car.doorSize" to base.copy(car = car.copy(doorSize = 70)),
        "car.doorCarOnly" to base.copy(car = car.copy(doorCarOnly = true)),
        "car.doorOpacity" to base.copy(car = car.copy(doorOpacity = 60)),
        "car.pageOpacity" to base.copy(car = car.copy(pageOpacity = 55)),
        "car.plate" to base.copy(car = car.copy(plate = Plate("AA 1234 BB", "UA"))),
        "car.slotCar" to base.copy(car = car.copy(slotCar = false)),
        "car.road" to base.copy(car = car.copy(road = "A")),
        "car.dev" to base.copy(car = car.copy(dev = true)),
        "gfx" to base.copy(gfx = GfxConfig(Preset.HIGH, "night", Backend.VULKAN, GfxOver(fps = 60, aa = Aa.TAA, tone = Tone.AGX), Small.SAME)),
        "itpms.watchPct" to base.copy(itpms = ItpmsConfig(watchPct = 0.5)),
        "itpms.lowPct" to base.copy(itpms = ItpmsConfig(lowPct = 1.2)),
        "itpms.learnKm" to base.copy(itpms = ItpmsConfig(learnKm = 25)),
        "overview" to base.copy(overview = OverviewPrefs(listOf("dynamics", "trip"))),
    )

    @Test fun everyFieldRoundTrips() {
        val plain = SettingsFile.encode(base)
        for ((name, v) in oneField) {
            val text = SettingsFile.encode(v)
            assertNotEquals("$name is not in the file", plain, text)
            assertEquals(name, v, SettingsFile.decode(text, base))
        }
    }

    @Test fun allFieldsAtOnceRoundTrip() {
        val all = oneField.values.fold(base) { acc, v ->
            acc.copy(
                voiceOn = acc.voiceOn && v.voiceOn,
                autostart = acc.autostart && v.autostart, voiceLang = if (v.voiceLang != base.voiceLang) v.voiceLang else acc.voiceLang,
                volume = minOf(acc.volume, v.volume), others = acc.others || v.others, pre = acc.pre || v.pre,
                off = acc.off + v.off, phrases = acc.phrases + v.phrases, repeat = acc.repeat + v.repeat,
                notify = acc.notify && v.notify, window = acc.window && v.window,
            )
        }.copy(
            car = CarLook(paint = 7, finish = Finish.MATTE, rims = 8, head = LampTint.COLD, position = LampTint.COLD,
                autoPip = false, demo = true, body = "sedan", doorWhen = "off", doorSize = 85, doorCarOnly = true,
                doorOpacity = 40, pageOpacity = 90, plate = Plate("X", ""), slotCar = false, road = "D", dev = true),
            gfx = GfxConfig(Preset.LOW), itpms = ItpmsConfig(0.4, 0.9, 50), overview = OverviewPrefs(listOf("engine")),
        )
        assertEquals(all, SettingsFile.decode(SettingsFile.encode(all), base))
        // the same values always give the same text
        assertEquals(SettingsFile.encode(all), SettingsFile.encode(all.copy(off = all.off.reversed().toSet())))
    }

    @Test fun deviceKeysAreNotInTheFile() {
        val dev = base.copy(installedTag = "v1.20.6", pendingTag = "v1.21.0-rc1", gfxClass = DeviceClass.Stored(GpuClass.C, "fp1", "Mali-G52"), gfxAuto = Learned("fp1", Learned.At(5, 17, false)))
        val text = SettingsFile.encode(dev)
        for (k in SettingsFile.DEVICE_KEYS + listOf("gfxClass", "gfxAuto", "loaded")) assertFalse(k, keysOf(JSONObject(text)).contains(k))
        for (s in listOf("v1.20.6", "v1.21.0-rc1", "Mali-G52")) assertFalse(s, text.contains(s))
        assertEquals(text, SettingsFile.encode(base))                 // the device's keys change nothing in the file
        // and taking a file keeps this device's own values
        val other = base.copy(volume = 10)
        assertEquals(dev.copy(volume = 10), SettingsFile.decode(SettingsFile.encode(other), dev))
    }

    /** «Маршрут з телефону»: the topic is a pairing secret; it and its switch and app stay on this device. */
    @Test fun theSharedRouteStaysOnTheDevice() {
        val topic = "mo-Zm9vYmFyZm9vYmFyZm9vYg"
        val dev = base.copy(routeOn = true, routeTopic = topic, routeApp = "waze")
        for (k in listOf("routeOn", "routeTopic", "routeApp")) assertTrue(k, k in SettingsFile.DEVICE_KEYS)
        val text = SettingsFile.encode(dev)
        assertFalse(text.contains(topic))
        assertFalse(text.contains("route"))
        assertEquals(text, SettingsFile.encode(base))
        // a file from elsewhere, even one that names them, never changes them here
        val other = JSONObject(SettingsFile.encode(base.copy(volume = 10)))
            .put("routeOn", false).put("routeTopic", "mo-someone-elses").put("routeApp", "geo").toString()
        assertEquals(dev.copy(volume = 10), SettingsFile.decode(other, dev))
    }

    @Test fun aBrokenFileChangesNothing() {
        val cur = base.copy(volume = 33, phrases = mapOf("door" to "x"))
        val good = JSONObject(SettingsFile.encode(base.copy(volume = 90)))
        val broken = listOf(
            "", "not json", "[1,2]", "42", "\"text\"", "null", SettingsFile.encode(base).dropLast(3),
            JSONObject(good.toString()).put("volume", "loud").toString(),
            JSONObject(good.toString()).put("volume", 1.5).toString(),
            JSONObject(good.toString()).put("voiceOn", 1).toString(),
            JSONObject(good.toString()).put("off", JSONArray().put(1)).toString(),
            JSONObject(good.toString()).put("phrases", JSONArray()).toString(),
            JSONObject(good.toString()).put("car", JSONObject(good.getJSONObject("car").toString()).put("finish", "CHROME")).toString(),
            JSONObject(good.toString()).put("car", JSONObject(good.getJSONObject("car").toString()).put("doorWhen", "never")).toString(),
            JSONObject(good.toString()).put("car", "red").toString(),
            JSONObject(good.toString()).put("itpms", JSONObject().put("watchPct", "a lot")).toString(),
            JSONObject(good.toString()).put("overview", JSONArray().put(JSONObject())).toString(),
        )
        // the good part (volume 90) is never taken from a file broken elsewhere
        for (t in broken) assertNull(t, SettingsFile.decode(t, cur))
        assertEquals(90, SettingsFile.decode(good.toString(), cur)!!.volume)
    }

    @Test fun aPartialFileKeepsTheRestAndUnknownKeysAreIgnored() {
        val cur = base.copy(volume = 33, voiceLang = "en")
        val got = SettingsFile.decode("""{"v":1,"pre":true,"fromTheFuture":{"x":1}}""", cur)
        assertEquals(cur.copy(pre = true), got)
    }

    /**
     * AppSync takes GitHub's copy through [SettingsFile.decode] on the device's own values, then
     * Settings.replace writes poll_* / ids_* from what it gave: a copy without «poll» / «ids» (an
     * older app's) keeps the device's switches; one with them is the owner's synced choice.
     */
    @Test fun aCopyWithoutTheBlocksSwitchesKeepsTheDevices() {
        val cur = base.copy(pollOn = mapOf("indicators" to true, "engine_watch" to false), ids = setOf("engine", "uch"))
        val older = JSONObject(SettingsFile.encode(base.copy(volume = 12))).also { it.remove("poll"); it.remove("ids") }.toString()
        val got = SettingsFile.decode(older, cur)!!
        assertEquals(cur.pollOn, got.pollOn)
        assertEquals(cur.ids, got.ids)
        assertEquals(12, got.volume)
        val other = base.copy(pollOn = mapOf("climate" to false), ids = setOf("climate"))
        val synced = SettingsFile.decode(SettingsFile.encode(other), cur)!!
        assertEquals(other.pollOn, synced.pollOn)
        assertEquals(other.ids, synced.ids)
    }

    @Test fun valuesComeInRangeAsTheStoreReadsThem() {
        val t = JSONObject(SettingsFile.encode(base)).put("volume", 250)
            .put("repeat", JSONObject().put("door", 9999))
            .put("phrases", JSONObject().put("door", "  hi  ").put("oil", "   "))
            .put("overview", JSONArray().put("nope").put("trip").put("trip"))
        t.getJSONObject("car").put("doorSize", 5).put("plate", JSONObject.NULL)
        val got = SettingsFile.decode(t.toString(), base.copy(car = car.copy(plate = Plate("old", ""))))!!
        assertEquals(100, got.volume)
        assertEquals(mapOf("door" to 600), got.repeat)
        assertEquals(mapOf("door" to "hi"), got.phrases)
        assertEquals(listOf("trip"), got.overview.sets)
        assertEquals(40, got.car.doorSize)
        assertNull(got.car.plate)
        // what was taken encodes to a stable text (no false "changed" after taking a file)
        assertEquals(got, SettingsFile.decode(SettingsFile.encode(got), base))
        assertEquals(SettingsFile.VERSION, JSONObject(SettingsFile.encode(got)).getInt("v"))
    }

    /** A file written before the exposure was turned the right way: the picture stays, the number changes its sign. */
    @Test fun anOldFilesExposureKeepsItsPicture() {
        val t = JSONObject(SettingsFile.encode(base)).put("gfx", JSONObject("""{"v":1,"preset":"mid","over":{"ev":1}}"""))
        val got = SettingsFile.decode(t.toString(), base)!!
        assertEquals(-1f, got.gfx.over.ev)
        assertEquals(got, SettingsFile.decode(SettingsFile.encode(got), base))
    }

    private fun keysOf(o: JSONObject): Set<String> {
        val out = HashSet<String>()
        for (k in o.keys()) {
            out += k
            (o.get(k) as? JSONObject)?.let { out += keysOf(it) }
        }
        return out
    }
}
