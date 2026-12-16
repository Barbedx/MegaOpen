package ua.megaopen.companion.ui.overview

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.car.stage.Level
import ua.megaopen.companion.car.stage.Reading
import ua.megaopen.companion.car.stage.ReadingChip
import ua.megaopen.companion.car.stage.Tell
import ua.megaopen.companion.car.stage.rpmText
import ua.megaopen.companion.car.stage.statics
import ua.megaopen.companion.car.stage.telltales
import ua.megaopen.carview.CarState
import ua.megaopen.carview.Door
import ua.megaopen.carview.Lamps
import org.junit.Assert.assertTrue
import ua.megaopen.companion.itpms.ItpmsAuto
import ua.megaopen.companion.ui.overview.blocks.learning
import ua.megaopen.companion.ui.overview.blocks.miniText
import java.io.File
import java.util.Locale

/** The compact dashboard's logic (#421): the zones the scene fits the car between, the reading chips, the tyres' texts, the units. */
class CompactTest {
    private val was = Locale.getDefault()
    @Before fun ua() = Locale.setDefault(Locale.forLanguageTag("uk-UA"))
    @After fun back() = Locale.setDefault(was)

    @Test fun noFitIsSaidBeforeAllZonesAreMeasured() {
        // at start (and after a resize, until laid out again) the car keeps its place: no (0, 0) then a jump
        assertNull(CompactZones.clear(Float.NaN, Float.NaN, Float.NaN))
        assertNull(CompactZones.clear(0.3f, Float.NaN, 0.8f))
        assertNull(CompactZones.clear(0.3f, 0.7f, Float.NaN))
    }

    @Test fun theTopLeftZoneTheBottomLineAndTheRightColumn() {
        fun near(want: Triple<Float, Float, Float>, got: Triple<Float, Float, Float>?) {
            assertEquals(want.first, got!!.first, 1e-5f); assertEquals(want.second, got.second, 1e-5f); assertEquals(want.third, got.third, 1e-5f)
        }
        near(Triple(0.3f, 0.07f, 0.28f), CompactZones.clear(0.3f, 0.72f, 0.93f))   // speed+boost to 30 %, column from 72 % of the width, the line from 93 %
        near(Triple(0.3f, 0f, 0.28f), CompactZones.clear(0.3f, 0.72f, 1f))         // no action line
        near(Triple(1f, 0f, 1f), CompactZones.clear(1.2f, -0.1f, 1.1f))            // kept inside the block
    }

    @Test fun theZonesOnlyGrowWithinOneWindowSize() {
        // the right column's left edge: a wider chip moves it left, a narrower one does not move it back
        assertEquals(0.72f, CompactZones.keep(Float.NaN, 0.72f, larger = false), 0f)
        assertEquals(0.70f, CompactZones.keep(0.72f, 0.70f, larger = false), 0f)
        assertEquals(0.70f, CompactZones.keep(0.70f, 0.72f, larger = false), 0f)
        // the top left zone's bottom: only down
        assertEquals(0.30f, CompactZones.keep(0.25f, 0.30f, larger = true), 0f)
        assertEquals(0.30f, CompactZones.keep(0.30f, 0.25f, larger = true), 0f)
    }

    @Test fun aSubPixelChangeIsNoNewFit() {
        // whole per cents, rounded towards more room
        assertEquals(CompactZones.clear(0.3012f, 0.7201f, 0.9301f), CompactZones.clear(0.302f, 0.7203f, 0.9302f))
        assertEquals(0.31f, CompactZones.clear(0.3012f, 0.72f, 1f)!!.first, 1e-6f)
    }

    @Test fun theRightColumnIsAlwaysTheSameFourInTheSameOrder() {
        // nothing comes or goes: a signal the frame lacks is «—» in its place
        assertEquals(listOf(
            ReadingChip(Reading.Coolant, "—", Level.Muted), ReadingChip(Reading.Battery, "—", Level.Muted),
            ReadingChip(Reading.Cabin, "—", Level.Muted), ReadingChip(Reading.Outside, "—", Level.Muted),
        ), statics(emptyMap()))
        assertEquals(listOf(
            ReadingChip(Reading.Coolant, "89", Level.Normal), ReadingChip(Reading.Battery, "14,1", Level.Normal),
            ReadingChip(Reading.Cabin, "22", Level.Normal), ReadingChip(Reading.Outside, "-4", Level.Normal),
        ), statics(mapOf(Sig.ENG_TEMP to 89.4, Sig.BATT_V to 14.08, Sig.CABIN_TEMP to 21.6, Sig.OUT_TEMP to -4.0)))
    }

