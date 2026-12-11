package ua.megaopen.companion.service

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.roundToInt
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.FilamentCarView
import ua.megaopen.carview.Quality
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarActivity
import ua.megaopen.companion.car.CarChips
import ua.megaopen.companion.car.CarFeed
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.car.LinkBadgeView
import ua.megaopen.companion.itpms.ItpmsAuto
import ua.megaopen.companion.car.RoundButton
import ua.megaopen.companion.ui.CompanionTheme

/** Which half of the screen the side panel takes. */
enum class PanelSide { LEFT, RIGHT }

/** The side panel's decisions, apart from the window (tested on the JVM). */
object SidePanelRules {
    /** The setting ([CarLook.sidePanel]) as a side; null: off. */
    fun side(key: String): PanelSide? = when (key) {
        "left" -> PanelSide.LEFT
        "right" -> PanelSide.RIGHT
        else -> null
    }

    /** On screen: a side chosen, "display over other apps" granted, and the car screen not showing the car itself. */
    fun shown(side: PanelSide?, allowed: Boolean, carScreen: Boolean) = side != null && allowed && !carScreen

    /** The panel's width: [parts] 3 a third of the screen (the default, a phone upright), 2 a half. */
    fun width(screenW: Int, parts: Int) = screenW / (if (parts == 2) 2 else 3)

    /** The tyre line: [wheels] are 0…3 (FL, FR, RL, RR) for [Kind.WATCH] / [Kind.LOW]. */
    data class Tyres(val kind: Kind, val pct: Int = 0, val wheels: List<Int> = emptyList()) {
        enum class Kind { NONE, LEARNING, OK, WATCH, LOW }
    }

    /** The app's tyre check (ItpmsAuto) in one line: the worst wheels win. */
    fun tyres(v: ItpmsAuto.View?): Tyres {
        if (v == null) return Tyres(Tyres.Kind.NONE)
        if (v.learned < 1.0) return Tyres(Tyres.Kind.LEARNING, pct = (v.learned * 100).toInt())
        val low = v.state.indices.filter { v.state[it] == ItpmsAuto.State.LOW }
        if (low.isNotEmpty()) return Tyres(Tyres.Kind.LOW, wheels = low)
        val watch = v.state.indices.filter { v.state[it] == ItpmsAuto.State.WATCH }
        if (watch.isNotEmpty()) return Tyres(Tyres.Kind.WATCH, wheels = watch)
        return Tyres(Tyres.Kind.OK)
    }
}

/**
 * The car as a panel over a third (or a half) of the screen, left or right, beside the
 * launcher or the player (owner, 2026-12-11: "upright, to drive", the screen
 * "split in two"): the speed, the link badge, the 3D car as on the car screen
 * (the doors), the chips (the handbrake, lamps) and the tyre check, all from the
 * app's one stream (CarFeed.frames). An overlay window, like [DoorWindow]: it
 * works the same on the head unit and in BlueStacks, which show one app and one
 * small PiP. The window is only as wide as the panel and takes no focus, so a
 * touch outside it goes to the app underneath; a touch on the car (or the button)
 * opens the car screen. Needs "display over other apps". Main thread only.
 */
class SidePanel(private val ctx: Context, private val graph: AppGraph) {
    private val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private var root: ComposeView? = null
    private var owner: WindowOwner? = null
    private var side: PanelSide? = null
    private var look: CarLook? = null
    private var parts = 0

    /** The panel is on screen (the door window then stays away: the panel shows the doors). */
    val showing get() = root != null

    /** On [s]'s half, with the car in [l]'s look; moved or rebuilt when either changed. */
    fun show(s: PanelSide, l: CarLook) {
        // only what the car looks like: the other switches never rebuild it
        val bodyLook = l.copy(sidePanel = "", sideParts = 3, demo = false, doorWindow = true, pipTall = false, autoPip = true, showFps = true)
        if (root != null && look != bodyLook) remove()
        val r = root
        if (r != null) {
            if (s != side || l.sideParts != parts) {
                side = s; parts = l.sideParts
                try { wm.updateViewLayout(r, params(s, parts)) } catch (_: Exception) {}
            }
            return
        }
        make(s, bodyLook, l.sideParts)
    }

    fun remove() {
        val r = root ?: return
        root = null; side = null; look = null
        try { wm.removeView(r) } catch (_: Exception) {}
        owner?.destroy(); owner = null
    }

