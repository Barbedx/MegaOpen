package ua.megaopen.companion.diag

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.link.HttpWire
import ua.megaopen.companion.link.Mo
import java.io.IOException

/** «Тест протитуманок»: both ways' 20 s, every end, the lamps let go, the UPC's word from the car's own frames. */
@OptIn(ExperimentalCoroutinesApi::class)
class FogTestTest {
    private val log = ArrayList<String>()
    private val sent = ArrayList<Pair<Long, String>>()
    private val posts = ArrayList<String>()
    private val car = hashMapOf(Sig.SPEED to 0.0, Sig.FOG_FRONT to 0.0, Sig.KEY_ON to 1.0, Sig.KEY_ACC to 1.0)
    private var up = true
    private var wasOn = false
    private var armCode = 200
    private var oldBoardMoving = false
    private var reply: (String) -> DiagReply = { hex -> DiagReply.Ok(ObdReq.hexBytes(when (hex) {
        "10C0" -> "50C0"; "30830020" -> "708301"; "308311" -> "708302"; else -> "7E" })!!, 0x76D) }

    private inner class Board(val t: TestScope, override val canFrame: Boolean = true) : FogLink {
        override val can = MutableSharedFlow<Mo.CanBatch>(extraBufferCapacity = 64)
        val ops = ArrayList<Pair<Long, Int>>()
        var startAt = -1L
        var why = 0
        var refuse = 0
        var streams = 0
        override suspend fun canOn() { streams++ }
        override suspend fun canOff() { streams-- }
        override suspend fun fog(op: Int): Mo.FogStat {
            if (!up) throw IOException("no link")
            val now = t.testScheduler.currentTime
            ops += now to op
            when (op) {
                Mo.FOG_START -> if (refuse != 0) why = refuse else { startAt = now; why = 0 }
                Mo.FOG_STOP -> if (startAt >= 0) { startAt = -1; why = 2 }
            }
            if (startAt >= 0 && now - startAt >= 20_000) { startAt = -1; why = 1 }
            return Mo.FogStat(if (startAt >= 0) 1 else 0, if (startAt >= 0) 0 else why, 10, 0, 0, 0,
                if (startAt >= 0) (20_000 - (now - startAt)).toInt() else 0, 0, 0, 0, 0, 0)
        }
    }

    private lateinit var arb: DiagArbiter
    private fun TestScope.test(b: Board): FogTest {
        val clock = { testScheduler.currentTime }
        arb = DiagArbiter({ r ->
            sent += clock() to r.hex
            when {
                !up -> DiagReply.Lost("no_link")
                oldBoardMoving && r.hex == "308311" && car[Sig.SPEED]!! > 0 -> DiagReply.Refused(10, "obd_moving")
                else -> reply(r.hex)
            }
        }, clock)
        val http = BoardCall { m, _, body ->
            if (!up) throw IOException("no link")
            if (m == "POST") posts += body!!
            if (m == "GET") HttpWire.Response(200, emptyMap(), """{"on":$wasOn}""".toByteArray())
            else HttpWire.Response(if ("true" in body!!) armCode else 200, emptyMap(), (if (armCode == 200) "{}" else "obd_moving").toByteArray())
        }
        return FogTest(this, arb, http, { b.takeIf { up } }, { car }, say = { log += it }, now = clock)
    }

    private fun rec(ms: Long, id: Long, hex: String, tx: Boolean = false) =
        Mo.CanRec(ms * 1000, id, hex.length / 2, tx, false, ObdReq.hexBytes(hex)!!.copyOf(8))
    private fun batch(vararg r: Mo.CanRec) = Mo.CanBatch(0, 0, 0, r.toList())

    // ---- the UPC's test output ----

    @Test fun theUpcsOutputIsHeldTwentySecondsAndLetGo() = runTest {
        val f = test(Board(this))
        f.press(FogTest.Way.Diag)
        advanceTimeBy(5_000)
        assertEquals(FogTest.Way.Diag, f.state.value.running)
        assertTrue(f.state.value.leftS in 15..16)
        advanceUntilIdle()
        assertEquals(listOf("10C0", "30830020"), sent.take(2).map { it.second })
        val on = sent.first { it.second == "30830020" }.first
        assertEquals(20_000L, sent.last().first - on)
        assertEquals("308311", sent.last().second)
        val keeps = sent.filter { it.second == "3E01" }.map { it.first }
        assertTrue("the session never waits 2 s: $keeps", (listOf(on) + keeps + sent.last().first).zipWithNext().all { (a, b) -> b - a < 2_000 })
        assertEquals(FogTest.End.Time, f.state.value.result?.end)
        assertNull(f.state.value.running)
        // the UPC's own clock is over ours and not by much: it lets go without us
        assertTrue(0x20 * 640 in 20_001..21_000)
        assertEquals("the adapter's switch as it was", """{"on":false}""", posts.last())
    }

