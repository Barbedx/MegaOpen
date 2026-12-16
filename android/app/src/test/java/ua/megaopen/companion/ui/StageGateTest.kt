package ua.megaopen.companion.ui

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageGateTest {
    @Test fun inFrontAtOnce() {
        assertTrue(StageGate.build(Lifecycle.State.RESUMED, waited = false, carScreenShown = false))
        assertTrue(StageGate.build(Lifecycle.State.RESUMED, waited = false, carScreenShown = true))   // the car in PiP over us
    }

    @Test fun seenButNotInFrontAfterTheWaitUnlessCarActivityShowsTheCar() {
        // a permission dialog over us, a split screen on Android 9: built, a moment later
        assertFalse(StageGate.build(Lifecycle.State.STARTED, waited = false, carScreenShown = false))
        assertTrue(StageGate.build(Lifecycle.State.STARTED, waited = true, carScreenShown = false))
        // CarActivity came up over us: it builds its own scene; ours waits (the ANR's coincidence)
        assertFalse(StageGate.build(Lifecycle.State.STARTED, waited = true, carScreenShown = true))
    }

    @Test fun notSeenNever() {
        assertFalse(StageGate.build(Lifecycle.State.CREATED, waited = true, carScreenShown = false))
    }
}
