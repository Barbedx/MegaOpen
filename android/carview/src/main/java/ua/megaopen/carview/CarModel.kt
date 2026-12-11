package ua.megaopen.carview

import android.content.res.AssetManager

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
        fun cc(assets: AssetManager): CarModel = if (available(assets, MEGANE_CC)) MEGANE_CC else MEGANE_CC_OPEN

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
         */
        val MEGANE_CC = CarModel(
            car = "carview/megane_cc.glb",
            lamps = "",
            doors = mapOf(
                Door.FL to Hinge("FL", 'y', -1f, 1.12f),
                Door.FR to Hinge("FR", 'y', 1f, 1.12f),
                Door.BOOT to Hinge("TG", 'z', -1f, 1.05f),
                Door.HOOD to Hinge("HOOD", 'z', 1f, 0.85f),
            ),
            wheelRadius = 0.319f,
            wheelbase = 2.53f,
            headGlass = "", tailGlass = emptyList(), highBrakeGlass = "",
            headlamps = listOf(floatArrayOf(1.90f, 0.72f, -0.64f), floatArrayOf(1.90f, 0.72f, 0.64f)),
            // the order of the real car (owner's videos to confirm): side glass down, the boot lid
            // tips back on its rear hinge, the rear half swings back into the boot carrying the
            // front half, which folds under it, the lid shuts. ~6 s here, ~22 s in the car.
            roof = listOf("WIN_FL", "WIN_FR", "WIN_RL", "WIN_RR").map { Step(it, 't', 'y', -0.40f, 0f, 0.15f) } + listOf(
                Step("TGR", 'r', 'z', 1.15f, 0.10f, 0.30f),
                Step("TGR", 'r', 'z', -1.15f, 0.85f, 1.0f),
                Step("RR", 'r', 'z', 3.0f, 0.30f, 0.85f),
                Step("RF", 'r', 'z', -2.9f, 0.35f, 0.85f),
            ),
            glow = listOf("L", "R").flatMap { s ->
                listOf(
                    Glow("lamp_head_$s|lens", "position", 0.35f, 'w'),
                    Glow("lamp_low_$s|lens", "dipped", 1.8f, 'w'),
                    Glow("lamp_low_$s|lens", "main", 1.8f, 'w'),
                    Glow("lamp_high_$s|glass", "main", 3.0f, 'w'),
                    Glow("lamp_fog_$s|lens", "fogFront", 2.0f, 'w'),
                    Glow("lamp_fog_$s|glass", "fogFront", 1.2f, 'w'),
                    Glow("lamp_tail_$s|red", "position", 0.6f, 'r'),
                    Glow("lamp_tailglass_$s|red", "position", 0.25f, 'r'),
                    Glow("lamp_tail_$s|red", "brake", 1.4f, 'r'),
                    Glow("lamp_tailglass_$s|red", "brake", 0.5f, 'r'),
                    Glow("lamp_brake3_$s|red", "brake", 1.6f, 'r'),
                    Glow("lamp_rev_$s|lens", "reverse", 1.8f, 'w'),
                    // the tail lamp's clear disc shows the reverse and the indicator behind it
                    Glow("lamp_disc_$s|lens", "reverse", 1.6f, 'w'),
                    Glow("lamp_disc_$s|chrome", "reverse", 0.8f, 'w'),
                ) + listOf("lamp_indF_$s|amber", "lamp_indS_$s|amber", "lamp_indS_$s|lens", "lamp_indR_$s|amber", "lamp_disc_$s|lens", "lamp_disc_$s|chrome").map {
                    Glow(it, if (s == "L") "left" else "right", 2.4f, 'a')
                }
            } + Glow("lamp_tail_L|red", "fogRear", 1.4f, 'r'),   // the rear fog: the driver's side lamp
        )
    }
}
