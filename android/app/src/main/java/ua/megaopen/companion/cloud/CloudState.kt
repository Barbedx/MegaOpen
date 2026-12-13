package ua.megaopen.companion.cloud

import org.json.JSONArray
import org.json.JSONObject

/*
 * «Хмара» as the board says it (docs/design/cloud-sync.md §2.2, src/net/Cloud.h): one answer
 * for the web card and this app. THE CONTRACT IS THE EXAMPLES in test/fixtures/cloud (one .json each);
 * CloudStateTest parses every one of them. The parsers are pure and forgiving: a field the
 * board leaves out reads as its "nothing" (an older or newer board still shows what it can).
 */

/** `GET /api/cloud`: the connection and the five categories, in the board's order. */
data class CloudView(val conn: CloudConn, val cats: List<CloudCat>) {
    fun cat(id: String): CloudCat? = cats.firstOrNull { it.id == id }

    companion object {
        fun parse(text: String): CloudView = parse(JSONObject(text))

        fun parse(j: JSONObject): CloudView {
            val c = j.optJSONObject("conn") ?: JSONObject()
            val conn = CloudConn(
                state = c.optString("state", "off"),
                via = c.optString("via", "none"),
                repo = c.optString("repo"),
                device = c.optString("device"),
                name = c.optString("name"),
                hasToken = c.optBoolean("hasToken"),
                err = c.optString("err"),
                lastStatus = c.optInt("lastStatus"),
                busy = c.optBoolean("busy"),
            )
            val arr = j.optJSONArray("cats") ?: JSONArray()
            val cats = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map(CloudCat::parse)
            return CloudView(conn, cats)
        }
    }
}

/**
 * The way to GitHub. [state]: ok|off|no_token|refused|offline; [via]: wifi|app|none.
 * The token itself never comes back, only [hasToken].
 */
data class CloudConn(
    val state: String, val via: String, val repo: String, val device: String, val name: String,
    val hasToken: Boolean, val err: String, val lastStatus: Int, val busy: Boolean,
)

/**
 * One category: settings, car, app (files, [dir] "both") or logs, can (up only).
 * [state]: same|ahead|behind|conflict|unknown|sending|off for a file, waiting|sending|stopped|off
 * for the log and the recording. [acts]: the buttons the board takes now (check|pull|push), and
 * the screen draws those and nothing else. [okAgoS] null: never. The fields of the other kind
 * read as zero.
 */
data class CloudCat(
    val id: String, val on: Boolean, val dir: String, val state: String, val okAgoS: Long?,
    val err: String, val acts: List<String>,
    // files
    val path: String = "", val sha: String = "", val trial: Boolean = false, val autoPull: Boolean? = null,
    // the log
    val queuedB: Long = 0, val lostB: Long = 0, val files: Int = 0,
    // the CAN recording
    val limitMB: Int = 0, val todayB: Long = 0, val budget: Boolean = false,
) {
    val isFile: Boolean get() = dir == "both"

    companion object {
        fun parse(o: JSONObject): CloudCat {
            val acts = o.optJSONArray("acts")
            return CloudCat(
                id = o.optString("id"),
                on = o.optBoolean("on"),
                dir = o.optString("dir", "up"),
                state = o.optString("state", "off"),
                okAgoS = if (o.isNull("okAgoS")) null else o.optLong("okAgoS"),
                err = o.optString("err"),
                acts = (0 until (acts?.length() ?: 0)).map { acts!!.optString(it) }.filter { it.isNotEmpty() },
                path = o.optString("path"),
                sha = o.optString("sha"),
                trial = o.optBoolean("trial"),
                autoPull = if (o.has("autoPull") && !o.isNull("autoPull")) o.optBoolean("autoPull") else null,
                queuedB = o.optLong("queuedB"),
                lostB = o.optLong("lostB"),
                files = o.optInt("files"),
                limitMB = o.optInt("limitMB"),
                todayB = o.optLong("todayB"),
                budget = o.optBoolean("budget"),
            )
        }
    }
}

