package ua.megaopen.companion.car.stage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarHistory
import ua.megaopen.companion.car.Sig

class BoostGraphTest {
    @Test fun theGraphTakesTheWhole30s() {
        val h = CarHistory()
        h.add(mapOf(Sig.BOOST to 0.5))
        val s = boostSeries(h.series(Sig.BOOST), 0.5f)!!
        assertEquals(300, s.size)
        assertEquals(30_000L, s.size * CarHistory.PERIOD_MS)
        assertEquals(0.5f, s.last())
    }

    @Test fun nothingToDrawWithoutABoost() {
        assertNull(boostSeries(FloatArray(0), null))                  // nothing added yet
        val h = CarHistory()
        h.add(mapOf(Sig.SPEED to 50.0))                                // frames come, the engine gives no boost
        assertNull(boostSeries(h.series(Sig.BOOST), null))
    }

    @Test fun noDataIsOneShortRowWithADash() {
        // PiP 138 dp wide wrapped the old long text into four lines over the car (2.0.3)
        assertEquals(R.string.boost_no_source to "—", boostRow(null, null, bare = false, small = false, decimals = 2))
        assertEquals(R.string.tel_boost to "—", boostRow(null, null, bare = false, small = true, decimals = 2))   // PiP: «Наддув —»
        assertEquals(null to "—", boostRow(null, null, bare = true, small = true, decimals = 2))
    }

    @Test fun withDataTheTitleAndTheSignedNumber() {
        val s = FloatArray(4) { 0.5f }
        assertEquals(R.string.tel_boost to "%+.2f".format(0.5f), boostRow(s, 0.5f, bare = false, small = false, decimals = 2))
        assertEquals(R.string.tel_boost to "—", boostRow(s, null, bare = false, small = true, decimals = 2))  // samples in the window, none now
    }

    @Test fun aGraphOnceAnySampleOrAValueNow() {
        val h = CarHistory(4)
        h.add(mapOf(Sig.BOOST to -0.3)); h.add(emptyMap())
        assertNotNull(boostSeries(h.series(Sig.BOOST), null))          // the window still holds a sample
        assertNotNull(boostSeries(FloatArray(4) { Float.NaN }, 0.1f))  // the first value has just come
    }
}
