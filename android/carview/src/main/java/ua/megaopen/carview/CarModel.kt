package ua.megaopen.carview

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * One car the view can show: its .glb, its lamps file and how its parts move.
 * The .glb's scene roots are the parts (body, doors, wheels); their child meshes
 * are named "<part>|<material>" (tools/glb_merge_parts.js). Coordinates: x
 * forward, y up, z right; the ground at y = 0.
 *
 * Every body is a row of carview/models.json ([load]); both engines read that
 * file (FilamentCarView through this class, CarView's page carview/view itself),
 * so a body, a hinge or a lamp is changed in one place.
 */
data class CarModel(
    /** Its row in models.json (after a fallback: the row shown). */
    val id: String,
    /** Asset path of the car .glb. */
    val car: String,
    /** Asset path of its lamp glows (tools/carview_assets.js); nodes as in [lampNodes]. Empty: none, the model's own [glow] glass lights. */
    val lamps: String = "",
    val doors: Map<Door, Hinge> = emptyMap(),
    /** Wheel nodes: front left, front right, rear left, rear right. */
    val wheels: List<String> = listOf("wFL", "wFR", "wRL", "wRR"),
    val wheelRadius: Float = 0.32f,
    val wheelbase: Float = 2.7f,
    /** Material names (the part after "|") the colour menu changes. */
    val paint: String = "paint",
    val rim: String = "rim",
    /** Where the camera looks. */
    val center: FloatArray = floatArrayOf(0.1f, 0.58f, 0f),
    /** The car's own lamp glass that glows: headlamps (dim with the side lights), tail lamps, the high brake lamp. */
    val headGlass: String = "body|lens",
    val tailGlass: List<String> = listOf("body|red"),
    val highBrakeGlass: String = "TG|red",
    /** Brake discs: darkened, they do not turn with the wheels. */
    val discs: String = "body|disc",
    /** Headlamps: position and the beam's direction (spot lights on the road). */
    val headlamps: List<FloatArray> = listOf(floatArrayOf(2.05f, 0.73f, -0.60f), floatArrayOf(2.05f, 0.73f, 0.60f)),
    /** The roof's fold, 0 up … 1 stowed: every step of it (empty: the roof does not move). */
    val roof: List<Step> = emptyList(),
    /** Lamp glass of its own (nodes "lamp_<what>_<L|R>|<kind>", tools/blender_rig_cc.py): what lights each and how much. */
    val glow: List<Glow> = emptyList(),
    /** How long the roof takes to fold (up -> stowed) and to rise (stowed -> up), seconds: the car's own times. */
    val roofFoldSeconds: Float = 6f,
    val roofRaiseSeconds: Float = 6f,
    /** Never drawn by the WebView engine (its licence: the paid CC); [load] with webView = true falls back. */
    val filamentOnly: Boolean = false,
    /** Side glass that slides: the node, the axis and how far (metres, negative = down). */
    val windows: Map<Window, Slide> = emptyMap(),
    /** Seconds for a window's full travel. */
    val windowSeconds: Float = 1.2f,
    /** Renderables the number plate's texture goes on (front, rear). */
    val plates: List<String> = emptyList(),
) {
    data class Slide(val node: String, val axis: Char, val amount: Float)
    /** A door's turn: the node, the axis (y = a side door, z = a tailgate), its sign and the full angle in radians. */
    data class Hinge(val node: String, val axis: Char, val sign: Float, val maxRad: Float)

    /**
     * One move of the roof's fold: [node] turns ('r', radians) or slides ('t', metres) by
     * [amount] about / along [axis] while the fold runs from [from] to [to] (eased). A node's
     * steps add up, so a part can go and come back (the boot lid).
     */
    data class Step(val node: String, val kind: Char, val axis: Char, val amount: Float, val from: Float, val to: Float)

    /**
     * A lamp's glass glowing: [node] (a renderable) lit by [what] (a [lampNodes] key, "left"/"right"
     * blink) at [level], in [tint] ('w' white, 'a' amber, 'r' red). A node's glows add up.
     */
    data class Glow(val node: String, val what: String, val level: Float, val tint: Char)

    /** The road's look while driving (models.json "scene.roadStyles"): see there. */
    data class RoadStyle(
        val dashes: Boolean, val edges: Boolean, val lanes: Boolean,
        val move: Float, val bend: Float, val brightness: Float, val fog: Float, val width: Float = 1f,
    )

    /** How lamps glow, for every body (models.json "light"); colours linear RGB. */
    class Light(
        val red: FloatArray, val amber: FloatArray, val tints: Map<String, FloatArray>,
        val headGain: Float, val headLevel: Map<String, Float>,
        val tailPosition: Float, val tailBrake: Float, val highBrake: Float,
        /** Halo material name -> r, g, b, gain. */
        val halo: Map<String, FloatArray>,
    ) {
        fun tint(t: LampTint): FloatArray = tints.getValue(t.name)
    }

    companion object {
        private const val CATALOGUE = "carview/models.json"
        private var cache: JSONObject? = null

        /** Node names in a lamps file, by what lights them (models.json "lampNodes"). */
        var lampNodes: Map<String, List<String>> = emptyMap()
            private set

        /** The road styles by id ("A".."D") and the default one, and the road marks' colour (models.json "scene"). */
        var roadStyles: Map<String, RoadStyle> = emptyMap()
            private set
        var roadStyleDefault: String = "A"
            private set
        var lineColor: FloatArray = floatArrayOf(0.55f, 0.56f, 0.58f)
            private set

        /** The style [id], else the default one. */
        fun roadStyle(id: String?): RoadStyle = roadStyles[id] ?: roadStyles.getValue(roadStyleDefault)

        /** How lamps glow (models.json "light"); read with the first [load]. */
        lateinit var light: Light
            private set

        private fun catalogue(text: (String) -> String): JSONObject = cache ?: JSONObject(text(CATALOGUE)).also { c ->
            cache = c
            val ln = c.getJSONObject("lampNodes")
            lampNodes = ln.keys().asSequence().associateWith { k -> ln.getJSONArray(k).let { a -> (0 until a.length()).map { a.getString(it) } } }
            val sc = c.getJSONObject("scene")
            val rs = sc.getJSONObject("roadStyles")
            roadStyles = rs.keys().asSequence().filter { it != "_" }.associateWith { k ->
                val o = rs.getJSONObject(k)
                RoadStyle(o.getBoolean("dashes"), o.getBoolean("edges"), o.getBoolean("lanes"),
                    o.getDouble("move").toFloat(), o.getDouble("bend").toFloat(), o.getDouble("brightness").toFloat(), o.getDouble("fog").toFloat(), o.optDouble("width", 1.0).toFloat())
            }
            roadStyleDefault = sc.getString("roadStyle")
            lineColor = sc.getJSONArray("lineColor").let { a -> FloatArray(3) { a.getDouble(it).toFloat() } }
            val l = c.getJSONObject("light")
            fun arr(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
            fun map(o: JSONObject) = o.keys().asSequence().associateWith { arr(o.getJSONArray(it)) }
            val hl = l.getJSONObject("headLevel")
            light = Light(
                red = arr(l.getJSONArray("red")), amber = arr(l.getJSONArray("amber")), tints = map(l.getJSONObject("tints")),
                headGain = l.getDouble("headGain").toFloat(), headLevel = hl.keys().asSequence().associateWith { hl.getDouble(it).toFloat() },
                tailPosition = l.getDouble("tailPosition").toFloat(), tailBrake = l.getDouble("tailBrake").toFloat(),
                highBrake = l.getDouble("highBrake").toFloat(), halo = map(l.getJSONObject("halo")),
            )
        }

        /**
         * The body [id] ("estate", "sedan", "cc_open", "cc"; anything else: the estate). A body whose
         * .glb is not in the build gives its "fallback" (the bought CC -> the one cut from the sedan).
         */
        fun load(assets: AssetManager, id: String, webView: Boolean = false): CarModel = load(
            // the paid models are only in builds with megaopen-assets
            exists = { p -> runCatching { assets.open(p).close() }.isSuccess },
            text = { p -> assets.open(p).use { it.readBytes().toString(Charsets.UTF_8) } },
            id = id,
            webView = webView,
        )

        /** File names of the bodies the WebView engine must not show (CarView refuses to serve them). */
        fun filamentOnlyFiles(assets: AssetManager): Set<String> {
            val bodies = catalogue { p -> assets.open(p).use { it.readBytes().toString(Charsets.UTF_8) } }.getJSONObject("bodies")
            return bodies.keys().asSequence().map { bodies.getJSONObject(it) }
                .filter { it.optBoolean("filamentOnly", false) }.map { it.getString("car") }.toSet()
        }

        /** [load] over any file source (tests read the module's assets folder). */
        internal fun load(exists: (String) -> Boolean, text: (String) -> String, id: String, webView: Boolean = false): CarModel {
            val c = catalogue(text)
            val bodies = c.getJSONObject("bodies")
            var name = if (bodies.has(id)) id else "estate"
            while (true) {
                val b = bodies.getJSONObject(name)
                val allowed = !(webView && b.optBoolean("filamentOnly", false))
                if ((allowed && exists("carview/" + b.getString("car"))) || !b.has("fallback")) break
                name = b.getString("fallback")
            }
            return parse(merged(c, name), name)
        }

        /** The body's rows over its bases' over the defaults. */
        private fun merged(c: JSONObject, name: String): JSONObject {
            val b = c.getJSONObject("bodies").getJSONObject(name)
            val base = if (b.has("base")) merged(c, b.getString("base")) else JSONObject(c.getJSONObject("defaults").toString())
            for (k in b.keys()) base.put(k, b.get(k))
            return base
        }

        private fun parse(o: JSONObject, id: String): CarModel {
            fun f(a: JSONArray, i: Int) = a.getDouble(i).toFloat()
            fun rows(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getJSONArray(it) } }
            fun strings(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } }
            fun num(key: String) = o.getDouble(key).toFloat()
            val d = o.getJSONObject("doors")
            val lamps = o.getString("lamps")
            return CarModel(
                id = id,
                car = "carview/" + o.getString("car"),
                lamps = if (lamps.isEmpty()) "" else "carview/$lamps",
                doors = d.keys().asSequence().associate { k ->
                    val r = d.getJSONArray(k)
                    Door.valueOf(k) to Hinge(r.getString(0), r.getString(1)[0], f(r, 2), f(r, 3))
                },
                wheels = strings("wheels"),
                wheelRadius = num("wheelRadius"),
                wheelbase = num("wheelbase"),
                paint = o.getString("paint"),
                rim = o.getString("rim"),
                center = o.getJSONArray("center").let { floatArrayOf(f(it, 0), f(it, 1), f(it, 2)) },
                headGlass = o.getString("headGlass"),
                tailGlass = strings("tailGlass"),
                highBrakeGlass = o.getString("highBrakeGlass"),
                discs = o.getString("discs"),
                headlamps = rows("headlamps").map { floatArrayOf(f(it, 0), f(it, 1), f(it, 2)) },
                roof = rows("roof").map { Step(it.getString(0), it.getString(1)[0], it.getString(2)[0], f(it, 3), f(it, 4), f(it, 5)) },
                glow = rows("glow").map { Glow(it.getString(0), it.getString(1), f(it, 2), it.getString(3)[0]) },
                roofFoldSeconds = num("roofFoldSeconds"),
                roofRaiseSeconds = num("roofRaiseSeconds"),
                filamentOnly = o.optBoolean("filamentOnly", false),
                windows = o.getJSONObject("windows").let { w ->
                    w.keys().asSequence().associate { k -> val r = w.getJSONArray(k); Window.valueOf(k) to Slide(r.getString(0), r.getString(1)[0], f(r, 2)) }
                },
                windowSeconds = num("windowSeconds"),
                plates = strings("plates"),
            )
        }
    }
}
