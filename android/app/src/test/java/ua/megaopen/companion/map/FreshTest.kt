package ua.megaopen.companion.map

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** Where the car is, for the 3D world: no old streets when the receiver falls silent or the demo ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class FreshTest {
    private fun at(t: Long) = Here(52.0, 21.0, 0f, 10f, 4f, t)

    @Test fun aSilentReceiverIsNoPlaceAfterAWhile() = runTest {
        val here = MutableStateFlow<Here?>(at(0))
        val got = ArrayList<Here?>()
        backgroundScope.launch { here.fresh { testScheduler.currentTime }.collect { got += it } }
        runCurrent()
        assertEquals(listOf(at(0)), got)
        // each fix begins the wait anew
        advanceTimeBy(10_000); here.value = at(10_000); runCurrent()
        advanceTimeBy(Here.STALE_MS - 1); runCurrent()
        assertEquals(listOf(at(0), at(10_000)), got)
        advanceTimeBy(2); runCurrent()
        assertNull(got.last())
        // and the first one after the tunnel is a place again
        here.value = at(testScheduler.currentTime); runCurrent()
        assertNotNull(got.last())
    }

    @Test fun anOldFixIsNoPlaceAtAll() = runTest {
        val got = ArrayList<Here?>()
        backgroundScope.launch { MutableStateFlow<Here?>(at(0)).fresh { Here.STALE_MS }.collect { got += it } }
        runCurrent()
        assertEquals(listOf(null), got)
    }

    @Test fun theDemoLeavesNoPlaceBehind() = runTest {
        val here = MutableStateFlow<Here?>(null)
        val demo = launch { DemoDrive().run(here) { 10f } }
        advanceTimeBy(3_500)
        assertNotNull(here.value)
        demo.cancel(); runCurrent()
        assertNull(here.value)
    }
}
