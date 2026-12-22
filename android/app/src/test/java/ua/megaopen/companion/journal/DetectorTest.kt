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
        repeat(70) { out += d.step(after + (Sig.RPM to 800.0), t); t += 1000 }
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
        repeat(70) { f += back.step(car(800.0, fuel = 58.0), t); t += 1000 }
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
        assertEquals(30.0, back.before!!.fuelL!!, 0.0)   // the running readings' median, not the stop frame's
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
        repeat(70) { f += d.step(car(800.0, fuel = 55.0), t); t += 1000 }
        assertEquals(listOf(Kind.Refuel), f.map { it.kind })
    }

    @Test fun oneOilStepIsNothing() {
        // hot at the stop, cold after the night: the cluster's level 0 -> 1 (17.12, #467)
        assertTrue(cycle(Detector(), car(800.0, oil = 3.0), parkMs = 12 * 3_600_000).isEmpty())
    }

    @Test fun anOilLevelTheClusterDoesNotGiveIsNoTopUp() {
        assertTrue(cycle(Detector(), car(800.0, oil = 15.0), parkMs = 12 * 3_600_000).isEmpty())
    }

    @Test fun theFuelSwingIsNoRefuel() {
        // mo-4580 boot 2155/2157 (#467): the raw level swings 46-59 L around 51 while driving
        val swing = listOf(51.0, 49.0, 56.0, 51.0, 50.0, 53.0, 59.0, 51.0, 48.0, 55.0, 51.0, 52.0)
        val d = Detector()
        var t = 1_000_000L
        var i = 0
        repeat(120) { d.step(car(800.0, fuel = swing[i++ % swing.size]), t); t += 500 }
        d.step(car(0.0, fuel = 50.0), t)             // stopped on a low swing
        t += 2_841_000
        val f = ArrayList<Detector.Found>()
        // started on a high one: 55, 54, 55, then around 51
        for (x in listOf(55.0, 54.0, 55.0, 53.0) + List(120) { swing[it % swing.size] }) { f += d.step(car(800.0, fuel = x), t); t += 500 }
        assertTrue(f.isEmpty())
    }

    @Test fun aBrokenSaveIsAFreshStart() {
        assertEquals(null, Detector.load("nope").before)
        assertEquals(null, Detector.load(null).before)
    }
}
