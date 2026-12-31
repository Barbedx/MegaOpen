package ua.megaopen.companion.settings

import org.json.JSONArray
import org.json.JSONObject
import ua.megaopen.carview.Plate
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.itpms.ItpmsConfig
import ua.megaopen.companion.ui.overview.BlockSets

/**
 * The app's settings as the file it keeps on GitHub (`<device>/config/app.json`,
 * cloud/AppSync): [Settings.Values] ↔ JSON, pure.
 *
 * The file is about the car, not the device: [DEVICE_KEYS] (`installedTag`, `pendingTag`, `gfx_class`, `gfx_auto`, the shared route's `routeOn`, `routeTopic`, `routeApp`, the OBD bridge's `obdBridge`, the street map's `map_mini`, `map_north`) never go in, and on the way back they keep the
 * device's own values. Shape (version [VERSION]):
 *
 * ```
 * { "v": 3, "voiceOn", "autostart", "voiceLang", "volume", "others", "pre",
 *   "notify", "window", "screenAuto", "poll": {id: on}, "ids": [block…], "off": [sig…], "phrases": {sig: text}, "repeat": {sig: s},
 *   "car": {paint, finish, rims, head, position, autoPip, demo, body, doorWhen, doorSize,
 *           doorCarOnly, doorOpacity, pageOpacity, plate: {text, country} | null, slotCar, road, dev},
 *   "gfx": {GfxConfig.toJson()}, "itpms": {watchPct, lowPct, learnKm}, "overview": [set id…] }
 * ```
 *
 * [decode] checks the whole file before anything is taken: not a JSON object, or any known key
 * with the wrong type (or an unknown enum name) gives null and no setting changes. A key the file
 * does not have keeps the base's value; keys it has that this app does not know are ignored.
 * v3 (2.0) dropped `connMode` (the board is on USB only): a v2 file's `connMode` is ignored like any unknown key.
 * Values are brought in range the way [Settings] reads them, so what [decode] gives is what the
 * store reads back (no false "changed" after a file is taken).
 */
object SettingsFile {
    const val VERSION = 3

    /** The device's own keys (Settings' DataStore names), never in the file. */
    val DEVICE_KEYS = setOf("installedTag", "pendingTag", "gfx_class", "gfx_auto",
        // «Маршрут з телефону»: the topic pairs the owner's phone with this head unit (a secret: whoever
        // has it can send the head unit somewhere); the switch and the app go with it
        "routeOn", "routeTopic", "routeApp",
        // «OBD-міст»: a server on this head unit
        "obdBridge",
        // the street map: its file is on this head unit
        "map_mini", "map_north")

    /** [v] as the file's text; the same values always give the same text (sorted sets and maps). */
    fun encode(v: Settings.Values): String {
        val c = v.car
        val car = JSONObject()
            .put("paint", c.paint).put("finish", c.finish.name).put("rims", c.rims)
            .put("head", c.head.name).put("position", c.position.name)
            .put("autoPip", c.autoPip).put("demo", c.demo).put("body", c.body)
            .put("doorWhen", c.doorWhen).put("doorSize", c.doorSize).put("doorCarOnly", c.doorCarOnly)
            .put("doorOpacity", c.doorOpacity).put("pageOpacity", c.pageOpacity)
            .put("plate", c.plate?.let { JSONObject().put("text", it.text).put("country", it.country) } ?: JSONObject.NULL)
            .put("slotCar", c.slotCar).put("road", c.road).put("dev", c.dev)
        val phrases = JSONObject().also { o -> v.phrases.toSortedMap().forEach { (k, s) -> o.put(k, s) } }
        val repeat = JSONObject().also { o -> v.repeat.toSortedMap().forEach { (k, s) -> o.put(k, s) } }
        return JSONObject()
            .put("v", VERSION)
            .put("voiceOn", v.voiceOn).put("autostart", v.autostart)
            .put("voiceLang", v.voiceLang).put("volume", v.volume).put("others", v.others).put("pre", v.pre)
            .put("notify", v.notify).put("window", v.window).put("screenAuto", v.screenAuto)
            .put("poll", JSONObject().also { o -> v.pollOn.toSortedMap().forEach { (k, on) -> o.put(k, on) } })
            .put("ids", JSONArray(v.ids.sorted()))
            .put("off", JSONArray(v.off.sorted()))
            .put("phrases", phrases).put("repeat", repeat)
            .put("car", car)
            .put("gfx", v.gfx.toJson())
            .put("itpms", JSONObject().put("watchPct", v.itpms.watchPct).put("lowPct", v.itpms.lowPct).put("learnKm", v.itpms.learnKm))
            .put("overview", JSONArray(v.overview.sets))
            .toString(2)
    }

    /**
     * The file [text] over [base]: the settings it carries, the device keys and anything it
     * leaves out from [base]. Null when the file is broken anywhere (then nothing is taken).
     */
    fun decode(text: String, base: Settings.Values): Settings.Values? = try {
        read(JSONObject(text), base)
    } catch (_: Exception) {
        null
    }

    private class Bad(what: String) : Exception(what)

