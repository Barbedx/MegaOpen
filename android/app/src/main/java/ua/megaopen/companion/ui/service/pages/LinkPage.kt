package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.BuildConfig
import ua.megaopen.companion.R
import ua.megaopen.companion.board.BoardConnection
import ua.megaopen.companion.car.LinkBadgeView
import ua.megaopen.companion.link.LinkStats
import ua.megaopen.companion.link.UsbSeen
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.stateText
import ua.megaopen.companion.ui.usbText

/**
 * Service › Link: the way to the board in detail, the one place for it (audit §3: the badge
 * everywhere, the details only here). The connection and its badge, the firmware, the USB
 * link with its frame counters, every USB device the head unit sees, how
 * the menu was last opened (AppGraph.slotLine) and this app's version. Copied from
 * the old home screen's ways and the old More screen's diagnostics (link stats, USB devices).
 */
@Composable
fun LinkPage(graph: AppGraph) {
    val ctx = LocalContext.current
    val state by graph.connection.state.collectAsStateWithLifecycle()
    val usb by graph.usb.state.collectAsStateWithLifecycle()
    val usbSt by graph.usb.stats.collectAsStateWithLifecycle()
    val feed by graph.car.links.collectAsStateWithLifecycle()

    ServicePageColumn {
        Group(stringResource(R.string.svc_link_now), first = true) {
            Line(stateText(ctx, state), main = true)
            // The same badge as on the car screen: the way in and how long ago the board answered the car feed.
            LinkBadgeView(feed, System.currentTimeMillis(),
                Modifier.padding(vertical = Dimens.Gap / 2))
            val fw = (state as? BoardConnection.State.Usb)?.fw.orEmpty()
            Line(if (fw.isNotEmpty()) stringResource(R.string.home_fw, fw) else stringResource(R.string.svc_fw_none))
        }

        Group(stringResource(R.string.svc_link_usb)) {
            Line(usbText(ctx, usb), main = true)
            Stats(usbSt)
        }

        Group(stringResource(R.string.diag_usb_seen)) { UsbDevices(graph) }

        Group(stringResource(R.string.svc_link_app)) {
            // A plain field (AppGraph.slotLine), set when the menu opens: read on each composition.
            Line(graph.slotLine.ifEmpty { stringResource(R.string.svc_slot_none) })
            Line(stringResource(R.string.diag_about, BuildConfig.VERSION_NAME, BuildConfig.RELEASES_REPO))
        }
    }
}

/** The link's counters, and its last error when there was one. */
@Composable
private fun Stats(st: LinkStats) {
    Line(stringResource(R.string.diag_link_stats, st.rxFrames, st.txFrames, st.bad, st.requests, st.failures))
    if (st.lastError.isNotEmpty()) Line(stringResource(R.string.diag_last_error, st.lastError), color = Palette.Warn)
}

// Every USB device the head unit sees (UsbSeen), the board marked, and what
// came and went: the board missing while a phone in the same cable and port
// shows up says the port works and the board, its cable or its power does not.
@Composable
private fun UsbDevices(graph: AppGraph) {
    val seen by graph.usbSeen.devices.collectAsStateWithLifecycle()
    val log by graph.usbSeen.log.collectAsStateWithLifecycle()
    val noName = stringResource(R.string.diag_usb_noname)
    val label = { d: UsbSeen.Dev -> d.name.ifEmpty { noName } }
    if (seen.isEmpty()) Line(stringResource(R.string.diag_usb_seen_none))
    seen.forEach { d ->
        Line(stringResource(if (d.ours) R.string.diag_usb_dev_ours else R.string.diag_usb_dev, label(d), d.id, d.classText),
            main = d.ours)
    }
    when {
        seen.any { it.rom } -> Line(stringResource(R.string.diag_usb_rom), color = Palette.Warn)
        seen.isNotEmpty() && seen.none { it.ours } -> Line(stringResource(R.string.diag_usb_others), color = Palette.Warn)
    }
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    log.asReversed().forEach { e ->
        Line(stringResource(if (e.came) R.string.diag_usb_came else R.string.diag_usb_went,
            clock.format(Date(e.atMs)), label(e.dev), e.dev.id))
    }
}
