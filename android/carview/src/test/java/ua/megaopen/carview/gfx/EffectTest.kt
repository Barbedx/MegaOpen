package ua.megaopen.carview.gfx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The twelve effects (#650): each switches its own keys and nothing else, and none is claimed before it is drawn. */
class EffectTest {
    private val presets = Presets.parse(File("src/main/assets/carview/gfx.json").readText())
    private val bases = Preset.entries.filter { it != Preset.AUTO }.map { presets[it] }

    @Test fun twelveAndTheLamps() = assertEquals(12, (Effect.entries - Effect.LAMPS).size)

    @Test fun eachSwitchesOnlyItsOwnKeys() {
        for (e in Effect.entries) for (p in bases) {
            val off = e.without(p).toJson()
            val on = e.with(p).toJson()
            val changed = off.keySet().filter { off.get(it) != on.get(it) }.toSet()
            assertEquals("${e.id}: the pair", e.keys, changed)
            val base = p.toJson()
            for (o in listOf(off, on)) for (k in base.keySet() - e.keys) assertEquals("${e.id}: $k", base.get(k), o.get(k))
            assertEquals("${e.id}: in range", e.with(p), e.with(p).clamped())
        }
    }

    @Test fun anEffectNotDrawnYetIsOffInEveryPreset() {
        for (e in Effect.entries) if (!e.ready) for (p in bases) assertEquals("${e.id}: claimed", p, e.without(p))
    }

    @Test fun everyReadyEffectIsInSomePreset() {
        for (e in Effect.READY) assertTrue("${e.id}: in no preset", bases.any { e.without(it) != it })
    }
}
