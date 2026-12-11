package ua.megaopen.companion.car

import androidx.datastore.preferences.core.mutablePreferencesOf
import org.junit.Assert.assertEquals
import org.junit.Test
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Quality

class CarLookTest {
    /** The old SharedPreferences "car_view", as CarPrefs wrote it, comes back whole from the DataStore. */
    @Test fun theOldFileMigrates() {
        val old = mapOf<String, Any?>(
            "paint" to 123, "finish" to "PEARL", "rims" to 456, "head" to "COLD", "position" to "WARM",
            "quality" to "HIGH", "fps" to false, "autoPip" to false, "demo" to true, "engine" to "filament",
            "body" to "cc", "doorWindow" to false, "doorSize" to 70, "doorOpacity" to 60, "doorCarOnly" to true,
        )
        val p = mutablePreferencesOf()
        CarLook.fromOld(old, p)
        assertEquals(
            CarLook(paint = 123, finish = Finish.PEARL, rims = 456, head = LampTint.COLD, position = LampTint.WARM,
                quality = Quality.HIGH, showFps = false, autoPip = false, demo = true, engine = "filament",
                body = "cc", doorWindow = false, doorSize = 70, doorOpacity = 60, doorCarOnly = true),
            CarLook.read(p),
        )
    }

    @Test fun writeReadRoundTrip() {
        val l = CarLook(paint = 7, finish = Finish.MATTE, quality = Quality.LOW, engine = "filament", body = "sedan", doorSize = 85, doorCarOnly = true, pageOpacity = 55)
        val p = mutablePreferencesOf()
        CarLook.write(l, p)
        assertEquals(l, CarLook.read(p))
    }

    @Test fun thePlateIsKeptOnceSet() {
        val p = mutablePreferencesOf()
        CarLook.write(CarLook(), p)
        assertEquals(null, CarLook.read(p).plate)                       // unset: the build's owner.json decides
        CarLook.write(CarLook(plate = ua.megaopen.carview.Plate("AA 1234 BB", "UA")), p)
        assertEquals(ua.megaopen.carview.Plate("AA 1234 BB", "UA"), CarLook.read(p).plate)
    }

    @Test fun nothingStoredIsTheDefaults() {
        assertEquals(CarLook(), CarLook.read(mutablePreferencesOf()))
    }
}
