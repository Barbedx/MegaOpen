package ua.megaopen.companion.ddt

import org.junit.Assert.assertEquals
import org.junit.Test

/** The car's DDT files (DdtIdent.CAR) against the checked-in subset. */
class DdtIdentTest {
    private val heads by lazy { DdtAsset.store.heads() }

    @Test fun everyCarSlotHasItsFile() {
        for (s in DdtIdent.CAR) {
            val h = heads.firstOrNull { it.file == s.file }
            assertEquals(s.file, s.tx, h?.tx)
            assertEquals(s.file, s.rx, h?.rx)
        }
    }
}
