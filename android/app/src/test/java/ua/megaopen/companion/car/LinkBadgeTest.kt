package ua.megaopen.companion.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import ua.megaopen.companion.board.Board

class LinkBadgeTest {
    private val now = 1_000_000L
    private fun link(ageMs: Long, via: Board.Via? = Board.Via.Usb) = CarFeed.Link(via, now - ageMs)

    @Test fun freshIsGreenThenYellowThenRed() {
        assertEquals(LinkHealth.Fresh, LinkBadge.health(link(500), now))
        assertEquals(LinkHealth.Fresh, LinkBadge.health(link(3_000), now))
        assertEquals(LinkHealth.Stale, LinkBadge.health(link(3_001), now))
        assertEquals(LinkHealth.Stale, LinkBadge.health(link(60_000), now))
        assertEquals(LinkHealth.Gone, LinkBadge.health(link(60_001), now))
    }

    @Test fun noBoardIsRedAndAWayWithoutAnAnswerIsYellow() {
        assertEquals(LinkHealth.Gone, LinkBadge.health(CarFeed.Link(), now))
        assertEquals(LinkHealth.Stale, LinkBadge.health(CarFeed.Link(Board.Via.Ble, 0), now))
        assertNull(LinkBadge.age(CarFeed.Link(Board.Via.Ble, 0), now))
        assertNull(LinkBadge.age(CarFeed.Link(), now))
    }

    @Test fun ageUnits() {
        assertEquals(LinkAge(0, LinkAge.Unit.Sec), LinkBadge.age(link(400), now))
        assertEquals(LinkAge(2, LinkAge.Unit.Sec), LinkBadge.age(link(2_300), now))
        assertEquals(LinkAge(59, LinkAge.Unit.Sec), LinkBadge.age(link(59_999), now))
        assertEquals(LinkAge(5, LinkAge.Unit.Min), LinkBadge.age(link(5 * 60_000L + 10_000), now))
        assertEquals(LinkAge(3, LinkAge.Unit.Hour), LinkBadge.age(link(3 * 3_600_000L), now))
    }

    @Test fun clockGoingBackIsZero() {
        assertEquals(LinkAge(0, LinkAge.Unit.Sec), LinkBadge.age(CarFeed.Link(Board.Via.Usb, now + 5_000), now))
    }
}
