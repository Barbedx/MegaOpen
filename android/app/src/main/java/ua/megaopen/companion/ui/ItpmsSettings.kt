package ua.megaopen.companion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import ua.megaopen.companion.R
import ua.megaopen.companion.itpms.ItpmsConfig

/** The tyre check's settings (itpms/ItpmsConfig): the voice switch and four values, each a − / + stepper. */
@Composable
fun ItpmsSettings(c: ItpmsConfig, onChange: (ItpmsConfig) -> Unit) {
    SwitchRow(stringResource(R.string.tyre_voice), c.voice, { onChange(c.copy(voice = it)) }, note = stringResource(R.string.tyre_note))
    Stepper(stringResource(R.string.tyre_watch, c.watchPct), { onChange(c.copy(watchPct = c.watchPct + it * 0.05)) })
    Stepper(stringResource(R.string.tyre_low, c.lowPct), { onChange(c.copy(lowPct = c.lowPct + it * 0.05)) })
    Stepper(stringResource(R.string.tyre_learn, c.learnKm), { onChange(c.copy(learnKm = c.learnKm + it * 5)) })
    Stepper(stringResource(R.string.tyre_remind, c.remindMin), { onChange(c.copy(remindMin = c.remindMin + it)) })
    OutlinedButton(onClick = { onChange(ItpmsConfig(voice = c.voice)) }) { Text(stringResource(R.string.tyre_defaults)) }
}

@Composable
private fun Stepper(label: String, step: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { step(-1) }) { Text("−") }
            OutlinedButton(onClick = { step(1) }) { Text("+") }
        }
    }
}
