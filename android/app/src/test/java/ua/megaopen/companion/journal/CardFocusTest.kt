package ua.megaopen.companion.journal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CardFocusTest {
    @Test fun eachTapIsForOneScroll() {
        val f = CardFocus()
        assertNull(f.id.value)
        f.ask("a")
        assertEquals("a", f.id.value)
        f.done("a")
        assertNull(f.id.value)        // the journal opened again by hand: no scroll
        f.ask("a")
        assertEquals("a", f.id.value) // the same card tapped again: a scroll again
    }

    @Test fun aNewerTapIsNotLostToTheOlderScroll() {
        val f = CardFocus()
        f.ask("a")
        f.ask("b")
        f.done("a")
        assertEquals("b", f.id.value)
    }
}
