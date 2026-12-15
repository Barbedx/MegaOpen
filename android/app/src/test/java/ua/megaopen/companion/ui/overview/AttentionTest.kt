package ua.megaopen.companion.ui.overview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.board.BoardConnection.State
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.perm.Permissions.Kind
import ua.megaopen.companion.settings.ConnMode
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.ui.shell.Dest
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

    @Test fun board() {
        assertNull(kind(State.Starting))
        assertEquals(Attention.Kind.NoBoard, kind(State.Searching))
        assertEquals(Attention.Kind.NoBoard, kind(State.NotFound(0)))
        assertEquals(Attention.Kind.NoBoard, kind(State.Waiting(ConnMode.Usb)))
        assertEquals(Attention.Kind.BoardLost, kind(State.Lost("h", 0)))
        assertEquals(Dest.Settings(SettingsPage.Connection), attention(State.Searching, all, s, idle, false)?.dest)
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
        assertNull(kind(p = without(Kind.Notifications, Kind.Install, Kind.Bluetooth)))
    }

    @Test fun update() {
        assertEquals(Attention.Kind.UpdateReady, kind(u = UpdateState.Available(plan, "v1.20.6")))
        assertEquals(Attention.Kind.UpdateReady, kind(u = UpdateState.NeedsInstallPermission(plan)))
        assertEquals(Dest.Settings(SettingsPage.Updates), attention(up, all, s, UpdateState.Available(plan, null), false)?.dest)
        assertNull(kind(u = UpdateState.Running("v1.20.7", emptyList(), ua.megaopen.companion.update.Step.BoardRecovery, 10)))
    }

    @Test fun noCloudTokenIsSaidFirstAndLeadsToTheCloudPage() {
        // owner 2026-12-15: with no token no log leaves the car; said before even «no board»
        val a = attention(State.Searching, all, s, UpdateState.Available(plan, null), false, cloudToken = false)
        assertEquals(Attention.Kind.NoCloudToken, a?.kind)
        assertEquals(Dest.Settings(SettingsPage.Cloud), a?.dest)
        assertEquals(Attention.Kind.NoBoard, attention(State.Searching, all, s, idle, false, cloudToken = true)?.kind)
    }

    @Test fun importanceIsTheEnumsOrder() {
        val worst = attention(State.Searching, Permissions.Status(emptySet()), s, UpdateState.Available(plan, null), true)
        assertEquals(Attention.Kind.NoBoard, worst?.kind)
        assertEquals(Attention.Kind.NoOverlay, kind(p = Permissions.Status(emptySet()), playing = true, u = UpdateState.Available(plan, null)))
        assertEquals(Attention.Kind.NoMediaAccess, kind(p = without(Kind.MediaAccess, Kind.Mic), playing = true))
        assertEquals(Attention.Kind.NoMic, kind(p = without(Kind.Mic), playing = true, u = UpdateState.Available(plan, null)))
    }
}