    private fun params(s: PanelSide, parts: Int) = WindowManager.LayoutParams(
        SidePanelRules.width(ctx.resources.displayMetrics.widthPixels, parts),
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        // not focusable implies not touch-modal: a touch outside the panel goes to the app under it;
        // laid out between the status and the navigation bars (no FLAG_LAYOUT_IN_SCREEN)
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = (if (s == PanelSide.LEFT) Gravity.START else Gravity.END) or Gravity.TOP
    }

    private fun make(s: PanelSide, l: CarLook, n: Int) {
        if (!AlertWindow.allowed(ctx)) return
        val car = FilamentCarView(ctx).apply {
            model = when (l.body) { "sedan" -> CarModel.MEGANE_SEDAN; "cc" -> CarModel.MEGANE_CC_OPEN; else -> CarModel.MEGANE_ESTATE }
            quality = if (l.quality == Quality.HIGH) Quality.MID else l.quality
            paint(l.paint, l.finish, l.rims)
            lampTint(l.head, l.position)
        }
        val o = WindowOwner()
        val v = ComposeView(ctx).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setContent { CompanionTheme { Panel(car) } }
        }
        try {
            wm.addView(v, params(s, n))
            root = v; owner = o; side = s; look = l; parts = n
        } catch (_: Exception) {
            o.destroy()      // the permission was taken back between the check and here
        }
    }

    private fun openCarScreen() {
        ctx.startActivity(Intent(ctx, CarActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    @Composable
    private fun Panel(car: FilamentCarView) {
        val f by graph.car.frames.collectAsStateWithLifecycle()
        val tyres by graph.tyres.collectAsStateWithLifecycle()
        val frame = f
        SideEffect { frame?.let { car.set(it.state) } }
        // a narrow upright column, like a phone: each thing on its own row, nothing side by side but the top bar
        Column(Modifier.fillMaxSize().background(Color(0xFF0B0C0F)).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                LinkBadgeView(frame?.link ?: CarFeed.Link(), frame?.atMs ?: System.currentTimeMillis())
                Spacer(Modifier.weight(1f))
                RoundButton({ openCarScreen() }) { Icon(Icons.Filled.OpenInFull, stringResource(R.string.side_open)) }
            }
            Row(verticalAlignment = Alignment.Bottom) {
                Text(frame?.state?.speedKmh?.roundToInt()?.toString() ?: "–", color = Color.White,
                    fontWeight = FontWeight.Light, fontSize = 72.sp)
                Text(" " + stringResource(R.string.car_kmh), color = Color(0xFF9AA1AB), fontSize = 18.sp,
                    modifier = Modifier.padding(bottom = 14.dp))
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { car }, modifier = Modifier.fillMaxSize())
                // the car takes no gestures here: a touch opens the car screen
                Box(Modifier.fillMaxSize().clickable { openCarScreen() })
            }
            if (frame != null) CarChips(frame.state, frame.values, false, Modifier.fillMaxWidth())
            TyreLine(SidePanelRules.tyres(tyres), Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }


    @Composable
    private fun TyreLine(t: SidePanelRules.Tyres, modifier: Modifier) {
        val names = listOf(R.string.side_fl, R.string.side_fr, R.string.side_rl, R.string.side_rr).map { stringResource(it) }
        val wheels = t.wheels.joinToString(", ") { names[it] }
        val (text, c) = when (t.kind) {
            SidePanelRules.Tyres.Kind.NONE -> stringResource(R.string.tel_nodata) to Color(0xFF7D8490)
            SidePanelRules.Tyres.Kind.LEARNING -> stringResource(R.string.tel_learning, t.pct) to Color(0xFF9AA1AB)
            SidePanelRules.Tyres.Kind.OK -> stringResource(R.string.tel_ok) to Color(0xFF81C784)
            SidePanelRules.Tyres.Kind.WATCH -> stringResource(R.string.tel_check) + ": " + wheels to Color(0xFFFFD54F)
            SidePanelRules.Tyres.Kind.LOW -> stringResource(R.string.tel_low) + ": " + wheels to Color(0xFFF18A59)
        }
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(stringResource(R.string.side_tyres), color = Color(0xFF7D8490), fontSize = 13.sp)
            Text(text, color = c, fontSize = 18.sp)
        }
    }

    /** A window's own lifecycle and saved state: Compose needs both, a service gives neither. */
    private class WindowOwner : SavedStateRegistryOwner {
        private val reg = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = reg
        override val savedStateRegistry get() = saved.savedStateRegistry

        init {
            saved.performAttach()
            saved.performRestore(null)
            reg.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() { reg.currentState = Lifecycle.State.DESTROYED }
    }
}
