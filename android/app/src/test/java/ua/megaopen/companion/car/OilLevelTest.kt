package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OilLevelTest {
    @Test fun theLevelByDdtsList() {
        for (n in 0..8) assertEquals(n, OilLevel.of(n.toDouble()))
        for (n in 9..15) assertNull("$n", OilLevel.of(n.toDouble()))
        assertNull(OilLevel.of(null))
    }
}
