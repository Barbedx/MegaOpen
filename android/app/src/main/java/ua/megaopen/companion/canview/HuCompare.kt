package ua.megaopen.companion.canview

/**
 * What the board sent the head unit over the UART (the T frames of /api/canbox/last)
 * against what the head unit's own decoder gave out (com.syu.ms update codes,
 * SyuCanbus): the same fact twice, side by side (docs/hu-decoder.md §2a, §2b).
 * Only the frames whose decoding is known are compared.
 */
object HuCompare {
    /** [ok] null: nothing to compare yet (the head unit has not said it, or the board did not send it). */
    data class Row(val label: String, val sent: String, val hu: String, val ok: Boolean?)

    /** The newest T frame of each command as bytes; a 0x7D frame is keyed 0x7D00 | its sub-command. */
    fun sentPayloads(frames: List<UartFrame>): Map<Int, ByteArray> {
        val out = HashMap<Int, ByteArray>()
        for (f in frames) {                                   // newest first
            if (f.dir != 'T') continue
            val p = bytes(f.data)
            val cmd = f.cmd.toIntOrNull(16) ?: continue
            val key = if (cmd == 0x7D && p.isNotEmpty()) 0x7D00 or (p[0].toInt() and 0xFF) else cmd
            out.putIfAbsent(key, p)
        }
        return out
    }

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun ByteArray.u(i: Int) = if (i < size) this[i].toInt() and 0xFF else null
    private fun bit(b: Int, n: Int) = (b shr n) and 1 != 0

    /**
     * [hu]: update code → its first int (null when the head unit has not sent that code).
     * Door frame 0x24: D0 b6 FL, b7 FR, b4 RL, b5 RR, b3 tailgate, D1 b7 bonnet → codes 1, 2, 3, 4, 5, 0.
     * 0x7D 01 lights: b3 right ind, b4 left ind, b5 main (136), b6 dipped (135), b7 position (137).
     * 0x7D 03 speed: u16 LE x100 km/h → code 1031 (whole km/h).
     */
    fun rows(sent: Map<Int, ByteArray>, hu: (Int) -> Int?): List<Row> {
        val out = ArrayList<Row>()
        fun flag(label: String, v: Boolean, code: Int) {
            val h = hu(code)
            out += Row(label, if (v) "on" else "off", h?.let { if (it != 0) "on" else "off" } ?: "—", h?.let { (it != 0) == v })
        }
        sent[0x24]?.let { p ->
            val d0 = p.u(0) ?: 0; val d1 = p.u(1) ?: 0
            flag("door FL (0x24)", bit(d0, 6), 1); flag("door FR (0x24)", bit(d0, 7), 2)
            flag("door RL (0x24)", bit(d0, 4), 3); flag("door RR (0x24)", bit(d0, 5), 4)
            flag("tailgate (0x24)", bit(d0, 3), 5); flag("bonnet (0x24 D1 b7)", bit(d1, 7), 0)
        }
        sent[0x7D01]?.let { p ->
            val m = p.u(1) ?: 0
            flag("right indicator (7D 01)", bit(m, 3), 140); flag("left indicator (7D 01)", bit(m, 4), 141)
            flag("main beam (7D 01)", bit(m, 5), 136); flag("dipped (7D 01)", bit(m, 6), 135)
            flag("position (7D 01)", bit(m, 7), 137)
        }
        sent[0x7D03]?.let { p ->
            val lo = p.u(1); val hi = p.u(2)
            if (lo != null && hi != null) {
                val kmh = (lo or (hi shl 8)) / 100
                val h = hu(1031)
                out += Row("speed (7D 03)", "$kmh km/h", h?.let { "$it km/h" } ?: "—", h?.let { Math.abs(it - kmh) <= 1 })
            }
        }
        return out
    }

    /** Update code 1049 carries one {index, value} per update (the DUDU dashboard): keep the latest of each index. */
    fun dash(old: Map<Int, Int>, ints: IntArray?): Map<Int, Int> =
        if (ints == null || ints.size < 2) old else old + (ints[0] to ints[1])

    /** The dashboard indexes the decoder doc names (docs/hu-decoder.md §2b). */
    fun dashName(idx: Int): String? = when (idx) {
        1 -> "speed, km/h"; 2 -> "temperature"; 3 -> "status b0"; 4 -> "status D2 low nibble"; 5 -> "D4-D5 / 10"
        8 -> "wheel"; 11 -> "lights mask"; 12 -> "status b6"; 15 -> "0x1F"; 20 -> "odometer"; 21 -> "trip 1"; 22 -> "trip 2"
        else -> null
    }
}
