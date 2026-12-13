package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.ui.BoardScreen

/** Settings › Board (architecture §3.8): the board's own web page, whole (BoardScreen's WebView). */
@Composable
fun BoardPage(graph: AppGraph) {
    BoardScreen(graph)
}
