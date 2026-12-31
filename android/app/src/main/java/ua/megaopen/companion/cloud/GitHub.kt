package ua.megaopen.companion.cloud

import org.json.JSONObject
import ua.megaopen.companion.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * GitHub's contents API, as this app uses it: a file read (its text and blob sha) and a file
 * written (created or replaced). The token lives in the app ([CloudStore]); the board never
 * sees it (megaopen-2.0.md §0, §14: "GitHub only from Android").
 *
 * [http] is the one way out (HttpsURLConnection in the app, a made-up GitHub in GitHubTest);
 * calls block, so run them on Dispatchers.IO.
 */
class GitHub(private val repo: String, private val token: String, private val http: Http = Http.Real) {
    /** One HTTP exchange: [code] -1 when there was no answer at all (no network). */
    class Resp(val code: Int, val body: ByteArray) {
        fun text(): String = String(body, Charsets.UTF_8)
    }

    fun interface Http {
        fun call(method: String, url: String, headers: Map<String, String>, body: ByteArray?): Resp

        companion object {
            /** HttpsURLConnection, to the hosts the app may talk to (BuildConfig.NET_HOSTS) only. */
            val Real = Http { method, url, headers, body ->
                val u = URL(url)
                if (u.protocol != "https" || u.host !in BuildConfig.NET_HOSTS) return@Http Resp(-1, "host".toByteArray())
                val c = u.openConnection() as HttpURLConnection
                try {
                    c.requestMethod = method
                    c.connectTimeout = 15_000
                    c.readTimeout = 60_000
                    for ((k, v) in headers) c.setRequestProperty(k, v)
                    if (body != null) {
                        c.doOutput = true
                        c.setFixedLengthStreamingMode(body.size)
                        c.outputStream.use { it.write(body) }
                    }
                    val code = c.responseCode
                    val b = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
                    Resp(code, b)
                } catch (e: IOException) {
                    Resp(-1, (e.javaClass.simpleName + " " + (e.message ?: "")).trim().toByteArray())
                } finally {
                    c.disconnect()
                }
            }
        }
    }

    /** A file as GitHub has it: [sha] its blob sha, [bytes] its content. */
    class File(val sha: String, val bytes: ByteArray)

    /** How a call ended, for the caller's queue. */
    sealed interface Outcome {
        /** Written; [sha] the new blob sha. */
        data class Done(val sha: String) : Outcome
        /** GitHub will never take this one (too big, a bad path): drop it. */
        data class Drop(val code: Int, val why: String) : Outcome
        /** Try again later: [why] says what to tell the owner. */
        data class Wait(val why: Cloud.Why, val code: Int, val text: String) : Outcome
    }

    private fun headers(json: Boolean) = buildMap {
        put("Authorization", "Bearer $token")
        put("Accept", "application/vnd.github+json")
        put("X-GitHub-Api-Version", "2022-11-28")
        put("User-Agent", "MegaOpen-Companion/" + BuildConfig.VERSION_NAME)
        if (json) put("Content-Type", "application/json")
    }

    /** The file at [path], null when there is none (404). Throws [Failed] on any other answer. */
    fun get(path: String): File? {
        val r = http.call("GET", url(repo, path), headers(false), null)
        if (r.code == 404) return null
        if (r.code != 200) throw Failed(outcome(r) as Outcome.Wait)
        val j = JSONObject(r.text())
        return File(j.optString("sha"), decode(j.optString("content")))
    }

    /**
     * The repository is private (GitHub's `private`); null when GitHub did not say it of THIS
     * repository: no network, any answer but 200 (401/403 refused, 404 none, a redirect), or a 200
     * whose `full_name` is another (a renamed or moved repository, the redirect followed). Only a
     * plain `false` for this very repository is "public" (positions are dropped on it).
     */
    fun isPrivate(): Boolean? {
        val r = http.call("GET", "https://api.github.com/repos/$repo", headers(false), null)
        return answer(repo, r)
    }

    /** What a failed [get] said. */
    class Failed(val wait: Outcome.Wait) : IOException("${wait.why} ${wait.code}")

