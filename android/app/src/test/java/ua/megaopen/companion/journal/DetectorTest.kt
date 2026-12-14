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

    @Test fun aBrokenSaveIsAFreshStart() {
        assertEquals(null, Detector.load("nope").before)
        assertEquals(null, Detector.load(null).before)
    }
}
