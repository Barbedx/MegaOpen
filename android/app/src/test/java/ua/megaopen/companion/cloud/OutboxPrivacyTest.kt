package ua.megaopen.companion.cloud

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections

/**
 * The positions (the GPS rows, the drive's maps, the car's pages) go only into a repository
 * GitHub says is private (orchestrator's review of #448/#449): a public one never gets them,
 * one GitHub did not answer for keeps them waiting; the rest of the logs go as before.
 */
class OutboxPrivacyTest {
    @get:Rule val tmp = TemporaryFolder()

    private val log = "hu-1/2025-12-15/run-1/log-000.txt"
    private val gps = "hu-1/2025-12-15/run-1/gps-000.csv"
    private val page = "mo-4580/LATEST.md"
    private val map = "mo-4580/trips/2025-12/trip-1/track.geojson"

    @Test fun whatTellsWhereTheCarWas() {
        assertTrue(Outbox.positions(gps))
        assertTrue(Outbox.positions(page))
        assertTrue(Outbox.positions(map))
        assertTrue(Outbox.positions("mo-4580/trips/2025-12/trip-1/events.geojson"))
        assertTrue(Outbox.positions("mo-4580/trips/2025-12/trip-1/README.md"))
        assertFalse(Outbox.positions(log))
        assertFalse(Outbox.positions("mo-4580/README.md"))
        assertFalse(Outbox.positions("mo-4580/trips/2025-12/trip-1/charts.svg"))
        assertFalse(Outbox.positions("mo-4580/boot-02151/log-000001.txt"))
    }

    private class Rig(root: File, private: Boolean?) {
        val gh = FakeGitHub().also { it.private = private }
        val said: MutableList<String> = Collections.synchronizedList(ArrayList())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cloud = Cloud(MapStore(tok = "t", dev = "mo-4580"), gh)
        val outbox = Outbox(root, scope, cloud, { said += it })
        fun sent(path: String) = synchronized(gh.files) { gh.files.containsKey(path) }
    }

    private fun queued(root: File, rel: String) = File(root, "logs/$rel").exists()

    private suspend fun until(what: String, ok: () -> Boolean) = withTimeout(10_000) { while (!ok()) delay(20) }.also { assertTrue(what, ok()) }

    private suspend fun Rig.addAll() {
        for (r in listOf(log, gps, page, map)) outbox.add(Cloud.Cat.Logs, r.substringBefore('/'), r.substringAfter('/'), "x".toByteArray())
    }

    @Test fun aPublicRepositoryGetsTheLogsButNoPosition() = runBlocking {
        val root = tmp.newFolder("out")
        val r = Rig(root, private = false)
        try {
            r.addAll()
            r.outbox.start()
            until("the log went") { r.sent(log) }
            until("the positions left the queue") { !queued(root, gps) && !queued(root, page) && !queued(root, map) }
            assertFalse(r.sent(gps)); assertFalse(r.sent(page)); assertFalse(r.sent(map))
            assertTrue(r.said.toString(), r.said.any { "is public" in it })
            // one line says what was dropped and why
            assertTrue(r.said.toString(), r.said.any { it.startsWith("cloud: dropped 3 file(s) with positions") && "gps-000.csv" in it && "is public" in it })
        } finally { r.scope.cancel() }
    }

    @Test fun noAnswerKeepsThePositionsWaitingThenAPrivateOneTakesThem() = runBlocking {
        val root = tmp.newFolder("out")
        val r = Rig(root, private = null)
        try {
            r.addAll()
            r.outbox.start()
            until("the log went") { r.sent(log) }
            assertFalse(r.sent(gps))
            assertTrue(queued(root, gps) && queued(root, page) && queued(root, map))   // kept, not dropped
            assertTrue(r.said.toString(), r.said.any { "could not check" in it })

            r.gh.private = true
            r.outbox.kick()
            until("the positions went") { r.sent(gps) && r.sent(page) && r.sent(map) }
            assertTrue(r.said.any { "is private" in it })
        } finally { r.scope.cancel() }
    }

    private val repo = Cloud.DEFAULT_REPO
    private fun resp(code: Int, body: String) = GitHub.Resp(code, body.toByteArray())

    /** Only GitHub's plain "private": false for this very repository reads as public (review of #449). */
    @Test fun onlyAPlainFalseForThisRepositoryIsPublic() {
        assertEquals(false, GitHub.answer(repo, resp(200, """{"full_name":"$repo","private":false}""")))
        assertEquals(false, GitHub.answer(repo, resp(200, """{"full_name":"${repo.uppercase()}","private":false}""")))
        assertEquals(true, GitHub.answer(repo, resp(200, """{"full_name":"$repo","private":true}""")))
        for ((what, r) in listOf(
            "a redirect not followed" to resp(301, """{"message":"Moved Permanently"}"""),
            "404" to resp(404, """{"message":"Not Found"}"""),
            "401" to resp(401, """{"message":"Bad credentials"}"""),
            "403" to resp(403, """{"message":"rate limit"}"""),
            "no network" to resp(-1, "UnknownHostException"),
            "renamed: the redirect followed to another" to resp(200, """{"full_name":"Barbedx/other-logs","private":false}"""),
            "no full_name" to resp(200, """{"private":false}"""),
            "private not a boolean" to resp(200, """{"full_name":"$repo","private":"false"}"""),
            "not JSON" to resp(200, "<html>"),
        )) assertEquals(what, null, GitHub.answer(repo, r))
    }

    /** Every answer but that one keeps the positions queued: none sent, none dropped. */
    @Test fun anyOtherAnswerKeepsThePositionsQueued() = runBlocking {
        val answers = listOf(
            resp(301, "{}"), resp(404, "{}"), resp(401, "{}"), resp(403, "{}"), resp(-1, "UnknownHostException"),
            resp(200, """{"full_name":"Barbedx/other-logs","private":false}"""),
        )
        for (a in answers) {
            val root = tmp.newFolder()
            val r = Rig(root, private = null).also { it.gh.repoAnswer = a }
            try {
                r.addAll()
                r.outbox.start()
                until("the log went (${a.code})") { r.sent(log) }
                delay(200)
                assertFalse(r.sent(gps)); assertFalse(r.sent(page)); assertFalse(r.sent(map))
                assertTrue("kept (${a.code} ${a.text()})", queued(root, gps) && queued(root, page) && queued(root, map))
                assertTrue(r.said.toString(), r.said.none { "dropped" in it })
            } finally { r.scope.cancel() }
        }
    }

    @Test fun theAnswerIsKeptNotAskedForEachFile() = runBlocking {
        val gh = FakeGitHub()
        val cloud = Cloud(MapStore(tok = "t"), gh)
        assertEquals(true, cloud.repoPrivate(1_000))
        assertEquals(true, cloud.repoPrivate(2_000))
        assertEquals(1, gh.calls.count { "/contents/" !in it && it.startsWith("GET ") && "repos/" in it })
        gh.private = false
        assertEquals(true, cloud.repoPrivate(1_000 + Cloud.PRIVATE_KEEP_MS - 1))
        assertEquals(false, cloud.repoPrivate(1_000 + Cloud.PRIVATE_KEEP_MS))
        // made public: seen within 5 min, not an hour (review of #448)
        assertEquals(5 * 60_000L, Cloud.PRIVATE_KEEP_MS)
    }
}
