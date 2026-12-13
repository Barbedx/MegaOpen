package ua.megaopen.companion.car.stage

import org.junit.Assert.assertEquals
import org.junit.Test
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Plate
import ua.megaopen.carview.Quality
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.car.stage.LookApplier.Part

class LookApplierTest {
    private val base = CarLook()

    @Test fun nothingAppliedYetTakesEveryPart() = assertEquals(Part.entries.toSet(), LookApplier.diff(null, base))

    @Test fun theSameLookChangesNothing() = assertEquals(emptySet<Part>(), LookApplier.diff(base, base.copy()))

    @Test fun eachFieldMapsToItsPart() {
        assertEquals(setOf(Part.Model), LookApplier.diff(base, base.copy(body = "cc")))
        assertEquals(setOf(Part.Quality), LookApplier.diff(base, base.copy(quality = Quality.LOW)))
        assertEquals(setOf(Part.Paint), LookApplier.diff(base, base.copy(paint = 1)))
        assertEquals(setOf(Part.Paint), LookApplier.diff(base, base.copy(finish = Finish.MATTE)))
        assertEquals(setOf(Part.Paint), LookApplier.diff(base, base.copy(rims = 2)))
        assertEquals(setOf(Part.Lamps), LookApplier.diff(base, base.copy(head = LampTint.COLD)))
        assertEquals(setOf(Part.Lamps), LookApplier.diff(base, base.copy(position = LampTint.COLD)))
        assertEquals(setOf(Part.Plate), LookApplier.diff(base, base.copy(plate = Plate("AA 1234 BB", "UA"))))
        assertEquals(setOf(Part.Road), LookApplier.diff(base, base.copy(road = "A")))
    }

    /** The behaviour settings (door window, PiP, slot, opacity, developer mode) never touch the scene. */
    @Test fun behaviourIsNotLook() {
        val b = base.copy(doorWhen = "auto", doorSize = 70, doorCarOnly = true, doorOpacity = 50, pageOpacity = 40,
            autoPip = false, slotCar = false, dev = true, showFps = false, demo = true)
        assertEquals(emptySet<Part>(), LookApplier.diff(base, b))
    }

    @Test fun severalChangesTogether() =
        assertEquals(setOf(Part.Model, Part.Paint, Part.Road), LookApplier.diff(base, base.copy(body = "sedan", paint = 9, road = "D")))

    @Test fun liveIsEverythingButTheModel() = assertEquals(Part.entries.toSet() - Part.Model, LookApplier.LIVE)

    @Test fun theQualityCapOnlyLowers() {
        assertEquals(Quality.MID, LookApplier.quality(base.copy(quality = Quality.HIGH), Quality.MID))
        assertEquals(Quality.LOW, LookApplier.quality(base.copy(quality = Quality.LOW), Quality.MID))
        assertEquals(Quality.HIGH, LookApplier.quality(base.copy(quality = Quality.HIGH)))
    }
}
