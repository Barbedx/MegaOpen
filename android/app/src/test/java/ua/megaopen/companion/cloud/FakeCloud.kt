package ua.megaopen.companion.cloud

import org.json.JSONObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** «Хмара»'s settings in a map (the app keeps them in prefs and the Keystore). */
class MapStore(var theRepo: String = Cloud.DEFAULT_REPO, var tok: String = "", var dev: String = "",
               val on: MutableSet<Cloud.Cat> = Cloud.Cat.entries.filter { it.byDefault }.toMutableSet()) : Cloud.Store {
    val notes = HashMap<String, String>()
    override fun load() = Cloud.Config(theRepo, tok.isNotEmpty(), on.toSet(), dev)
    override fun token() = tok
    override fun setToken(t: String) { tok = t }
    override fun setRepo(r: String) { theRepo = r }
    override fun setOn(c: Cloud.Cat, on: Boolean) { if (on) this.on += c else this.on -= c }
    override fun setDevice(d: String) { dev = d }
    override fun note(key: String) = notes[key] ?: ""
    override fun setNote(key: String, v: String) { notes[key] = v }
}

/** A made-up GitHub contents API: files by path, blob shas made up, every call in [calls]. */
class FakeGitHub(var offline: Boolean = false, var status: Int = 0) : GitHub.Http {
    class Stored(val sha: String, val bytes: ByteArray)

    val files = HashMap<String, Stored>()
    val calls = ArrayList<String>()
    /** What GET /repos/<repo> says of `private`; null: 404. */
    var private: Boolean? = true
    /** GET /repos/<repo>'s whole answer instead of [private] (a refusal, a renamed repository...). */
    var repoAnswer: GitHub.Resp? = null
    /** A PUT with this many conflicts first (someone wrote the file meanwhile). */
    var conflicts = 0
    /** Runs once just before the next PUT is looked at: someone else's write. */
    var beforePut: (() -> Unit)? = null
    private var n = 0

    @OptIn(ExperimentalEncodingApi::class)
    override fun call(method: String, url: String, headers: Map<String, String>, body: ByteArray?): GitHub.Resp {
        val path = url.substringAfter("/contents/")
        calls += "$method $path"
        if (offline) return GitHub.Resp(-1, "UnknownHostException".toByteArray())
        if (status != 0) return GitHub.Resp(status, """{"message":"Bad credentials"}""".toByteArray())
        require(headers["Authorization"]?.startsWith("Bearer ") == true)
        if ("/contents/" !in url) return repoAnswer ?: private?.let {
            GitHub.Resp(200, JSONObject().put("full_name", url.substringAfter("/repos/")).put("private", it).toString().toByteArray()) }
            ?: GitHub.Resp(404, """{"message":"Not Found"}""".toByteArray())
        return when (method) {
            "GET" -> files[path]?.let {
                GitHub.Resp(200, JSONObject().put("sha", it.sha).put("content", Base64.Mime.encode(it.bytes)).toString().toByteArray())
            } ?: GitHub.Resp(404, """{"message":"Not Found"}""".toByteArray())
            "PUT" -> {
                beforePut?.let { beforePut = null; it() }
                val j = JSONObject(String(body!!))
                val have = files[path]
                if (conflicts > 0) { conflicts--; return GitHub.Resp(409, """{"message":"is at x but expected y"}""".toByteArray()) }
                if (have != null && j.optString("sha") != have.sha)
                    return GitHub.Resp(422, """{"message":"sha wasn't supplied"}""".toByteArray())
                val sha = "sha${++n}"
                files[path] = Stored(sha, Base64.decode(j.getString("content")))
                GitHub.Resp(if (have == null) 201 else 200, JSONObject().put("content", JSONObject().put("sha", sha)).toString().toByteArray())
            }
            else -> GitHub.Resp(405, ByteArray(0))
        }
    }
}
