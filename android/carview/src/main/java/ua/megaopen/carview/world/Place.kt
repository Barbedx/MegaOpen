package ua.megaopen.carview.world

import java.io.Closeable
import java.io.File
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Where the car is on the offline map: the [tiles] round it, its metres [east] and [south] of the first
 * tile's corner, its [course], the [road] it is on (null: none near), and what the road is like ahead.
 */
class Place internal constructor(val tiles: List<CityTile>, val east: Double, val south: Double, val course: Float, val road: RoadHere?, private val steps: List<RoadContext>,
                              /** The houses within [ROUND] m, within [WILD] m, and the mean height of the first. */
                              private val close: Int, private val far: Int, private val height: Float) {
    /** The road [metres] ahead; past the known road, or off it: by the speed alone. */
    fun at(metres: Float, speedKmh: Float): RoadContext {
        val s = steps.getOrNull((metres / STEP).toInt()) ?: return RoadContext(speedKmh)
        return RoadContext(speedKmh, s.biome, s.bridge, s.tunnel)
    }

    private val under: Boolean get() = steps.firstOrNull()?.tunnel == true
    /** Houses stand round the car: the map's own streets are drawn. */
    val town: Boolean get() = close >= 3 && !under
    /** Not one house far and wide: out of the town again. Between the two a town stays what it was. */
    val wild: Boolean get() = far == 0 || under
    /** Low houses in gardens, not blocks. */
    val green: Boolean get() = height < 9f

    companion object {
        /** A made-up town, the only one there is: the race's. */
        fun of(tile: CityTile) = Place(listOf(tile), 0.0, 0.0, 0f, null, emptyList(), 9, 9, 12f)

        /** [Roads.match] tells the road ahead by so many metres. */
        const val STEP = 25f
        /** Houses this near make a place a town, m. */
        private const val NEAR = 70
        private const val ROUND = 160
        private const val WILD = 260

        /** What stands beside [r] with the houses of [near] round it: their number, their mean height. */
        fun biome(r: Road, houses: Int, height: Float): Biome = when {
            r.cls == "motorway" -> Biome.HIGHWAY
            houses >= 3 && height >= 9f -> Biome.CITY
            houses >= 3 -> Biome.SUBURB
            r.cls == "trunk" || r.cls == "primary" -> Biome.HIGHWAY
            else -> Biome.FOREST
        }

        fun of(tiles: List<CityTile>, east: Double, south: Double, course: Float, last: RoadHere?): Place {
            var close = 0; var far = 0; var height = 0f
            for (t in tiles) {
                val tx = (t.x - tiles[0].x) * tiles[0].size - east; val tz = (t.y - tiles[0].y) * tiles[0].size - south
                for (b in t.buildings) {
                    val d = hypot(tx + b.outline[0], tz + b.outline[1])
                    if (d < WILD) far++
                    if (d < ROUND) { close++; height += b.height }
                }
            }
            if (close > 0) height /= close
            val r = Roads.match(tiles, east, south, course, last) ?: return Place(tiles, east, south, course, null, emptyList(), close, far, height)
            val sin = sin(Math.toRadians(r.heading.toDouble())); val cos = cos(Math.toRadians(r.heading.toDouble()))
            val steps = r.ahead.mapIndexed { i, road ->
                val f = r.aheadM[i * 2]; val a = r.aheadM[i * 2 + 1]
                val x = east + f * sin + a * cos; val z = south - f * cos + a * sin
                var n = 0; var h = 0f
                for (t in tiles) {
                    val tx = (t.x - tiles[0].x) * tiles[0].size; val tz = (t.y - tiles[0].y) * tiles[0].size
                    for (b in t.buildings) if (hypot(tx + b.outline[0] - x, tz + b.outline[1] - z) < NEAR) { n++; h += b.height }
                }
                RoadContext(0f, biome(road, n, if (n > 0) h / n else 0f), road.brunnel == "bridge", road.brunnel == "tunnel")
            }
            return Place(tiles, east, south, course, r, steps, close, far, height)
        }
    }
}

/** The offline map's file read round the car, the last few tiles kept. Not for the main thread: a tile takes tens of ms. */
class Around(file: File) : Closeable {
    private val map = PmTiles(file)
    private val kept = object : LinkedHashMap<Long, CityTile?>(16, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, CityTile?>) = size > 9
    }
    private var last: RoadHere? = null

    private fun tile(x: Int, y: Int): CityTile? {
        val key = (x.toLong() shl 32) + y
        if (key !in kept) kept[key] = map.tile(Z, x, y)?.let { City.of(it, x, y) }
        return kept[key]
    }

    /** Null: the map ends before here. */
    fun look(lat: Double, lon: Double, course: Float): Place? {
        val tx = Geo.tileX(lon, Z); val ty = Geo.tileY(lat, Z)
        val x = floor(tx).toInt(); val y = floor(ty).toInt()
        val here = tile(x, y) ?: return null.also { last = null }
        // the neighbours the car is nearer to
        val nx = if (tx - x > 0.5) x + 1 else x - 1; val ny = if (ty - y > 0.5) y + 1 else y - 1
        val tiles = listOfNotNull(here, tile(nx, y), tile(x, ny), tile(nx, ny))
        return Place.of(tiles, (tx - x) * here.size, (ty - y) * here.size, course, last).also { last = it.road }
    }

    override fun close() = map.close()

    private companion object { const val Z = 14 }
}
