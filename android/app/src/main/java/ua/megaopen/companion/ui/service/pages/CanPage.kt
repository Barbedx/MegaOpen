package ua.megaopen.companion.ui.service.pages

import androidx.compose.runtime.Composable
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.canview.CanScreen

/** Service › CAN: the CAN view as it is (canview/CanScreen: the signals, what the board sends, the head unit's com.syu.ms). */
@Composable
fun CanPage(graph: AppGraph) {
    CanScreen(graph)
}
