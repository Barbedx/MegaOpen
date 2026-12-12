package ua.megaopen.companion.car

import android.content.Context
import android.graphics.Color
import androidx.datastore.core.DataMigration
import androidx.datastore.migrations.SharedPreferencesMigration
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Plate
import ua.megaopen.carview.Quality
import ua.megaopen.companion.R

/**
 * The car view's look and behaviour, kept on the head unit (not the board's
 * settings): part of the app's DataStore (settings/Settings.kt), keys "car_*".
 */
data class CarLook(
    val paint: Int = PALETTE[0].second,
    val finish: Finish = Finish.METALLIC,
    val rims: Int = RIMS[0].second,
    val head: LampTint = LampTint.WARM,
    val position: LampTint = LampTint.WARM,
    val quality: Quality = Quality.MID,
    val showFps: Boolean = true,
    val autoPip: Boolean = true,
    val demo: Boolean = false,
    /** "estate", "sedan" or "cc" (the CC, roof down). */
    val body: String = "estate",
    /**
     * The car over every app while a door or the boot is open: "always" (the default, the
     * owner 2026-12-12: first always, then we see), "auto" (only while the car screen is not
     * really on screen: CarActivity's visibility) or "off".
     */
    val doorWhen: String = "always",
    /** The door window's height, % of the screen's: 70, 85 or 100 (about 1.3x, 1.6x, 1.8x the first version). */
    val doorSize: Int = 100,
    /** The door window's opacity, %. */
    /** The door window shows only the car: no road, sky or fog behind it. */
    val doorCarOnly: Boolean = false,
    val doorOpacity: Int = 100,
    /** The opacity of the narrow window's tyres and graphs pages, %. */
    val pageOpacity: Int = 70,
    /** The number plates (the CC); null until set: the owner's own build's carview/owner.json, else none ([plateOr]). */
    val plate: Plate? = null,
    /** The app put in the launcher's slot (a small embedded window) opens the car, not the menu. */
    val slotCar: Boolean = true,
    /** The road while driving: a style of carview's models.json scene.roadStyles: "A" as before, "B" calm, "C" two still lines (default), "D" none. */
    val road: String = "C",
    /** Developer mode: the test-by-hand bar, the demo drive and the fps counter. Off by default. */
    val dev: Boolean = false,
) {
    companion object {
        /** CarLook.doorWhen's values. */
        val DOOR_WHENS = listOf("always", "auto", "off")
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

        private const val P = "car_"
        private val PAINT = intPreferencesKey(P + "paint")
        private val FINISH = stringPreferencesKey(P + "finish")
        private val RIMS_KEY = intPreferencesKey(P + "rims")
        private val HEAD = stringPreferencesKey(P + "head")
        private val POSITION = stringPreferencesKey(P + "position")
        private val QUALITY = stringPreferencesKey(P + "quality")
        private val FPS = booleanPreferencesKey(P + "fps")
        private val AUTO_PIP = booleanPreferencesKey(P + "autoPip")
        private val DEMO = booleanPreferencesKey(P + "demo")
        private val BODY = stringPreferencesKey(P + "body")
        private val DOOR_WHEN = stringPreferencesKey(P + "doorWhen")
        private val DOOR_WINDOW = booleanPreferencesKey(P + "doorWindow")   // 1.20.2's switch: read once into doorWhen
        private val DOOR_SIZE = intPreferencesKey(P + "doorSize")
        private val DOOR_CAR_ONLY = booleanPreferencesKey(P + "doorCarOnly")
        private val DOOR_OPACITY = intPreferencesKey(P + "doorOpacity")
        private val PAGE_OPACITY = intPreferencesKey(P + "pageOpacity")
        private val PLATE = stringPreferencesKey(P + "plate")
        private val ROAD = stringPreferencesKey(P + "road")
        private val SLOT_CAR = booleanPreferencesKey(P + "slotCar")
        private val PLATE_COUNTRY = stringPreferencesKey(P + "plateCountry")
        private val DEV = booleanPreferencesKey(P + "dev")

        fun read(p: Preferences): CarLook {
            val d = CarLook()
            return CarLook(
                paint = p[PAINT] ?: d.paint,
                finish = enumOr(p[FINISH], d.finish),
                rims = p[RIMS_KEY] ?: d.rims,
                head = enumOr(p[HEAD], d.head),
                position = enumOr(p[POSITION], d.position),
                quality = enumOr(p[QUALITY], d.quality),
                showFps = p[FPS] ?: d.showFps,
                autoPip = p[AUTO_PIP] ?: d.autoPip,
                demo = p[DEMO] ?: d.demo,
                body = p[BODY] ?: d.body,
                doorWhen = p[DOOR_WHEN]?.takeIf { it in DOOR_WHENS } ?: if (p[DOOR_WINDOW] == false) "off" else d.doorWhen,
                doorSize = (p[DOOR_SIZE] ?: d.doorSize).coerceIn(40, 100),
                doorCarOnly = p[DOOR_CAR_ONLY] ?: d.doorCarOnly,
                doorOpacity = (p[DOOR_OPACITY] ?: d.doorOpacity).coerceIn(30, 100),
                pageOpacity = (p[PAGE_OPACITY] ?: d.pageOpacity).coerceIn(30, 100),
                plate = p[PLATE]?.let { Plate(it, p[PLATE_COUNTRY] ?: "") },
                road = p[ROAD] ?: d.road,
                slotCar = p[SLOT_CAR] ?: d.slotCar,
                dev = p[DEV] ?: d.dev,
            )
        }

        fun write(l: CarLook, p: MutablePreferences) {
            p[PAINT] = l.paint; p[FINISH] = l.finish.name; p[RIMS_KEY] = l.rims
            p[HEAD] = l.head.name; p[POSITION] = l.position.name; p[QUALITY] = l.quality.name
            p[FPS] = l.showFps; p[AUTO_PIP] = l.autoPip; p[DEMO] = l.demo
            p[BODY] = l.body; p[DOOR_WHEN] = l.doorWhen; p.remove(DOOR_WINDOW); p[DOOR_SIZE] = l.doorSize; p[DOOR_CAR_ONLY] = l.doorCarOnly; p[DOOR_OPACITY] = l.doorOpacity; p[PAGE_OPACITY] = l.pageOpacity
            l.plate?.let { p[PLATE] = it.text; p[PLATE_COUNTRY] = it.country }
            p[ROAD] = l.road
            p[SLOT_CAR] = l.slotCar
            p[DEV] = l.dev
        }

        /** The plate to show: the owner's choice, else the build's carview/owner.json, else none. */
        fun plateOr(l: CarLook, assets: android.content.res.AssetManager): Plate = l.plate ?: Plate.owner(assets)

        /**
         * Before 2026-12-11 the look was SharedPreferences "car_view" with these
         * names unprefixed: copied once into the DataStore as "car_<name>", the
         * old file deleted ([SharedPreferencesMigration] removes what it moved).
         */
        fun migration(ctx: Context): DataMigration<Preferences> =
            SharedPreferencesMigration(ctx, OLD_FILE) { old, cur: Preferences ->
                cur.toMutablePreferences().also { fromOld(old.getAll(), it) }
            }

        const val OLD_FILE = "car_view"

        /** The old file's values (name → Int / String / Boolean) under today's keys. */
        fun fromOld(old: Map<String, Any?>, into: MutablePreferences) {
            for ((k, v) in old) when (v) {
                is Int -> into[intPreferencesKey(P + k)] = v
                is String -> into[stringPreferencesKey(P + k)] = v
                is Boolean -> into[booleanPreferencesKey(P + k)] = v
            }
        }

        private inline fun <reified E : Enum<E>> enumOr(s: String?, d: E): E =
            enumValues<E>().firstOrNull { it.name == s } ?: d
    }
}
