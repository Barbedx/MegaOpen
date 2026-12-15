package ua.megaopen.companion.cloud

import ua.megaopen.companion.link.Mo
import java.util.zip.CRC32

/**
 * What to pull of the board's rings and blackbox (mo-protocol-2.0.md §8-9, §17.5), and the
 * names the pieces get in the logs repository. Pure: unit-tested in RingPlanTest.
 */
object RingPlan {
    /**
     * Where the app is in one ring: [boot] of the board, segment [seg], [off] bytes of it already
     * kept. Persisted as "boot:seg:off".
     */
    data class Cursor(val boot: Long, val seg: Long, val off: Long) {
        fun text() = "$boot:$seg:$off"

        companion object {
            fun parse(s: String): Cursor? {
                val p = s.split(':')
                if (p.size != 3) return null
                return Cursor(p[0].toLongOrNull() ?: return null, p[1].toLongOrNull() ?: return null, p[2].toLongOrNull() ?: return null)
            }
        }
    }

    /** A hole in what the app has: segments [from] until [until] (excl.) of [boot] never came; [newBoot]: the board restarted. */
    data class Gap(val boot: Long, val from: Long, val until: Long?, val newBoot: Boolean)

    /**
     * The cursor to go on from, for a board in [boot] whose ring says [info]. A new boot starts
     * at the first segment not acked yet (acks are per boot, a fresh ring has none) and leaves
     * a gap note for the rest of the old boot; a cursor the ring went past (overwritten before
     * the app took it) moves to the oldest and leaves a gap for what was lost.
     */
    fun resume(cur: Cursor?, boot: Long, info: Mo.RingInfo): Pair<Cursor, Gap?> {
        val start = maxOf(info.ackedUpTo, info.oldest)
        if (cur == null) return Cursor(boot, start, 0) to null
        if (cur.boot != boot) return Cursor(boot, start, 0) to Gap(cur.boot, cur.seg, null, newBoot = true)
        if (cur.seg < info.oldest) return Cursor(boot, info.oldest, 0) to Gap(boot, cur.seg, info.oldest, newBoot = false)
        if (cur.seg > info.newest) return Cursor(boot, start, 0) to null     // a cursor from nowhere: start over
        return cur to null
    }

    /** The pull that comes next from [c] (segment, offset), null when the app has all there is. */
    fun next(c: Cursor, info: Mo.RingInfo): Pair<Long, Long>? = when {
        c.seg < info.newest -> c.seg to c.off
        c.seg == info.newest && c.off < info.newestLen -> c.seg to c.off
        else -> null
    }

    /** `boot-00012/log-000003.txt` for the log ring, `…/can-000003.bin` for the CAN ring. */
    fun name(ring: Int, boot: Long, seg: Long): String =
        "%s/%s-%06d.%s".format(bootDir(boot), if (ring == Mo.RING_LOG) "log" else "can", seg, if (ring == Mo.RING_LOG) "txt" else "bin")

    fun bootDir(boot: Long) = "boot-%05d".format(boot)

    /** A CAN segment's v2 header (MOCAP2): its segLen and records are patched while it grows. */
    const val CAN_HEADER = 80

    /** The last CAN segment of [boot] the Outbox got, from the note "boot:seg"; -1 none (another boot, no note). */
    fun sentUpTo(note: String, boot: Long): Long {
        val p = note.split(':')
        return if (p.size == 2 && p[0].toLongOrNull() == boot) p[1].toLongOrNull() ?: -1 else -1
    }

    /** The log segment's 16-byte header (`MOLG`, seq, boot, t0Ms) is the board's; the repository gets the lines. */
    const val LOG_HEADER = 16

    fun logText(segment: ByteArray): ByteArray =
        if (segment.size >= LOG_HEADER && segment[0] == 'M'.code.toByte() && segment[1] == 'O'.code.toByte() &&
            segment[2] == 'L'.code.toByte() && segment[3] == 'G'.code.toByte()) segment.copyOfRange(LOG_HEADER, segment.size)
        else segment

    /** What a gap says, as a file of its own next to the segments. */
    fun gapNote(ring: Int, g: Gap, reset: String, nowBoot: Long): Pair<String, String> {
        val r = if (ring == Mo.RING_LOG) "log" else "can"
        return if (g.newBoot)
            "${bootDir(g.boot)}/$r-end.txt" to
                "The board restarted (boot $nowBoot, reset $reset) before the app took its $r ring from segment ${g.from} on: not received.\n"
        else
            "${bootDir(g.boot)}/$r-gap-%06d.txt".format(g.from) to
                "Segments ${g.from}..${g.until!! - 1} of the $r ring were overwritten before the app took them.\n"
    }

    /** The blackbox slot's file name: `bb/000011-eng551-boot00042.bin`. */
    fun bbName(s: Mo.BbSlot): String = "bb/%06d-%s-boot%05d.bin".format(s.seq, s.eventName, s.boot)

    /**
     * A pulled slot (header + data) is whole: the magic, its own seq and length, and the data's
     * CRC-32 the board gave in BB_INFO. Null when good, else why not.
     */
    fun bbCheck(s: Mo.BbSlot, bytes: ByteArray): String? {
        if (bytes.size.toLong() != s.pullLen) return "length ${bytes.size}, want ${s.pullLen}"
        val magic = String(bytes, 0, 5, Charsets.US_ASCII)
        if (magic != "MOBB1") return "magic $magic"
        val c = CRC32()
        c.update(bytes, Mo.BB_HEADER.toInt(), bytes.size - Mo.BB_HEADER.toInt())
        if (c.value != s.crc32) return "crc %08x, want %08x".format(c.value, s.crc32)
        return null
    }
}
