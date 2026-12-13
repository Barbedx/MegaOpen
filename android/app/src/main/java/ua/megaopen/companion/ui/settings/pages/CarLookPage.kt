package ua.megaopen.companion.ui.settings.pages

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.carview.Finish
import ua.megaopen.carview.LampTint
import ua.megaopen.carview.Plate
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.ChoiceRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.SwatchRow
import ua.megaopen.companion.ui.shell.Dest
import ua.megaopen.companion.ui.shell.LocalNav
import ua.megaopen.companion.ui.shell.SettingsPage

/**
 * Settings › Car: look (`car-look`, architecture §3.8): colour, finish, wheels, lamps, the
 * plate (the CC), body, road, and the way to Settings › Graphics. Copied from the old car settings sheet. The shell puts the
 * scene beside this page (StageSlot Side / Top), so a change shows on the car at once; the
 * page itself knows nothing of it.
 */
@Composable
fun CarLookPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val l = s.car
    val set = { n: CarLook -> graph.saveCar(n) }
    val nav = LocalNav.current

    SettingsColumn {
        SwatchRow(stringResource(R.string.car_paint), CarLook.PALETTE.map { (n, c) -> stringResource(n) to c }, l.paint) {
            set(l.copy(paint = it))
        }
        ChoiceRow(stringResource(R.string.car_finish), Finish.entries, l.finish, { stringResource(finishName(it)) }) {
            set(l.copy(finish = it))
        }
        SwatchRow(stringResource(R.string.car_rims), CarLook.RIMS.map { (n, c) -> stringResource(n) to c }, l.rims) {
            set(l.copy(rims = it))
        }
        ChoiceRow(stringResource(R.string.car_head_tint), LampTint.entries, l.head, { stringResource(tintName(it)) }) {
            set(l.copy(head = it))
        }
        ChoiceRow(stringResource(R.string.car_pos_tint), LampTint.entries, l.position, { stringResource(tintName(it)) }) {
            set(l.copy(position = it))
        }
        ChoiceRow(stringResource(R.string.car_body), listOf("estate", "sedan", "cc"), l.body, { stringResource(bodyName(it)) }) {
            set(l.copy(body = it))
        }
        if (l.body == "cc") PlateRow(l, set)
        ChoiceRow(stringResource(R.string.car_road), listOf("C", "B", "A", "D"), l.road, { stringResource(roadName(it)) }) {
            set(l.copy(road = it))
        }
        // the graphics have their own page (G0: a plain link; G4 makes it «Графіка: Авто · Студія ›»)
        ActionRow(stringResource(R.string.gfx_page), stringResource(R.string.gfx_open)) { nav.go(Dest.Settings(SettingsPage.Graphics)) }
    }
}

// The number plates (the CC): text and country. The fields keep their own text (a write
// per key would race the store); every change is written whole with the look it was typed on.
@Composable
private fun PlateRow(l: CarLook, set: (CarLook) -> Unit) {
    val p0 = l.plate ?: Plate()
    var text by remember { mutableStateOf(p0.text) }
    var country by remember { mutableStateOf(p0.country) }
    Text(stringResource(R.string.car_plate), color = Palette.Ink, fontSize = Dimens.Body, modifier = Modifier.padding(top = Dimens.Gap))
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).padding(vertical = Dimens.Gap),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = ButtonGap) {
        OutlinedTextField(value = text, singleLine = true, modifier = Modifier.weight(1f), onValueChange = {
            text = it.take(12)
            set(l.copy(plate = Plate(text, country)))
        })
        OutlinedTextField(value = country, singleLine = true, modifier = Modifier.width(96.dp), onValueChange = {
            country = it.take(3)
            set(l.copy(plate = Plate(text, country)))
        })
    }
}

private fun finishName(f: Finish) = when (f) {
    Finish.METALLIC -> R.string.car_fin_metallic
    Finish.PEARL -> R.string.car_fin_pearl
    Finish.SOLID -> R.string.car_fin_solid
    Finish.MATTE -> R.string.car_fin_matte
}

private fun tintName(t: LampTint) = if (t == LampTint.WARM) R.string.car_tint_warm else R.string.car_tint_cold

private fun bodyName(b: String) = when (b) {
    "sedan" -> R.string.car_body_sedan
    "cc" -> R.string.car_body_cc
    else -> R.string.car_body_estate
}

private fun roadName(r: String) = when (r) {
    "A" -> R.string.car_road_a
    "B" -> R.string.car_road_b
    "D" -> R.string.car_road_d
    else -> R.string.car_road_c
}
