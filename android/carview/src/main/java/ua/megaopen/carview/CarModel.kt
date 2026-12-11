package ua.megaopen.carview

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
    /** Asset path of its lamp glows (tools/carview_assets.js); nodes as in [lampNodes]. */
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
) {
    /** A door's turn: the node, the axis (y = a side door, z = a tailgate), its sign and the full angle in radians. */
    data class Hinge(val node: String, val axis: Char, val sign: Float, val maxRad: Float)

    companion object {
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
            tailGlass = listOf("body|red"),        // the ph1 lamps are all on the body; TG|red is the third brake lamp (tools/blender_ph1_rear.py)
            wheelbase = 2.625f,
            doors = MEGANE_ESTATE.doors + (Door.BOOT to Hinge("TG", 'z', -1f, 1.05f)),
        )

        /**
         * The CC with its roof stowed, made from the sedan (tools/blender_cut_roof.py:
         * roof, pillars and side glass cut above the belt, a rear deck): the first
         * step to the owner's car; no roof animation yet.
         */
        val MEGANE_CC_OPEN = MEGANE_SEDAN.copy(car = "carview/megane_cc_open.glb")
    }
}