    private fun read(o: JSONObject, b: Settings.Values): Settings.Values {
        val ver = if (o.has("v")) o.int("v", 0) else 1
        val off = o.arr("off")?.let { a -> (0 until a.length()).map { a.get(it) as? String ?: throw Bad("off") }.toSet() } ?: b.off
        val phrases = o.obj("phrases")?.let { p ->
            p.keys().asSequence().associateWith { (p.get(it) as? String ?: throw Bad("phrases")).trim() }.filterValues { it.isNotBlank() }
        } ?: b.phrases
        val repeat = o.obj("repeat")?.let { p -> p.keys().asSequence().associateWith { p.int(it, 0).coerceIn(0, 600) } } ?: b.repeat
        val car = o.obj("car")?.let { readCar(it, b.car) } ?: b.car
        val gfx = o.obj("gfx")?.let { GfxConfig.fromJson(it) } ?: b.gfx
        val itpms = o.obj("itpms")?.let {
            ItpmsConfig(it.dbl("watchPct", b.itpms.watchPct), it.dbl("lowPct", b.itpms.lowPct), it.int("learnKm", b.itpms.learnKm).let { km ->
                // a file from before 2.0 (v1) holds the old default 10: it moves to 5, as the store's step does
                if (ver < 2 && km == ItpmsConfig.OLD_DEFAULT_LEARN_KM) ItpmsConfig.DEFAULT_LEARN_KM else km
            }).sane()
        } ?: b.itpms
        val overview = o.arr("overview")?.let { a ->
            OverviewPrefs(BlockSets.parse(BlockSets.encode((0 until a.length()).map { a.get(it) as? String ?: throw Bad("overview") })))
        } ?: b.overview
        return b.copy(
            voiceOn = o.bool("voiceOn", b.voiceOn),
            autostart = o.bool("autostart", b.autostart),
            voiceLang = o.str("voiceLang", b.voiceLang),
            volume = o.int("volume", b.volume).coerceIn(0, 100),
            others = o.bool("others", b.others),
            pre = o.bool("pre", b.pre),
            notify = o.bool("notify", b.notify),
            window = o.bool("window", b.window),
            screenAuto = o.bool("screenAuto", b.screenAuto),
            pollOn = o.obj("poll")?.let { p -> p.keys().asSequence().associateWith { k -> p.optBoolean(k) } } ?: b.pollOn,
            ids = o.arr("ids")?.let { a -> (0 until a.length()).map { a.get(it) as? String ?: throw Bad("ids") }.toSet() } ?: b.ids,
            off = off, phrases = phrases, repeat = repeat,
            car = car, gfx = gfx, itpms = itpms, overview = overview,
        )
    }

    private fun readCar(o: JSONObject, d: CarLook): CarLook {
        val plate = when {
            !o.has("plate") -> d.plate
            o.isNull("plate") -> null
            else -> o.obj("plate")!!.let { Plate(it.str("text", ""), it.str("country", "")) }
        }
        return CarLook(
            paint = o.int("paint", d.paint),
            finish = o.enum("finish", d.finish),
            rims = o.int("rims", d.rims),
            head = o.enum("head", d.head),
            position = o.enum("position", d.position),
            autoPip = o.bool("autoPip", d.autoPip),
            demo = o.bool("demo", d.demo),
            body = o.str("body", d.body),
            doorWhen = o.str("doorWhen", d.doorWhen).takeIf { it in CarLook.DOOR_WHENS } ?: throw Bad("doorWhen"),
            doorSize = o.int("doorSize", d.doorSize).coerceIn(40, 100),
            doorCarOnly = o.bool("doorCarOnly", d.doorCarOnly),
            doorOpacity = o.int("doorOpacity", d.doorOpacity).coerceIn(30, 100),
            pageOpacity = o.int("pageOpacity", d.pageOpacity).coerceIn(30, 100),
            plate = plate,
            slotCar = o.bool("slotCar", d.slotCar),
            road = o.str("road", d.road),
            dev = o.bool("dev", d.dev),
        )
    }

    // Strict readers: a missing key gives the default, a key of the wrong type breaks the file.
    private fun JSONObject.bool(k: String, d: Boolean): Boolean = if (!has(k)) d else get(k) as? Boolean ?: throw Bad(k)
    private fun JSONObject.str(k: String, d: String): String = if (!has(k)) d else get(k) as? String ?: throw Bad(k)
    private fun JSONObject.int(k: String, d: Int): Int {
        if (!has(k)) return d
        val n = (get(k) as? Number ?: throw Bad(k)).toDouble()
        if (n != Math.floor(n) || n < Int.MIN_VALUE || n > Int.MAX_VALUE) throw Bad(k)
        return n.toInt()
    }
    private fun JSONObject.dbl(k: String, d: Double): Double {
        if (!has(k)) return d
        val n = (get(k) as? Number ?: throw Bad(k)).toDouble()
        if (n.isNaN() || n.isInfinite()) throw Bad(k)
        return n
    }
    private fun JSONObject.obj(k: String): JSONObject? = if (!has(k)) null else get(k) as? JSONObject ?: throw Bad(k)
    private fun JSONObject.arr(k: String): JSONArray? = if (!has(k)) null else get(k) as? JSONArray ?: throw Bad(k)
    private inline fun <reified E : Enum<E>> JSONObject.enum(k: String, d: E): E {
        if (!has(k)) return d
        val s = str(k, d.name)
        return enumValues<E>().firstOrNull { it.name == s } ?: throw Bad(k)
    }
}
