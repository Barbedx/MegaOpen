package ua.megaopen.companion.cloud

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app's parser on the contract's own examples (test/fixtures/cloud, read in place: the
 * board's test_cloud reads the same files).
 */
class CloudStateTest {
    private fun fx(name: String) = CloudFixtures.text(name)
    private val states = listOf("ok", "no_token", "refused", "conflict", "offline")

    @Test fun everyExampleParsesToFiveCatsInOrder() {
        for (n in states) {
            val v = CloudView.parse(fx(n))
            assertEquals(n, listOf("settings", "car", "app", "logs", "can"), v.cats.map { it.id })
            assertEquals(n, if (n == "conflict") "ok" else n, v.conn.state)   // a conflict is a file's, the way is fine
            assertEquals(n, "mo-4580", v.conn.device)
            for (c in v.cats) assertEquals("$n ${c.id}", c.id in listOf("settings", "car", "app"), c.isFile)
            // only the car has autoPull
            assertEquals(n, listOf("car"), v.cats.filter { it.autoPull != null }.map { it.id })
        }
    }

    @Test fun okReadsEveryField() {
        val v = CloudView.parse(fx("ok"))
        assertEquals(CloudConn("ok", "app", "owner/megaopen-logs", "mo-4580", "Mégane CC", true, "", 200, false), v.conn)
        val car = v.cat("car")!!
        assertEquals("ahead", car.state)
        assertEquals(60L, car.okAgoS)
        assertEquals(listOf("check", "pull", "push"), car.acts)
        assertEquals("mo-4580/config/car.json", car.path)
        assertEquals(false, car.autoPull)
        val logs = v.cat("logs")!!
        assertEquals(5120L, logs.queuedB)
        assertEquals(12, logs.files)
        assertEquals(listOf("push"), logs.acts)
        val can = v.cat("can")!!
        assertFalse(can.on)
        assertNull(can.okAgoS)
        assertEquals(200, can.limitMB)
        assertTrue(can.acts.isEmpty())
    }

    @Test fun errorsAndBudgets() {
        val r = CloudView.parse(fx("refused"))
        assertEquals("push_token", r.conn.err)
        assertEquals(401, r.conn.lastStatus)
        assertEquals("sync_http", r.cat("settings")!!.err)
        assertEquals("stopped", r.cat("logs")!!.state)
        val c = CloudView.parse(fx("conflict"))
        assertTrue(c.conn.busy)
        assertEquals("conflict", c.cat("car")!!.state)
        assertEquals(true, c.cat("car")!!.autoPull)
        assertTrue(c.cat("settings")!!.trial)
        assertTrue(c.cat("can")!!.budget)
        assertEquals(209715200L, c.cat("can")!!.todayB)
        val o = CloudView.parse(fx("offline"))
        assertEquals("none", o.conn.via)
        assertEquals(65536L, o.cat("logs")!!.lostB)
        val t = CloudView.parse(fx("no_token"))
        assertFalse(t.conn.hasToken)
        assertTrue(t.cats.all { it.acts.isEmpty() })
    }

    @Test fun devicesListThisBoardFirst() {
        val d = CloudDevices.parse(fx("devices"))
        assertEquals("ok", d.state)
        assertEquals(5L, d.agoS)
        assertEquals(listOf("mo-4580", "mo-9A21", "mo-1B2C"), d.list.map { it.id })
        assertTrue(d.list[0].self)
        assertEquals(listOf(true, false, false), d.list.map { it.self })
        assertEquals("Clio друга", d.list[1].name)
        // 2026-12-10T18:02Z → 2026-12-13T18:02Z: three days
        val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssX", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse("2026-12-13T18:02:00Z")!!.time
        assertEquals(3 * 86_400L, d.list[1].seenAgoS(now))
        assertNull(d.list[2].seenAgoS(now))
        assertFalse(CloudDevices.parse("""{"state":"loading","err":"","agoS":null,"list":[]}""").list.isNotEmpty())
        assertTrue(CloudDevices.parse("""{"state":"loading","err":"","agoS":null,"list":[]}""").loading)
    }

    @Test fun requestBodiesAreTheExamples() {
        val want = JSONObject(fx("requests"))
        val set = want.getJSONArray("set")
        val made = listOf(
            CloudRequests.set(repo = "owner/megaopen-logs", token = "github_pat_EXAMPLE"),
            CloudRequests.set(token = ""),
            CloudRequests.set(name = "Mégane CC"),
            CloudRequests.set(cats = mapOf("car" to CatChange(on = true, autoPull = true))),
            CloudRequests.set(cats = linkedMapOf("app" to CatChange(on = true), "logs" to CatChange(on = false))),
            CloudRequests.set(cats = mapOf("can" to CatChange(on = true, limitMB = 300))),
        )
        assertEquals(set.length(), made.size)
        for (i in made.indices) assertTrue("set[$i] ${made[i]}", made[i].similar(set.getJSONObject(i)))
        val act = want.getJSONArray("act")
        val acts = listOf(CloudRequests.act(null, "sync"), CloudRequests.act("settings", "check"),
            CloudRequests.act("car", "pull"), CloudRequests.act("app", "push"), CloudRequests.act("logs", "push"))
        for (i in acts.indices) assertTrue("act[$i] ${acts[i]}", acts[i].similar(act.getJSONObject(i)))
    }

    @Test fun aMissingFieldReadsAsNothing() {
        val v = CloudView.parse("""{"conn":{"state":"ok"},"cats":[{"id":"logs"}]}""")
        assertEquals("none", v.conn.via)
        assertFalse(v.conn.hasToken)
        val logs = v.cats.single()
        assertEquals("off", logs.state)
        assertNull(logs.okAgoS)
        assertTrue(logs.acts.isEmpty())
    }
}

/** test/fixtures/cloud at the repository's root; the unit tests run in android/app. */
object CloudFixtures {
    private val dir = File("../../test/fixtures/cloud")
    fun text(name: String): String = dir.resolve("$name.json").readText()
}
