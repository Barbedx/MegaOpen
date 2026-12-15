package ua.megaopen.companion.journal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ua.megaopen.companion.car.Sig

class DetectorTest {
    private fun car(rpm: Double, fuel: Double? = 30.0, oil: Double? = 2.0, svc: Double? = 9000.0, odo: Double = 123456.0) =
        buildMap {
            put(Sig.RPM, rpm); put(Sig.ODO_CLUSTER, odo); put(Sig.RANGE, 400.0)
            fuel?.let { put(Sig.FUEL_LEVEL, it) }; oil?.let { put(Sig.OIL_LEVEL, it) }; svc?.let { put(Sig.SERVICE_KM, it) }
        }

    /** Drive, stop for [parkMs], start with [after], run past the settle time: what was found. */
    private fun cycle(d: Detector, after: Map<String, Double>, parkMs: Long, t0: Long = 1_000_000L): List<Detector.Found> {
        val out = ArrayList<Detector.Found>()
        var t = t0
        repeat(5) { out += d.step(car(800.0), t); t += 1000 }
        out += d.step(car(0.0), t)                // engine off
        t += parkMs
        out += d.step(after + (Sig.RPM to 0.0), t)  // ignition on, engine off
        t += 1000
        repeat(30) { out += d.step(after + (Sig.RPM to 800.0), t); t += 1000 }
        return out
    }

    @Test fun aLongStopWithMoreFuelIsARefuel() {
        val f = cycle(Detector(), car(800.0, fuel = 55.0), parkMs = 6 * 60_000)
        assertEquals(1, f.size)
        assertEquals(Kind.Refuel, f[0].kind)
        assertFalse(f[0].noise)
        assertTrue(f[0].parkedMs >= 6 * 60_000)
        val e = Detector.entry(f[0])
        assertEquals(Status.Pending, e.status)
        assertEquals(25.0, e.litres!!, 0.01)
        assertEquals(Span(30.0, 55.0), e.fuel)
        assertEquals(123456L, e.odoKm)
    }

    @Test fun aShortStopIsMarkedNoiseButStillFound() {
        val f = cycle(Detector(), car(800.0, fuel = 36.0), parkMs = 60_000)
        assertEquals(listOf(Kind.Refuel), f.map { it.kind })
        assertTrue(f[0].noise)
    }

    @Test fun aSmallRiseIsNothing() {
        assertTrue(cycle(Detector(), car(800.0, fuel = 32.0), parkMs = 10 * 60_000).isEmpty())
    }

    @Test fun oilAndServiceReset() {
        val f = cycle(Detector(), car(800.0, oil = 4.0, svc = 30000.0), parkMs = 20 * 60_000)
        assertEquals(setOf(Kind.Oil, Kind.Service), f.map { it.kind }.toSet())
    }

    @Test fun serviceCountingDownIsNothing() {
        assertTrue(cycle(Detector(), car(800.0, svc = 8850.0), parkMs = 20 * 60_000).isEmpty())
    }

    @Test fun aServiceResetWhileRunning() {
        val d = Detector()
        d.step(car(800.0), 0)
        d.step(car(800.0), 1000)
        val f = d.step(car(800.0, svc = 30000.0), 2000)
        assertEquals(listOf(Kind.Service), f.map { it.kind })
        assertEquals(0L, f[0].parkedMs)
    }

    @Test fun noRpmChangesNothing() {
        val d = Detector()
        assertTrue(d.step(mapOf(Sig.FUEL_LEVEL to 60.0), 0).isEmpty())
        assertEquals(null, d.before)
    }

    @Test fun theLastReadingSurvivesARestart() {
        val d = Detector()
        d.step(car(800.0), 5_000)
        val back = Detector.load(d.save())
        assertEquals(d.before, back.before)
        assertTrue(back.armed)                    // a fresh process compares at the next start
        var t = 3_600_000L
        val f = ArrayList<Detector.Found>()
        repeat(30) { f += back.step(car(800.0, fuel = 58.0), t); t += 1000 }
        assertEquals(listOf(Kind.Refuel), f.map { it.kind })
    }

    @Test fun theStopIsKeptAtOnce() {
        val d = Detector()
        d.step(car(800.0, fuel = 30.0, odo = 100.0), 1_000)
        assertFalse(d.takeStopped())
        // the stop frame: newer fuel and odometer, the oil missing from it
        d.step(car(0.0, fuel = 29.0, oil = null, odo = 101.0), 61_000)
        assertTrue(d.takeStopped())                   // the store saves now, not 30 s later
        assertFalse(d.takeStopped())                  // once
        val back = Detector.load(d.save())
        assertEquals(61_000L, back.before!!.atMs)     // the stop's time, so the parked time is right
        assertEquals(29.0, back.before!!.fuelL!!, 0.0)
        assertEquals(101L, back.before!!.odoKm)
        assertEquals(2.0, back.before!!.oil!!, 0.0)   // kept from the last running reading
        assertTrue(back.armed)
    }

    @Test fun aStallInsideTheSettleTimeKeepsTheOlderReading() {
        val d = Detector()
        d.step(car(800.0, fuel = 30.0), 1_000)        // (0 is the detector's "not running")
        d.step(car(0.0, fuel = 30.0), 2_000)          // stop, refuel
        d.step(car(800.0, fuel = 55.0), 600_000)      // start
        d.step(car(0.0, fuel = 55.0), 605_000)        // stall before the comparison
        assertEquals(30.0, d.before!!.fuelL!!, 0.0)    // the refuel is not lost
        val f = ArrayList<Detector.Found>()
        var t = 610_000L
        repeat(30) { f += d.step(car(800.0, fuel = 55.0), t); t += 1000 }
        assertEquals(listOf(Kind.Refuel), f.map { it.kind })
    }

    @Test fun aBrokenSaveIsAFreshStart() {
        assertEquals(null, Detector.load("nope").before)
        assertEquals(null, Detector.load(null).before)
    }
}
