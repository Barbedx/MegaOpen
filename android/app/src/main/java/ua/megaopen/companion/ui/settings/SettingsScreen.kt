package ua.megaopen.companion.ui.settings

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.settings.pages.AlertsVoicePage
import ua.megaopen.companion.ui.settings.pages.BoardPage
import ua.megaopen.companion.ui.settings.pages.CarBehaviourPage
import ua.megaopen.companion.ui.settings.pages.CarLookPage
import ua.megaopen.companion.ui.settings.pages.CloudPage
import ua.megaopen.companion.ui.settings.pages.ConnectionPage
import ua.megaopen.companion.ui.settings.pages.GraphicsManualPage
import ua.megaopen.companion.ui.settings.pages.GraphicsPage
import ua.megaopen.companion.ui.settings.pages.OverviewSetsPage
import ua.megaopen.companion.ui.settings.pages.PermissionsPage
import ua.megaopen.companion.ui.settings.pages.ShareRoutePage
import ua.megaopen.companion.ui.settings.pages.TyresPage
import ua.megaopen.companion.ui.settings.pages.UpdatesPage
import ua.megaopen.companion.ui.settings.pages.saveCar
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.ListDetail
import ua.megaopen.companion.ui.shell.ListEntry
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage
import ua.megaopen.companion.update.ready

/**
 * The Settings section (architecture §3.8): the list of [SettingsPage]s and the open one
 * ([ListDetail]). AppShell calls it with the address's page (null: none open); the
 * signature `SettingsScreen(graph, page)` is the shell's contract. The list marks Updates
 * when one is ready and Permissions when one is missing (mockup 5); a sub-page (SettingsPage.parent:
 * Graphics › Manual) is not listed but has its title when open; its last row is
 * «Режим розробника» (`car.dev`: Service's «Car by hand» and the fps counter).
 */
@Composable
fun SettingsScreen(graph: AppGraph, page: SettingsPage?) {
    val nav = LocalNav.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val update by graph.update.state.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    ListDetail(
        entries = SettingsPage.entries.filter { it.parent == null || it == page }.map { p ->
            ListEntry(p, title(p), badge = when {
                p == SettingsPage.Updates && update.ready -> UpdateBadge
                p == SettingsPage.Permissions && perms.missing.isNotEmpty() -> PermBadge
                else -> null
            })
        },
        selected = page,
        onSelect = { nav.go(Dest.Settings(it)) },
        footer = {
            ToggleRow(stringResource(R.string.set_dev), s.car.dev, stringResource(R.string.set_dev_note)) { on ->
                // off takes the demo drive with it
                graph.saveCar(s.car.copy(dev = on, demo = on && s.car.demo))
            }
        },
    ) { p ->
        when (p) {
            SettingsPage.Connection -> ConnectionPage(graph)
            SettingsPage.AlertsVoice -> AlertsVoicePage(graph)
            SettingsPage.Tyres -> TyresPage(graph)
            SettingsPage.CarLook -> CarLookPage(graph)
            SettingsPage.CarBehaviour -> CarBehaviourPage(graph)
            SettingsPage.Graphics -> GraphicsPage(graph)
            SettingsPage.GraphicsManual -> GraphicsManualPage(graph)
            SettingsPage.Screen -> ua.megaopen.companion.ui.settings.pages.ScreenPage(graph)
            SettingsPage.Map -> ua.megaopen.companion.ui.settings.pages.MapPage(graph)
            SettingsPage.OverviewSets -> OverviewSetsPage(graph)
            SettingsPage.Updates -> UpdatesPage(graph)
            SettingsPage.Cloud -> CloudPage(graph)
            SettingsPage.ShareRoute -> ShareRoutePage(graph)
            SettingsPage.Permissions -> PermissionsPage(graph)
            SettingsPage.Board -> BoardPage(graph)
        }
    }
}

private val UpdateBadge: @Composable () -> Unit = {
    Icon(Icons.Filled.SystemUpdate, stringResource(R.string.set_badge_update), tint = Palette.Ok)
}

private val PermBadge: @Composable () -> Unit = {
    Icon(Icons.Filled.Warning, stringResource(R.string.set_badge_perm), tint = Palette.Warn)
}

/** A page's name, as the list and the page's header say it. */
fun title(p: SettingsPage): Int = when (p) {
    SettingsPage.Connection -> R.string.page_connection
    SettingsPage.AlertsVoice -> R.string.page_alerts
    SettingsPage.Tyres -> R.string.page_tyres
    SettingsPage.CarLook -> R.string.page_car_look
    SettingsPage.CarBehaviour -> R.string.page_car_behaviour
    SettingsPage.Graphics -> R.string.gfx_page
    SettingsPage.GraphicsManual -> R.string.gfx_manual_page
    SettingsPage.Screen -> R.string.page_screen
    SettingsPage.Map -> R.string.map_page
    SettingsPage.OverviewSets -> R.string.page_overview_sets
    SettingsPage.Updates -> R.string.page_updates
    SettingsPage.Cloud -> R.string.cl_page
    SettingsPage.ShareRoute -> R.string.sr_page
    SettingsPage.Permissions -> R.string.page_permissions
    SettingsPage.Board -> R.string.page_board
}
