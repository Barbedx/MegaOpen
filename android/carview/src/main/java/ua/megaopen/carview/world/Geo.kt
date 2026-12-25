package ua.megaopen.carview.world

import kotlin.math.*

/** Fractional tile coordinates keep the car's position precise across tile boundaries. */
object Geo {
    private fun width(z: Int) = (1L shl z).toDouble()

    fun tileX(lon: Double, z: Int) = (lon + 180) / 360 * width(z)
    fun tileY(lat: Double, z: Int): Double {
        val angle = lat.coerceIn(-85.0511287798066, 85.0511287798066) * PI / 180
        return ((1 - asinh(tan(angle)) / PI) / 2).coerceIn(0.0, 1.0) * width(z)
    }

    fun lon(tx: Double, z: Int) = tx / width(z) * 360 - 180
    fun lat(ty: Double, z: Int) = atan(sinh(PI * (1 - 2 * ty / width(z)))) * 180 / PI
    fun metresPerTile(lat: Double, z: Int) = 2 * PI * 6378137 * cos(lat * PI / 180) / width(z)
}
