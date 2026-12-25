package ua.megaopen.companion.update

import org.json.JSONArray
import org.json.JSONObject

/**
 * GitHub releases, as the app reads them (release.yml publishes
 * megaopen-companion-X.Y.Z.apk next to the firmware). Pure: unit-tested.
 *
 * An rc's APK carries its final's version, so the tag an install came from
 * is remembered (Settings.installedTag); an APK put on by hand is known by the
 * tag it was built for (BuildConfig.RELEASE_TAG), see [tagOf].
 */
object Releases {
    const val ASSET_PREFIX = "megaopen-companion-"
    /** A debug build's version suffix (app/build.gradle.kts `versionNameSuffix`). */
    const val DEV_SUFFIX = "-dev"

    class Release(val tag: String, val apkUrl: String, val apkName: String, val sumsUrl: String?)

    /** The board's image in a release: megaopen-<env>-X.Y.Z.bin (not the -factory one). */
    class Firmware(val tag: String, val version: String, val url: String, val name: String, val sumsUrl: String?)

    /** v1.6.0-rc2 -> [1, 6, 0, 2]; a final sorts after its rcs. Null: not a release tag. */
    fun order(tag: String): List<Int>? {
        val m = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:-rc(\d+))?$""").find(tag.trim()) ?: return null
        val (a, b, c, rc) = m.destructured
        return listOf(a.toInt(), b.toInt(), c.toInt(), if (rc.isEmpty()) Int.MAX_VALUE else rc.toInt())
    }

    fun compare(x: List<Int>, y: List<Int>): Int {
        for (i in 0 until 4) if (x[i] != y[i]) return x[i].compareTo(y[i])
        return 0
    }

    /**
     * This install's tag: of the remembered and the built-in one, those of this version, the newer
     * of the two. A remembered tag of another version is from before an APK put on by hand
     * (2.1.0-rc1 over 2.0.19 must not pass for the final). "" when neither is of this version.
     */
    fun tagOf(versionName: String, installedTag: String, builtTag: String): String {
        val own = order(versionName.removeSuffix(DEV_SUFFIX)) ?: return installedTag.ifEmpty { builtTag }
        return listOf(installedTag, builtTag).filter { order(it)?.subList(0, 3) == own.subList(0, 3) }
            .maxByOrNull { order(it)!![3] } ?: ""
    }

    /** What this install is: its tag ([tagOf]), else the version as a final. */
    fun mine(versionName: String, installedTag: String, builtTag: String = ""): List<Int>? {
        // A debug build ("2.0.1-dev", build.gradle's versionNameSuffix) counts as its version's final
        // (decided 2026-12-15): the release of the same number is not newer and is not offered; it
        // would not update this build anyway (another package, `.dev`, another key).
        return order(tagOf(versionName, installedTag, builtTag)) ?: order(versionName.removeSuffix(DEV_SUFFIX))
    }

    fun isNewer(r: Release, mine: List<Int>?): Boolean = mine == null || compare(order(r.tag)!!, mine) > 0

    /** The board's image [f] against what the board runs (the `tag` of its HELLO): by the full tag, rc1 < rc2 < final. */
    fun isNewerFirmware(f: Firmware, boardTag: String): Boolean {
        val mine = order(boardTag) ?: return true
        return compare(order(f.tag)!!, mine) > 0
    }

    /**
     * What one press of «Update» does: the newest release with our APK (an rc
     * only when [pre]), its board image for [env] when the board runs an older
     * tag, its APK when this app is older. Both from one release, so the app
     * and the board end on the same tag. Null: no release with our APK.
     */
    class Plan(val tag: String, val app: Release?, val board: Firmware?) {
        val nothing get() = app == null && board == null
    }

    fun plan(list: JSONArray, pre: Boolean, appMine: List<Int>?, env: String, boardTag: String?): Plan? {
        val o = newestJson(list, pre) ?: return null
        val r = parse(o)!!
        val fw = if (boardTag == null) null else firmware(o, env)?.takeIf { isNewerFirmware(it, boardTag) }
        return Plan(r.tag, r.takeIf { isNewer(it, appMine) }, fw)
    }

    /** One release from GitHub's JSON, if it is a published release with our APK. */
    fun parse(o: JSONObject): Release? {
        if (o.optBoolean("draft")) return null
        val tag = o.optString("tag_name")
        if (order(tag) == null) return null
        val assets = o.optJSONArray("assets") ?: return null
        var apk: JSONObject? = null
        var sums: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val n = a.optString("name")
            if (n.startsWith(ASSET_PREFIX) && n.endsWith(".apk")) apk = a
            if (n == "SHA256SUMS") sums = a.optString("browser_download_url")
        }
        apk ?: return null
        return Release(tag, apk.optString("browser_download_url"), apk.optString("name"), sums)
    }

    /** The newest release with our APK in GitHub's list; an rc only when [pre]. */
    fun newest(list: JSONArray, pre: Boolean): Release? = newestJson(list, pre)?.let(::parse)

    private fun newestJson(list: JSONArray, pre: Boolean): JSONObject? {
        var best: JSONObject? = null
        var bestTag: List<Int>? = null
        for (i in 0 until list.length()) {
            val o = list.getJSONObject(i)
            if (!pre && o.optBoolean("prerelease")) continue
            val r = parse(o) ?: continue
            val t = order(r.tag)!!
            if (bestTag == null || compare(t, bestTag) > 0) { best = o; bestTag = t }
        }
        return best
    }

    /** One release's image for the board's build [env] ("t2can"), if it has one. */
    fun firmware(o: JSONObject, env: String): Firmware? {
        if (env.isEmpty() || o.optBoolean("draft")) return null
        val tag = o.optString("tag_name")
        if (order(tag) == null) return null
        val assets = o.optJSONArray("assets") ?: return null
        val want = Regex("^megaopen-" + Regex.escape(env) + """-(\d+\.\d+\.\d+)\.bin$""")
        var bin: JSONObject? = null
        var ver = ""
        var sums: String? = null
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val n = a.optString("name")
            val m = want.find(n)
            if (m != null) { bin = a; ver = m.groupValues[1] }
            if (n == "SHA256SUMS") sums = a.optString("browser_download_url")
        }
        val b = bin ?: return null
        return Firmware(tag, ver, b.optString("browser_download_url"), b.optString("name"), sums)
    }

    /** The SHA-256 SHA256SUMS gives for [name], lower-case hex, or null. */
    fun sumFor(sums: String, name: String): String? =
        sums.lineSequence().map { it.trim() }.firstOrNull { it.endsWith(" $name") || it.endsWith("*$name") }
            ?.substringBefore(' ')?.lowercase()
}
