package ua.megaopen.companion.ui.overview

import androidx.compose.runtime.Composable
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.ui.HomeScreen
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * The overview's indicator area (architecture §3.4): the deck of block sets, the action
 * line ([AppGraph.attention]), the track. The shell puts the scene beside it on a rail
 * (StageSlot.Side) and under it on a bar (StageSlot.Under: the scene fills the area and
 * this screen lies over it, compact and semi-transparent, touches only on its cards; read
 * LocalShell to tell). Stub of package P01: the old Home screen. Filled by P06.
 */
@Composable
fun OverviewScreen(graph: AppGraph) {
    val nav = LocalNav.current
    HomeScreen(graph, openBoard = { nav.go(Dest.Settings(SettingsPage.Board)) })
}
