package ua.megaopen.companion.ui.shell

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette

/**
 * One row of a [ListDetail] list: [page] is what [ListDetail]'s `onSelect` and `content`
 * get; [badge] an optional mark at the row's end (Settings: «⬆» on Updates, «⚠» on
 * Permissions, mockup 5).
 */
class ListEntry<P>(val page: P, @StringRes val title: Int, val badge: (@Composable () -> Unit)? = null)

/**
 * «List — page» for Settings and Service (architecture §3.8, §3.9).
 *
 * Two columns (the list at [Dimens.ListWidth], the page beside it) when the shell is on a
 * rail, the page has no scene ([LocalShell] stage is None) and there is room
 * ([Dimens.TwoPaneMinWidth]); with nothing [selected] the first entry's page shows there.
 * Otherwise one column: the list alone while nothing is [selected], else the page under a
 * header with «back» ([LocalNav] back) and its title. [footer] goes under the list (P04:
 * «Режим розробника»).
 *
 * [content] draws a page and scrolls by itself (ua.megaopen.companion.ui.Page does).
 */
@Composable
fun <P> ListDetail(
    entries: List<ListEntry<P>>,
    selected: P?,
    onSelect: (P) -> Unit,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable (P) -> Unit,
) {
    val frame = LocalShell.current
    val nav = LocalNav.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val two = frame.layout == OverviewLayout.Rail && frame.stage == StageSlot.None && maxWidth >= Dimens.TwoPaneMinWidth
        if (two) {
            val shown = selected ?: entries.firstOrNull()?.page
            Row(Modifier.fillMaxSize()) {
                EntryList(entries, shown, onSelect, footer, Modifier.width(Dimens.ListWidth).fillMaxHeight())
                Box(Modifier.weight(1f).fillMaxHeight()) { if (shown != null) content(shown) }
            }
        } else if (selected == null) {
            EntryList(entries, null, onSelect, footer, Modifier.fillMaxSize())
        } else {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { nav.back() }, modifier = Modifier.heightIn(min = Dimens.Row).width(Dimens.Row)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.shell_back))
                    }
                    Text(entries.firstOrNull { it.page == selected }?.let { stringResource(it.title) }.orEmpty(),
                        color = Palette.Ink, fontSize = Dimens.Title, style = MaterialTheme.typography.titleMedium)
                }
                Box(Modifier.weight(1f).fillMaxWidth()) { content(selected) }
            }
        }
    }
}

@Composable
private fun <P> EntryList(
    entries: List<ListEntry<P>>, shown: P?, onSelect: (P) -> Unit,
    footer: (@Composable ColumnScope.() -> Unit)?, modifier: Modifier,
) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(vertical = Dimens.Gap)) {
        for (e in entries) {
            val on = e.page == shown
            Row(
                Modifier.fillMaxWidth().heightIn(min = Dimens.Row)
                    .background(if (on) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                    .clickable(role = Role.Button) { onSelect(e.page) }
                    .padding(horizontal = Dimens.Pad),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(e.title), color = Palette.Ink, fontSize = Dimens.Body, modifier = Modifier.weight(1f))
                e.badge?.invoke()
                Spacer(Modifier.width(Dimens.Gap))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Palette.InkDim)
            }
        }
        if (footer != null) {
            HorizontalDivider(Modifier.padding(vertical = Dimens.Gap))
            Column(Modifier.padding(horizontal = Dimens.Pad), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) { footer() }
        }
    }
}

/** A page not built yet: the line «ще не перенесено» (the stubs of package P01). */
@Composable
fun NotMovedYet() {
    Box(Modifier.fillMaxSize().padding(Dimens.Pad), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.shell_not_moved), color = Palette.InkDim, fontSize = Dimens.Body)
    }
}
