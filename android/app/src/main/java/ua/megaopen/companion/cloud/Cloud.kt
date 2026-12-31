package ua.megaopen.companion.cloud

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * «Хмара» in the app (megaopen-2.0.md §0, §14 decision 4: "GitHub only from Android"): the
 * token, the repository and the switches live here ([CloudStore]); every file to GitHub goes
 * through [put], under `<repo>/<device>/…`, `<device>` being the board's folder `mo-XXXX`
 * named after the board last met ([meet]). The board has no token and syncs nothing.
 *
 * What goes: the board's log and CAN rings, its blackbox dumps and last words ([BoardLogs],
 * through the [Outbox]), the car journal, the graphics test's files, the app's settings file
 * ([AppSync]) and the board's ([BoardSync]). [state] is what the «Хмара» page shows.
 */
class Cloud internal constructor(private val store: Store, private val http: GitHub.Http) {
    constructor(ctx: Context) : this(Store.of(CloudStore(ctx)), GitHub.Http.Real)

    /** A category of files, its folder's switch, on or off by default. */
    enum class Cat(val id: String, val byDefault: Boolean) {
        /** The board's log ring and the last words of each run. */
        Logs("logs", true),
        /** The board's CAN ring (about 6 kB/s while the car is on). */
        Can("can", false),
        /** The board's blackbox dumps (a fault, «Save CAN»). */
        Blackbox("bb", true),
        Journal("journal", true),
        Gfx("gfx", true),
        /** The app's and the board's settings files (AppSync, BoardSync). */
        Settings("settings", true),
    }

    /** Why a file waits. */
    enum class Why { NoDevice, Off, NoToken, NoRepo, Refused, Offline, Error }

    data class Config(val repo: String, val hasToken: Boolean, val on: Set<Cat>, val device: String)

    /** One category's last word: files sent, when the last went ([okAtMs], wall clock, 0 never), why it waits now. */
    data class CatState(val sent: Int = 0, val bytes: Long = 0, val okAtMs: Long = 0,
                        val why: Why? = null, val code: Int = 0, val text: String = "")

    data class State(val config: Config, val cats: Map<Cat, CatState> = emptyMap(),
                     /** The board's settings.json is broken: nothing is synced with it ([BoardSync]). */
                     val boardFileBad: Boolean = false) {
        fun cat(c: Cat): CatState = cats[c] ?: CatState()
    }

    /** Where the settings are kept: [CloudStore] in the app, a map in the tests. */
    interface Store {
        fun load(): Config
        fun token(): String
        fun setToken(t: String)
        fun setRepo(r: String)
        fun setOn(c: Cat, on: Boolean)
        fun setDevice(d: String)
        fun note(key: String): String
        fun setNote(key: String, v: String)

        companion object {
            fun of(s: CloudStore): Store = object : Store {
                override fun load() = s.load()
                override fun token() = s.token()
                override fun setToken(t: String) = s.setToken(t)
                override fun setRepo(r: String) = s.setRepo(r)
                override fun setOn(c: Cat, on: Boolean) = s.setOn(c, on)
                override fun setDevice(d: String) = s.setDevice(d)
                override fun note(key: String) = s.note(key)
                override fun setNote(key: String, v: String) = s.setNote(key, v)
            }
        }
    }

    private val _state = MutableStateFlow(State(store.load()))
    val state: StateFlow<State> = _state
    val config: Config get() = _state.value.config

    fun setToken(t: String) { store.setToken(t.trim()); reload() }
    fun setRepo(r: String) { if (validRepo(r.trim())) { store.setRepo(r.trim()); reload() } }
    fun setOn(c: Cat, on: Boolean) { store.setOn(c, on); reload() }

    /** The board's HELLO name ("MegaOpen-8428"): its folder becomes `mo-8428`. */
    fun meet(boardName: String) {
        val d = deviceOf(boardName)
        if (d.isNotEmpty() && d != config.device) { store.setDevice(d); reload() }
    }

    fun note(key: String): String = store.note(key)
    fun setNote(key: String, v: String) = store.setNote(key, v)

    private fun reload() = _state.update { it.copy(config = store.load(), boardFileBad = false) }

    /** Why [cat] cannot go now (before asking GitHub) to [device]'s folder, null when it can. */
    fun gate(cat: Cat, device: String = config.device): Why? {
        val c = config
        return when {
            device.isEmpty() -> Why.NoDevice
            cat !in c.on -> Why.Off
            !c.hasToken -> Why.NoToken
            else -> null
        }
    }

