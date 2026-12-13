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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.Board
import ua.megaopen.companion.link.HttpWire
import java.io.IOException

/**
 * UpdateRunner on a made-up board and GitHub, through the real BoardFlash: the steps in
 * order, no board, a bad SHA, a rollback, a late board, the missing install permission, and
 * leaving the page in the middle (the run goes on).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpdateRunnerTest {
    private val old = "v1.20.5"
    private val new = "v1.20.6"

    /** How the board behaves after the upload. */
    private enum class After { NewTag, RollsBack, NeverBack }

    /** A board on USB that takes an image: writes it (its percent), reboots, comes back per [after]. */
    private class FakeBoard(val after: After, val oldTag: String, val newTag: String) : Board {
        override val via = Board.Via.Usb
        override val label = "MegaOpen-TEST"
        override val fw = oldTag
        val paths = mutableListOf<String>()
        var writing = false
        var uploaded = false
        var downAfterUpload = 2
        /** Answers on the new tag still on trial (`ota.trial` true) before it confirms. */
        var trialAnswers = 0
        var trialSeen = 0
        var confirmedSent = false

        override suspend fun request(method: String, path: String, headers: Map<String, String>, body: ByteArray?, timeoutMs: Long): HttpWire.Response {
            paths += path.substringBefore('?')
            return when (path.substringBefore('?')) {
                "/api/status" -> status()
                "/ota/start" -> ok("{}")
                "/ota/upload" -> {
                    writing = true
                    delay(5_000)           // the board writes; the runner hears its percent meanwhile
                    writing = false
                    uploaded = true
                    ok("{}")
                }
                else -> HttpWire.Response(404, emptyMap(), ByteArray(0))
            }
        }

        private fun status(): HttpWire.Response {
            val o = JSONObject().put("mode", "ap").put("uptimeMs", 30_000)
            when {
                writing -> o.put("tag", oldTag).put("boots", 10).put("ota", JSONObject().put("state", "running").put("pct", 40))
                !uploaded -> o.put("tag", oldTag).put("boots", 10)
                downAfterUpload-- > 0 -> throw IOException("rebooting")
                after == After.NewTag && trialAnswers-- > 0 -> {
                    trialSeen++
                    // on trial; an older update's rollback still in the status must not end the wait
                    o.put("tag", newTag).put("boots", 11).put("ota", JSONObject().put("state", "idle").put("trial", true)
                        .put("rolledBack", JSONObject().put("why", "crashed")))
                }
                after == After.NewTag -> {
                    confirmedSent = true
                    o.put("tag", newTag).put("boots", 11).put("ota", JSONObject().put("state", "idle").put("trial", false))
                }
                after == After.RollsBack -> o.put("tag", oldTag).put("boots", 11)
                    .put("ota", JSONObject().put("state", "idle").put("rolledBack", JSONObject().put("why", "hung")))
                else -> o.put("tag", oldTag).put("boots", 10)
            }
            return ok(o.toString())
        }

        private fun ok(s: String) = HttpWire.Response(200, emptyMap(), s.toByteArray())
    }

    private inner class FakeOps(var board: Board?, val plan: Releases.Plan?) : UpdateRunner.Ops {
        var canInstallNow = true
        var badSha = false
        var downloads = 0
        var installed: String? = null
        var pending: String? = null
        /** The board had confirmed when the app's install began (null: no install). */
        var installAfterConfirm: Boolean? = null

        override fun board() = board
        override suspend fun boardIs(board: Board) = Updater.BoardIs(board.fw, "t2can")
        override fun pre() = false
        override fun appMine() = Releases.order(old)
        override fun appTag() = old
        override suspend fun plan(pre: Boolean, appMine: List<Int>?, board: Updater.BoardIs?) = plan
        override fun canInstall() = canInstallNow
        override suspend fun firmwareBytes(f: Releases.Firmware, progress: (Int) -> Unit): ByteArray {
            downloads++
            progress(30); delay(1_000); progress(100)
            if (badSha) throw IOException("SHA-256 does not match")
            return ByteArray(1024) { it.toByte() }
        }
        override suspend fun setPendingTag(tag: String) { pending = tag }
        override suspend fun install(r: Releases.Release, progress: (Int) -> Unit) {
            installAfterConfirm = (board as? FakeBoard)?.confirmedSent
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
        val b = FakeBoard(After.NewTag, old, new)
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
        // percents: the download's, the board's own while it writes
        val running = rig.seen.filterIsInstance<UpdateState.Running>()
        assertTrue(running.any { it.step == Step.BoardDownload && it.percent == 30 })
        assertTrue(running.any { it.step == Step.BoardWrite && it.percent == 40 })
        assertTrue(running.any { it.step == Step.AppDownload && it.percent == 50 })
        assertTrue(running.all { it.steps == Step.entries.toList() && it.tag == new })
        // the app only after the board answered with the new tag
        val confirm = rig.seen.indexOfFirst { it is UpdateState.Running && it.step == Step.BoardConfirm }
        val app = rig.seen.indexOfFirst { it is UpdateState.Running && it.step == Step.AppDownload }
        assertTrue(confirm in 0 until app)
    }

    @Test fun theAppWaitsUntilTheBoardConfirmsNotJustTheNewTag() = runTest {
        val b = FakeBoard(After.NewTag, old, new).apply { trialAnswers = 4 }
        val ops = FakeOps(b, plan())
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        // through the upload, the reboot and two answers on trial
        advanceTimeBy(1_000 + 5_000 + 8_000 + 2 * 3_000 + 2 * 3_000 + 500)
        runCurrent()
        assertTrue(b.trialSeen >= 2)
        assertFalse(b.confirmedSent)
        assertEquals(Step.BoardConfirm, (rig.runner.state.value as UpdateState.Running).step)
        assertEquals(null, ops.installAfterConfirm)
        advanceUntilIdle()
        assertEquals(4, b.trialSeen)
        assertEquals(true, ops.installAfterConfirm)
        assertEquals(UpdateState.Done(new, appPending = true), rig.runner.state.value)
        assertEquals(Step.entries.toList(), rig.steps())
    }

    @Test fun aBoardOnlyPlanHasOnlyTheBoardsSteps() = runTest {
        val ops = FakeOps(FakeBoard(After.NewTag, old, new), plan(app = false))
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
        val ops2 = FakeOps(FakeBoard(After.NewTag, old, new), plan())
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
        val rig = rig(FakeOps(FakeBoard(After.NewTag, new, new), Releases.Plan(new, null, null)))
        checked(rig)
        assertEquals(UpdateState.UpToDate(old, new), rig.runner.state.value)
        rig.runner.start()       // nothing to start
        advanceUntilIdle()
        assertEquals(UpdateState.UpToDate(old, new), rig.runner.state.value)
    }

    @Test fun aBadShaStopsAtTheDownloadAndTheBoardIsNotTouched() = runTest {
        val b = FakeBoard(After.NewTag, old, new)
        val ops = FakeOps(b, plan()).apply { badSha = true }
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Failed(Step.BoardDownload, "SHA-256 does not match"), rig.runner.state.value)
        assertFalse("/ota/start" in b.paths)
        assertEquals(null, ops.installed)
    }

    @Test fun aRollbackSaysWhatRunsAndWhyAndTheAppStays() = runTest {
        val ops = FakeOps(FakeBoard(After.RollsBack, old, new), plan())
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.RolledBack(old, new, "hung"), rig.runner.state.value)
        assertEquals(null, ops.installed)
    }

    @Test fun aBoardThatDoesNotComeBackIsLateAndTheAppStays() = runTest {
        val ops = FakeOps(FakeBoard(After.NeverBack, old, new), plan())
        val rig = rig(ops)
        checked(rig)
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Late(new), rig.runner.state.value)
        assertEquals(null, ops.installed)
    }

    @Test fun noInstallPermissionStartsNothingNotEvenTheBoard() = runTest {
        val b = FakeBoard(After.NewTag, old, new)
        val ops = FakeOps(b, plan()).apply { canInstallNow = false }
        val rig = rig(ops)
        checked(rig)
        val asked = b.paths.size
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.NeedsInstallPermission(ops.plan!!), rig.runner.state.value)
        assertEquals(asked, b.paths.size)
        assertEquals(0, ops.downloads)
        // granted on the Permissions page, then «Update» again
        ops.canInstallNow = true
        rig.runner.start()
        advanceUntilIdle()
        assertEquals(UpdateState.Done(new, appPending = true), rig.runner.state.value)
    }

    @Test fun leavingThePageMidRunStopsNothingAndComingBackShowsTheStep() = runTest {
        val ops = FakeOps(FakeBoard(After.NewTag, old, new), plan())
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
        val ops = FakeOps(FakeBoard(After.NewTag, old, new), plan())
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
}
