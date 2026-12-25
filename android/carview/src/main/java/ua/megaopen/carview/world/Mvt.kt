package ua.megaopen.carview.world

import java.nio.ByteBuffer
import java.nio.ByteOrder

class MvtFeature(val type: Int, val parts: List<FloatArray>, private val tags: Map<String, Any>) {
    fun str(key: String) = tags[key]?.toString()
    fun num(key: String): Double? = when (val v = tags[key]) {
        is Boolean -> if (v) 1.0 else 0.0
        is Number -> v.toDouble()
        is ULong -> v.toDouble()
        is String -> v.toDoubleOrNull()
        else -> null
    }
}

class MvtLayer(val name: String, val extent: Int, val features: List<MvtFeature>)

/** Scan for the name first. Large layers such as land cover need no feature or geometry allocations. */
object Mvt {
    private class Reader(val data: ByteArray, var pos: Int = 0, val end: Int = data.size) {
        fun more() = pos < end

        fun integer(): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                require(more())
                val b = data[pos++].toInt() and 255
                require(shift < 63 || b <= 1)
                value = value or ((b and 127).toLong() shl shift)
                if (b < 128) return value
            }
            throw IllegalArgumentException("Bad varint")
        }

        fun uint(): Int {
            val value = integer()
            require(value in 0L..0xffffffffL)
            return value.toInt()
        }

        fun field() = uint().also { require(it ushr 3 != 0) }

        private fun take(n: Int): Int {
            require(n in 0..end - pos)
            val start = pos
            pos += n
            return start
        }

        fun message() = Reader(data, take(uint()), pos)
        fun text(): String {
            val n = uint()
            return String(data, take(n), n, Charsets.UTF_8)
        }

        fun fixed(n: Int): ByteBuffer = ByteBuffer.wrap(data, take(n), n).order(ByteOrder.LITTLE_ENDIAN)

        fun skip(field: Int) {
            when (field and 7) {
                0 -> integer()
                1 -> take(8)
                2 -> take(uint())
                5 -> take(4)
                else -> throw IllegalArgumentException("Bad wire type")
            }
        }
    }

    fun decode(tile: ByteArray, only: Set<String>): Map<String, MvtLayer> {
        val layers = mutableMapOf<String, MvtLayer>()
        val r = Reader(tile)
        while (r.more()) {
            val field = r.field()
            if (field != 26) {
                r.skip(field)
                continue
            }
            val layer = r.message()
            val start = layer.pos
            var name: String? = null
            while (layer.more()) {
                val f = layer.field()
                if (f == 10) {
                    name = layer.text()
                    break
                }
                layer.skip(f)
            }
            require(name != null)
            if (name in only) {
                layer.pos = start
                layers[name] = layer(layer, name)
            }
        }
        return layers
    }

    private fun layer(r: Reader, name: String): MvtLayer {
        val keys = mutableListOf<String>()
        val values = mutableListOf<Any>()
        val features = mutableListOf<Reader>()
        var extent = 4096
        while (r.more()) {
            when (val f = r.field()) {
                18 -> features.add(r.message())
                26 -> keys.add(r.text())
                34 -> values.add(value(r.message()))
                40 -> extent = r.uint()
                else -> r.skip(f)
            }
        }
        require(extent > 0)
        return MvtLayer(name, extent, features.map { feature(it, keys, values) })
    }

    private fun value(r: Reader): Any {
        var result: Any? = null
        while (r.more()) {
            result = when (val f = r.field()) {
                10 -> r.text()
                21 -> r.fixed(4).float
                25 -> r.fixed(8).double
                32 -> r.integer()
                40 -> r.integer().toULong()
                48 -> r.integer().let { (it ushr 1) xor -(it and 1L) }
                56 -> r.integer() != 0L
                else -> {
                    r.skip(f)
                    continue
                }
            }
        }
        return requireNotNull(result)
    }

    private fun feature(r: Reader, keys: List<String>, values: List<Any>): MvtFeature {
        var type = 0
        val tags = mutableMapOf<String, Any>()
        var geometry: Reader? = null
        while (r.more()) {
            when (val f = r.field()) {
                24 -> type = r.uint()
                18 -> {
                    val t = r.message()
                    while (t.more()) {
                        val k = t.uint()
                        val v = t.uint()
                        require(k in keys.indices && v in values.indices)
                        tags[keys[k]] = values[v]
                    }
                }
                34 -> geometry = r.message()
                else -> r.skip(f)
            }
        }
        require(type in 1..3)
        return MvtFeature(type, parts(requireNotNull(geometry), type), tags)
    }

    private fun parts(r: Reader, type: Int): List<FloatArray> {
        val parts = mutableListOf<FloatArray>()
        var x = 0L
        var y = 0L
        fun delta(): Int = r.uint().let { (it ushr 1) xor -(it and 1) }
        fun command(id: Int): Int {
            val cmd = r.uint()
            val n = cmd ushr 3
            require(cmd and 7 == id && n > 0 && n <= (r.end - r.pos) / 2)
            return n
        }
        fun point(a: FloatArray, i: Int) {
            x += delta()
            y += delta()
            a[i] = x.toFloat()
            a[i + 1] = y.toFloat()
        }
        while (r.more()) {
            val moves = command(1)
            if (type == 1) {
                repeat(moves) { parts.add(FloatArray(2).also { point(it, 0) }) }
                continue
            }
            require(moves == 1)
            x += delta()
            y += delta()
            val lines = command(2)
            val a = FloatArray(2 + lines * 2)
            a[0] = x.toFloat()
            a[1] = y.toFloat()
            repeat(lines) { point(a, 2 + it * 2) }
            if (type == 3) {
                require(lines >= 2 && r.uint() == 15)
                if (a[0] == a[a.size - 2] && a[1] == a.last()) {
                    require(lines >= 3)
                    parts.add(a.copyOf(a.size - 2))
                    continue
                }
            }
            parts.add(a)
        }
        require(parts.isNotEmpty())
        return parts
    }
}
