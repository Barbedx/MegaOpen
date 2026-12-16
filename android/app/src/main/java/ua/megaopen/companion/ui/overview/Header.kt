package ua.megaopen.companion.ui.overview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.update.UpdateState
import ua.megaopen.companion.update.ready

/** The update mark for [u]: nothing, «ready», or a run's progress (0..1, null when it cannot be told). */
sealed interface UpdateMark {
    data object Ready : UpdateMark
    data class Running(val fraction: Float?) : UpdateMark

    companion object {
        fun of(u: UpdateState): UpdateMark? = when {
            u.ready -> Ready
            u is UpdateState.Running -> Running(u.percent?.let { it / 100f })
            else -> null
        }
    }
}

/**
 * The indicator area's header (architecture §3.4): the set's name, [note] beside it (the tyres'
 * learning in portrait), the quick voice switch (the same `voiceOn` as Settings) and the
 * update mark, which leads to Settings › Updates. [target]: a button's size (Dimens.Target in
 * landscape, smaller in the portrait block).
 */
@Composable
fun Header(
    title: String,
    voiceOn: Boolean,
    setVoice: (Boolean) -> Unit,
    update: UpdateMark?,
    openUpdates: () -> Unit,
    target: Dp,
    modifier: Modifier = Modifier,
    note: String? = null,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), color = Palette.Ink, fontSize = Dimens.Title, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Box(Modifier.weight(1f).size(1.dp))
        if (note != null) Text(note, color = Palette.Warn, fontSize = Dimens.Label, maxLines = 1)
        HeaderActions(voiceOn, setVoice, update, openUpdates, target)
    }
}

/**
 * The header's buttons: the quick voice switch (the same `voiceOn` as Settings) and the update mark,
 * which leads to Settings › Updates. Also the compact overview's, at the top of its right column
 * (it has no header). [target]: a button's size.
 */
@Composable
fun HeaderActions(voiceOn: Boolean, setVoice: (Boolean) -> Unit, update: UpdateMark?, openUpdates: () -> Unit, target: Dp) {
        IconButton(onClick = { setVoice(!voiceOn) }, modifier = Modifier.size(target)) {
            Icon(if (voiceOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                stringResource(if (voiceOn) R.string.ov_voice_on else R.string.ov_voice_off),
                tint = if (voiceOn) Palette.Ink else Palette.Muted, modifier = Modifier.size(28.dp))
        }
        when (update) {
            null -> Unit
            UpdateMark.Ready -> IconButton(onClick = openUpdates, modifier = Modifier.size(target)) {
                Icon(Icons.Filled.SystemUpdate, stringResource(R.string.ov_update_ready), tint = Palette.Ok, modifier = Modifier.size(28.dp))
            }
            is UpdateMark.Running -> IconButton(onClick = openUpdates, modifier = Modifier.size(target)) {
                val desc = stringResource(R.string.ov_update_running)
                Box(contentAlignment = Alignment.Center) {
                    if (update.fraction != null) CircularProgressIndicator(progress = { update.fraction }, color = Palette.Ok, modifier = Modifier.size(28.dp))
                    else CircularProgressIndicator(color = Palette.Ok, modifier = Modifier.size(28.dp))
                    Icon(Icons.Filled.SystemUpdate, desc, tint = Palette.Ok, modifier = Modifier.size(14.dp))
                }
            }
        }
}
