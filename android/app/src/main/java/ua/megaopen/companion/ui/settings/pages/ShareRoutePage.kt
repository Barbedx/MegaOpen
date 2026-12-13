package ua.megaopen.companion.ui.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.route.NavApp
import ua.megaopen.companion.route.Ntfy
import ua.megaopen.companion.route.ShareRoute
import ua.megaopen.companion.settings.Settings
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.rememberClock
import java.text.DateFormat
import java.util.Date

/**
 * Settings › «Маршрут з телефону» (`share-route`, docs/design/share-route.md): the switch, the
 * stream's state, the topic (copy, a new one), the navigation app, the last route and what became
 * of it, and the iPhone Shortcut's steps with this head unit's address in them.
 */
@Composable
fun ShareRoutePage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()

    SettingsColumn {
        ToggleRow(stringResource(R.string.sr_on), s.routeOn, stringResource(R.string.sr_on_note)) { on -> graph.save { setRouteOn(on) } }
        if (s.routeOn) On(graph, s)
    }
}

@Composable
private fun On(graph: AppGraph, s: Settings.Values) {
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val link by graph.route.link.collectAsStateWithLifecycle()
    val last by graph.route.last.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    val installed = remember { ShareRoute.installed(ctx) }
    Column {
        // without it Android 10+ may refuse to bring the map up from the background
        if (Permissions.Kind.Overlay in perms.missing) PermissionLink(stringResource(R.string.sr_overlay_missing))
        LinkRow(link)

        val url = Ntfy.publishUrl(s.routeTopic)
        Heading(stringResource(R.string.sr_topic))
        SelectionContainer {
            Text(s.routeTopic, color = Palette.Ink, fontSize = Dimens.Body, fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(vertical = Dimens.Gap))
        }
        PageNote(stringResource(R.string.sr_topic_note))
        Row(horizontalArrangement = ButtonGap) {
            OutlinedButton(onClick = { clip.setText(AnnotatedString(url)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.sr_copy_url), fontSize = Dimens.Label)
            }
            OutlinedButton(onClick = { graph.save { newRouteTopic() } }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.sr_new_topic), fontSize = Dimens.Label)
            }
        }

        Heading(stringResource(R.string.sr_app))
        RadioRows(stringResource(R.string.sr_app_label), NavApp.entries.map { a -> a to appName(a, installed) }, NavApp.of(s.routeApp)) {
            graph.save { setRouteApp(it) }
        }

        Heading(stringResource(R.string.sr_last))
        LastRow(last)

        Heading(stringResource(R.string.sr_shortcut))
        val steps = listOf(
            stringResource(R.string.sr_step1), stringResource(R.string.sr_step2), stringResource(R.string.sr_step3, url),
            stringResource(R.string.sr_step4), stringResource(R.string.sr_step5), stringResource(R.string.sr_step6),
        )
        steps.forEachIndexed { i, t ->
            Text("${i + 1}. $t", color = Palette.Ink, fontSize = Dimens.Body, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
        }
        val all = steps.mapIndexed { i, t -> "${i + 1}. $t" }.joinToString("\n")
        Row(horizontalArrangement = ButtonGap, modifier = Modifier.padding(vertical = Dimens.Gap)) {
            OutlinedButton(onClick = { clip.setText(AnnotatedString(url)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.sr_copy_url), fontSize = Dimens.Label)
            }
            OutlinedButton(onClick = { clip.setText(AnnotatedString(all)) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.sr_copy_steps), fontSize = Dimens.Label)
            }
        }
        PageNote(stringResource(R.string.sr_shortcut_note))
    }
}

@Composable
private fun LinkRow(l: ShareRoute.Link) {
    val now = rememberClock()
    val (state, text) = when (l) {
        ShareRoute.Link.Off -> RowState.Idle to stringResource(R.string.sr_link_off)
        ShareRoute.Link.Connecting -> RowState.Idle to stringResource(R.string.sr_link_connecting)
        ShareRoute.Link.Listening -> RowState.Ok to stringResource(R.string.sr_link_listening)
        is ShareRoute.Link.Waiting -> RowState.Warn to
            stringResource(R.string.sr_link_waiting, ((l.at - now + 999) / 1000).coerceAtLeast(0), l.why)
    }
    StatusRow(stringResource(R.string.sr_link), state, text)
}

@Composable
private fun LastRow(l: ShareRoute.Last?) {
    if (l == null) {
        StatusRow(stringResource(R.string.sr_last_none), RowState.Idle)
        return
    }
    val at = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(l.at))
    val (state, text) = when (l.outcome) {
        ShareRoute.Outcome.Opened -> RowState.Ok to stringResource(R.string.sr_out_opened, l.detail)
        ShareRoute.Outcome.NoApp -> RowState.Bad to stringResource(R.string.sr_out_no_app)
        ShareRoute.Outcome.NotUnderstood -> RowState.Warn to stringResource(R.string.sr_out_unknown, l.what + (if (l.detail.isEmpty()) "" else " · " + l.detail))
    }
    val what = if (l.outcome == ShareRoute.Outcome.NotUnderstood) at else "$at · ${l.source} · ${l.what}"
    StatusRow(what, state, text)
}

@Composable
private fun appName(a: NavApp, installed: Set<String>): String {
    val name = stringResource(when (a) {
        NavApp.Auto -> R.string.sr_app_auto
        NavApp.Google -> R.string.sr_app_google
        NavApp.Waze -> R.string.sr_app_waze
        NavApp.Geo -> R.string.sr_app_geo
    })
    val pkg = a.pkg ?: return name
    return name + " · " + stringResource(if (pkg in installed) R.string.sr_installed else R.string.sr_not_installed)
}