    /**
     * Write [bytes] to [path] with [message]. [sha]: the blob sha it replaces when known (null:
     * asked first; none there: created). A sha that is no longer the file's (someone wrote it
     * meanwhile) is asked again once.
     */
    fun put(path: String, bytes: ByteArray, message: String, sha: String? = null): Outcome {
        if (bytes.size > MAX_FILE) return Outcome.Drop(413, "over ${MAX_FILE / (1024 * 1024)} MB")
        var known: String? = sha
        for (attempt in 0..1) {
            val now: String = known ?: run {
                val g = http.call("GET", url(repo, path), headers(false), null)
                when (g.code) {
                    200 -> JSONObject(g.text()).optString("sha")
                    404 -> ""
                    else -> return outcome(g)
                }
            }
            val replaces = now.takeIf { it.isNotEmpty() }
            val r = http.call("PUT", url(repo, path), headers(true), putBody(message, bytes, replaces))
            if ((r.code == 409 || r.code == 422) && attempt == 0) { known = null; continue }
            return outcome(r)
        }
        return Outcome.Wait(Cloud.Why.Error, 409, "conflict")
    }

    /**
     * [put] only over the copy the caller has read: [was] its blob sha (null: there was no file).
     * Someone wrote the file meanwhile → [CONFLICT], nothing written.
     */
    fun replace(path: String, bytes: ByteArray, message: String, was: String?): Outcome {
        val r = http.call("PUT", url(repo, path), headers(true), putBody(message, bytes, was))
        return if (r.code == 409 || r.code == 422) CONFLICT else outcome(r)
    }

    companion object {
        /** [replace]: the file is no longer the copy that was read. */
        val CONFLICT = Outcome.Wait(Cloud.Why.Error, 409, "conflict")

        /** The contents API takes up to 100 MB; a board's blackbox slot is 4 MB. */
        const val MAX_FILE = 50 * 1024 * 1024

        /** The contents URL of [path] in [repo] ("owner/name"), each path segment escaped. */
        fun url(repo: String, path: String): String =
            "https://api.github.com/repos/$repo/contents/" +
                path.split('/').filter { it.isNotEmpty() }.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

        /** A PUT's body: the message, the content in base64, the sha it replaces (null: a new file). */
        @OptIn(ExperimentalEncodingApi::class)
        fun putBody(message: String, bytes: ByteArray, sha: String?): ByteArray {
            val j = JSONObject().put("message", message).put("content", Base64.encode(bytes))
            if (sha != null) j.put("sha", sha)
            return j.toString().toByteArray(Charsets.UTF_8)
        }

        /** GitHub's base64 (lines of 60). */
        @OptIn(ExperimentalEncodingApi::class)
        fun decode(content: String): ByteArray = Base64.Mime.decode(content)

        /** [isPrivate]'s reading of GET /repos/[repo]'s answer. Pure. */
        fun answer(repo: String, r: Resp): Boolean? {
            if (r.code != 200) return null
            return try {
                val j = JSONObject(r.text())
                if (!j.optString("full_name").equals(repo, ignoreCase = true) || !j.has("private")) null
                else j.get("private") as? Boolean
            } catch (_: Exception) { null }
        }

        /** An answer, sorted. Pure (GitHubTest). */
        fun outcome(r: Resp): Outcome = when {
            r.code == 200 || r.code == 201 -> Outcome.Done(
                try { JSONObject(r.text()).optJSONObject("content")?.optString("sha").orEmpty() } catch (_: Exception) { "" })
            r.code < 0 -> Outcome.Wait(Cloud.Why.Offline, r.code, r.text().take(60))
            r.code == 401 -> Outcome.Wait(Cloud.Why.Refused, r.code, message(r))
            r.code == 403 || r.code == 429 -> Outcome.Wait(Cloud.Why.Refused, r.code, message(r))
            r.code == 404 -> Outcome.Wait(Cloud.Why.NoRepo, r.code, message(r))
            r.code == 413 -> Outcome.Drop(r.code, message(r))
            r.code == 422 -> Outcome.Drop(r.code, message(r))
            else -> Outcome.Wait(Cloud.Why.Error, r.code, message(r))
        }

        private fun message(r: Resp): String =
            try { JSONObject(r.text()).optString("message") } catch (_: Exception) { r.text() }.take(80)
    }
}
