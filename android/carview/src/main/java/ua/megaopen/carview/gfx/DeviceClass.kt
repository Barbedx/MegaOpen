package ua.megaopen.carview.gfx

import org.json.JSONObject

/**
 * The device's graphics class (§3 step 1): the preset «Авто» starts from. Measured once and kept
 * in the app's DataStore (key `gfx_class`, [Stored]) with the build's fingerprint: a new system
 * image measures again.
 */
enum class GpuClass(override val id: String) : Id { B("B"), C("C"), D("D"), UNKNOWN("unknown") }

/** gfx.json "classes": patterns per class (checked D, C, B as listed), the RAM floor, unknown's start. */
class ClassTable(val list: List<Entry>, val ramMinMb: Long, val unknownStart: Preset) {
    class Entry(val cls: GpuClass, val start: Preset, val match: List<Regex>)

    /** The preset Auto starts from; never [Preset.ULTRA] (only by hand). */
    fun start(cls: GpuClass): Preset =
        (list.firstOrNull { it.cls == cls }?.start ?: unknownStart).let { if (it == Preset.ULTRA || it == Preset.AUTO) Preset.HIGH else it }

    companion object {
        fun fromJson(o: JSONObject): ClassTable {
            val a = o.getJSONArray("list")
            val list = (0 until a.length()).map { i ->
                val e = a.getJSONObject(i)
                val m = e.getJSONArray("match")
                Entry(
                    idOf<GpuClass>(e.getString("id")) ?: error("gfx.json: class ${e.getString("id")}"),
                    idOf<Preset>(e.getString("start")) ?: Preset.MID,
                    (0 until m.length()).map { Regex(m.getString(it), RegexOption.IGNORE_CASE) },
                )
            }
            return ClassTable(list, o.optLong("ramMinMb", 1536), idOf<Preset>(o.optString("unknown")) ?: Preset.MID)
        }
    }
}

object DeviceClass {
    /** What [probe] found: the GPU's GL_RENDERER, the RAM, Android's low-RAM flag. */
    data class Probe(val renderer: String, val ramMb: Long, val lowRam: Boolean)

    /**
     * Pure: the class of [p] by [t]. Low RAM (the flag or under the floor) is [GpuClass.D]
     * whatever the GPU; then the first class whose pattern finds itself in the renderer; else
     * [GpuClass.UNKNOWN].
     */
    fun classify(p: Probe, t: ClassTable): GpuClass {
        if (p.lowRam || (p.ramMb in 1 until t.ramMinMb)) return GpuClass.D
        return t.list.firstOrNull { e -> e.match.any { it.containsMatchIn(p.renderer) } }?.cls ?: GpuClass.UNKNOWN
    }

    /**
     * The stored result (DataStore `gfx_class`): the class, the build fingerprint it was measured
     * on, and the renderer string (for the settings snapshot and the graphics test).
     */
    data class Stored(val cls: GpuClass, val fingerprint: String, val renderer: String) {
        /** Still valid on a build with [fingerprint]. */
        fun validFor(fingerprint: String) = this.fingerprint == fingerprint

        fun encode(): String = JSONObject().put("cls", cls.id).put("fp", fingerprint).put("gl", renderer).toString()

        companion object {
            /** Null: nothing stored, or text that is not a [Stored]. */
            fun decode(s: String?): Stored? = try {
                if (s.isNullOrBlank()) null else JSONObject(s).let { o ->
                    idOf<GpuClass>(o.optString("cls"))?.let { Stored(it, o.optString("fp"), o.optString("gl")) }
                }
            } catch (_: Exception) { null }
        }
    }

    /**
     * Android: GL_RENDERER from a throwaway 1×1 pbuffer EGL context (ES 2, any device has it),
     * the RAM and the low-RAM flag. Blocking, a few ms; call it off the main thread, once
     * (the result is [Stored]). An EGL failure gives an empty renderer (class unknown or by RAM).
     */
    fun probe(ctx: android.content.Context): Probe {
        val am = ctx.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        return Probe(renderer(), mi.totalMem / (1024 * 1024), am.isLowRamDevice)
    }

    private fun renderer(): String {
        val egl = android.opengl.EGL14.eglGetDisplay(android.opengl.EGL14.EGL_DEFAULT_DISPLAY)
        if (egl == android.opengl.EGL14.EGL_NO_DISPLAY) return ""
        val v = IntArray(2)
        if (!android.opengl.EGL14.eglInitialize(egl, v, 0, v, 1)) return ""
        var surface = android.opengl.EGL14.EGL_NO_SURFACE
        var context = android.opengl.EGL14.EGL_NO_CONTEXT
        try {
            val cfgs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val n = IntArray(1)
            val attrs = intArrayOf(
                android.opengl.EGL14.EGL_RENDERABLE_TYPE, android.opengl.EGL14.EGL_OPENGL_ES2_BIT,
                android.opengl.EGL14.EGL_SURFACE_TYPE, android.opengl.EGL14.EGL_PBUFFER_BIT, android.opengl.EGL14.EGL_NONE,
            )
            if (!android.opengl.EGL14.eglChooseConfig(egl, attrs, 0, cfgs, 0, 1, n, 0) || n[0] == 0) return ""
            context = android.opengl.EGL14.eglCreateContext(egl, cfgs[0], android.opengl.EGL14.EGL_NO_CONTEXT,
                intArrayOf(android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, android.opengl.EGL14.EGL_NONE), 0)
            surface = android.opengl.EGL14.eglCreatePbufferSurface(egl, cfgs[0],
                intArrayOf(android.opengl.EGL14.EGL_WIDTH, 1, android.opengl.EGL14.EGL_HEIGHT, 1, android.opengl.EGL14.EGL_NONE), 0)
            if (!android.opengl.EGL14.eglMakeCurrent(egl, surface, surface, context)) return ""
            return android.opengl.GLES20.glGetString(android.opengl.GLES20.GL_RENDERER).orEmpty()
        } catch (_: Exception) {
            return ""
        } finally {
            android.opengl.EGL14.eglMakeCurrent(egl, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_SURFACE, android.opengl.EGL14.EGL_NO_CONTEXT)
            if (surface != android.opengl.EGL14.EGL_NO_SURFACE) android.opengl.EGL14.eglDestroySurface(egl, surface)
            if (context != android.opengl.EGL14.EGL_NO_CONTEXT) android.opengl.EGL14.eglDestroyContext(egl, context)
            // no eglTerminate: the display is the process's, and Filament's engine may be on it
        }
    }
}
