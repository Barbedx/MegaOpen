package ua.megaopen.companion.ui.settings.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.launch
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/*
 * What every Settings page shares (package P04): the page's column, a group's heading, the
 * write and the link to the Permissions page.
 */

/** A Settings page: a scrolling column at the page's margins, the rows touching (each is ≥ Dimens.Row). */
@Composable
internal fun SettingsColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Dimens.Pad, vertical = Dimens.Gap),
        content = content)
}

/** A group's title, with a line above it unless [first]. */
@Composable
internal fun Heading(text: String, first: Boolean = false) {
    if (!first) HorizontalDivider(Modifier.padding(top = Dimens.Gap))
    Text(text.uppercase(), color = Palette.InkDim, fontSize = Dimens.Label,
        modifier = Modifier.padding(top = if (first) Dimens.Gap else Dimens.Group, bottom = Dimens.Gap))
}

/** A note under a group, not a row. */
@Composable
internal fun PageNote(text: String) {
    Text(text, color = Palette.Muted, fontSize = Dimens.Label, modifier = Modifier.padding(vertical = Dimens.Gap))
}

/**
 * A change, written at once (architecture §2.6): in the app's scope, so leaving the page
 * never cancels a write half way.
 */
internal fun AppGraph.save(block: suspend Settings.() -> Unit) {
    scope.launch { settings.block() }
}

/** The car's look and behaviour: one [CarLook], written whole. */
internal fun AppGraph.saveCar(l: CarLook) = save { setCar(l) }

/** One of [all] as radio rows, each a whole Dimens.Row target: for choices whose words are long. */
@Composable
internal fun <E> RadioRows(label: String, all: List<Pair<E, String>>, cur: E, pick: (E) -> Unit) {
    Text(label, color = Palette.Ink, fontSize = Dimens.Body, modifier = Modifier.padding(top = Dimens.Gap))
    Column(Modifier.selectableGroup()) {
        for ((e, name) in all) {
            Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row)
                .selectable(selected = e == cur, role = Role.RadioButton, onClick = { pick(e) }),
                verticalAlignment = Alignment.CenterVertically) {
                RadioButton(selected = e == cur, onClick = null)
                Spacer(Modifier.width(Dimens.Gap))
                Text(name, color = Palette.Ink, fontSize = Dimens.Body)
            }
        }
    }
}

/**
 * A missing permission, said where it matters, with the way to the Permissions page (the
 * only screen that asks, architecture §4.6).
 */
@Composable
internal fun PermissionLink(text: String) {
    val nav = LocalNav.current
    StatusRow(text, RowState.Warn, action = stringResource(R.string.set_to_permissions)) {
        nav.go(Dest.Settings(SettingsPage.Permissions))
    }
}

/** Spacing between groups of buttons in one row. */
internal val ButtonGap = Arrangement.spacedBy(Dimens.Gap)
