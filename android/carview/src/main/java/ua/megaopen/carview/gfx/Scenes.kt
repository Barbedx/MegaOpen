package ua.megaopen.carview.gfx

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.pow
import ua.megaopen.carview.world.Biome

/**
 * assets/carview/scenes.json as data (§2.3): the light, backdrop and floor of each scene. Pure;
 * SceneRig puts a [SceneDef] into Filament. The road (CarLook.road) is not a scene's: it shows
 * over any scene while driving.
 */
class Scenes(val list: List<SceneDef>) {
    val ids: List<String> get() = list.map { it.id }

    /** The scene [id]; unknown: the first (the studio). */
    operator fun get(id: String): SceneDef = list.firstOrNull { it.id == id } ?: list.first()

    fun has(id: String) = list.any { it.id == id }

    companion object {
        const val FILE = "carview/scenes.json"

        fun parse(text: String): Scenes {
            val a = JSONObject(text).getJSONArray("scenes")
            val list = (0 until a.length()).map { SceneDef.fromJson(a.getJSONObject(it)) }
            require(list.isNotEmpty()) { "scenes.json: no scene" }
            return Scenes(list)
        }

        fun load(assets: android.content.res.AssetManager): Scenes =
            parse(assets.open(FILE).use { it.readBytes().toString(Charsets.UTF_8) })
    }
}

