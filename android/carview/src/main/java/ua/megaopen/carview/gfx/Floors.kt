package ua.megaopen.carview.gfx

/**
 * A floor kind of scenes.json: its colour (linear), [alpha] (how much of the mirrored car shows
 * through when the scene has `mirror`) and [roughness] (the scene's own wins), and what the effects draw on
 * it: the [grain] of its colour, its [bump], how much the roughness varies ([roughVary]), and the share under
 * water ([puddles]; between them the floor is [dryAlpha], [dryRoughness]).
 */
class FloorKind(
    val color: FloatArray, val alpha: Float, val roughness: Float,
    val grain: Float = 0f, val bump: Float = 0f, val roughVary: Float = 0f,
    val puddles: Float = 0f, val dryAlpha: Float = alpha, val dryRoughness: Float = roughness,
    /** Glowing lines every 4 m, this colour; null: none. */
    val grid: FloatArray? = null,
)

/** The floor's numbers for the ground material: a scene's floor under a view's params. */
data class FloorLook(
    val alpha: Float, val roughness: Float, val detail: Int, val grain: Float, val bump: Float, val roughVary: Float,
    val puddles: Float, val dryAlpha: Float, val dryRoughness: Float, val ripples: Float,
)

object Floors {
    /** "road" is road.glb's own asphalt (tools/carview_assets.js). */
    val KINDS: Map<String, FloorKind> = mapOf(
        "road" to FloorKind(floatArrayOf(0.010f, 0.011f, 0.013f), 0.90f, 0.9f, grain = 1.0f, bump = 0.12f, roughVary = 0.2f),
        "gloss" to FloorKind(floatArrayOf(0.016f, 0.016f, 0.018f), 0.82f, 0.35f, grain = 0.15f, roughVary = 0.08f),
        "asphalt" to FloorKind(floatArrayOf(0.035f, 0.035f, 0.038f), 0.97f, 0.85f, grain = 1.1f, bump = 0.18f, roughVary = 0.25f),
        "wet" to FloorKind(floatArrayOf(0.010f, 0.010f, 0.012f), 0.80f, 0.25f, grain = 0.8f, bump = 0.14f, roughVary = 0.25f,
            puddles = 0.35f, dryAlpha = 0.93f, dryRoughness = 0.5f),
        "rain" to FloorKind(floatArrayOf(0.012f, 0.012f, 0.015f), 0.62f, 0.12f, grain = 0.9f, bump = 0.14f, roughVary = 0.2f,
            puddles = 0.42f, dryAlpha = 0.9f, dryRoughness = 0.42f),
        "quay" to FloorKind(floatArrayOf(0.045f, 0.045f, 0.05f), 0.86f, 0.18f, grain = 0.9f, bump = 0.16f, roughVary = 0.2f,
            puddles = 0.38f, dryAlpha = 0.94f, dryRoughness = 0.5f),
        "grid" to FloorKind(floatArrayOf(0.006f, 0.003f, 0.014f), 0.75f, 0.22f, grain = 0.3f, roughVary = 0.05f, grid = floatArrayOf(1f, 0.12f, 0.75f)),
        "snow" to FloorKind(floatArrayOf(0.30f, 0.32f, 0.36f), 1f, 0.8f, grain = 0.5f, bump = 0.22f, roughVary = 0.3f),
        "concrete" to FloorKind(floatArrayOf(0.10f, 0.095f, 0.09f), 0.95f, 0.7f, grain = 0.45f, bump = 0.12f, roughVary = 0.25f),
    )

    fun look(d: SceneDef, p: GfxParams): FloorLook {
        val k = KINDS[d.floor.kind] ?: KINDS.getValue("road")
        val on = p.noise != Noise.OFF
        val puddles = if (on) k.puddles else 0f
        // the puddles not drawn: damp all over, else the sun lies on the road as on glass
        val rough = d.floor.roughness ?: if (k.puddles > 0f && !on) k.roughness + (k.dryRoughness - k.roughness) * 0.7f else k.roughness
        // not mirrored: an opaque floor, the sky's lower half must not show through
        fun see(a: Float) = if (d.floor.mirror) a else 1f
        return FloorLook(
            alpha = see(k.alpha), roughness = rough,
            detail = when {
                p.noise == Noise.HIGH -> 2
                on || p.normal == Switch.ON || p.rough == Switch.ON -> 1
                else -> 0
            },
            grain = if (on) k.grain else 0f,
            bump = if (p.normal == Switch.ON) k.bump else 0f,
            roughVary = if (p.rough == Switch.ON) k.roughVary else 0f,
            puddles = puddles, dryAlpha = see(k.dryAlpha),
            // one roughness everywhere without the roughness map
            dryRoughness = if (p.rough == Switch.ON) k.dryRoughness else rough,
            ripples = if (p.normal == Switch.ON && puddles > 0f) d.rain else 0f,
        )
    }
}
