package ua.megaopen.companion.car

import androidx.compose.material3.OutlinedTextField
import ua.megaopen.carview.Plate
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Quality
import ua.megaopen.companion.R
import ua.megaopen.companion.service.AlertWindow
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.platform.LocalContext
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.SwitchRow

/** The car screen's settings sheet (the gear button): the look and the behaviour ([CarLook]). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CarSettingsSheet(l: CarLook, set: (CarLook) -> Unit, close: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color(0x66000000)).clickable { close() }) {
        Surface(
            Modifier.align(Alignment.CenterEnd).padding(12.dp).widthIn(max = 460.dp).clickable(enabled = false) {},
            shape = RoundedCornerShape(20.dp), color = Palette.Sheet,
        ) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.car_settings), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    FilledTonalIconButton(onClick = close) { Icon(Icons.Filled.Close, stringResource(R.string.car_close)) }
                }
                Label(R.string.car_paint)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CarLook.PALETTE.forEach { (name, c) -> Swatch(stringResource(name), c, l.paint == c) { set(l.copy(paint = c)) } }
                }
                Choice(R.string.car_finish, Finish.entries, l.finish, {
                    when (it) { Finish.METALLIC -> R.string.car_fin_metallic; Finish.PEARL -> R.string.car_fin_pearl
                        Finish.SOLID -> R.string.car_fin_solid; Finish.MATTE -> R.string.car_fin_matte }
                }) { set(l.copy(finish = it)) }
                Label(R.string.car_rims)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CarLook.RIMS.forEach { (name, c) -> Swatch(stringResource(name), c, l.rims == c) { set(l.copy(rims = c)) } }
                }
                Choice(R.string.car_head_tint, LampTint.entries, l.head, ::tintName) { set(l.copy(head = it)) }
                Choice(R.string.car_pos_tint, LampTint.entries, l.position, ::tintName) { set(l.copy(position = it)) }
                Choice(R.string.car_quality, Quality.entries, l.quality, {
                    when (it) { Quality.LOW -> R.string.car_q_low; Quality.MID -> R.string.car_q_mid; Quality.HIGH -> R.string.car_q_high; Quality.MAX -> R.string.car_q_max }
                }) { set(l.copy(quality = it)) }
                Text(stringResource(R.string.car_quality_note), color = Palette.Muted, fontSize = 12.sp)
                Toggle(R.string.car_auto_pip, l.autoPip) { set(l.copy(autoPip = it)) }
                Toggle(R.string.car_slot_car, l.slotCar) { set(l.copy(slotCar = it)) }

                Choice(R.string.car_door_window, CarLook.DOOR_WHENS, l.doorWhen, { when (it) { "auto" -> R.string.car_door_auto; "off" -> R.string.car_door_off; else -> R.string.car_door_always } }) { set(l.copy(doorWhen = it)) }
                if (l.doorWhen != "off" && !ua.megaopen.companion.service.AlertWindow.allowed(LocalContext.current)) {
                    // Said plainly: without this Android permission the door window never comes up.
                    val ctx = LocalContext.current
                    Label(R.string.car_door_no_overlay)
                    androidx.compose.material3.OutlinedButton(onClick = {
                        ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            android.net.Uri.parse("package:" + ctx.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text(stringResource(R.string.window_allow)) }
                }
                if (l.doorWhen != "off") PctChoice(R.string.car_door_size, listOf(70, 85, 100), l.doorSize) { set(l.copy(doorSize = it)) }
                if (l.doorWhen != "off") Toggle(R.string.car_door_car_only, l.doorCarOnly) { set(l.copy(doorCarOnly = it)) }
                if (l.doorWhen != "off") PctChoice(R.string.car_door_opacity, listOf(40, 60, 80, 100), l.doorOpacity) { set(l.copy(doorOpacity = it)) }
                PctChoice(R.string.car_page_opacity, listOf(40, 55, 70, 85, 100), l.pageOpacity) { set(l.copy(pageOpacity = it)) }
                Choice(R.string.car_road, listOf("C", "B", "A", "D"), l.road, { when (it) { "A" -> R.string.car_road_a; "B" -> R.string.car_road_b; "D" -> R.string.car_road_d; else -> R.string.car_road_c } }) { set(l.copy(road = it)) }
                Choice(R.string.car_body, listOf("estate", "sedan", "cc"), l.body, { when (it) { "sedan" -> R.string.car_body_sedan; "cc" -> R.string.car_body_cc; else -> R.string.car_body_estate } }) { set(l.copy(body = it)) }
                if (l.body == "cc") {
                    val p = l.plate ?: Plate()
                    Label(R.string.car_plate)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = p.text, singleLine = true, modifier = Modifier.weight(1f),
                            onValueChange = { set(l.copy(plate = p.copy(text = it.take(12)))) })
                        OutlinedTextField(value = p.country, singleLine = true, modifier = Modifier.width(72.dp),
                            onValueChange = { set(l.copy(plate = p.copy(country = it.take(3)))) })
                    }
                }
                Toggle(R.string.car_dev, l.dev) { set(l.copy(dev = it, demo = it && l.demo)) }
                if (l.dev) Toggle(R.string.car_show_fps, l.showFps) { set(l.copy(showFps = it)) }
                if (l.dev) Toggle(R.string.car_demo, l.demo) { set(l.copy(demo = it)) }
            }
        }
    }
}

private fun tintName(t: LampTint) = if (t == LampTint.WARM) R.string.car_tint_warm else R.string.car_tint_cold

@Composable
private fun Label(id: Int) = Text(stringResource(id), color = Palette.Ink, fontSize = 14.sp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <E> Choice(label: Int, all: List<E>, cur: E, name: (E) -> Int, pick: (E) -> Unit) {
    Label(label)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { e -> FilterChip(selected = e == cur, onClick = { pick(e) }, label = { Text(stringResource(name(e))) }) }
    }
}

@Composable
private fun Toggle(label: Int, on: Boolean, set: (Boolean) -> Unit) = SwitchRow(stringResource(label), on, set)

@Composable
private fun Swatch(name: String, c: Int, on: Boolean, pick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable { pick() }) {
        Box(Modifier.size(34.dp).background(Color(c), CircleShape)
            .border(if (on) 3.dp else 1.dp, if (on) Color(0xFF3D7BFF) else Color(0x33FFFFFF), CircleShape))
        Text(name, fontSize = 10.sp, color = Color(0xFFB8BEC8))
    }
}

/** A choice among percentages ("80 %"). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PctChoice(label: Int, all: List<Int>, cur: Int, pick: (Int) -> Unit) {
    Label(label)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        all.forEach { p -> FilterChip(selected = p == cur, onClick = { pick(p) }, label = { Text("$p %") }) }
    }
}
