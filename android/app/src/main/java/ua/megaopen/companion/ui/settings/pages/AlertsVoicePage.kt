package ua.megaopen.companion.ui.settings.pages

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.alerts.Alert
import ua.megaopen.companion.alerts.Phrases
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.ChoiceRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.toast

/**
 * Settings › Alerts and voice (architecture §3.8): the voice (on, language, volume, the TTS
 * engine), what to say (each known alert: on, the phrase, ▶, the repeat), the notification
 * and the window over other apps. Copied from the old voice screen without the tyre check (Settings ›
 * Tyres) and without the permission button (a link to Settings › Permissions instead).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertsVoicePage(graph: AppGraph) {
    val ctx = LocalContext.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val say: (String) -> Unit = { graph.speaker.say(it, s.voiceLang, s.volume) }

    SettingsColumn {
        Heading(stringResource(R.string.voice_title), first = true)
        ToggleRow(stringResource(R.string.voice_on), s.voiceOn) { v -> graph.save { setVoiceOn(v) } }
        val langs = listOf("uk" to R.string.lang_uk, "en" to R.string.lang_en, "" to R.string.lang_system)
        ChoiceRow(stringResource(R.string.voice_lang), langs.map { it.first }, s.voiceLang,
            { id -> stringResource(langs.first { it.first == id }.second) }) { id -> graph.save { setVoiceLang(id) } }
        Column(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap)) {
            var vol by remember(s.volume) { mutableFloatStateOf(s.volume.toFloat()) }
            Text(stringResource(R.string.voice_volume, vol.toInt()), color = Palette.Ink, fontSize = Dimens.Body)
            Slider(value = vol, onValueChange = { vol = it }, valueRange = 0f..100f,
                onValueChangeFinished = {
                    val v = vol.toInt()
                    graph.save { setVolume(v) }
                    graph.speaker.say(ctx.getString(R.string.voice_sample), s.voiceLang, v)
                })
        }
        ActionRow(stringResource(R.string.voice_tts_settings), stringResource(R.string.voice_tts_settings),
            stringResource(R.string.voice_engine_note)) {
            try { ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
            catch (e: Exception) { toast(ctx, ctx.getString(R.string.voice_no_tts_settings)) }
        }

        Heading(stringResource(R.string.voice_what))
        for (k in Phrases.KNOWN) {
            ToggleRow(stringResource(k.label), k.sig !in s.off) { v -> graph.save { setAlertOn(k.sig, v) } }
            // the field keeps its own text; each change is written at once
            var text by remember(k.sig, s.loaded) { mutableStateOf(s.phrases[k.sig].orEmpty()) }
            Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; graph.save { setPhrase(k.sig, it) } },
                    placeholder = { Text(k.default(s.voiceLang), fontSize = Dimens.Body) },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { Phrases.say(Alert(0, k.sig, 1, ""), s.copy(off = emptySet()))?.let(say) },
                    modifier = Modifier.size(Dimens.Row)) {
                    Icon(Icons.Filled.PlayArrow, stringResource(R.string.voice_play))
                }
            }
            // While it lasts: once, or again every N seconds until it is fixed.
            val choices = (listOf(0, 15, 30, 60) + k.repeatS).distinct().sorted()
            val rep = s.repeatOf(k.sig, k.repeatS)
            FlowRow(Modifier.fillMaxWidth().padding(bottom = Dimens.Gap), horizontalArrangement = ButtonGap, verticalArrangement = ButtonGap) {
                choices.forEach { sec ->
                    FilterChip(selected = rep == sec, onClick = { graph.save { setRepeat(k.sig, sec) } },
                        label = { Text(repeatText(sec), fontSize = Dimens.Label) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }
        ToggleRow(stringResource(R.string.voice_others), s.others, stringResource(R.string.voice_others_note)) { v ->
            graph.save { setOthers(v) }
        }
        PageNote(stringResource(R.string.voice_phrase_note))
        PageNote(stringResource(R.string.voice_speeds_note))

        Heading(stringResource(R.string.notify_title))
        ToggleRow(stringResource(R.string.notify_on), s.notify, stringResource(R.string.notify_note)) { v -> graph.save { setNotify(v) } }
        ToggleRow(stringResource(R.string.window_on), s.window, stringResource(R.string.window_note)) { v -> graph.save { setWindow(v) } }
        if (s.window && Permissions.Kind.Overlay in perms.missing) PermissionLink(stringResource(R.string.set_overlay_missing))
    }
}

@Composable
private fun repeatText(sec: Int): String = when {
    sec == 0 -> stringResource(R.string.repeat_once)
    sec >= 120 && sec % 60 == 0 -> stringResource(R.string.repeat_every_min, sec / 60)
    else -> stringResource(R.string.repeat_every, sec)
}
