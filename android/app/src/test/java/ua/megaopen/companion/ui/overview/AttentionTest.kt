package ua.megaopen.companion.ui.overview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.board.BoardConnection.State
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.perm.Permissions.Kind
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.ServicePage
import ua.megaopen.companion.ui.shell.SettingsPage
import ua.megaopen.companion.update.Releases
import ua.megaopen.companion.update.UpdateState

class AttentionTest {
    private val up = State.Usb("mo", "1.20.6")
    private val all = Permissions.Status.ALL
    private fun without(vararg k: Kind) = Permissions.Status(Kind.entries.toSet() - k.toSet())
    private val s = Settings.Values(loaded = true)
    private val idle = UpdateState.Idle
    private val plan = Releases.Plan("v1.20.7", null, null)

    private fun kind(st: State = up, p: Permissions.Status = all, v: Settings.Values = s, u: UpdateState = idle, playing: Boolean = false) =
        attention(st, p, v, u, playing)?.kind

    @Test fun nothingWrong() = assertNull(kind())

    /** A block with fault codes: said with its name and count, and the line leads to «Діагностика» on that block. */
    @Test fun aBlocksFaults() {
        val f = BlockFaults("blk_engine", 2, "7E0", now = 1)
        val a = attention(up, all, s, idle, false, faults = f)!!
        assertEquals(Attention.Kind.Faults, a.kind)
        assertEquals(Dest.Service(ServicePage.Diagnostics), a.dest)
        assertEquals(listOf("blk_engine", 2, "7E0"), listOf(a.what, a.count, a.block))
        assertEquals(Attention.Kind.NoBoard, attention(State.Waiting, all, s, idle, false, faults = f)?.kind)
        assertEquals(Attention.Kind.Faults, attention(up, Permissions.Status(emptySet()), s, idle, true, journalPending = true, faults = f)?.kind)
    }

    /** Codes only stored (no fault there now, no lamp) are said quietly; one there now is a fault (owner, 2026-12-20). */
    @Test fun storedCodesAreNotFaultsNow() {
        val stored = attention(up, all, s, idle, false, faults = BlockFaults("blk_engine", 2, "7E0", now = 0))!!
        assertTrue(stored.storedOnly)
        assertEquals(listOf(2, 0), listOf(stored.count, stored.now))
        val now = attention(up, all, s, idle, false, faults = BlockFaults("blk_engine", 2, "7E0", now = 1))!!
        assertEquals(Attention.Kind.Faults, now.kind)
        assertTrue(!now.storedOnly)
        assertEquals(1, now.now)
        assertTrue(!attention(State.Waiting, all, s, idle, false)!!.storedOnly)
    }

    /** A code only stored hides nothing: this car keeps 2502 for good. One there now, or the lamp, goes first. */
    @Test fun aStoredCodeComesAfterTheRest() {
        val stored = BlockFaults("blk_engine", 1, "7E0", code = "2502")
        val update = UpdateState.Available(plan, "v1.20.6")
        fun k(f: BlockFaults, p: Permissions.Status = all, u: UpdateState = idle, journal: Boolean = false, scanned: Boolean = true) =
            attention(up, p, s, u, false, journalPending = journal, carScanned = scanned, faults = f)?.kind
        assertEquals(Attention.Kind.Faults, k(stored))
        assertEquals(Attention.Kind.UpdateReady, k(stored, u = update))
        assertEquals(Attention.Kind.NoMediaAccess, k(stored, without(Kind.MediaAccess), update))
        assertEquals(Attention.Kind.JournalPending, k(stored, journal = true))
        assertEquals(Attention.Kind.CarNotScanned, k(stored, scanned = false))
        for (f in listOf(stored.copy(now = 1), stored.copy(lamp = true))) assertEquals(Attention.Kind.Faults, k(f, without(Kind.MediaAccess), update, journal = true))
    }

    /** Form #514: there now without the lamp is yellow, «present, no lamp»; red with the lamp or two minutes there. */
    @Test fun presentWithoutTheLampIsNotRed() {
        val f = BlockFaults("blk_engine", 2, "7E0", now = 1)
        val a = attention(up, all, s, idle, false, faults = f)!!
        assertTrue(a.noLamp && !a.red && !a.storedOnly)
        assertTrue(attention(up, all, s, idle, false, faults = f.copy(lamp = true))!!.red)
        assertTrue(attention(up, all, s, idle, false, faults = f.copy(long = 1))!!.red)
        assertTrue(!attention(up, all, s, idle, false, faults = f.copy(now = 0))!!.noLamp)
    }

