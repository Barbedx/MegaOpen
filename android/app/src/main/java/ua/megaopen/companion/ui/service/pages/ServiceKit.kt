package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import ua.megaopen.companion.R
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/*
 * The Service pages' own pieces: a scrolling page, a group with its title, a line of text.
 * Sizes and colours from Dimens / Palette, no text under Dimens.Label (architecture §2).
 */

/** A Service page: scrolls by itself, the page's margins. */
@Composable
internal fun ServicePageColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Dimens.Pad),
        verticalArrangement = Arrangement.spacedBy(Dimens.Gap),
        content = content,
    )
}

/** A group of a page: a divider over every group but the first ([first]), its [title], then the rows. */
@Composable
internal fun Group(title: String, first: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    if (!first) HorizontalDivider(Modifier.padding(vertical = Dimens.Gap))
    Text(title, color = Palette.Ink, fontSize = Dimens.Title)
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.Gap / 2), content = content)
}

/** A line of a diagnostic: [main] lines in Ink at Body size, the rest as notes. */
@Composable
internal fun Line(text: String, main: Boolean = false, color: Color? = null) {
    Text(text, color = color ?: if (main) Palette.Ink else Palette.InkDim, fontSize = if (main) Dimens.Body else Dimens.Label)
}

/**
 * A permission this page needs and has not got: its name in a warning row and the way to
 * Settings › Permissions (the only screen with the permission buttons, architecture §4.6).
 */
@Composable
internal fun MissingPermission(kind: Permissions.Kind) {
    val nav = LocalNav.current
    StatusRow(stringResource(kind.title), RowState.Warn, stringResource(R.string.svc_perm_missing),
        action = stringResource(R.string.svc_perm_open)) { nav.go(Dest.Settings(SettingsPage.Permissions)) }
}
