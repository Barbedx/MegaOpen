package ua.megaopen.companion.cloud

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The contents API as the app uses it, on a made-up GitHub. */
class GitHubTest {
    @Test fun theUrlEscapesEachSegment() {
        assertEquals("https://api.github.com/repos/o/r/contents/mo-8428/boot-00012/log-000003.txt",
            GitHub.url("o/r", "mo-8428/boot-00012/log-000003.txt"))
        assertEquals("https://api.github.com/repos/o/r/contents/a%20b/c%2Bd", GitHub.url("o/r", "/a b//c+d"))
    }

    @Test fun thePutBodyIsBase64AndTheShaItReplaces() {
        val j = JSONObject(String(GitHub.putBody("m", "hello".toByteArray(), "abc")))
        assertEquals("m", j.getString("message"))
        assertEquals("aGVsbG8=", j.getString("content"))
        assertEquals("abc", j.getString("sha"))
        assertTrue(!JSONObject(String(GitHub.putBody("m", ByteArray(0), null))).has("sha"))
        assertArrayEquals("hello".toByteArray(), GitHub.decode("aGVs\nbG8=\n"))
    }

    @Test fun createThenReplaceThenRead() {
        val gh = FakeGitHub()
        val c = GitHub("o/r", "t", gh)
        assertEquals(GitHub.Outcome.Done("sha1"), c.put("d/f.txt", "one".toByteArray(), "m"))
        assertEquals(GitHub.Outcome.Done("sha2"), c.put("d/f.txt", "two".toByteArray(), "m"))
        val f = c.get("d/f.txt")!!
        assertEquals("sha2", f.sha)
        assertEquals("two", String(f.bytes))
        assertNull(c.get("d/none.txt"))
        // a known sha saves the GET
        gh.calls.clear()
        assertEquals(GitHub.Outcome.Done("sha3"), c.put("d/f.txt", "3".toByteArray(), "m", sha = "sha2"))
        assertEquals(listOf("PUT d/f.txt"), gh.calls)
    }

    @Test fun aConflictIsAskedAgainOnce() {
        val gh = FakeGitHub().apply { conflicts = 1 }
        assertEquals(GitHub.Outcome.Done("sha1"), GitHub("o/r", "t", gh).put("f", "x".toByteArray(), "m"))
        assertEquals(listOf("GET f", "PUT f", "GET f", "PUT f"), gh.calls)
        val gh2 = FakeGitHub().apply { conflicts = 2 }
        assertTrue(GitHub("o/r", "t", gh2).put("f", "x".toByteArray(), "m") is GitHub.Outcome.Wait)
    }

    @Test fun answersSorted() {
        fun o(code: Int, body: String = "{}") = GitHub.outcome(GitHub.Resp(code, body.toByteArray()))
        assertEquals(GitHub.Outcome.Wait(Cloud.Why.Offline, -1, "x"), o(-1, "x"))
        assertEquals(GitHub.Outcome.Wait(Cloud.Why.Refused, 401, "Bad credentials"), o(401, """{"message":"Bad credentials"}"""))
        assertTrue((o(403) as GitHub.Outcome.Wait).why == Cloud.Why.Refused)
        assertTrue((o(404) as GitHub.Outcome.Wait).why == Cloud.Why.NoRepo)
        assertTrue((o(500) as GitHub.Outcome.Wait).why == Cloud.Why.Error)
        assertTrue(o(413) is GitHub.Outcome.Drop)
        assertTrue(o(422) is GitHub.Outcome.Drop)
        assertEquals(GitHub.Outcome.Done("s"), o(201, """{"content":{"sha":"s"}}"""))
    }

    @Test fun aFileTooBigIsDroppedUnasked() {
        val gh = FakeGitHub()
        assertTrue(GitHub("o/r", "t", gh).put("f", ByteArray(GitHub.MAX_FILE + 1), "m") is GitHub.Outcome.Drop)
        assertTrue(gh.calls.isEmpty())
    }
}
