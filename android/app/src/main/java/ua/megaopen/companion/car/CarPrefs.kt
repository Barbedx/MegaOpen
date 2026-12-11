package ua.megaopen.companion.car

import android.content.Context
import android.graphics.Color
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Plate
import ua.megaopen.carview.Quality
import ua.megaopen.companion.R

/** The car view's look and behaviour, kept on the head unit (not the board's settings). */
class CarPrefs(private val ctx: Context) {
    private val p = ctx.getSharedPreferences("car_view", Context.MODE_PRIVATE)

    data class Look(
        val paint: Int, val finish: Finish, val rims: Int,
        val head: LampTint, val position: LampTint,
        val quality: Quality, val showFps: Boolean, val autoPip: Boolean, val demo: Boolean,
        /** "web": the author's three.js page; "filament": native. */
        val engine: String,
        /** "estate", "sedan" or "cc" (the CC, roof down): Filament only. */
        val body: String,
        /** The car over every app while a door or the boot is open. */
        val doorWindow: Boolean,
        /** Picture in picture upright (9:16), for a narrow slot beside other apps. */
        val pipTall: Boolean,
        /** The number plates (the CC); until set, the owner's own build's carview/owner.json, else none. */
        val plate: Plate,
    )

    fun read() = Look(
        paint = p.getInt("paint", PALETTE[0].second),
        finish = enumOr(p.getString("finish", null), Finish.METALLIC),
        rims = p.getInt("rims", RIMS[0].second),
        head = enumOr(p.getString("head", null), LampTint.WARM),
        position = enumOr(p.getString("position", null), LampTint.WARM),
        quality = enumOr(p.getString("quality", null), Quality.MID),
        showFps = p.getBoolean("fps", true),
        autoPip = p.getBoolean("autoPip", true),
        demo = p.getBoolean("demo", false),
        engine = p.getString("engine", "web") ?: "web",
        body = p.getString("body", "estate") ?: "estate",
        doorWindow = p.getBoolean("doorWindow", true),
        pipTall = p.getBoolean("pipTall", false),
        plate = if (p.contains("plate")) Plate(p.getString("plate", "") ?: "", p.getString("plateCountry", "") ?: "") else Plate.owner(ctx.assets),
    )

    fun write(l: Look) {
        p.edit().putInt("paint", l.paint).putString("finish", l.finish.name).putInt("rims", l.rims)
            .putString("head", l.head.name).putString("position", l.position.name)
            .putString("quality", l.quality.name).putBoolean("fps", l.showFps).putBoolean("autoPip", l.autoPip).putBoolean("demo", l.demo).putString("engine", l.engine).putString("body", l.body).putBoolean("doorWindow", l.doorWindow).putBoolean("pipTall", l.pipTall)
            .putString("plate", l.plate.text).putString("plateCountry", l.plate.country)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(s: String?, d: E): E =
        enumValues<E>().firstOrNull { it.name == s } ?: d

    companion object {
        /** Mégane II body colours, roughly (name → sRGB). */
        val PALETTE = listOf(
            R.string.car_col_white to Color.rgb(236, 237, 239),
            R.string.car_col_silver to Color.rgb(176, 180, 186),
            R.string.car_col_graphite to Color.rgb(86, 90, 96),
            R.string.car_col_black to Color.rgb(18, 19, 22),
            R.string.car_col_blue to Color.rgb(28, 56, 112),
            R.string.car_col_red to Color.rgb(150, 18, 22),
            R.string.car_col_green to Color.rgb(48, 78, 60),
            R.string.car_col_beige to Color.rgb(190, 176, 150),
        )
        val RIMS = listOf(
            R.string.car_rim_silver to Color.rgb(190, 192, 196),
            R.string.car_rim_graphite to Color.rgb(70, 72, 76),
            R.string.car_rim_black to Color.rgb(20, 20, 22),
        )
    }
}