/** `GET /api/cloud/devices`: [state] idle|loading|ok|err, the board itself first ([CloudDevice.self]). */
data class CloudDevices(val state: String, val err: String, val agoS: Long?, val list: List<CloudDevice>) {
    val loading: Boolean get() = state == "loading"

    companion object {
        val NONE = CloudDevices("idle", "", null, emptyList())

        fun parse(text: String): CloudDevices = parse(JSONObject(text))

        fun parse(j: JSONObject): CloudDevices {
            val arr = j.optJSONArray("list") ?: JSONArray()
            val list = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map {
                CloudDevice(it.optString("id"), it.optString("name"), it.optString("env"), it.optString("fw"),
                    it.optInt("boots"), it.optString("seen"), it.optBoolean("self"))
            }
            return CloudDevices(j.optString("state", "idle"), j.optString("err"),
                if (j.isNull("agoS") || !j.has("agoS")) null else j.optLong("agoS"), list)
        }
    }
}

/** A board's folder in the repository: [id] mo-XXXX (never changes), [name] for people, [seen] ISO UTC or "". */
data class CloudDevice(val id: String, val name: String, val env: String, val fw: String, val boots: Int,
                       val seen: String, val self: Boolean) {
    /** Seconds from [seen] to [nowMs] (wall clock), null when unknown or unreadable. */
    fun seenAgoS(nowMs: Long): Long? {
        if (seen.isEmpty()) return null
        return try {
            val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssX", java.util.Locale.US)
            f.timeZone = java.util.TimeZone.getTimeZone("UTC")
            val t = f.parse(seen)?.time ?: return null
            ((nowMs - t) / 1000).coerceAtLeast(0)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * The bodies the page sends (test/fixtures/cloud/requests.json). Each part is optional on the
 * board: only what is given changes.
 */
object CloudRequests {
    /** `POST /api/cloud`. An empty [token] keeps the stored one; an empty [name] goes back to the folder's id. */
    fun set(repo: String? = null, token: String? = null, name: String? = null,
            cats: Map<String, CatChange> = emptyMap()): JSONObject {
        val j = JSONObject()
        if (repo != null) j.put("repo", repo)
        if (token != null) j.put("token", token)
        if (name != null) j.put("name", name)
        if (cats.isNotEmpty()) {
            val c = JSONObject()
            for ((id, ch) in cats) c.put(id, ch.json())
            j.put("cats", c)
        }
        return j
    }

    /** `POST /api/cloud/act`: [cat] null with "sync" for everything that is on, else one category's act. */
    fun act(cat: String?, what: String): JSONObject =
        JSONObject().apply { if (cat != null) put("cat", cat); put("what", what) }
}

/** One category's switches in a `POST /api/cloud`: null leaves it as it is. */
data class CatChange(val on: Boolean? = null, val autoPull: Boolean? = null, val limitMB: Int? = null) {
    fun json(): JSONObject = JSONObject().apply {
        if (on != null) put("on", on)
        if (autoPull != null) put("autoPull", autoPull)
        if (limitMB != null) put("limitMB", limitMB)
    }
}

/** What the page shows: [CloudClient.state]. */
sealed interface CloudScreen {
    /** No way to the board: «плата не на зв'язку», never an empty page. */
    data object NoBoard : CloudScreen
    /** The board is there, its first answer not yet in. */
    data object Loading : CloudScreen
    /**
     * The board did not answer `/api/cloud` as expected: [code] is the HTTP status (404: a
     * board without «Хмара», older firmware), 0 when the answer did not arrive or did not parse.
     */
    data class Failed(val code: Int) : CloudScreen
    /**
     * The board's answer, read at [atMs] (the ages count from there). [error]: the last change's
     * refusal, a code (cl_*, push_*, sync_*), "" when none; [sending]: a change is on its way.
     */
    data class Ready(val view: CloudView, val devices: CloudDevices, val atMs: Long,
                     val error: String = "", val sending: Boolean = false) : CloudScreen
}