    @Test fun aSecondPressStopsAtOnceAndTheAdapterStaysOnWhenItWas() = runTest {
        wasOn = true
        val f = test(Board(this))
        f.press(FogTest.Way.Diag)
        advanceTimeBy(4_000)
        f.press(FogTest.Way.Frame)                 // any press while one runs
        advanceTimeBy(150)
        assertEquals("308311", sent.last().second)
        advanceUntilIdle()
        assertEquals(FogTest.End.Stopped, f.state.value.result?.end)
        assertEquals(FogTest.Way.Diag, f.state.value.result?.way)
        assertEquals("""{"arm":false}""", posts.last())
    }

    @Test fun theCarMovesTheLampsAreLetGo() = runTest {
        val f = test(Board(this))
        f.press(FogTest.Way.Diag)
        advanceTimeBy(4_000)
        car[Sig.SPEED] = 2.0
        advanceTimeBy(150)
        assertEquals("308311", sent.last().second)
        advanceUntilIdle()
        assertEquals(FogTest.End.Moving, f.state.value.result?.end)
    }

    /** 2.0.15 refuses the stop on the move: nothing keeps the session then, and it is asked again a few times. */
    @Test fun anOldBoardThatRefusesTheStopGetsNoMoreTesterPresent() = runTest {
        oldBoardMoving = true
        val f = test(Board(this, canFrame = false))
        f.press(FogTest.Way.Diag)
        advanceTimeBy(4_000)
        car[Sig.SPEED] = 2.0
        val from = testScheduler.currentTime + 100
        advanceUntilIdle()
        val after = sent.filter { it.first > from }.map { it.second }
        assertTrue(after.isNotEmpty() && after.all { it == "308311" })
        assertTrue(log.any { "ends by itself" in it })
        assertEquals(FogTest.End.Moving, f.state.value.result?.end)
    }

    @Test fun doorsAndADarkScreenDoNotEndIt() = runTest {
        val f = test(Board(this))
        f.press(FogTest.Way.Diag)
        advanceTimeBy(3_000)
        car[Sig.DOOR_FL] = 1.0
        advanceTimeBy(10_000)
        assertEquals(FogTest.Way.Diag, f.state.value.running)
        advanceUntilIdle()
        assertEquals(FogTest.End.Time, f.state.value.result?.end)
    }

    @Test fun theLinkGoes() = runTest {
        for (w in FogTest.Way.entries) {
            up = true
            val f = test(Board(this))
            f.press(w)
            advanceTimeBy(4_000)
            up = false
            advanceUntilIdle()
            assertEquals(FogTest.End.Link, f.state.value.result?.end)
            assertFalse("the poller has the bus again", arb.skip(0x744))
        }
    }

    @Test fun whatItDoesNotStartOn() = runTest {
        val f = test(Board(this))
        car[Sig.SPEED] = 5.0
        f.press(FogTest.Way.Diag); advanceUntilIdle()
        assertEquals(FogTest.End.Moving, f.state.value.result?.end)
        car[Sig.SPEED] = 0.0
        car[Sig.FOG_FRONT] = 1.0
        f.press(FogTest.Way.Frame); advanceUntilIdle()
        assertEquals(FogTest.End.AlreadyOn, f.state.value.result?.end)
        car[Sig.FOG_FRONT] = 0.0
        armCode = 403
        f.press(FogTest.Way.Diag); advanceUntilIdle()
        assertEquals(FogTest.End.Moving, f.state.value.result?.end)
        assertTrue("nothing went to the UPC", sent.isEmpty())
        armCode = 200
        reply = { DiagReply.Refused(13, "obd_key_off") }
        f.press(FogTest.Way.Diag); advanceUntilIdle()
        assertEquals(FogTest.End.KeyOff, f.state.value.result?.end)
        assertEquals(listOf("10C0"), sent.map { it.second })
        reply = { if (it == "30830020") DiagReply.Negative(0x22) else DiagReply.Ok(byteArrayOf(0x50), 0x76D) }
        f.press(FogTest.Way.Diag); advanceUntilIdle()
        assertEquals(FogTest.End.Refused, f.state.value.result?.end)
        assertEquals("let go all the same", "308311", sent.last().second)
    }

