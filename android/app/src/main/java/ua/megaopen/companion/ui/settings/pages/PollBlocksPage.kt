package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.diag.poll.PollConfig
import ua.megaopen.companion.diag.poll.Poller
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.service.pages.sourceName

/**
 * Settings › «Опитування блоків» (owner 2026-12-17): each block the poller can read, «читати»
 * (Settings.pollOn; the engine and the climate on by default, the rest off) and, where the block
 * has them, its identities: VIN, part numbers (Settings.ids, off by default). Each change goes to
 * the settings log and the app's file; «Фонове читання» shows the same switches with their state.
 */
@Composable
fun PollBlocksPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val cfg by graph.poller.config.collectAsStateWithLifecycle()
    SettingsColumn {
        Heading(stringResource(R.string.pb_title), first = true)
        PageNote(stringResource(R.string.pb_note))
        for (id in PollConfig.IDS) {
            Heading(sourceName(id))
            ToggleRow(stringResource(R.string.pb_read), Poller.isOn(id, cfg, s.pollOn)) { v -> graph.save { setPollOn(id, v) } }
            val block = Poller.blockOf(id)
            if (block != null && Poller.readsIds(id))
                ToggleRow(stringResource(R.string.pb_ids), block in s.ids, stringResource(R.string.pb_ids_note)) { v -> graph.save { setIds(block, v) } }
        }
    }
}
