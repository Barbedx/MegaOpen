package ua.megaopen.companion.ui.service

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.service.pages.BackgroundPage
import ua.megaopen.companion.ui.service.pages.BeatPage
import ua.megaopen.companion.ui.service.pages.CanPage
import ua.megaopen.companion.ui.service.pages.RenScanPage
import ua.megaopen.companion.ui.service.pages.FogTestPage
import ua.megaopen.companion.ui.service.pages.GfxTestPage
import ua.megaopen.companion.ui.service.pages.JournalPage
import ua.megaopen.companion.ui.service.pages.LinkPage
import ua.megaopen.companion.ui.service.pages.ManualPage
import ua.megaopen.companion.ui.service.pages.MediaPage
import ua.megaopen.companion.ui.service.pages.SnapshotPage
import ua.megaopen.companion.ui.service.pages.TestAlertsPage
import ua.megaopen.companion.ui.service.pages.VoicePage
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.ListDetail
import ua.megaopen.companion.ui.shell.ListEntry
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.ServicePage

/**
 * The Service section (architecture §3.9): diagnostics, away from the driver's eyes.
 * [ServicePage.Manual] is listed only in developer mode (CarLook.dev); its address opens it
 * regardless. Leaving the manual page hands the car back to the board (CarFeed.manual = null),
 * whatever the page did. The signature `ServiceScreen(graph, page)` is the shell's contract.
 */
@Composable
fun ServiceScreen(graph: AppGraph, page: ServicePage?) {
    val nav = LocalNav.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    if (page == ServicePage.Manual) DisposableEffect(Unit) { onDispose { graph.car.manual.value = null } }
    ListDetail(
        entries = ServicePage.entries.filter { it != ServicePage.Manual || s.car.dev }.map { ListEntry(it, title(it)) },
        selected = page,
        onSelect = { nav.go(Dest.Service(it)) },
    ) { p ->
        when (p) {
            ServicePage.Journal -> JournalPage(graph)
            ServicePage.Link -> LinkPage(graph)
            ServicePage.Media -> MediaPage(graph)
            ServicePage.Beat -> BeatPage(graph)
            ServicePage.Can -> CanPage(graph)
            ServicePage.Background -> BackgroundPage(graph)
            ServicePage.Diagnostics -> RenScanPage(graph)
            ServicePage.TestAlerts -> TestAlertsPage(graph)
            ServicePage.FogTest -> FogTestPage(graph)
            ServicePage.Manual -> ManualPage(graph)
            ServicePage.Snapshot -> SnapshotPage(graph)
            ServicePage.Voice -> VoicePage(graph)
            ServicePage.GfxTest -> GfxTestPage(graph)
        }
    }
}

/** A page's name, as the list and the page's header say it. */
fun title(p: ServicePage): Int = when (p) {
    ServicePage.Journal -> R.string.page_journal
    ServicePage.Link -> R.string.page_link
    ServicePage.Media -> R.string.page_media
    ServicePage.Beat -> R.string.page_beat
    ServicePage.Can -> R.string.page_can
    ServicePage.Background -> R.string.page_background
    ServicePage.Diagnostics -> R.string.page_diagnostics
    ServicePage.TestAlerts -> R.string.page_test_alerts
    ServicePage.FogTest -> R.string.page_fog_test
    ServicePage.Manual -> R.string.page_manual
    ServicePage.Snapshot -> R.string.page_snapshot
    ServicePage.Voice -> R.string.page_voice
    ServicePage.GfxTest -> R.string.gfxtest_page
}
