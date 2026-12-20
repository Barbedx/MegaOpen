package ua.megaopen.companion.diag.poll

/**
 * The replies the poller turns into the board's signals, decoded as the board's
 * `src/diag/ClimDiag.cpp` did before 2.0 (the byte numbers are DDT's: byte 1 = the positive SID,
 * so byte k is `r[k - 1]`). Pure: CarReadsTest.
 */
object CarReads {
    private fun u(r: ByteArray, i: Int) = r[i].toInt() and 0xFF

    /**
     * `61 C1`: the cabin (byte 9, x0.5 - 40 °C) as °C x10, the sun (byte 10, x3 W/m²). A
     * temperature byte of 0xFF is the ECU's "no value" (seen with the ignition just on): null,
     * never 87.5 °C or 215 °C.
     */
    data class Clim(val cabinX10: Int?, val sunWm2: Int, val outsideC: Int?, val coolantC: Int?, val evapX10: Int?)

    fun clim21C1(r: ByteArray): Clim? {
        if (r.size < 10 || u(r, 0) != 0x61 || u(r, 1) != 0xC1) return null
        fun t(i: Int) = u(r, i).takeIf { it != 0xFF }
        return Clim(cabinX10 = t(8)?.let { it * 5 - 400 }, sunWm2 = u(r, 9) * 3, outsideC = t(3)?.let { it - 40 },
            coolantC = t(5)?.let { it - 40 }, evapX10 = t(7)?.let { it * 5 - 400 })
    }

    /**
     * `61 90` (in the `10 C0` session): byte 3 bits 7-5 recirculation, bits 4-0 the setpoint
     * (x+30)/2 °C; byte 4 distribution / blower; byte 5 «voir clair» (bit 4) / the A/C request.
     */
    data class Panel(val setX10: Int, val recirc: Int, val dist: Int, val blower: Int, val ac: Int, val clear: Int)

    fun clim2190(r: ByteArray): Panel? {
        if (r.size < 5 || u(r, 0) != 0x61 || u(r, 1) != 0x90) return null
        return Panel(setX10 = ((u(r, 2) and 0x1F) + 30) * 5, recirc = u(r, 2) shr 5, dist = u(r, 3) shr 4,
            blower = u(r, 3) and 0x0F, ac = u(r, 4) and 0x0F, clear = u(r, 4) shr 4 and 1)
    }

    /**
     * `61 14` from the UCH: byte 6 the faults now (0x40 right open, 0x80 right lamp, 0x08 left
     * open, 0x10 left lamp). [left] / [right]: bit 0 open/short, bit 1 lamp out (`ind_fault_*`).
     */
    data class Indicators(val left: Int, val right: Int, val b6: Int, val b22: Int)

    fun uch2114(r: ByteArray): Indicators? {
        if (r.size < 22 || u(r, 0) != 0x61 || u(r, 1) != 0x14) return null
        val b6 = u(r, 5)
        val left = (if (b6 and 0x08 != 0) 1 else 0) or (if (b6 and 0x10 != 0) 2 else 0)
        val right = (if (b6 and 0x40 != 0) 1 else 0) or (if (b6 and 0x80 != 0) 2 else 0)
        return Indicators(left, right, b6, u(r, 21))
    }

    /** `61 15`: the left indicator's current (bytes 3-4), the right's (5-6), big-endian raw counts. */
    fun uch2115(r: ByteArray): Pair<Int, Int>? {
        if (r.size < 6 || u(r, 0) != 0x61 || u(r, 1) != 0x15) return null
        return (u(r, 2) shl 8 or u(r, 3)) to (u(r, 4) shl 8 or u(r, 5))
    }

    /**
     * The codes of a faults reply, four hex digits each: `57 N` then N x (code, status) for
     * `17 FF 00` (pyren's STD_A); `59 02 mask` then (code, type, status) each for `19 02 AF`
     * (STD_B, UDS). null: not such a reply.
     */
    fun dtcCodes(r: ByteArray): List<String>? {
        val (at, size) = when {
            r.size >= 2 && u(r, 0) == 0x57 -> 2 to 3
            r.size >= 3 && u(r, 0) == 0x59 -> 3 to 4
            else -> return null
        }
        val n = if (u(r, 0) == 0x57) u(r, 1) else (r.size - at) / size
        return (0 until n).mapNotNull { i ->
            val p = at + size * i
            if (p + size > r.size) null else "%02X%02X".format(u(r, p), u(r, p + 1))
        }
    }

    /**
     * Each record's status byte, in [dtcCodes]' order. null: not such a reply.
     */
    fun dtcStatuses(r: ByteArray): List<Int>? {
        val (at, size) = when {
            r.size >= 2 && u(r, 0) == 0x57 -> 2 to 3
            r.size >= 3 && u(r, 0) == 0x59 -> 3 to 4
            else -> return null
        }
        val n = if (u(r, 0) == 0x57) u(r, 1) else (r.size - at) / size
        return (0 until n).mapNotNull { i -> val p = at + size * i; if (p + size > r.size) null else u(r, p + size - 1) }
    }

    /**
     * A record's fault is there now. `57` (KWP, Renault's StatusDTC, DDT S3000_A791 and every X84
     * file): bit 0x20 «panne présente», 0x40 «panne mémorisée», both 0x60 (0x21..0x36, 0x41..,
     * 0x61.., and with 0x80 the extended A1/C1/E1..). `59` (UDS, ISO 14229-1): bit 0x01 testFailed.
     */
    fun dtcPresent(status: Int, uds: Boolean): Boolean = if (uds) status and 0x01 != 0 else status and 0x20 != 0

    /** `57 N ...`: the record count N (one code may have several records), or null (not a `17 FF 00` reply). */
    fun dtcCount(r: ByteArray): Int? = if (r.size >= 2 && u(r, 0) == 0x57) u(r, 1) else null
}
