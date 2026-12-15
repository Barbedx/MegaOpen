package ua.megaopen.companion.cloud

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The app's «Хмара»: the board's folder, the gates, a file written with the app's token. */
class CloudTest {
    @Test fun theBoardsFolderComesFromItsName() {
        assertEquals("mo-8428", Cloud.deviceOf("MegaOpen-8428"))
        assertEquals("mo-AB0F", Cloud.deviceOf("MegaOpen-ab0f"))
        assertEquals("", Cloud.deviceOf("MegaOpen"))
        assertEquals("", Cloud.deviceOf(""))
        assertTrue(Cloud.validRepo("Barbedx/megaopen-logs"))
        assertFalse(Cloud.validRepo("megaopen-logs"))
        assertFalse(Cloud.validRepo("a/b/c"))
    }

    @Test fun nothingGoesWithoutAFolderATokenOrTheSwitch() = runTest {
        val store = MapStore()
        val gh = FakeGitHub()
        val c = Cloud(store, gh)
        assertEquals(Cloud.Why.NoDevice, c.gate(Cloud.Cat.Logs))
        c.meet("MegaOpen-8428")
        assertEquals("mo-8428", c.config.device)
        assertEquals(Cloud.Why.NoToken, c.gate(Cloud.Cat.Logs))
        c.setToken(" ghp_x ")
        assertEquals("ghp_x", store.tok)
        assertNull(c.gate(Cloud.Cat.Logs))
        assertEquals(Cloud.Why.Off, c.gate(Cloud.Cat.Can))          // off by default
        val o = c.put(Cloud.Cat.Can, "boot-00001/can-000000.bin", ByteArray(3))
        assertEquals(GitHub.Outcome.Wait(Cloud.Why.Off, 0, ""), o)
        assertTrue(gh.calls.isEmpty())
        assertEquals(Cloud.Why.Off, c.state.value.cat(Cloud.Cat.Can).why)
    }

    @Test fun aFileGoesIntoTheBoardsFolder() = runTest {
        val gh = FakeGitHub()
        val c = Cloud(MapStore(tok = "t", dev = "mo-8428"), gh)
        assertEquals(GitHub.Outcome.Done("sha1"), c.put(Cloud.Cat.Logs, "boot-00002/log-000001.txt", "hi".toByteArray()))
        assertEquals("hi", String(gh.files["mo-8428/boot-00002/log-000001.txt"]!!.bytes))
        val s = c.state.value.cat(Cloud.Cat.Logs)
        assertEquals(1, s.sent)
        assertEquals(2L, s.bytes)
        assertNull(s.why)
        // another board's file goes to its own folder
        c.put(Cloud.Cat.Logs, "x.txt", "b".toByteArray(), device = "mo-0001")
        assertTrue("mo-0001/x.txt" in gh.files)
        // refused: said, kept in the state
        gh.status = 401
        assertEquals(Cloud.Why.Refused, (c.put(Cloud.Cat.Logs, "y", ByteArray(1)) as GitHub.Outcome.Wait).why)
        assertEquals(Cloud.Why.Refused, c.state.value.cat(Cloud.Cat.Logs).why)
        assertEquals(401, c.state.value.cat(Cloud.Cat.Logs).code)
    }
}
