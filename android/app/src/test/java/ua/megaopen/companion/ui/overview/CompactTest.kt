package ua.megaopen.companion.ui.overview

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.car.stage.Ac
import ua.megaopen.companion.car.stage.AcLamp
import ua.megaopen.companion.car.stage.Level
import ua.megaopen.companion.car.stage.Reading
import ua.megaopen.companion.car.stage.ReadingChip
import ua.megaopen.companion.car.stage.Tell
import ua.megaopen.companion.car.stage.ac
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

/** The compact dashboard's logic: the zones the scene fits the car between, the reading chips, the tyres' texts, the units. */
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

    @Test fun theRightColumnIsAlwaysTheSameFiveInTheSameOrder() {
        // nothing comes or goes: a signal the frame lacks is «—» in its place
        assertEquals(listOf(
            ReadingChip(Reading.Coolant, "—", Level.Muted), ReadingChip(Reading.Battery, "—", Level.Muted),
            ReadingChip(Reading.Cabin, "—", Level.Muted), ReadingChip(Reading.Outside, "—", Level.Muted),
            ReadingChip(Reading.Sun, "—", Level.Muted),
        ), statics(emptyMap()))
        assertEquals(listOf(
            ReadingChip(Reading.Coolant, "89", Level.Normal), ReadingChip(Reading.Battery, "14,1", Level.Normal),
            ReadingChip(Reading.Cabin, "22", Level.Normal), ReadingChip(Reading.Outside, "-4", Level.Normal),
            ReadingChip(Reading.Sun, "300", Level.Normal),
        ), statics(mapOf(Sig.ENG_TEMP to 89.4, Sig.BATT_V to 14.08, Sig.CABIN_TEMP to 21.6, Sig.OUT_TEMP to -4.0, Sig.CLIM_SUN to 300.0)))
        assertEquals("0", statics(mapOf(Sig.CLIM_SUN to 0.0)).last().number)      // the dark is a value, not «—»
    }

    @Test fun theAcAskedForRunningAndItsPressure() {
        fun of(req: Double?, sel: Double?, comp: Double?, bar: Double?, evap: Double? = null) = ac(listOfNotNull(req?.let { Sig.AC_REQUEST to it },
            sel?.let { Sig.CLIM_AC_SEL to it }, comp?.let { Sig.AC_COMP to it }, bar?.let { Sig.AC_PRESS to it }, evap?.let { Sig.CLIM_EVAP to it }).toMap())
        assertEquals(Ac(AcLamp.Off, AcLamp.Off, "—", "3,4"), of(0.0, 0.0, 0.0, 3.4))          // not asked for
        val waits = of(1.0, 1.0, 0.0, 3.4)
        assertEquals(Ac(AcLamp.On, AcLamp.Off, "—", "3,4"), waits)                            // asked for, the compressor stands
        assertTrue(waits.waits)
        val runs = of(1.0, 1.0, 1.0, 12.42)
        assertEquals(Ac(AcLamp.On, AcLamp.On, "—", "12,4"), runs)
        assertEquals(false, runs.waits)
        assertEquals(Ac(AcLamp.None, AcLamp.None, "—", "—"), of(null, null, null, null))      // no data is not «off»
        val half = of(1.0, 1.0, null, null)                                              // the compressor not known: no «stands»
        assertEquals(Ac(AcLamp.On, AcLamp.None, "—", "—"), half)
        assertEquals(false, half.waits)
        assertTrue(of(0.0, 1.0, 0.0, null).waits)                                        // the panel asks, the UCH does not pass it on
        assertEquals("0,0", of(null, null, null, 0.0).bar)                               // an empty system is a value
        assertEquals(Ac(AcLamp.On, AcLamp.On, "3", "5,0"), of(1.0, 1.0, 1.0, 5.0, 3.0))  // the evaporator beside the pressure
        assertEquals("0", of(null, null, null, null, 0.0).evap)                          // zero is a value
        assertEquals("-2", of(null, null, null, null, -2.0).evap)
        // the climate panel's lamp is not the compressor
        assertEquals(AcLamp.None, ac(mapOf("ac_compressor" to 1.0)).compressor)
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

    @Test fun aWideWindowKeepsTheDesign() {
        // 441 dp at font 1.25: the right column at its least 140 dp, the left with its words
        val f = CompactFit.decide(avail = 441f, rightNeed = 128f, leftFull = 150f, leftShort = 70f, bottomNeed = 270f, floor = 140f, edge = 12f)
        assertEquals(CompactFit.Fit(false, 1f, 140f, 441f - 36f - 140f), f)
    }

    @Test fun theRightColumnGivesUpItsFloorBeforeTheLeftLosesItsWords() {
        // 320 dp: 140 + 150 does not fit in 284; the right takes what the left leaves, down to its need
        val f = CompactFit.decide(avail = 320f, rightNeed = 128f, leftFull = 150f, leftShort = 70f, bottomNeed = 270f, floor = 140f, edge = 12f)
        assertEquals(false, f.short); assertEquals(1f, f.scale, 0f); assertEquals(134f, f.rightW, 0f); assertEquals(150f, f.leftW, 0f)
    }

    @Test fun thenTheWordsGoThenEverythingIsSmaller() {
        // 300 dp at font 1.5: the right needs 176, the left 170 with its words, 80 without: the words go
        val short = CompactFit.decide(avail = 300f, rightNeed = 176f, leftFull = 170f, leftShort = 80f, bottomNeed = 250f, floor = 140f, edge = 12f)
        assertEquals(true, short.short); assertEquals(1f, short.scale, 0f); assertEquals(176f, short.rightW, 0f); assertEquals(88f, short.leftW, 0f)
        // a lamp row wider than the window: all smaller as well
        assertTrue(CompactFit.decide(avail = 300f, rightNeed = 176f, leftFull = 170f, leftShort = 80f, bottomNeed = 280f, floor = 140f, edge = 12f).scale < 1f)
        // 240 dp: not even without words: all smaller, so that the short left and the right fit at their needs
        val small = CompactFit.decide(avail = 240f, rightNeed = 176f, leftFull = 170f, leftShort = 80f, bottomNeed = 280f, floor = 140f, edge = 12f)
        assertEquals(true, small.short)
        assertTrue(small.scale < 1f)
        assertTrue("nothing cut: both at their needs in the scaled zones", small.leftW >= 80f - 1e-3f && small.rightW == 176f)
        assertTrue("the lamp row fits too", (280f + 24f) * small.scale <= 240f + 1e-3f)
    }

    @Test fun theCarIsFittedLeftOfTheRightColumn() {
        // a 441 dp window, the column 140 dp at a 12 dp margin: its left edge at 289 dp
        val (_, _, right) = CompactZones.clear(0.3f, 289f / 441f, 0.85f)!!
        assertTrue("the right reserve covers the column", right >= (140f + 12f) / 441f)
        // with that reserve ClearTop keeps the car left of it: ClearTopTest.theCarStaysLeftOfA140dpColumn
    }

    @Test fun theWidthProbeDrawsTheWidestEachSlotShows() {
        // the fit is measured once per window size: the probe's samples must be at least as wide as any live value
        assertTrue(CompactProbe.SPEED.length >= "300".length)          // km/h, three digits at most
        assertTrue(CompactProbe.RPM.length >= "8000".length)           // the X84's engine, four digits
        assertTrue(CompactProbe.SPEED.all { it == '8' } && CompactProbe.RPM.all { it == '8' })   // tabular: any digit as wide
        // the badge's longest text is «немає плати» (no board), never an age («59 с»)
        assertEquals(false, CompactProbe.LINK.up)
        assertNull(ua.megaopen.companion.car.LinkBadge.age(CompactProbe.LINK, 1_000_000L))
        // the update mark comes late: the probe has it shown (Ready and Running are one button each)
        assertEquals(UpdateMark.Ready, CompactProbe.UPDATE)
    }

    @Test fun whenScaledTheZonesStillFitTheWindowAndTheSharesAreTheWindowsOwn() {
        // 240 dp at font 1.5: everything drawn smaller (scale < 1); positions are measured in the window's own
        // pixels (onGloballyPositioned), so a share is a pixel over the window's pixels whatever the scale
        val avail = 240f; val edge = 12f
        val f = CompactFit.decide(avail = avail, rightNeed = 176f, leftFull = 170f, leftShort = 80f, bottomNeed = 280f, floor = 140f, edge = edge)
        assertTrue(f.scale < 1f)
        // the zones in window dp: the scaled widths and margins add up to the window, never past it
        val used = (edge + f.leftW + edge + f.rightW + edge) * f.scale
        assertEquals(avail, used, 1e-3f)
        // the right column's left edge in window dp, and the share CompactZones gives for it
        val rightLeftShare = (avail - (f.rightW + edge) * f.scale) / avail
        val (_, _, right) = CompactZones.clear(0.3f, rightLeftShare, 0.9f)!!
        assertTrue("the car's right reserve covers the scaled column", right >= (f.rightW + edge) * f.scale / avail - 1e-6f)
        assertTrue("and is not the unscaled one (which would push the car too far)", right < (f.rightW + edge) / avail)
    }

    @Test fun theExtraPagesAreAlwaysTheirSixSlots() {
        for (page in 1..3) {
            val none = ExtraPages.slots(page, emptyMap())
            assertEquals(6, none.size)
            assertTrue(none.all { it.number == "—" })   // nothing hidden: «—» in each place
            assertEquals(none.map { it.label }, ExtraPages.slots(page, mapOf(Sig.BOOST to 0.5, Sig.ACCEL_LAT to 0.1)).map { it.label })
        }
        val engine = ExtraPages.slots(1, mapOf(Sig.INTAKE_TEMP to 31.6, Sig.OIL_LEVEL to 7.0, Sig.THROTTLE to 12.4,
            Sig.FUEL_RATE to 1.24, Sig.BATT_V to 14.08, Sig.BOOST to 0.571))
        assertEquals(listOf("32", "7", "12", "1,2", "14,1", "+0,57"), engine.map { it.number })
        val trip = ExtraPages.slots(2, mapOf(Sig.CONS_INST to 7.84, Sig.CONS_AVG to 8.1, Sig.AVG_SPEED to 41.6,
            Sig.TRIP_MIN to 23.0, Sig.ACCEL_LAT to -0.123, Sig.YAW_RATE to 4.56))
        assertEquals(listOf("7,8", "8,1", "42", "23", "-0,12", "+4,6"), trip.map { it.number })
        val climate = ExtraPages.slots(3, mapOf(Sig.CABIN_TEMP to 21.5, Sig.CLIM_SET to 20.0, Sig.OUT_TEMP to -4.0,
            Sig.CLIM_SUN to 300.0, Sig.ENG_TEMP to 89.4, Sig.HEATER_W to 600.0))
        assertEquals(listOf("21,5", "20,0", "-4", "300", "89", "600"), climate.map { it.number })
        assertEquals(emptyList<ExtraPages.Slot>(), ExtraPages.slots(0, emptyMap()))   // page 0 is the steady column
    }

    /** 0x715 by DDT: 0 the warning, 1..8 elements, 15 no data. */
    @Test fun theOilIsOfEightZeroAWarningFifteenNoData() {
        fun oil(v: Double) = ExtraPages.slots(1, mapOf(Sig.OIL_LEVEL to v))[1]
        assertEquals("! 0" to true, oil(0.0).let { it.number to it.warn })
        assertEquals("1" to false, oil(1.0).let { it.number to it.warn })
        assertEquals("8" to false, oil(8.0).let { it.number to it.warn })
        assertEquals("—" to false, oil(15.0).let { it.number to it.warn })
        for (d in listOf("values", "values-uk"))
            assertTrue(d, "<string name=\"unit_oil\">/8</string>" in java.io.File("src/main/res/$d/strings_overview.xml").readText())
    }

    @Test fun pagesTurnRound() {
        assertEquals(1, ExtraPages.turn(0, 1)); assertEquals(2, ExtraPages.turn(1, 1)); assertEquals(3, ExtraPages.turn(2, 1)); assertEquals(0, ExtraPages.turn(3, 1))
        assertEquals(3, ExtraPages.turn(0, -1))
    }

    @Test fun theExtraPagesProbeSampleIsAtLeastAsLongAsAnyValue() {
        // each slot at the top of the board's range for it (Signals.cpp), both signs where it has them
        val tops = mapOf(Sig.INTAKE_TEMP to -40.0, Sig.OIL_LEVEL to 0.0, Sig.THROTTLE to 100.0, Sig.FUEL_RATE to 999.9,
            Sig.BATT_V to 15.9, Sig.BOOST to -0.99, Sig.CONS_INST to 999.9, Sig.CONS_AVG to 999.9, Sig.AVG_SPEED to 655.35,
            Sig.TRIP_MIN to 65535.0, Sig.ACCEL_LAT to -1.99, Sig.YAW_RATE to -99.9,
            Sig.CABIN_TEMP to -40.0, Sig.CLIM_SET to 30.5, Sig.OUT_TEMP to -40.0, Sig.CLIM_SUN to 765.0, Sig.ENG_TEMP to -40.0,
            Sig.HEATER_W to 3000.0)
        for (lang in listOf("uk-UA", "en-US")) {
            Locale.setDefault(Locale.forLanguageTag(lang))
            for (page in 1..3) for (slot in ExtraPages.slots(page, tops))
                assertTrue("$lang page $page: «${slot.number}» longer than the sample", slot.number.length <= ExtraPages.SAMPLE.length)
        }
    }
}