    /** The board is up and the car was never scanned: the poller reads no block, the line leads to «Діагностика». */
    @Test fun theCarNotScanned() {
        val a = attention(up, all, s, idle, false, carScanned = false)
        assertEquals(Attention.Kind.CarNotScanned, a?.kind)
        assertEquals(Dest.Service(ServicePage.Diagnostics), a?.dest)
        assertEquals(Attention.Kind.NoBoard, attention(State.Waiting, all, s, idle, false, carScanned = false)?.kind)
        assertEquals(Attention.Kind.JournalPending, attention(up, all, s, idle, false, journalPending = true, carScanned = false)?.kind)
    }

    @Test fun board() {
        assertNull(kind(State.Starting))
        assertEquals(Attention.Kind.NoBoard, kind(State.Waiting))
        assertEquals(Dest.Service(ServicePage.Link), attention(State.Waiting, all, s, idle, false)?.dest)
    }

    @Test fun overlayOnlyWhenAWindowIsOn() {
        val noOverlay = without(Kind.Overlay)
        assertEquals(Attention.Kind.NoOverlay, kind(p = noOverlay))   // the alert window is on by default
        val off = s.copy(window = false, car = CarLook(doorWhen = "off"))
        assertNull(kind(p = noOverlay, v = off))
        assertEquals(Attention.Kind.NoOverlay, kind(p = noOverlay, v = off.copy(car = CarLook(doorWhen = "auto"))))
        // never for a kind this Android cannot give
        assertNull(kind(p = Permissions.Status(Kind.entries.toSet() - Kind.Overlay, setOf(Kind.Overlay))))
    }

    @Test fun mediaAccess() {
        val a = attention(up, without(Kind.MediaAccess), s, idle, false)
        assertEquals(Attention.Kind.NoMediaAccess, a?.kind)
        assertEquals(Dest.Settings(SettingsPage.Permissions), a?.dest)
    }

    @Test fun micOnlyWhilePlaying() {
        assertNull(kind(p = without(Kind.Mic)))
        assertEquals(Attention.Kind.NoMic, kind(p = without(Kind.Mic), playing = true))
    }

    @Test fun otherPermissionsRaiseNothing() {
        assertNull(kind(p = without(Kind.Notifications, Kind.Install)))
    }

    @Test fun update() {
        assertEquals(Attention.Kind.UpdateReady, kind(u = UpdateState.Available(plan, "v1.20.6")))
        assertEquals(Attention.Kind.UpdateReady, kind(u = UpdateState.NeedsInstallPermission(plan)))
        assertEquals(Dest.Settings(SettingsPage.Updates), attention(up, all, s, UpdateState.Available(plan, null), false)?.dest)
        assertNull(kind(u = UpdateState.Running("v1.20.7", emptyList(), ua.megaopen.companion.update.Step.BoardRecovery, 10)))
    }

    @Test fun noCloudTokenIsSaidFirstAndLeadsToTheCloudPage() {
        // owner 2026-12-15: with no token no log leaves the car; said before even «no board»
        val a = attention(State.Waiting, all, s, UpdateState.Available(plan, null), false, cloudToken = false)
        assertEquals(Attention.Kind.NoCloudToken, a?.kind)
        assertEquals(Dest.Settings(SettingsPage.Cloud), a?.dest)
        assertEquals(Attention.Kind.NoBoard, attention(State.Waiting, all, s, idle, false, cloudToken = true)?.kind)
    }

    @Test fun importanceIsTheEnumsOrder() {
        val worst = attention(State.Waiting, Permissions.Status(emptySet()), s, UpdateState.Available(plan, null), true)
        assertEquals(Attention.Kind.NoBoard, worst?.kind)
        assertEquals(Attention.Kind.NoOverlay, kind(p = Permissions.Status(emptySet()), playing = true, u = UpdateState.Available(plan, null)))
        assertEquals(Attention.Kind.NoMediaAccess, kind(p = without(Kind.MediaAccess, Kind.Mic), playing = true))
        assertEquals(Attention.Kind.NoMic, kind(p = without(Kind.Mic), playing = true, u = UpdateState.Available(plan, null)))
    }
}
