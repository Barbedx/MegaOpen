package ua.megaopen.companion.ui.settings.pages

import android.content.Intent
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.itpms.ItpmsConfig
import ua.megaopen.companion.service.CompanionService
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.RowState
import ua.megaopen.companion.ui.StatusRow

/**
 * Settings › Tyres (architecture §3.8): the two thresholds, the learning km, the learning's
 * progress and «remember the normal» (a button that asks once, architecture §2.6). Copied
 * from the old ItpmsSettings.kt and car/Telemetry.kt's TyresResettable (its long press on the car's tyres page
 * is gone with that page); the check itself is the service's (itpms/, AppGraph.tyres).
 */
@Composable
fun TyresPage(graph: AppGraph) {
    val ctx = LocalContext.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val tyres by graph.tyres.collectAsStateWithLifecycle()
    var ask by remember { mutableStateOf(false) }
    val c = s.itpms
    val set = { n: ItpmsConfig -> graph.save { setItpms(n) } }

    SettingsColumn {
        Heading(stringResource(R.string.tyre_title), first = true)
        Stepper(stringResource(R.string.tyre_watch, c.watchPct)) { set(c.copy(watchPct = c.watchPct + it * ItpmsConfig.STEP_PCT)) }
        Stepper(stringResource(R.string.tyre_low, c.lowPct)) { set(c.copy(lowPct = c.lowPct + it * ItpmsConfig.STEP_PCT)) }
        Stepper(stringResource(R.string.tyre_learn, c.learnKm)) { set(c.copy(learnKm = c.learnKm + it * 5)) }
        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { set(ItpmsConfig()) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.tyre_defaults), fontSize = Dimens.Label)
            }
        }

        Heading(stringResource(R.string.set_tyre_progress))
        val t = tyres
        when {
            t == null -> StatusRow(stringResource(R.string.set_tyre_progress), RowState.Idle, stringResource(R.string.set_tyre_no_data))
            t.learned < 1.0 -> StatusRow(stringResource(R.string.set_tyre_progress), RowState.Warn,
                stringResource(R.string.set_tyre_learning, (t.learned * 100).toInt()))
            else -> StatusRow(stringResource(R.string.set_tyre_progress), RowState.Ok, stringResource(R.string.set_tyre_learned))
        }
        ActionRow(stringResource(R.string.set_tyre_remember), stringResource(R.string.set_tyre_remember_action),
            stringResource(R.string.set_tyre_remember_note)) { ask = true }
    }

    if (ask) AlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(stringResource(R.string.tel_reset_title)) },
        text = { Text(stringResource(R.string.tel_reset_text), fontSize = Dimens.Body) },
        confirmButton = {
            TextButton(onClick = {
                ask = false
                ctx.startService(Intent(ctx, CompanionService::class.java).setAction(CompanionService.ACTION_TYRE_CHANGED))
            }) { Text(stringResource(R.string.tel_reset_yes), fontSize = Dimens.Body) }
        },
        dismissButton = { TextButton(onClick = { ask = false }) { Text(stringResource(R.string.tel_reset_no), fontSize = Dimens.Body) } },
    )
}

/** A value with − and + at its end; [step] gets −1 or +1. */
@Composable
private fun Stepper(label: String, step: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Palette.Ink, fontSize = Dimens.Body, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(Dimens.Gap))
        val less = stringResource(R.string.set_minus)
        val more = stringResource(R.string.set_plus)
        OutlinedButton(onClick = { step(-1) }, modifier = Modifier.size(Dimens.Row, 48.dp).semantics { contentDescription = less }) {
            Text("−", fontSize = Dimens.Title)
        }
        Spacer(Modifier.width(Dimens.Gap))
        OutlinedButton(onClick = { step(1) }, modifier = Modifier.size(Dimens.Row, 48.dp).semantics { contentDescription = more }) {
            Text("+", fontSize = Dimens.Title)
        }
    }
}
