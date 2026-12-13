package ua.megaopen.companion.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.perm.Permissions
import ua.megaopen.companion.ui.ChoiceRow
import ua.megaopen.companion.ui.PctRow
import ua.megaopen.companion.ui.ToggleRow

/**
 * Settings › Car: behaviour (`car-behaviour`, architecture §3.6, §3.7, §3.8): picture in
 * picture on leaving, the launcher's slot, the door window (Always / Auto / Off, its size,
 * opacity, the car only). Copied from the old car settings sheet; the overlay permission is a link to
 * Settings › Permissions.
 */
@Composable
fun CarBehaviourPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val perms by graph.permissions.status.collectAsStateWithLifecycle()
    val l = s.car
    val set = { n: CarLook -> graph.saveCar(n) }

    SettingsColumn {
        ToggleRow(stringResource(R.string.car_auto_pip), l.autoPip) { set(l.copy(autoPip = it)) }
        ToggleRow(stringResource(R.string.car_slot_car), l.slotCar) { set(l.copy(slotCar = it)) }
        ChoiceRow(stringResource(R.string.car_door_window), CarLook.DOOR_WHENS, l.doorWhen, { stringResource(doorName(it)) }) {
            set(l.copy(doorWhen = it))
        }
        if (l.doorWhen != "off") {
            // said plainly: without this permission the door window never comes up
            if (Permissions.Kind.Overlay in perms.missing) PermissionLink(stringResource(R.string.set_overlay_missing))
            PctRow(stringResource(R.string.car_door_size), listOf(70, 85, 100), l.doorSize) { set(l.copy(doorSize = it)) }
            PctRow(stringResource(R.string.car_door_opacity), listOf(40, 60, 80, 100), l.doorOpacity) { set(l.copy(doorOpacity = it)) }
            ToggleRow(stringResource(R.string.car_door_car_only), l.doorCarOnly) { set(l.copy(doorCarOnly = it)) }
        }
    }
}

private fun doorName(w: String) = when (w) {
    "auto" -> R.string.car_door_auto
    "off" -> R.string.car_door_off
    else -> R.string.car_door_always
}
