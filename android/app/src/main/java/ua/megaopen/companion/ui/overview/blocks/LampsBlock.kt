package ua.megaopen.companion.ui.overview.blocks

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ua.megaopen.carview.Door
import ua.megaopen.companion.R
import ua.megaopen.companion.car.Lamps
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.overview.COMPACT_LABEL
import ua.megaopen.companion.ui.overview.COMPACT_VALUE
import ua.megaopen.companion.ui.overview.Live

/** One lamp of the block: its symbol, its word and colour (grey when off), a value (the heater's watts). */
internal class Lamp(val icon: ImageVector, @StringRes val word: Int, val color: Color, val value: String? = null)

private val MAIN_BEAM = Color(0xFF64B5F6)

/**
 * The four lamps, always in this order and always there (off is grey, not gone): the handbrake,
 * the doors (the boot alone: the boot), the lights (main, dipped, position or off), the PTC heater
 * (its watts, «—» when the board does not send it). Colours as the car's chips (CarHud). Null: no frame.
 */
internal fun lamps(live: Live): List<Lamp>? {
    val v = live.values ?: return null
    val st = live.state ?: return null
    val hand = (v[Sig.HANDBRAKE] ?: 0.0) != 0.0
    val bootOnly = st.doors == setOf(Door.BOOT)
    val l = st.lamps
    val heater = Sig.heaterW(v[Sig.HEATER_W])
    return listOf(
        Lamp(Lamps.handbrake, R.string.car_st_handbrake, if (hand) Palette.Bad else Palette.Muted),
        Lamp(if (bootOnly) Lamps.boot else Lamps.door, if (bootOnly) R.string.ov_lamp_boot else R.string.ov_lamp_doors,
            if (st.doors.isNotEmpty()) Palette.Bad else Palette.Muted),
        when {
            l.main -> Lamp(Lamps.main, R.string.car_st_main, MAIN_BEAM)
            l.dipped -> Lamp(Lamps.dipped, R.string.car_st_dipped, Palette.Ok)
            l.position -> Lamp(Lamps.position, R.string.car_st_position, Palette.Ok)
            else -> Lamp(Lamps.dipped, R.string.ov_lamp_lights, Palette.Muted)
        },
        Lamp(Lamps.heater, R.string.car_st_heater_name, if ((heater ?: 0) > 0) Palette.Hot else Palette.Muted, heater?.toString() ?: DASH),
    )
}

/** The lamp symbol in the landscape block: with the label above and the word under it, the block fits DeckLayout.LAMPS_DP. */
private val LAMP_ICON = 26.dp

/** The landscape lamps block: each lamp's symbol over its word, in its colour. */
@Composable
fun LampsBlock(live: Live, modifier: Modifier = Modifier) {
    val all = lamps(live)
    Column(modifier, verticalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.ov_lamps), color = Palette.InkDim, fontSize = Dimens.Label)
        if (all == null) Number(DASH, null, Dimens.Value)
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            // each lamp a quarter of the width: a long word ends in «…» instead of pushing the next away
            for (lamp in all) Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(lamp.icon, null, tint = lamp.color, modifier = Modifier.size(LAMP_ICON))
                val word = stringResource(lamp.word)
                Text(if (lamp.value != null) "$word ${lamp.value}" else word, color = lamp.color, fontSize = Dimens.Label, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The portrait card: the four symbols in their colours (the words are the symbols' descriptions). */
@Composable
fun LampsCard(live: Live, modifier: Modifier = Modifier) {
    val all = lamps(live)
    Column(modifier, verticalArrangement = Arrangement.Center) {
        Text(stringResource(R.string.ov_lamps), color = Palette.InkDim, fontSize = COMPACT_LABEL, maxLines = 1)
        if (all == null) Number(DASH, null, COMPACT_VALUE)
        else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            for (lamp in all) Icon(lamp.icon, stringResource(lamp.word), tint = lamp.color, modifier = Modifier.size(26.dp))
        }
    }
}
