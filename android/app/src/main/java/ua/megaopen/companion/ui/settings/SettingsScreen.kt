package ua.megaopen.companion.ui.settings

import androidx.compose.runtime.Composable
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.settings.pages.AlertsVoicePage
import ua.megaopen.companion.ui.settings.pages.BoardPage
import ua.megaopen.companion.ui.settings.pages.CarBehaviourPage
import ua.megaopen.companion.ui.settings.pages.CarLookPage
import ua.megaopen.companion.ui.settings.pages.ConnectionPage
import ua.megaopen.companion.ui.settings.pages.OverviewSetsPage
import ua.megaopen.companion.ui.settings.pages.PermissionsPage
import ua.megaopen.companion.ui.settings.pages.TyresPage
import ua.megaopen.companion.ui.settings.pages.UpdatesPage
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.ListDetail
import ua.megaopen.companion.ui.shell.ListEntry
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * The Settings section (architecture §3.8): the list of [SettingsPage]s and the open one
 * ([ListDetail]). AppShell calls it with the address's page (null: none open); the
 * signature `SettingsScreen(graph, page)` is the shell's contract. In wave 1 only P04
 * changes this file (the «Режим розробника» row in the footer, the badges).
 */
@Composable
fun SettingsScreen(graph: AppGraph, page: SettingsPage?) {
    val nav = LocalNav.current
    ListDetail(
        entries = SettingsPage.entries.map { ListEntry(it, title(it)) },
        selected = page,
        onSelect = { nav.go(Dest.Settings(it)) },
    ) { p ->
        when (p) {
            SettingsPage.Connection -> ConnectionPage(graph)
            SettingsPage.AlertsVoice -> AlertsVoicePage(graph)
            SettingsPage.Tyres -> TyresPage(graph)
            SettingsPage.CarLook -> CarLookPage(graph)
            SettingsPage.CarBehaviour -> CarBehaviourPage(graph)
            SettingsPage.OverviewSets -> OverviewSetsPage(graph)
            SettingsPage.Updates -> UpdatesPage(graph)
            SettingsPage.Permissions -> PermissionsPage(graph)
            SettingsPage.Board -> BoardPage(graph)
        }
    }
}

/** A page's name, as the list and the page's header say it. */
fun title(p: SettingsPage): Int = when (p) {
    SettingsPage.Connection -> R.string.page_connection
    SettingsPage.AlertsVoice -> R.string.page_alerts
    SettingsPage.Tyres -> R.string.page_tyres
    SettingsPage.CarLook -> R.string.page_car_look
    SettingsPage.CarBehaviour -> R.string.page_car_behaviour
    SettingsPage.OverviewSets -> R.string.page_overview_sets
    SettingsPage.Updates -> R.string.page_updates
    SettingsPage.Permissions -> R.string.page_permissions
    SettingsPage.Board -> R.string.page_board
}
