package ua.megaopen.companion.cloud

import org.junit.Assert.assertEquals
import org.junit.Test
import ua.megaopen.companion.cloud.Outbox.Item

/** The Outbox's order, its room and its names. */
class OutboxTest {
    private fun i(rel: String, size: Long, t: Long) = Item(Cloud.Cat.Logs, rel, size, t)

    @Test fun theOldestGoesFirstThenByName() {
        val l = listOf(i("mo-1/b", 1, 20), i("mo-1/a", 1, 20), i("mo-1/c", 1, 10))
        assertEquals("mo-1/c", Outbox.oldest(l)!!.rel)
        assertEquals("mo-1/a", Outbox.oldest(l.drop(1).dropLast(1) + i("mo-1/b2", 1, 20))!!.rel)
        assertEquals(null, Outbox.oldest(emptyList()))
    }

    @Test fun pastTheCapTheOldestAreDropped() {
        val l = listOf(i("x/new", 50, 30), i("x/old", 40, 10), i("x/mid", 30, 20))
        assertEquals(emptyList<Item>(), Outbox.over(l, 120))
        assertEquals(listOf("x/old"), Outbox.over(l, 100).map { it.rel })
        assertEquals(listOf("x/old", "x/mid"), Outbox.over(l, 50).map { it.rel })
    }

    @Test fun aPathStaysInsideItsFolder() {
        assertEquals("mo-8428/boot-00001/log-000000.txt", Outbox.safe("mo-8428/boot-00001/log-000000.txt"))
        assertEquals("mo/x/y", Outbox.safe("/mo/../x/./y"))
        assertEquals("a_b/_", Outbox.safe("a b/ü"))
        assertEquals("_", Outbox.safe(""))
        assertEquals("mo-1", Item(Cloud.Cat.Gfx, "mo-1/gfx/a.jpg", 1, 1).device)
    }
}
