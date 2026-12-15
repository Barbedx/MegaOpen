package ua.megaopen.companion.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.link.Frames
import ua.megaopen.companion.link.Mo
import java.io.IOException

/**
 * UpdateRunner on a made-up board (FakeMoBoard: main, recovery, the MO OTA) and GitHub, through
 * the real BoardFlash: the steps in order, no board, a bad SHA, an image that does not start, a
 * late board, the missing install permission, leaving the page in the middle (the run goes on),
 * and «start the main image» from recovery.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateRunnerTest {
    private val old = "v1.20.5"
    private val new = "v1.20.6"

    private fun TestScope.board(after: FakeMoBoard.After = FakeMoBoard.After.Starts, fw: String = "1.20.5") =
        FakeMoBoard(backgroundScope, fw).apply { newFw = "1.20.6"; this.after = after }

    private inner class FakeOps(var board: FakeMoBoard?, val plan: Releases.Plan?) : UpdateRunner.Ops {
        var canInstallNow = true
        var badSha = false
        var downloads = 0
        var installed: String? = null
        var pending: String? = null
        /** The board ran the new main when the app's install began (null: no install). */
        var installAfterNewMain: Boolean? = null

        override fun board() = board?.current()?.second
        override fun pre() = false
        override fun appMine() = Releases.order(old)
        override fun appTag() = old
        override suspend fun plan(pre: Boolean, appMine: List<Int>?, board: Updater.BoardIs?) = plan
        override fun canInstall() = canInstallNow
        override suspend fun firmwareBytes(f: Releases.Firmware, progress: (Int) -> Unit): ByteArray {
            downloads++
            progress(30); delay(1_000); progress(100)
            if (badSha) throw IOException("SHA-256 does not match")
            return ByteArray(20_000) { it.toByte() }
        }
        override suspend fun flash(f: Releases.Firmware, data: ByteArray, phase: (BoardFlash.Phase) -> Unit, pct: (Int) -> Unit, log: (String) -> Unit) =
            BoardFlash.flash(board ?: throw IOException("no link"), data, f.version, f.tag, phase, pct)
        override suspend fun reboot(to: Int): Mo.Result =
            (board ?: throw IOException("no link")).result(Frames.REBOOT, Mo.reboot(to), 1_000)
        override suspend fun setPendingTag(tag: String) { pending = tag }
        override suspend fun install(r: Releases.Release, progress: (Int) -> Unit) {
            installAfterNewMain = board?.let { it.image == Mo.IMAGE_MAIN && it.fw == "1.20.6" }
            progress(50); delay(1_000); progress(100); delay(500)
            installed = r.tag
        }
    }

    private fun plan(app: Boolean = true, board: Boolean = true) = Releases.Plan(new,
        if (app) Releases.Release(new, "https://x/app.apk", "megaopen-companion-1.20.6.apk", "https://x/SHA256SUMS") else null,
        if (board) Releases.Firmware(new, "1.20.6", "https://x/fw.bin", "megaopen-t2can-1.20.6.bin", "https://x/SHA256SUMS") else null)

    /** The runner in its own scope (AppGraph.scope's stand-in), every state it went through in [seen]. */
    private class Rig(val runner: UpdateRunner, val seen: MutableList<UpdateState>, val appScope: CoroutineScope)

    private fun TestScope.rig(ops: FakeOps): Rig {
        val appScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val r = UpdateRunner(appScope, ops)
        val seen = mutableListOf<UpdateState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { r.state.collect { seen += it } }
        return r.let { Rig(it, seen, appScope) }
    }

    private fun Rig.steps() = seen.filterIsInstance<UpdateState.Running>().map { it.step }.distinct()

    private suspend fun TestScope.checked(rig: Rig) {
        rig.runner.check()
        advanceUntilIdle()
    }

    @Test fun theHappyPathGoesTheBoardsFiveThenTheAppsTwo() = runTest {
        val b = board()
        val ops = FakeOps(b, plan())
        val rig = rig(ops)
        checked(rig)
        assertEquals(UpdateState.Available(ops.plan!!, old), rig.runner.state.value)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(Step.entries.toList(), rig.steps())
        assertEquals(UpdateState.Done(new, appPending = true), rig.runner.state.value)
        assertEquals(new, ops.pending)
        assertEquals(new, ops.installed)
        assertEquals(true, ops.installAfterNewMain)
        assertEquals(Mo.IMAGE_MAIN, b.image)
        // percents: the download's, the chunks', the app's
        val running = rig.seen.filterIsInstance<UpdateState.Running>()
        assertTrue(running.any { it.step == Step.BoardDownload && it.percent == 30 })
        assertTrue(running.any { it.step == Step.BoardWrite && it.percent in 1..99 })
        assertTrue(running.any { it.step == Step.BoardWrite && it.percent == 100 })
        assertTrue(running.any { it.step == Step.AppDownload && it.percent == 50 })
        assertTrue(running.all { it.steps == Step.entries.toList() && it.tag == new })
        // the app only after the new main answered
        val confirm = rig.seen.indexOfFirst { it is UpdateState.Running && it.step == Step.BoardConfirm }
        val app = rig.seen.indexOfFirst { it is UpdateState.Running && it.step == Step.AppDownload }
        assertTrue(confirm in 0 until app)
    }

    @Test fun aBoardInRecoveryIsOfferedTheReleaseAndCanStartItsMain() = runTest {
        val b = board().apply { image = Mo.IMAGE_RECOVERY; why = "crashes" }
        val ops = FakeOps(b, plan(app = false))
        val rig = rig(ops)
        runCurrent()
        assertEquals(UpdateRunner.Recovery("crashes", true), rig.runner.recovery.value)
        rig.runner.startMain()
        advanceUntilIdle()
        advanceTimeBy(b.rebootMs + 1)       // the board's restart runs in the background scope
        runCurrent()
        assertEquals(Mo.IMAGE_MAIN, b.image)
        assertEquals("", rig.runner.recovery.value!!.error)
        // with no valid main: nothing to start; the update writes one
        val c = board().apply { image = Mo.IMAGE_RECOVERY; why = "manual"; mainValid = false }
        val ops2 = FakeOps(c, plan(app = false))
        val rig2 = rig(ops2)
        runCurrent()
        rig2.runner.startMain()
        advanceUntilIdle()
        assertFalse(Frames.REBOOT in c.asked)
        checked(rig2)
        assertEquals(UpdateState.Available(ops2.plan!!, ""), rig2.runner.state.value)
        rig2.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Done(new, appPending = false), rig2.runner.state.value)
        assertEquals("1.20.6", c.fw)
    }

    @Test fun aBoardOnlyPlanHasOnlyTheBoardsSteps() = runTest {
        val ops = FakeOps(board(), plan(app = false))
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(Step.entries.filter { it.board }, rig.steps())
        assertEquals(UpdateState.Done(new, appPending = false), rig.runner.state.value)
        assertEquals(null, ops.installed)
    }

    @Test fun noBoardChecksTheAppAloneAndAPlanWithAnImageFailsWithoutOne() = runTest {
        val ops = FakeOps(null, plan(board = false))
        val rig = rig(ops)
        checked(rig)
        assertEquals(UpdateState.Available(ops.plan!!, null), rig.runner.state.value)

        // the board went away between the check and the press
        val ops2 = FakeOps(board(), plan())
        val rig2 = rig(ops2)
        checked(rig2)
        ops2.board = null
        rig2.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Failed(Step.BoardDownload, UpdateRunner.NO_BOARD), rig2.runner.state.value)
        assertEquals(0, ops2.downloads)
        assertEquals(null, ops2.installed)
    }

    @Test fun nothingNewIsUpToDate() = runTest {
        val rig = rig(FakeOps(board(fw = "1.20.6"), Releases.Plan(new, null, null)))
        checked(rig)
        assertEquals(UpdateState.UpToDate(old, new), rig.runner.state.value)
        rig.runner.start()       // nothing to start
        advanceUntilIdle()
        assertEquals(UpdateState.UpToDate(old, new), rig.runner.state.value)
    }

    @Test fun aBadShaStopsAtTheDownloadAndTheBoardIsNotTouched() = runTest {
        val b = board()
        val ops = FakeOps(b, plan()).apply { badSha = true }
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Failed(Step.BoardDownload, "SHA-256 does not match"), rig.runner.state.value)
        assertTrue(b.asked.isEmpty())
        assertEquals(null, ops.installed)
    }

    @Test fun anImageThatDoesNotStartIsNotTakenAndTheAppStays() = runTest {
        val ops = FakeOps(board(FakeMoBoard.After.DoesNotStart), plan())
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.NotTaken(new, "", recovery = true), rig.runner.state.value)
        assertEquals(null, ops.installed)
    }

    @Test fun aBoardThatDoesNotComeBackIsLateAndTheAppStays() = runTest {
        val ops = FakeOps(board(FakeMoBoard.After.NeverBack), plan())
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Late(new), rig.runner.state.value)
        assertEquals(null, ops.installed)
    }

    @Test fun noInstallPermissionStartsNothingNotEvenTheBoard() = runTest {
        val b = board()
        val ops = FakeOps(b, plan()).apply { canInstallNow = false }
        val rig = rig(ops)
        checked(rig)
        val asked = b.asked.size
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.NeedsInstallPermission(ops.plan!!), rig.runner.state.value)
        assertEquals(asked, b.asked.size)
        assertEquals(0, ops.downloads)
        // granted on the Permissions page, then «Update» again
        ops.canInstallNow = true
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Done(new, appPending = true), rig.runner.state.value)
    }

    @Test fun leavingThePageMidRunStopsNothingAndComingBackShowsTheStep() = runTest {
        val ops = FakeOps(board(), plan())
        val rig = rig(ops)
        checked(rig)
        // the Updates page: its own scope (rememberCoroutineScope), pressing «Update» and watching
        val page = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        val onPage = mutableListOf<UpdateState>()
        page.launch { rig.runner.start(); rig.runner.state.collect { onPage += it } }
        runCurrent()
        advanceTimeBy(3_000)        // downloaded, on its way to the board
        runCurrent()
        assertTrue(rig.runner.state.value is UpdateState.Running)
        // to another section: the page's scope is gone
        page.cancel()
        advanceTimeBy(1_000)
        runCurrent()
        // back on the page: the step it is at now
        val now = rig.runner.state.value as UpdateState.Running
        assertTrue(now.step.board && now.step != Step.BoardDownload)
        advanceUntilIdle()
        assertEquals(UpdateState.Done(new, appPending = true), rig.runner.state.value)
        assertEquals(new, ops.installed)
        assertEquals(Step.entries.toList(), rig.steps())
    }

    @Test fun dismissIsRefusedWhileRunningAndCheckIsIgnored() = runTest {
        val ops = FakeOps(board(), plan())
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        runCurrent()
        rig.runner.dismiss()
        rig.runner.check()
        assertTrue(rig.runner.state.value is UpdateState.Running)
        advanceUntilIdle()
        assertTrue(rig.runner.state.value is UpdateState.Done)
        rig.runner.dismiss()
        assertEquals(UpdateState.Idle, rig.runner.state.value)
    }

    @Test fun aCheckThatFailsSaysWhy() = runTest {
        val ops = object : UpdateRunner.Ops by FakeOps(null, null) {
            override suspend fun plan(pre: Boolean, appMine: List<Int>?, board: Updater.BoardIs?): Releases.Plan? = throw IOException("GitHub said 403")
        }
        val appScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val r = UpdateRunner(appScope, ops)
        r.check()
        assertEquals(UpdateState.Checking, r.state.value)
        advanceUntilIdle()
        assertEquals(UpdateState.Failed(null, "GitHub said 403"), r.state.value)
    }

    // ---- the own check (owner, 2026-12-15: no button, no board needed) ----

    /** [plans] answered in turn (an exception thrown), each call counted. */
    private inner class Checks(vararg val plans: Any?) : UpdateRunner.Ops by FakeOps(null, null) {
        var n = 0
        override suspend fun plan(pre: Boolean, appMine: List<Int>?, board: Updater.BoardIs?): Releases.Plan? {
            val p = plans[minOf(n++, plans.size - 1)]
            if (p is Exception) throw p
            return p as Releases.Plan?
        }
    }

    @Test fun theOwnCheckFindsTheUpdateWithNoBoardAndAsks() = runTest {
        val ops = Checks(plan(board = false))
        val appScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val r = UpdateRunner(appScope, ops)
        val said = mutableListOf<String>()
        r.startAuto { said += it }
        advanceTimeBy(UpdateRunner.AUTO_FIRST_MS - 1)
        runCurrent()
        assertEquals(0, ops.n)                                   // not before the network had its time
        advanceTimeBy(2)
        runCurrent()
        assertEquals(1, ops.n)
        assertEquals(new, r.offer.value?.tag)                    // asked: «Є v1.20.6. Оновити?»
        assertTrue(r.state.value is UpdateState.Available)
        assertTrue(said.single(), said.single().contains("$new found"))
        r.later()
        assertEquals(null, r.offer.value)
        // a day later, asked again
        advanceTimeBy(UpdateRunner.AUTO_MS)
        runCurrent()
        assertEquals(2, ops.n)
        assertEquals(new, r.offer.value?.tag)
        appScope.cancel()
    }

    @Test fun aFailedOwnCheckLeavesNoFailureAndTriesAgainSooner() = runTest {
        val ops = Checks(IOException("no network"), Releases.Plan(new, null, null))
        val appScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val r = UpdateRunner(appScope, ops)
        r.startAuto()
        advanceTimeBy(UpdateRunner.AUTO_FIRST_MS + 1)
        runCurrent()
        assertEquals(1, ops.n)
        assertEquals(UpdateState.Idle, r.state.value)            // nobody asked: no failure on the page
        assertEquals(null, r.offer.value)
        advanceTimeBy(UpdateRunner.AUTO_RETRY_MS)
        runCurrent()
        assertEquals(2, ops.n)                                   // half an hour later, not a day
        assertEquals(UpdateState.UpToDate(old, null), r.state.value)
        appScope.cancel()
    }

    @Test fun theOwnCheckLeavesARunAndItsResultAlone() = runTest {
        val ops = Checks(plan(board = false))
        val appScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val r = UpdateRunner(appScope, ops)
        r.check(); advanceTimeBy(1); runCurrent()
        r.take()                                                 // «Оновити»: the page's own run
        advanceTimeBy(1); runCurrent()
        val after = r.state.value
        assertFalse(after is UpdateState.Available)
        val n = ops.n
        r.autoCheck()
        assertEquals(n, ops.n)                                   // a run's result is the owner's to read
        appScope.cancel()
    }
}