/** One scene. Colours linear RGB; light intensities in display units at exposure 1. */
data class SceneDef(
    val id: String,
    val ibl: IblDef,
    /** The key light (casts the shadows). */
    val sun: LightDef,
    /** The fill light, no shadows; null: none. */
    val fill: LightDef?,
    val background: Background,
    val floor: Floor,
    val fog: Fog,
    val tone: Tone,
    /** How bright the picture is (linear, more is lighter); the user's ev shifts it: exposure · 2^ev ([brightness]). */
    val exposure: Float,
    /** Added to the preset's bloom (clamped 0…1); a bloom of 0 stays off. */
    val bloomBias: Float,
    /** Coloured lamps beside the car, no shadows: their streaks lie on a wet floor. */
    val neon: List<Lamp> = emptyList(),
    /** Falling rain, 0 (none) to 1; the view keeps drawing while it falls. */
    val rain: Float = 0f,
    /** Street lamps along the road; null: none. */
    val street: Street? = null,
    /** How much the car's own lamps show, 0…1: less by day. */
    val lampGain: Float = 1f,
    /** The rim light's colour: the car's outline lit from behind. */
    val rim: FloatArray = FloatArray(3),
    /** Water beside the road; null: none. */
    val caustics: Caustics? = null,
    /** What stands beside the road; null: nothing. */
    val world: World? = null,
    /** Falling snow, 0 (none) to 1; the view keeps drawing while it falls. */
    val snow: Float = 0f,
) {
    /** Something in it moves by itself: the view keeps drawing while the car stands. */
    val alive: Boolean get() = rain > 0f || snow > 0f || caustics != null

    /** [ktx]: a prefiltered KTX1 cube (cmgen); [hdr]: a source panorama or null. Rotation in degrees about Y. */
    data class IblDef(val ktx: String?, val hdr: String?, val intensity: Float, val rotation: Float)

    /** [at] m, in the car's space; [candela] in display units (1 lights a surface 1 m away fully); dark past [reach] m. */
    class Lamp(val at: FloatArray, val color: FloatArray, val candela: Float, val reach: Float)

    /** A lamp every [spacing] m, the two sides by turns, its head [height] m up, [side] m from the lane's middle; [candela] as [Lamp]'s. */
    class Street(val spacing: Float, val height: Float, val side: Float, val color: FloatArray, val candela: Float,
                 /** False: the lamps' light alone, what holds them is the world's. */
                 val posts: Boolean = true)

    /** The [color] of the light the water throws up, and the z where the water begins, m. */
    class Caustics(val color: FloatArray, val shore: Float)

    /** [biome] null: by the speed. [always]: while the car stands too. [night]: lit windows. */
    data class World(val biome: Biome?, val always: Boolean, val night: Boolean)

    data class LightDef(val dir: FloatArray, val color: FloatArray, val intensity: Float, val shadow: Boolean) {
        override fun equals(other: Any?) = other is LightDef && dir.contentEquals(other.dir) && color.contentEquals(other.color) &&
            intensity == other.intensity && shadow == other.shadow
        override fun hashCode() = (dir.contentHashCode() * 31 + color.contentHashCode()) * 31 + intensity.hashCode()
    }

    /**
     * [mode]: "color" (a clear colour), "gradient" ([color] at the top, [horizon] at the horizon),
     * "sky" (the IBL blurred by [blur]); [tall]: the colour behind a tall slot. [horizon] is
     * optional in the JSON (`tall` when missing).
     */
    data class Background(val mode: String, val color: FloatArray, val tall: FloatArray, val blur: Float, val horizon: FloatArray = tall,
                          /** The road's drawn skyline shows while driving; false: the panorama has its own city. */
                          val skyline: Boolean = true) {
        override fun equals(other: Any?) = other is Background && mode == other.mode && color.contentEquals(other.color) &&
            tall.contentEquals(other.tall) && blur == other.blur && skyline == other.skyline && horizon.contentEquals(other.horizon)
        override fun hashCode() = ((mode.hashCode() * 31 + color.contentHashCode()) * 31 + tall.contentHashCode()) * 31 + horizon.contentHashCode()
    }

    /** [kind]: "road" (road.glb); [roughness] null: the model's own; [mirror]: the floor may reflect the car. */
    data class Floor(val kind: String, val roughness: Float?, val mirror: Boolean)

    /** Filament's height fog; its colour is the background's. */
    data class Fog(val on: Boolean, val distance: Float, val density: Float, val heightFalloff: Float, val maxOpacity: Float)

    companion object {
        fun fromJson(o: JSONObject): SceneDef {
            val ibl = o.getJSONObject("ibl")
            val bg = o.getJSONObject("background")
            val fl = o.getJSONObject("floor")
            val fog = o.optJSONObject("fog")
            return SceneDef(
                id = o.getString("id"),
                ibl = IblDef(ibl.str("ktx"), ibl.str("hdr"), ibl.getDouble("intensity").toFloat(), ibl.optDouble("rotation", 0.0).toFloat()),
                sun = light(o.getJSONObject("sun")),
                fill = o.optJSONObject("fill")?.let { light(it) },
                background = background(bg),
                floor = Floor(fl.optString("kind", "road"), (fl.opt("roughness") as? Number)?.toFloat(), fl.optBoolean("mirror", false)),
                fog = if (fog == null) Fog(false, 0f, 0f, 0f, 0f) else Fog(fog.optBoolean("on", true), fog.optDouble("distance", 0.0).toFloat(),
                    fog.optDouble("density", 0.0).toFloat(), fog.optDouble("heightFalloff", 1.0).toFloat(), fog.optDouble("maxOpacity", 1.0).toFloat()),
                tone = idOf<Tone>(o.optString("tone")) ?: Tone.ACES,
                exposure = o.optDouble("exposure", 1.0).toFloat(),
                bloomBias = o.optDouble("bloomBias", 0.0).toFloat(),
                neon = o.optJSONArray("neon")?.let { a -> (0 until a.length()).map { lamp(a.getJSONObject(it)) } } ?: emptyList(),
                rain = o.optDouble("rain", 0.0).toFloat(),
                street = o.optJSONObject("street")?.let { s ->
                    Street(s.getDouble("spacing").toFloat(), s.getDouble("height").toFloat(), s.getDouble("side").toFloat(),
                        vec(s.getJSONArray("color")), s.getDouble("candela").toFloat(), s.optBoolean("posts", true))
                },
                lampGain = o.optDouble("lampGain", 1.0).toFloat(),
                rim = o.optJSONArray("rim")?.let { vec(it) } ?: FloatArray(3),
                caustics = o.optJSONObject("caustics")?.let { Caustics(vec(it.getJSONArray("color")), it.getDouble("shore").toFloat()) },
                world = o.optJSONObject("world")?.let { w ->
                    val b = w.getString("biome")
                    World(if (b == "auto") null else Biome.valueOf(b.uppercase()), w.optBoolean("always"), w.optBoolean("night"))
                },
                snow = o.optDouble("snow", 0.0).toFloat(),
            )
        }

        private fun background(bg: JSONObject): Background {
            val color = vec(bg.getJSONArray("color"))
            val tall = bg.optJSONArray("tall")?.let { vec(it) } ?: color
            return Background(bg.optString("mode", "color"), color, tall, bg.optDouble("blur", 0.0).toFloat(),
                bg.optJSONArray("horizon")?.let { vec(it) } ?: tall, bg.optBoolean("skyline", true))
        }

        private fun lamp(o: JSONObject) = Lamp(vec(o.getJSONArray("at")), vec(o.getJSONArray("color")),
            o.getDouble("candela").toFloat(), o.getDouble("reach").toFloat())

        private fun light(o: JSONObject) = LightDef(vec(o.getJSONArray("dir")), vec(o.getJSONArray("color")),
            o.getDouble("intensity").toFloat(), o.optBoolean("shadow", false))

        private fun vec(a: JSONArray) = FloatArray(a.length()) { a.getDouble(it).toFloat() }
        private fun JSONObject.str(k: String): String? = opt(k) as? String
    }
}

/** The picture's brightness: the scene's own, twice as light for each stop of [ev]. */
fun brightness(d: SceneDef, ev: Float): Float = d.exposure * 2f.pow(ev)
