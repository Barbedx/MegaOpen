package ua.megaopen.carview

import android.content.res.AssetManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * One car the view can show: its .glb, its lamps file and how its parts move.
 * The .glb's scene roots are the parts (body, doors, wheels); their child meshes
 * are named "<part>|<material>" (tools/glb_merge_parts.js). Coordinates: x
 * forward, y up, z right; the ground at y = 0. Another body (the CC) is another
 * CarModel: no code changes.
 */
data class CarModel(
    /** Asset path of the car .glb. */
    val car: String,
    /** Asset path of its lamp glows (tools/carview_assets.js); nodes as in [lampNodes]. Empty: none, the model's own [glow] glass lights. */
    val lamps: String,
    val doors: Map<Door, Hinge>,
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
    /** How long the roof's fold takes here (the car takes ~22 s). */
    val roofSeconds: Float = 6f,
) {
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

    companion object {
        /** Whether [m]'s .glb is in the APK (the bought CC is only in local builds). */
        fun available(assets: AssetManager, m: CarModel): Boolean = runCatching { assets.open(m.car).close() }.isSuccess

        /** The CC: the bought one with its roof fold when the build has it, else the roofless one made from the sedan. */
        fun cc(assets: AssetManager): CarModel =
            if (available(assets, MEGANE_CC)) fromJson(assets.open("carview/megane_cc.json").use { it.readBytes().toString(Charsets.UTF_8) })
            else MEGANE_CC_OPEN

        /** Node names in a lamps file, by what lights them. */
        val lampNodes = mapOf(
            "position" to emptyList(),   // the tail lamps' own glass glows (CarScene)
            "dipped" to listOf("head_low_L", "head_low_R"),
            "main" to listOf("head_main_L", "head_main_R"),
            "fogFront" to listOf("fog_F_L", "fog_F_R"),
            "fogRear" to listOf("fog_R_L"),
            "brake" to emptyList(),      // the red glass glows brighter
            "reverse" to listOf("rev_L", "rev_R"),
            "left" to listOf("ind_F_L", "ind_S_L", "ind_R_L"),
            "right" to listOf("ind_F_R", "ind_S_R", "ind_R_R"),
        )

        /**
         * Mégane II Grand Tour (estate). Model: tonielpro520 (Sketchfab, CC BY 4.0),
         * split into parts by BoardLauncher's author; door angles are his.
         */
        val MEGANE_ESTATE = CarModel(
            car = "carview/megane.glb",
            lamps = "carview/megane_lamps.glb",
            doors = mapOf(
                Door.FL to Hinge("FL", 'y', -1f, 1.12f),
                Door.FR to Hinge("FR", 'y', 1f, 1.12f),
                Door.RL to Hinge("RL", 'y', -1f, 1.0f),
                Door.RR to Hinge("RR", 'y', 1f, 1.0f),
                Door.BOOT to Hinge("TG", 'z', -1f, 1.28f),
            ),
        )

        /**
         * Mégane II sedan (Sketchfab, azul88007, CC BY 4.0), rigged by
         * tools/blender_rig_sedan.py: four doors, the boot lid hinged at its front
         * edge; its tail lamps are split between the body and the lid.
         */
        val MEGANE_SEDAN = MEGANE_ESTATE.copy(
            car = "carview/megane_sedan.glb",
            tailGlass = listOf("body|red", "TG|red"),
            highBrakeGlass = "",
            wheelbase = 2.625f,
            doors = MEGANE_ESTATE.doors + (Door.BOOT to Hinge("TG", 'z', -1f, 1.05f)),
        )

        /**
         * The CC with its roof stowed, made from the sedan (tools/blender_cut_roof.py:
         * roof, pillars and side glass cut above the belt, a rear deck): the first
         * step to the owner's car; no roof animation yet.
         */
        val MEGANE_CC_OPEN = MEGANE_SEDAN.copy(car = "carview/megane_cc_open.glb")

        /**
         * The owner's car: the bought Mégane II CC phase 1 (Swan3DStudios, paid: the .glb is built
         * locally by tools/blender_rig_cc.py and never committed; [available] says if it is in the APK).
         * Two doors, the hood, the boot lid on two hinges, the roof in two halves folding into the boot.
         * Its hinges, roof fold and lamps live in carview/megane_cc.json, which tools/ccview reads too.
         */
        val MEGANE_CC = CarModel(
            car = "carview/megane_cc.glb",
            lamps = "",
            doors = emptyMap(),
            headGlass = "", tailGlass = emptyList(), highBrakeGlass = "",
        )

        /** [MEGANE_CC] with the moving parts and lamps of [json] (carview/megane_cc.json). */
        fun fromJson(json: String, base: CarModel = MEGANE_CC): CarModel {
            val o = JSONObject(json)
            fun f(a: JSONArray, i: Int) = a.getDouble(i).toFloat()
            fun rows(key: String) = o.getJSONArray(key).let { a -> (0 until a.length()).map { a.getJSONArray(it) } }
            val d = o.getJSONObject("doors")
            return base.copy(
                car = o.optString("car", base.car),
                wheelRadius = o.optDouble("wheelRadius", base.wheelRadius.toDouble()).toFloat(),
                wheelbase = o.optDouble("wheelbase", base.wheelbase.toDouble()).toFloat(),
                headlamps = rows("headlamps").map { floatArrayOf(f(it, 0), f(it, 1), f(it, 2)) },
                roofSeconds = o.optDouble("roofSeconds", base.roofSeconds.toDouble()).toFloat(),
                doors = d.keys().asSequence().associate { k ->
                    val r = d.getJSONArray(k)
                    Door.valueOf(k) to Hinge(r.getString(0), r.getString(1)[0], f(r, 2), f(r, 3))
                },
                roof = rows("roof").map { Step(it.getString(0), it.getString(1)[0], it.getString(2)[0], f(it, 3), f(it, 4), f(it, 5)) },
                glow = rows("glow").map { Glow(it.getString(0), it.getString(1), f(it, 2), it.getString(3)[0]) },
            )
        }
    }
}
