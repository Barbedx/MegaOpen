package ua.megaopen.companion.ui.overview

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.ServicePage
import ua.megaopen.companion.ui.shell.SettingsPage

/** What the line says for [kind]. */
@StringRes
fun attentionText(kind: Attention.Kind): Int = when (kind) {
    Attention.Kind.NoCloudToken -> R.string.att_no_token
    Attention.Kind.NoBoard -> R.string.att_no_board
    Attention.Kind.Faults -> R.string.att_faults
    Attention.Kind.NoOverlay -> R.string.att_no_overlay
    Attention.Kind.NoMediaAccess -> R.string.att_no_media
    Attention.Kind.NoMic -> R.string.att_no_mic
    Attention.Kind.JournalPending -> R.string.att_journal
    Attention.Kind.CarNotScanned -> R.string.att_not_scanned
    Attention.Kind.UpdateReady -> R.string.att_update
}

/** A block's faults in words: those there now and those only stored; null for any other kind. */
@Composable
private fun faultsText(a: Attention): String? = when {
    a.kind != Attention.Kind.Faults -> null
    a.storedOnly -> stringResource(R.string.att_faults_stored, a.what, a.count)
    a.noLamp && a.count > a.now -> stringResource(R.string.att_faults_nolamp_stored, a.what, a.now, a.count - a.now)
    a.noLamp -> stringResource(R.string.att_faults_nolamp, a.what, a.now)
    a.count > a.now -> stringResource(R.string.att_faults_now_stored, a.what, a.now, a.count - a.now)
    else -> stringResource(R.string.att_faults, a.what, a.now)
}

/** Where the line leads, in words: the page's own name (strings_shell). */
@StringRes
fun destText(dest: Dest): Int = if (dest == Dest.Service(ServicePage.Link)) R.string.page_link
else if (dest == Dest.Service(ServicePage.Diagnostics)) R.string.page_diagnostics else when ((dest as? Dest.Settings)?.page) {
    SettingsPage.Permissions -> R.string.page_permissions
    SettingsPage.Updates -> R.string.page_updates
    SettingsPage.Cloud -> R.string.cl_page
    else -> R.string.sec_settings
}

/**
 * The overview's action line (architecture §4.5): only while [a] is not null; the problem and
 * where to fix it, one tap away ([go]: to [Attention.dest]). [height]: Dimens.Target in landscape.
 * [narrow]: the compact overview's line at the bottom (#421, owner 2026-12-16: "помилку — знизу
 * однією лінією, бігущою"): one line at the label's size that runs when it is longer than the
 * room (a fault's name is read whole, never cut to «INJECTION: fault c…»), no page name before
 * the arrow.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AttentionLine(a: Attention?, go: (Attention) -> Unit, modifier: Modifier = Modifier, height: Dp = Dimens.Target, narrow: Boolean = false) {
    if (a == null) return
    // a fault there now in red; codes only stored (no lamp) in grey (owner 2026-12-20: «чого помилки показує, хоч нема ніяких?»)
    // red: the lamp, or a code there two minutes; yellow: there now, no lamp (form #514); grey: only stored
    val tone = when { a.storedOnly -> Palette.Muted; a.kind == Attention.Kind.Faults && a.red -> Palette.Bad; else -> Palette.Warn }
    Row(modifier.fillMaxWidth().heightIn(min = height)
        .background(tone.copy(alpha = 0.14f), RoundedCornerShape(12.dp))
        .clickable(role = Role.Button) { go(a) }
        .padding(horizontal = if (narrow) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (narrow) 6.dp else Dimens.Gap)) {
        Icon(Icons.Filled.Warning, null, tint = tone, modifier = Modifier.size(if (narrow) 20.dp else 24.dp))
        Text(faultsText(a) ?: stringResource(attentionText(a.kind)), color = Palette.Ink, fontSize = if (narrow) Dimens.Label else Dimens.Body, maxLines = 1,
            overflow = if (narrow) TextOverflow.Clip else TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).then(if (narrow) Modifier.basicMarquee(iterations = Int.MAX_VALUE) else Modifier))
        if (!narrow) Text(stringResource(destText(a.dest)), color = tone, fontSize = Dimens.Label, maxLines = 1)
        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = tone, modifier = Modifier.size(20.dp))
    }
}