    // ---- the board's 0x60D ----

    @Test fun theBoardsTestIsAskedOftenAndEndsByItsOwnClock() = runTest {
        val b = Board(this)
        val f = test(b)
        f.press(FogTest.Way.Frame)
        advanceTimeBy(5_000)
        assertTrue("the polls wait", arb.skip(0x744))
        advanceUntilIdle()
        assertEquals(FogTest.End.Time, f.state.value.result?.end)
        assertEquals(1, b.ops.count { it.second == Mo.FOG_START })
        assertTrue("the board gives up after 3 s of silence", b.ops.zipWithNext().all { (x, y) -> y.first - x.first <= 500 })
        assertTrue("no diagnostic request meanwhile", sent.isEmpty())
        assertEquals("the stream is closed", 0, b.streams)
    }

    @Test fun aSecondPressStopsTheBoard() = runTest {
        val b = Board(this)
        val f = test(b)
        f.press(FogTest.Way.Frame)
        advanceTimeBy(4_000)
        val at = testScheduler.currentTime
        f.press(FogTest.Way.Frame)
        advanceUntilIdle()
        assertTrue(b.ops.first { it.second == Mo.FOG_STOP }.first - at <= 250)
        assertEquals(FogTest.End.Stopped, f.state.value.result?.end)
    }

    @Test fun theBoardsRefusalsAndEnds() = runTest {
        val b = Board(this)
        val f = test(b)
        for ((why, end) in listOf(4 to FogTest.End.Moving, 5 to FogTest.End.Asleep, 6 to FogTest.End.CanError, 7 to FogTest.End.CanError, 9 to FogTest.End.AlreadyOn, 10 to FogTest.End.KeyOff)) {
            b.refuse = why
            f.press(FogTest.Way.Frame); advanceUntilIdle()
            assertEquals(end, f.state.value.result?.end)
        }
        // a poll still on the bus is waited out
        b.refuse = 8
        f.press(FogTest.Way.Frame)
        advanceTimeBy(1_500)
        b.refuse = 0
        advanceTimeBy(2_000)
        assertEquals(FogTest.Way.Frame, f.state.value.running)
        advanceUntilIdle()
        assertEquals(FogTest.End.Time, f.state.value.result?.end)
    }

    @Test fun aBoardWithoutTheTestIsNotAsked() = runTest {
        val b = Board(this, canFrame = false)
        val f = test(b)
        f.press(FogTest.Way.Frame); advanceUntilIdle()
        assertEquals(FogTest.End.Board, f.state.value.result?.end)
        assertTrue(b.ops.isEmpty())
    }

    // ---- the UPC's word ----

    /** The frames of mo-4580 boot 2151 (can-000225, 5120816 ms on): the fogs on, then off and on again. */
    @Test fun theLampsAreReadFromTheUpcsOwnFrames() = runTest {
        val b = Board(this)
        val f = test(b)
        f.press(FogTest.Way.Frame)
        advanceTimeBy(100)
        b.can.emit(batch(rec(0, 0x60D, "06160400287A0F00"), rec(1, 0x625, "8260D611")))
        advanceTimeBy(1_000)
        b.can.emit(batch(rec(1000, 0x60D, "06170400287A0F00", tx = true), rec(1010, 0x60D, "06170400287A0F00", tx = true),
            rec(1100, 0x625, "8268CB11"), rec(1200, 0x625, "8260D611"), rec(1300, 0x625, "8268CB11"), rec(1310, 0x354, "0000")))
        advanceUntilIdle()
        assertEquals(FogTest.Result(FogTest.Way.Frame, FogTest.End.Time, true, 3), f.state.value.result)
        assertTrue(log.toString(), log.any { it.contains("0 UCH 06160400287A0F00; 1 UPC 8260D611; 1000 our 06170400287A0F00; 1010 our; 1100 UPC 8268CB11") })
        assertTrue(log.any { "0x625 3 with fogs 2 changes 3; 0x60D of the UCH 1, ours 2 (longest gap 10 ms)" in it })
    }

    @Test fun aLogLineIsNeverCutByTheLog() {
        val w = FogWatch { log += it }
        for (i in 0L until 3000L) w.take(batch(rec(i * 10, 0x60D, "06170400287A0F%02X".format(i % 2), tx = i % 3 == 0L)))
        w.flush()
        assertTrue(log.all { it.length <= 400 })
    }
}