    /**
     * Write [bytes] to `<device>/<rel>` for [cat] ([device]: the board's folder, the one last met
     * by default); the outcome is kept in [state] too.
     */
    suspend fun put(cat: Cat, rel: String, bytes: ByteArray, device: String = config.device,
                    message: String = "$device $rel"): GitHub.Outcome {
        gate(cat, device)?.let { return note(cat, GitHub.Outcome.Wait(it, 0, ""), 0) }
        val c = config
        val token = store.token().ifEmpty { return note(cat, GitHub.Outcome.Wait(Why.NoToken, 0, ""), 0) }
        val o = withContext(Dispatchers.IO) { GitHub(c.repo, token, http).put("$device/$rel", bytes, message) }
        return note(cat, o, bytes.size)
    }

    /** [put] only over the copy read as [was] (its sha, null: no file); else [GitHub.CONFLICT], for the caller to read again. */
    suspend fun replace(cat: Cat, rel: String, bytes: ByteArray, was: String?, device: String): GitHub.Outcome {
        gate(cat, device)?.let { return note(cat, GitHub.Outcome.Wait(it, 0, ""), 0) }
        val c = config
        val o = withContext(Dispatchers.IO) { GitHub(c.repo, store.token(), http).replace("$device/$rel", bytes, "$device $rel", was) }
        return if (o == GitHub.CONFLICT) o else note(cat, o, bytes.size)
    }

    /** The board's settings file on GitHub cannot be read ([BoardSync]): shown on the page until it can. */
    fun setBoardFileBad(bad: Boolean) = _state.update { it.copy(boardFileBad = bad) }

    private class Privacy(val repo: String, val private: Boolean, val atMs: Long)
    @Volatile private var privacy: Privacy? = null

    /**
     * The repository is private (asked of GitHub; either answer kept 5 min: [PRIVATE_KEEP_MS],
     * [PUBLIC_KEEP_MS], so a change either way is seen soon); null when GitHub did not say. The
     * positions go only where this is true (Outbox.positions).
     */
    suspend fun repoPrivate(now: Long = System.currentTimeMillis()): Boolean? {
        val c = config
        privacy?.let { p ->
            if (p.repo == c.repo && now - p.atMs < if (p.private) PRIVATE_KEEP_MS else PUBLIC_KEEP_MS) return p.private
        }
        val token = store.token().ifEmpty { return null }
        val p = withContext(Dispatchers.IO) { GitHub(c.repo, token, http).isPrivate() } ?: return null
        privacy = Privacy(c.repo, p, now)
        return p
    }

    /** The file `<device>/<rel>` for [cat] (null: none there); [GitHub.Failed] when GitHub does not say. */
    suspend fun get(cat: Cat, rel: String, device: String = config.device): GitHub.File? {
        gate(cat, device)?.let { throw GitHub.Failed(note(cat, GitHub.Outcome.Wait(it, 0, ""), 0) as GitHub.Outcome.Wait) }
        val c = config
        return withContext(Dispatchers.IO) {
            try {
                GitHub(c.repo, store.token(), http).get("$device/$rel")
            } catch (e: GitHub.Failed) {
                note(cat, e.wait, 0)
                throw e
            }
        }
    }

    private fun note(cat: Cat, o: GitHub.Outcome, n: Int): GitHub.Outcome {
        _state.update { s ->
            val was = s.cat(cat)
            val now = when (o) {
                is GitHub.Outcome.Done -> was.copy(sent = was.sent + 1, bytes = was.bytes + n, okAtMs = System.currentTimeMillis(),
                    why = null, code = 0, text = "")
                is GitHub.Outcome.Drop -> was.copy(why = null, code = o.code, text = o.why)
                is GitHub.Outcome.Wait -> was.copy(why = o.why, code = o.code, text = o.text)
            }
            s.copy(cats = s.cats + (cat to now))
        }
        return o
    }

    companion object {
        /** The default logs repository. */
        const val DEFAULT_REPO = "Barbedx/megaopen-logs"
        /** A repository made public is seen within this (one GET a send at most this often). */
        const val PRIVATE_KEEP_MS = 5 * 60_000L
        const val PUBLIC_KEEP_MS = 5 * 60_000L

        /** "MegaOpen-8428" → "mo-8428" (the board's folder); "" for anything else. */
        fun deviceOf(name: String): String {
            val m = Regex("""-([0-9A-Fa-f]{4})$""").find(name.trim()) ?: return ""
            return "mo-" + m.groupValues[1].uppercase()
        }

        fun validRepo(r: String): Boolean = Regex("""^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$""").matches(r)
    }
}
