package ua.megaopen.carview

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.sin

/**
 * A number plate as the view shows it: the owner's text on an EU plate (white, the blue band with
 * the stars and the country code). The PC viewer (tools/ccview/view) draws the same layout ([render] and the page's
 * drawPlate keep the same numbers).
 */
data class Plate(val text: String = "", val country: String = "") {
    companion object {
        const val W = 1024
        const val H = 220

        /** The owner's defaults for his own builds: carview/owner.json from the private assets repo, if the build has it. */
        fun owner(assets: AssetManager): Plate = runCatching {
            val o = JSONObject(assets.open("carview/owner.json").use { it.readBytes().toString(Charsets.UTF_8) })
            Plate(o.optString("plate"), o.optString("country"))
        }.getOrDefault(Plate())

        /** The plate's picture, [W] x [H], top row first. */
        fun render(p: Plate): Bitmap {
            val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            c.drawColor(Color.rgb(245, 245, 240))
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 8f; paint.color = Color.rgb(20, 20, 20)
            c.drawRoundRect(RectF(4f, 4f, W - 4f, H - 4f), 18f, 18f, paint)
            // the EU band
            paint.style = Paint.Style.FILL; paint.color = Color.rgb(0, 51, 153)
            c.drawRoundRect(RectF(8f, 8f, 120f, H - 8f), 12f, 12f, paint)
            paint.color = Color.rgb(255, 204, 0)
            for (i in 0 until 12) {
                val a = i * Math.PI / 6
                c.drawCircle((64 + 32 * cos(a)).toFloat(), (70 + 32 * sin(a)).toFloat(), 5f, paint)
            }
            paint.color = Color.WHITE; paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); paint.textSize = 54f
            c.drawText(p.country.take(3).uppercase(), 64f, 182f, paint)
            // the number
            paint.color = Color.rgb(15, 15, 15)
            paint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            val text = p.text.uppercase()
            paint.textSize = 160f
            val room = W - 160f
            val width = paint.measureText(text)
            if (width > room) paint.textSize *= room / width
            c.drawText(text, 120f + (W - 120f) / 2, H / 2f - (paint.ascent() + paint.descent()) / 2, paint)
            return b
        }
    }
}
