package ua.megaopen.companion.map

import android.content.res.AssetManager
import org.json.JSONObject
import java.io.File

/**
 * The street map's look: assets/map/style.json (MapLibre's style, the layers of the OpenMapTiles
 * schema) with its `@names` filled from one palette of assets/map/palettes.json and the file on
 * this head unit. No address in it leads to the network.
 */
object MapStyle {
    fun load(assets: AssetManager, night: Boolean, file: File): String {
        fun text(n: String) = assets.open("map/$n").bufferedReader().use { it.readText() }
        return fill(text("style.json"), text("palettes.json"), night, file.absolutePath)
    }

    /** Pure: MapStyleTest. */
    fun fill(style: String, palettes: String, night: Boolean, path: String): String {
        val p = JSONObject(palettes).getJSONObject(if (night) "night" else "day")
        return Regex("\"@(\\w+)\"").replace(style) { m ->
            JSONObject.quote(if (m.groupValues[1] == "url") "pmtiles://file://$path" else p.getString(m.groupValues[1]))
        }
    }
}
