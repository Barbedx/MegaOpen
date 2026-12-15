package ua.megaopen.companion.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The car file as the poller reads it. The fixture is RenScan's own output (`pollData` over the
 * Mégane II base: the engine 10088, the ABS, the UCH, one K-line block), not a hand-made one.
 */
class CarFileTest {
    @get:Rule val tmp = TemporaryFolder()
    private val text = File("src/test/resources/car-x84.json").readText()

    @Test fun theCarsCanBlocksByRequestId() {
        val car = CarFile.parse(text)!!
        assertEquals(setOf(0x7E0, 0x740, 0x745), car.keys)   // the K-line block has no id: not the poller's
        val engine = car[0x7E0]!!
        assertEquals("10088", engine.name)
        assertEquals("STD_A", engine.std)
        assertEquals("СИСТЕМА ВПРЫСКА", engine.title)
        assertEquals("17FF00", engine.dtcReq)
        assertEquals("RU", engine.lang)
        assertEquals(57, engine.names.size)
        assertEquals("DF004 ЦЕПЬ ДАТЧИКА ДАВЛЕНИЯ ТУРБОНАДДУВА", engine.names["0235"])
        assertEquals("", car[0x745]!!.dtcReq)                // the UCH: no list of codes
        assertTrue(car[0x745]!!.names.isEmpty())
    }

    @Test fun noCarIsNull_aCarBeforeItsPollDataHasBlocksWithNothingToAsk() {
        assertNull(CarFile.parse(null))
        assertNull(CarFile.parse(""))
        assertNull(CarFile.parse("[]"))
        assertNull(CarFile.parse("{not json"))
        val bare = CarFile.parse("""[{"id":"a","ecus":[{"name":"10088","doc":"INJ","bus":"can","tx":"7E0","rx":"7E8","stdType":"STD_A"}]}]""")
        assertEquals("", bare!![0x7E0]!!.dtcReq)
        assertEquals("INJ", bare[0x7E0]!!.title)   // no name yet: the block's own
    }

    @Test fun theNewestCarIsTheCar() {
        val two = """[{"id":"new","ecus":[{"name":"1","bus":"can","tx":"740","stdType":"STD_A","poll":{"dtcReq":"17ff00","lang":"GB","names":{"5001":"x"}}}]},
                      {"id":"old","ecus":[{"name":"2","bus":"can","tx":"7E0","stdType":"STD_A"}]}]"""
        val car = CarFile.parse(two)!!
        assertEquals(setOf(0x740), car.keys)
        assertEquals("17FF00", car[0x740]!!.dtcReq)
    }

    @Test fun theFileIsReadAgainWhenItChanges() {
        val f = File(tmp.root, "car.json")
        val blocks = CarBlocks(f)
        assertNull(blocks.get())
        f.writeText(text)
        assertNotNull(blocks.get()!![0x7E0])
        f.writeText("[]")
        assertNull(blocks.get())
    }
}
