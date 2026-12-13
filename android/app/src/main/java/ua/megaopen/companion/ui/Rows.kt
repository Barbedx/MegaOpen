package ua.megaopen.companion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/*
 * The settings' rows, for every page of Settings and Service (architecture §2: a row at
 * least Dimens.Row tall, text from Dimens.Label up). Copied from the old car settings sheet's private
 * Choice / PctChoice / Swatch, which go with it in P07. A row takes words, not ids: the
 * page calls stringResource.
 */

/** A row's label over its control, and an optional note under it. */
@Composable
private fun Labelled(label: String, note: String?, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap),
        verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        Text(label, color = Palette.Ink, fontSize = Dimens.Body)
        content()
        if (note != null) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
    }
}

/** One of [all], as chips: [name] says each (a word, from stringResource), [pick] gets the tapped one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <E> ChoiceRow(label: String, all: List<E>, cur: E, name: @Composable (E) -> String, note: String? = null, pick: (E) -> Unit) {
    Labelled(label, note) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
            all.forEach { e ->
                FilterChip(selected = e == cur, onClick = { pick(e) }, label = { Text(name(e), fontSize = Dimens.Label) },
                    modifier = Modifier.heightIn(min = 48.dp))
            }
        }
    }
}

/** A choice among percentages ("80 %"). */
@Composable
fun PctRow(label: String, all: List<Int>, cur: Int, note: String? = null, pick: (Int) -> Unit) =
    ChoiceRow(label, all, cur, { "$it %" }, note, pick)

/** A switch with its label (and a note), the whole row a target. */
@Composable
fun ToggleRow(label: String, on: Boolean, note: String? = null, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row)
        .clickable(role = Role.Switch) { set(!on) }.padding(vertical = Dimens.Gap),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Palette.Ink, fontSize = Dimens.Body)
            if (note != null) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
        }
        Spacer(Modifier.width(Dimens.Gap))
        Switch(checked = on, onCheckedChange = null)
    }
}

/** A colour to pick: a circle, ringed when [on], its [name] under it. [color] is an sRGB int (CarLook.PALETTE). */
@Composable
fun Swatch(name: String, color: Int, on: Boolean, pick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.semantics { selected = on; role = Role.RadioButton }.clickable { pick() }.padding(4.dp)) {
        Box(Modifier.size(Dimens.Swatch).background(Color(color), CircleShape)
            .border(if (on) 3.dp else 1.dp, if (on) SELECTED else Color(0x33FFFFFF), CircleShape))
        Text(name, fontSize = Dimens.Label, color = Palette.InkDim)
    }
}

/** A row of [Swatch]es: [all] is (name, sRGB) as CarLook.PALETTE / RIMS. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SwatchRow(label: String, all: List<Pair<String, Int>>, cur: Int, pick: (Int) -> Unit) {
    Labelled(label, null) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap), verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
            all.forEach { (name, c) -> Swatch(name, c, cur == c) { pick(c) } }
        }
    }
}

/** A label (and a note) with one button at its end. */
@Composable
fun ActionRow(label: String, action: String, note: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = Palette.Ink, fontSize = Dimens.Body)
            if (note != null) Text(note, color = Palette.Muted, fontSize = Dimens.Label)
        }
        Spacer(Modifier.width(Dimens.Gap))
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(action, fontSize = Dimens.Label)
        }
    }
}

/** A state for [StatusRow]: its colour and mark (always with a word beside it). */
enum class RowState(val color: Color) {
    Ok(Palette.Ok), Warn(Palette.Warn), Bad(Palette.Bad), Idle(Palette.Muted)
}

/**
 * A state: a coloured mark, the [label], the state in words ([text]) and, when given, one
 * button ([action], [onAction]): the Permissions page («⚠ Over other apps … [Allow]»).
 */
@Composable
fun StatusRow(label: String, state: RowState, text: String? = null, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(when (state) {
            RowState.Ok -> Icons.Filled.CheckCircle
            RowState.Bad -> Icons.Filled.Error
            else -> Icons.Filled.Warning
        }, contentDescription = null, tint = state.color, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(Dimens.Gap * 1.5f))
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { if (text != null) contentDescription = "$label: $text" }) {
            Text(label, color = Palette.Ink, fontSize = Dimens.Body)
            if (text != null) Text(text, color = state.color, fontSize = Dimens.Label)
        }
        if (action != null && onAction != null) {
            Spacer(Modifier.width(Dimens.Gap))
            OutlinedButton(onClick = onAction, modifier = Modifier.heightIn(min = 48.dp)) { Text(action, fontSize = Dimens.Label) }
        }
    }
}

/** The ring of a picked swatch (the old car settings sheet's blue). */
private val SELECTED = Color(0xFF3D7BFF)
