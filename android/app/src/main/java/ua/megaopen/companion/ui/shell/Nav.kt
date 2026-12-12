package ua.megaopen.companion.ui.shell

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * How a screen moves, given by [AppShell] to everything under it as [LocalNav]: pages
 * keep the fixed signature `XxxPage(graph: AppGraph)` and lead elsewhere by address
 * (`LocalNav.current.go(Dest.Settings(SettingsPage.Permissions))`), never by calling
 * another section's code (architecture §5).
 */
interface Nav {
    /** Where the app is now. */
    val here: Dest

    /**
     * Open [dest]. Back from a page returns to its section's list; back from a section
     * returns to the overview. Going to the section you are in drops its open page.
     */
    fun go(dest: Dest)

    /** One step back (a page → its list → the overview); at the overview, nothing. */
    fun back()
}

/** The shell's [Nav]; outside an [AppShell] (a preview) it goes nowhere. */
val LocalNav = staticCompositionLocalOf<Nav> {
    object : Nav {
        override val here: Dest = Dest.START
        override fun go(dest: Dest) {}
        override fun back() {}
    }
}

/**
 * The frame the shell draws now: [layout] (rail or bar) and where the scene is ([stage]).
 * [ListDetail] reads it: two columns only on a rail with no scene on the page.
 */
data class ShellFrame(val layout: OverviewLayout, val stage: StageSlot)

val LocalShell = compositionLocalOf { ShellFrame(OverviewLayout.Bar, StageSlot.None) }