    @Test fun readingLevels() {
        fun coolant(c: Double) = statics(mapOf(Sig.ENG_TEMP to c))[0].level
        assertEquals(Level.Muted, coolant(40.0))   // cold
        assertEquals(Level.Normal, coolant(60.0))
        assertEquals(Level.Bad, coolant(105.0))     // hot
        assertEquals(Level.Warn, statics(mapOf(Sig.BATT_V to 11.9))[1].level)   // low
    }

    @Test fun theEngineSpeedLine() {
        assertEquals("2500", rpmText(mapOf(Sig.RPM to 2499.6)))
        assertEquals("—", rpmText(emptyMap()))
        assertEquals("—", rpmText(null))
    }

    @Test fun theLampRowIsSevenTelltalesAlwaysLitOrDim() {
        val none = telltales(null, emptyMap())
        assertEquals(listOf(Tell.Lights, Tell.FogFront, Tell.FogRear, Tell.Handbrake, Tell.Reverse, Tell.Door, Tell.Heater), none.map { it.kind })
        assertTrue(none.none { it.lit })
        val s = CarState(lamps = Lamps(dipped = true, fogRear = true), doors = setOf(Door.BOOT))
        val on = telltales(s, mapOf(Sig.HANDBRAKE to 1.0, Sig.HEATER_W to 600.0))
        assertEquals(none.map { it.kind }, on.map { it.kind })                    // the same slots
        assertEquals(setOf(Tell.Lights, Tell.FogRear, Tell.Handbrake, Tell.Door, Tell.Heater), on.filter { it.lit }.map { it.kind }.toSet())
        assertEquals("600", on.single { it.kind == Tell.Heater }.value)
        // the heater at 0 W: its slot dim, no number (owner: "ТЕН тільки як включений")
        val cold = telltales(s, mapOf(Sig.HEATER_W to 0.0)).single { it.kind == Tell.Heater }
        assertEquals(false, cold.lit); assertNull(cold.value)
    }

    @Test fun theTyresByTheWheelsAndTheLearning() {
        assertEquals("+0,4%", miniText(0.4))
        assertEquals("-12,3%", miniText(-12.3))
        assertEquals("—", miniText(null))
        val learning = ItpmsAuto.View(List(4) { ItpmsAuto.State.OK }, List(4) { null }, 0.37, 12.0)
        assertEquals(37, learning(learning))                                      // «вчу 37 %» under the car
        assertNull(learning(learning.copy(learned = 1.0)))                        // learned: no note
        assertNull(learning(null))
    }

    @Test fun theChipsUnitsAreUkrainianInUkrainian() {
        fun units(path: String) = File(path).readText().let { x ->
            listOf("unit_rpm", "unit_volt", "unit_bar", "car_kmh").associateWith { n ->
                Regex("<string name=\"$n\">([^<]*)</string>").find(x)?.groupValues?.get(1)
            }
        }
        assertEquals(mapOf("unit_rpm" to "об/хв", "unit_volt" to "В", "unit_bar" to "бар", "car_kmh" to "км/год"),
            units("src/main/res/values-uk/strings.xml"))
        assertEquals(mapOf("unit_rpm" to "rpm", "unit_volt" to "V", "unit_bar" to "bar"),
            units("src/main/res/values/strings.xml").filterKeys { it != "car_kmh" })
    }

    @Test fun theRightColumnIsAsWideAsItsWidestPanelNeeds() {
        assertEquals(140f, CompactZones.rightWidth(140f, listOf(120f, 132f)), 0f)    // font 1.25: the least width
        assertEquals(171f, CompactZones.rightWidth(140f, listOf(171f, 150f)), 0f)    // font 1.5: the 2×2 panel's need
        assertEquals(140f, CompactZones.rightWidth(140f, emptyList()), 0f)
    }

    @Test fun theCarIsFittedLeftOfTheRightColumn() {
        // a 441 dp window, the column 140 dp at a 12 dp margin: its left edge at 289 dp
        val (_, _, right) = CompactZones.clear(0.3f, 289f / 441f, 0.85f)!!
        assertTrue("the right reserve covers the column", right >= (140f + 12f) / 441f)
        // with that reserve ClearTop keeps the car left of it: ClearTopTest.theCarStaysLeftOfA140dpColumn
    }
}
