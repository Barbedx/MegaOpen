package ua.megaopen.companion.diag.poll

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.ddt.DdtAsset
import ua.megaopen.companion.diag.CarFile
import ua.megaopen.companion.diag.DiagReply
import ua.megaopen.companion.diag.DiagReq
import ua.megaopen.companion.link.LinkSession
import ua.megaopen.companion.link.LinkStats
import ua.megaopen.companion.link.Pipe
import kotlin.time.Duration.Companion.minutes

/**
 * The poller's own loop against a car in virtual time: what leaves the app, and what the engine does
 * then. The steering, the ABS, the UPC, the roof and the airbag get nothing, a `10 C0` least of all,
 * unless the engine stands; the engine, the climate and the UCH are read all along.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PollScheduleTest {
    private val engine = DdtAsset.ecu("S3000_A791_Can_1_X84")
    private val event = setOf(0x740, 0x742, 0x74B, 0x74D, 0x752)
    private val scan = CarFile.parse(java.io.File("src/test/resources/car-x84.json").readText())!!
    private val car = (event + setOf(0x7E0, 0x744, 0x745)).associateWith { scan[it] ?: CarFile.Block(it, "1", "X", "STD_A", "X", "17FF00", "UK", emptyMap()) }

    private class Sent(val at: Long, val tx: Int, val hex: String, val rpm: Double?)

    /** Blocks answer only in a session 5.5 s old at most ([mute]: not even `10 C0`); a silence costs 1 s, a reply [rtt]. */
    private fun drive(
        until: Long, mute: Set<Int> = emptySet(), rtt: Long = 73, relink: Set<Long> = emptySet(),
        on: Map<String, Boolean> = emptyMap(), pace: Map<String, Long> = emptyMap(),
        dir: java.io.File = java.nio.file.Files.createTempDirectory("sched").toFile(), keyOffAt: Long = Long.MAX_VALUE,
        /** The ignition off ([event] blocks but the steering answer still): the S3000's `21 A1` says so. */
        ignOffAt: Long = Long.MAX_VALUE, coolant: (Long) -> Double? = { null }, watts: (Long) -> Double? = { null }, look: (Poller) -> Unit = {}, rpm: (Long) -> Double?,
    ): List<Sent> {
        val sent = ArrayList<Sent>()
        runTest(timeout = 5.minutes) {
            val opened = HashMap<Int, Long>()
            suspend fun ecu(q: DiagReq): DiagReply {
                val now = currentTime
                sent += Sent(now, q.tx, q.hex, rpm(now))
                val sid = q.bytes[0].toInt() and 0xFF
                val open = now - (opened[q.tx] ?: -100_000L) < 5_500
                if (q.tx in mute || sid != 0x10 && !open && q.tx != 0x7E0 && q.tx != 0x744) { delay(1_000); return DiagReply.Timeout }
                delay(if (q.tx == 0x7E0) rtt else 20)
                opened[q.tx] = currentTime
                val head = byteArrayOf((sid + 0x40).toByte())
                if (q.tx == 0x7E0 && ignOffAt != Long.MAX_VALUE && sid == 0x21) {
                    val b = head + q.bytes.copyOfRange(1, 2) + ByteArray(60)
                    if (q.hex == "21A0") (rpm(currentTime) ?: 0.0).toInt().let { b[8] = (it shr 8).toByte(); b[9] = it.toByte() }
                    if (q.hex == "21A1" && currentTime < ignOffAt) b[2] = 0xF0.toByte()
                    return DiagReply.Ok(b, 0)
                }
                return DiagReply.Ok(if (sid == 0x17) head + 0 else head + q.bytes.copyOfRange(1, 2) + ByteArray(60), 0)
            }
            val poller = Poller({ ecu(it) }, java.io.File(dir, "poll.json"), { engine.reads }, { emptyList() }, carBlocks = { car },
                rpm = { rpm(currentTime) }, clock = { currentTime }, wall = { currentTime }, climateReads = { DdtAsset.climate }, uchReads = { DdtAsset.uch },
                pollOn = { mapOf(PollConfig.block("airbag") to true) + on }, roofFile = { null }, keyOff = { currentTime >= keyOffAt },
                coolant = { coolant(currentTime) }, heaterW = { watts(currentTime) })
            for ((id, ms) in pace) assertTrue(id, poller.set(id, null, ms))
            fun session() = LinkSession(backgroundScope, object : Pipe {
                override fun start(rx: (ByteArray, Int) -> Unit, gone: (String) -> Unit) {}
                override fun write(b: ByteArray) = false
                override fun close() {}
            }, MutableStateFlow(LinkStats()), MutableSharedFlow(), ended = {})
            val link = MutableStateFlow<LinkSession?>(session())
            val job = launch { poller.run(link) }
            launch { for (t in relink.sorted()) { delay(t - currentTime); link.value = null; delay(300); link.value = session() } }
            delay(until)
            job.cancel()
            look(poller)
        }
        return sent
    }

    private fun List<Sent>.others() = filter { it.tx in event }
    private fun List<Sent>.assertOnlyStanding(what: String) {
        val bad = others().filter { it.rpm != 0.0 }
        assertTrue("$what: " + bad.joinToString { "%03X %s at %d rpm %s".format(it.tx, it.hex, it.at, it.rpm) }, bad.isEmpty())
    }

    /** The whole of it: powered with the engine running, a USB drop, a dip, the speed lost, the stop, a new start, a USB drop again. */
    @Test fun aDriveAsksThemOnlyWhileTheEngineStands() {
        fun rpm(t: Long): Double? = when (t) {
            in 20_000L..20_400L -> 342.0                      // boot 2190, 20:57:58
            in 20_400L..20_500L -> 0.0
            in 40_000L..45_000L -> null
            in 60_000L..80_000L -> 0.0                        // stopped
            in 80_000L..80_700L -> 250.0                      // the starter
            else -> 800.0
        }
        for (mute in listOf(emptySet(), event)) {
            val s = drive(140_000, mute, relink = setOf(30_000L, 100_000L), rpm = ::rpm)
            s.assertOnlyStanding("mute $mute")
            assertEquals(event, s.others().map { it.tx }.toSet())
            assertTrue(s.others().all { it.at in 61_000L..80_000L })
            // the engine, the climate and the UCH are asked while it runs, before the stop and after the new start
            for (tx in listOf(0x7E0, 0x744, 0x745)) for (w in listOf(0L..60_000L, 81_000L..140_000L)) assertTrue("%03X %s".format(tx, w), s.any { it.tx == tx && it.at in w && it.rpm == 800.0 })
        }
    }

    /** Once an event: outside a session, `10 C0`, in it, and nothing again while the engine goes on standing. */
    @Test fun eachIsReadOnceBeforeTheStartAndOnceAfterTheStop() {
        val s = drive(300_000) { t -> if (t < 60_000 || t >= 200_000) 0.0 else 800.0 }
        s.assertOnlyStanding("two events")
        for (tx in event - 0x74B) for (w in listOf(0L..60_000L, 200_000L..300_000L))
            assertEquals("%03X %s".format(tx, w), listOf("17FF00", "10C0", "17FF00"), s.filter { it.tx == tx && it.at in w }.map { it.hex })
    }

    /** The engine starts at every moment of the pass: after a silence, after a `10 C0`, in the retry's wait. */
    @Test fun aStartInTheMiddleOfAPassEndsIt() {
        val lastBefore = HashSet<String>()
        for (mute in listOf(emptySet(), event)) {
            for (start in 1_000L..14_000L step 130) {
                val s = drive(start + 25_000, mute, on = mapOf(PollConfig.ENGINE_WATCH to false)) { t -> if (t < start) 0.0 else 800.0 }
                s.assertOnlyStanding("start at $start, mute $mute")
                s.others().lastOrNull()?.let { lastBefore += it.hex }
            }
        }
        assertTrue("$lastBefore", lastBefore.containsAll(listOf("17FF00", "10C0")))     // both were cut there
    }

    /** A stop at 60 s, the key off [window] later, as mo-4580's of 2026-12-22: the steering silent, the others not. */
    private fun stop(window: Long, dir: java.io.File, on: Map<String, Boolean> = emptyMap(), look: (Poller) -> Unit = {}) =
        drive(60_000 + window + 5_000, mute = setOf(0x742, 0x752), rtt = 15, dir = dir, ignOffAt = 59_450, keyOffAt = 60_000 + window,
            on = mapOf(PollConfig.block("airbag") to false) + on, look = look) { if (it < 60_000) 800.0 else 0.0 }

    /** The blocks that answered `17 FF 00` or were silent to all: whose turn it was, in order. */
    private fun List<Sent>.asked() = others().map { it.tx }.distinct()

    private fun Poller.unread() = sources.value.filter { it.state == "unread" }.map { it.id.removePrefix("blk_") }

    /**
     * The windows of 2026-12-22 from the engine's stop to the key off: 1.7, 1.9, 2.4, 9.0 s, then minutes. The
     * stop's record has the queue alone first, and whole: the same reads as with no other block at all.
     */
    @Test fun afterAStopTheRecordIsWholeAndThoseWhoAnswerComeFirst() {
        val off = event.associate { tx -> PollConfig.block(Blocks.ALL.first { it.tx == tx }.key) to false }
        fun List<Sent>.record() = filter { it.at in 59_450..66_000L && it.tx == 0x7E0 }.map { it.at to it.hex }
        for ((window, asked, unread) in listOf(
            Triple(1_700L, emptyList<Int>(), listOf("abs", "dae", "roof", "upc")), Triple(1_900L, emptyList(), listOf("abs", "dae", "roof", "upc")),
            Triple(2_400L, emptyList(), listOf("abs", "dae", "roof", "upc")),
            Triple(9_000L, listOf(0x74D, 0x74B, 0x740, 0x742), listOf("dae")), Triple(30_000L, listOf(0x74D, 0x74B, 0x740, 0x742), emptyList()))) {
            val dir = java.nio.file.Files.createTempDirectory("stop").toFile()
            var left = listOf("?")
            val s = stop(window, dir) { left = it.unread() }
            val alone = stop(window, java.nio.file.Files.createTempDirectory("stop").toFile(), off)
            val first = s.others().firstOrNull()?.at ?: Long.MAX_VALUE
            println("window %.1f s: first block at %+.2f, last request %+.2f, asked %s, unread %s".format(window / 1000.0, (first - 60_000) / 1000.0,
                ((s.others().lastOrNull()?.at ?: 60_000) - 60_000) / 1000.0, s.asked().joinToString { "%03X".format(it) }, left))
            assertTrue("$window: $first", first > 65_000)
            assertEquals("$window", alone.record().filter { it.first < first }, s.record().filter { it.first < first })
            assertEquals("$window", asked, s.asked())
            assertEquals("$window", unread, left.sorted())
        }
    }

    /** What the key cut short goes first at the next stop, by another run of the app; read, the usual order is back. */
    @Test fun whatWasCutShortGoesFirstNextTime() {
        val dir = java.nio.file.Files.createTempDirectory("stop").toFile()
        assertEquals(listOf(0x74D), stop(6_000, dir).asked())
        assertEquals(listOf(0x74D), stop(6_000, dir).asked())             // cut in the middle: still first
        assertEquals(listOf(0x74D, 0x74B, 0x740), stop(8_000, dir).asked())
        assertEquals(listOf(0x740, 0x742, 0x74D, 0x74B), stop(30_000, dir).asked())
        assertEquals(listOf(0x74D, 0x74B, 0x740, 0x742), stop(30_000, dir).asked())
    }

    /** The UCH on the move: how often its session opens, and what its reads take from the engine's. */
    @Test fun theUchOnTheMoveCostsTheEngineLittle() {
        val min = 20
        fun run(on: Map<String, Boolean>) = drive(min * 60_000L, rtt = 25, on = on, pace = mapOf(PollConfig.INDICATORS to 20_000L)) { 800.0 }
        fun rate(s: List<Sent>) = s.count { it.tx == 0x7E0 } / (min * 60.0)
        val uch = PollConfig.block("uch")
        for (ind in listOf(false, true)) {
            val with = run(mapOf(PollConfig.INDICATORS to ind, uch to true))
            val without = run(mapOf(PollConfig.INDICATORS to ind, uch to false))
            val opens = { s: List<Sent> -> s.count { it.tx == 0x745 && it.hex == "10C0" } / min.toDouble() }
            val a = rate(with); val b = rate(without)
            println("UCH indicators=%s: 10C0/min %.2f (codes off %.2f), engine/s %.2f (codes off %.2f)".format(ind, opens(with), opens(without), a, b))
            assertTrue("$ind: ${opens(with)}", opens(with) - opens(without) <= 1.05)
            assertTrue("$ind: $a of $b", a >= 0.98 * b)
        }
    }

    /** The heater's outputs beside the rest: once a second, in no list, off with the UCH, and the others lose nothing. */
    @Test fun theHeatersOutputsTakeNothingFromTheOthers() {
        val rpm = { t: Long -> if (t < 5_000) 0.0 else 800.0 }
        val watts = { t: Long -> if (t in 60_000L..120_000L) 600.0 else 0.0 }
        var rows = emptyList<String>()
        val with = drive(200_000, coolant = { 30.0 }, watts = watts, look = { p -> rows = p.sources.value.map { it.id } }, rpm = rpm)
        val without = drive(200_000, rpm = rpm)
        fun List<Sent>.outputs() = filter { it.hex == "2112" }
        assertTrue(without.outputs().isEmpty())
        assertTrue(with.outputs().all { it.rpm == 800.0 && it.at < 151_000 })
        val heating = with.outputs().filter { it.at in 60_000..120_000 }
        assertTrue("${heating.size}", heating.size in 50..60)
        assertTrue("$rows", rows.isNotEmpty() && HeaterOutputsClient.ID !in rows)
        fun List<Sent>.n(tx: Int, hex: String) = count { it.tx == tx && it.hex == hex && it.at in 60_000..120_000 }
        for ((tx, hex) in listOf(0x7E0 to "21A0", 0x7E0 to "21A1", 0x7E0 to "17FF00", 0x744 to "21C1", 0x745 to "17FF00"))
            assertTrue("%03X %s: %d of %d".format(tx, hex, with.n(tx, hex), without.n(tx, hex)), with.n(tx, hex) >= without.n(tx, hex) * 0.95)
        assertTrue(drive(60_000, coolant = { 30.0 }, on = mapOf(PollConfig.block("uch") to false), rpm = rpm).outputs().isEmpty())
    }
}
