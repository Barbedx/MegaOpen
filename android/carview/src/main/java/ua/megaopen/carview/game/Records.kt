package ua.megaopen.carview.game

import org.json.JSONArray

/** Personal bests in seconds. Keep the seed as text even for JSON readers using doubles. */
class Records {
    data class Best(val lap: Float, val total: Float)
    private val times = linkedMapOf<Pair<Long,Int>,Best>()

    operator fun get(seed: Long,laps: Int) = times[seed to laps]

    fun record(seed: Long,laps: Int,lap: Float,total: Float) {
        require(laps > 0 && lap.isFinite() && total.isFinite() && lap > 0 && total > 0)
        val old = this[seed,laps]
        times[seed to laps] = Best(minOf(old?.lap ?: lap,lap),minOf(old?.total ?: total,total))
    }

    fun toJson(): String = JSONArray().apply {
        for ((key,best) in times) put(JSONArray().put(key.first.toString()).put(key.second)
            .put(best.lap.toDouble()).put(best.total.toDouble()))
    }.toString()

    companion object {
        fun fromJson(json: String): Records {
            val rows = JSONArray(json)
            return Records().apply {
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONArray(i)
                    record(row.getString(0).toLong(),row.getInt(1),row.getDouble(2).toFloat(),row.getDouble(3).toFloat())
                }
            }
        }
    }
}
