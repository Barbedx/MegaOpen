package ua.megaopen.carview.world

import ua.megaopen.carview.world.Biome.*
import ua.megaopen.carview.world.PropKind.*

enum class Biome { CITY, SUBURB, HIGHWAY, FOREST, TUNNEL, BRIDGE, SYNTH, WINTER }

/** The scene or map can name a biome. Otherwise speed decides. */
class RoadContext(val speedKmh: Float, val biome: Biome? = null, val bridge: Boolean = false, val tunnel: Boolean = false)

enum class PropKind {
    BLOCK, TOWER, HOUSE, TREE, FIR, BUSH, RAIL, SIGN, BILLBOARD, TUNNEL_RING, BRIDGE_ARCH,
    PYRAMID, PALM, SNOWBANK, BENCH, BARRIER, GANTRY, LAMP
}

/** Centre from the start of the segment, size along x, y, z in metres, turn about y in radians. */
data class Prop(
    val kind: PropKind, val x: Float, val z: Float, val turn: Float,
    val width: Float, val height: Float, val depth: Float, val variant: Int,
)

data class Segment(val index: Int, val biome: Biome, val props: List<Prop>, val since: Int = index)

/** SplitMix64. Each segment and each mesh starts its own sequence. */
internal class Dice(private var state: Long) {
    fun next(): Int {
        state -= 7046029254386353131L
        var n = state
        n = (n xor (n ushr 30)) * -4658895280553007687L
        n = (n xor (n ushr 27)) * -7723592293110705685L
        return ((n xor (n ushr 31)) ushr 32).toInt()
    }

    fun pick(count: Int) = (next() ushr 1) % count
    fun between(low: Float, high: Float) = low + (high - low) * (next() ushr 8) / 16777216f
}

class RoadGen(val seed: Long) {
    companion object {
        const val LENGTH = 32f
        const val ROAD_HALF = 6.2f
        val LAMP_CLEAR = 7.6f..8.2f
    }

    private fun choose(prev: Segment?, index: Int, c: RoadContext): Biome {
        if (c.tunnel) return TUNNEL
        if (c.bridge) return BRIDGE
        c.biome?.let { return it }
        val last = prev?.biome
        if (prev != null && last in listOf(CITY, SUBURB, HIGHWAY, FOREST)) {
            val hold = if (last == FOREST) 4 + Dice(seed + prev.since).pick(7) else 3
            if (index - prev.since < hold) return prev.biome
        }
        val speed = c.speedKmh
        val road = when (last) {
            CITY -> if (speed < 66) CITY else if (speed > 98) HIGHWAY else SUBURB
            SUBURB, HIGHWAY -> if (speed < 50) CITY else if (speed > (if (last == HIGHWAY) 82 else 98)) HIGHWAY else SUBURB
            else -> if (speed < 58) CITY else if (speed > 90) HIGHWAY else SUBURB
        }
        return if (road != CITY && prev != null && last != FOREST && Dice(seed xor index.toLong()).pick(14) == 0)
            FOREST else road
    }

    fun next(prev: Segment?, index: Int, c: RoadContext): Segment {
        val biome = choose(prev, index, c)
        val since = if (prev?.biome == biome) prev.since else index
        val dice = Dice(seed + index * 6364136223846793005L)
        val props = ArrayList<Prop>()
        fun add(kind: PropKind, x: Float, z: Float, w: Float, h: Float, d: Float, turn: Float = 0f) {
            props += Prop(kind, x, z, turn, w, h, d, dice.next())
        }
        for (side in listOf(-1f, 1f)) {
            fun tree(x: Float, z: Float, kind: PropKind = TREE) {
                val size = dice.between(3f, 5f)
                add(kind, x, side * z, size, size * (if (kind == FIR) 2.4f else 1.65f), size, dice.between(0f, 6f))
            }
            // in pieces: the road bends each corner, not the middle of a long side
            fun line(kind: PropKind, z: Float, h: Float, d: Float) = repeat(4) { add(kind, 4f + it * 8, side * z, 8f, h, d) }
            fun rail() = line(RAIL, 6.7f, .85f, .32f)
            fun sign() = add(SIGN, dice.between(3f, 29f), side * 6.94f, .1f, 3f, 1f)
            when (biome) {
                CITY -> {
                    for (i in 0..2) {
                        if (i == 2 && dice.pick(3) == 0) continue
                        val tower = dice.pick(12) == 0
                        val floors = if (tower) 10 + dice.pick(6) else 4 + dice.pick(5)
                        add(if (tower) TOWER else BLOCK, 5f + i * 10.6f, side * 19f,
                            dice.between(8f, 9.9f), floors * 3.1f, 11f)
                    }
                    tree(6f, 10.9f)
                    tree(24f, 10.9f)
                    add(BENCH, 12f, side * 9f, 2f, .9f, .65f)
                    sign()
                    if (dice.pick(5) == 0) add(BILLBOARD, 18f, side * 10.9f, .3f, 5f, 4.8f)
                }
                SUBURB, WINTER -> {
                    for (x in listOf(8f, 24f)) {
                        add(HOUSE, x + dice.between(-2f, 2f), side * dice.between(18f, 22f), 10f, 8f, 9f)
                        tree(x, 11f, if (biome == WINTER) FIR else TREE)
                        if (biome == SUBURB) add(BUSH, x + 5f, side * 10f, 3f, 1.5f, 2f)
                    }
                    if (biome == WINTER) line(SNOWBANK, 6.9f, .8f, 1.2f)
                }
                HIGHWAY -> {
                    rail()
                    sign()
                    repeat(5) { tree(dice.between(1f, 31f), dice.between(19f, 40f)) }
                    // One per eleven segments. Moving it up to three places gives gaps of eight to fourteen.
                    val slot = (index % 11 + 11) % 11
                    if (side > 0 && slot == Dice(seed + (index - slot) / 11).pick(4))
                        add(GANTRY, 16f, 0f, .5f, 7f, 14.6f)
                }
                FOREST -> repeat(18) {
                    tree(dice.between(0f, LENGTH), dice.between(11f, 45f), if (dice.pick(2) == 0) FIR else TREE)
                }
                TUNNEL -> {
                    line(BARRIER, 6.55f, .8f, .5f)
                    if (side > 0) repeat(4) { add(TUNNEL_RING, 4f + it * 8, 0f, 8f, 6f, 14.6f) }
                }
                BRIDGE -> {
                    rail()
                    if (side > 0) repeat(4) { add(BRIDGE_ARCH, 4f + it * 8, 0f, .45f, 8f, 14.6f) }
                }
                SYNTH -> {
                    repeat(4) { add(PALM, 4f + it * 8, side * 11f, 5f, dice.between(6f, 10f), 5f) }
                    add(PYRAMID, dice.between(5f, 27f), side * 41f, 32f, dice.between(9f, 21f), 32f)
                }
            }
        }
        return Segment(index, biome, props, since)
    }
}
