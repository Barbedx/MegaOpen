package ua.megaopen.companion.ui.settings.pages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.Tilt
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.PctRow
import ua.megaopen.companion.ui.toast
import ua.megaopen.companion.ui.overview.Block
import ua.megaopen.companion.ui.overview.BlockSet
import ua.megaopen.companion.ui.overview.BlockSets

/**
 * Settings › Overview (architecture §3.8, §4.7, mockup «Огляд»): which block sets show and in
 * which order in the wide overview (a switch and ▲ ▼ per set, [OverviewSetsOrder]; the narrow
 * one has no sets), and the opacity of the compact overview's panels over the car in portrait and
 * in the launcher's slot (`car.pageOpacity`, «Прозорість панелей»; CompactOverview), and the
 * tilt's zero («Тут рівно»).
 */
@Composable
fun OverviewSetsPage(graph: AppGraph) {
    val s by graph.settings.values.collectAsStateWithLifecycle()
    val on = s.overview.sets
    val save = { ids: List<String> -> graph.save { setOverviewSets(ids) } }

    SettingsColumn {
        Heading(stringResource(R.string.set_sets_title), first = true)
        PageNote(stringResource(R.string.set_sets_note))
        for (item in OverviewSetsOrder.items(on)) {
            val set = BlockSets.byId(item.id) ?: continue
            SetRow(set, item.on,
                canToggle = OverviewSetsOrder.toggle(on, item.id) != on,
                canUp = item.on && OverviewSetsOrder.move(on, item.id, -1) != on,
                canDown = item.on && OverviewSetsOrder.move(on, item.id, 1) != on,
                toggle = { save(OverviewSetsOrder.toggle(on, item.id)) },
                move = { by -> save(OverviewSetsOrder.move(on, item.id, by)) })
        }

        Heading(stringResource(R.string.set_card_opacity))
        PctRow(stringResource(R.string.set_card_opacity), listOf(40, 55, 70, 85, 100), s.car.pageOpacity,
            stringResource(R.string.set_card_opacity_note)) { graph.saveCar(s.car.copy(pageOpacity = it)) }

        Heading(stringResource(R.string.tilt_title))
        TiltLevelRow(graph)
    }
}

/** «Тут рівно»: the tilt's zero on level ground ([TiltSensor.level]), and what the sensor does now. */
@Composable
private fun TiltLevelRow(graph: AppGraph) {
    val v by graph.tilt.view.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    ActionRow(stringResource(R.string.tilt_zero), stringResource(R.string.tilt_here), stringResource(when {
        !v.sensor -> R.string.tilt_no_sensor
        !v.comes -> R.string.tilt_silent
        !v.level -> R.string.tilt_not_level
        else -> R.string.tilt_levelled
    }), enabled = v.comes) {
        toast(ctx, ctx.getString(when (graph.tilt.level()) {
            Tilt.Level.Done -> R.string.tilt_done
            Tilt.Level.Moving -> R.string.tilt_moving
            Tilt.Level.Shaking -> R.string.tilt_shaking
            Tilt.Level.NoData -> R.string.tilt_wait
        }))
    }
}

@Composable
private fun SetRow(set: BlockSet, on: Boolean, canToggle: Boolean, canUp: Boolean, canDown: Boolean,
                   toggle: () -> Unit, move: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = Dimens.Row).clickable(enabled = canToggle, role = Role.Switch) { toggle() },
            verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = on, onCheckedChange = null, enabled = canToggle)
            Spacer(Modifier.width(Dimens.Gap * 1.5f))
            Column(Modifier.weight(1f).padding(vertical = Dimens.Gap)) {
                Text(stringResource(set.title), color = if (on) Palette.Ink else Palette.InkDim, fontSize = Dimens.Body)
                Text(summary(set), color = Palette.Muted, fontSize = Dimens.Label, maxLines = 1)
            }
        }
        IconButton(onClick = { move(-1) }, enabled = canUp, modifier = Modifier.size(Dimens.Row)) {
            Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.set_up))
        }
        IconButton(onClick = { move(1) }, enabled = canDown, modifier = Modifier.size(Dimens.Row)) {
            Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.set_down))
        }
    }
}

/** What is in a set, in a few words: «швидкість, оберти, трек, лампи». */
@Composable
private fun summary(set: BlockSet): String = set.blocks.map { b ->
    when (b) {
        Block.Tyres -> stringResource(R.string.set_blk_tyres)
        Block.Media -> stringResource(R.string.set_blk_media)
        Block.Lamps -> stringResource(R.string.set_blk_lamps)
        is Block.Value -> stringResource(b.measure.title)
    }
}.distinct().joinToString(", ")

/**
 * The Overview page's list, pure (OverviewSetsOrderTest). [on] is the stored order of the
 * sets that show (`Settings.Values.overview.sets`, never empty); every function returns the
 * new list for `Settings.setOverviewSets`, or [on] itself when nothing changes.
 */
object OverviewSetsOrder {
    /** A row: a set and whether it shows. */
    data class Item(val id: String, val on: Boolean)

    /** The rows: the sets on, in their order, then the rest in [BlockSets.ALL]'s order. */
    fun items(on: List<String>): List<Item> =
        on.map { Item(it, true) } + BlockSets.ALL.map { it.id }.filter { it !in on }.map { Item(it, false) }

    /**
     * [id] switched: off drops it (never the last one: an empty list would read back as
     * [BlockSets.DEFAULT], a surprise); on puts it after the others.
     */
    fun toggle(on: List<String>, id: String): List<String> = when {
        id in on -> if (on.size <= 1) on else on - id
        BlockSets.byId(id) == null -> on
        else -> on + id
    }

    /** [id] moved [by] places (−1 up, +1 down) among the sets on; at an edge, or off, nothing. */
    fun move(on: List<String>, id: String, by: Int): List<String> {
        val i = on.indexOf(id)
        if (i < 0) return on
        val j = (i + by).coerceIn(0, on.lastIndex)
        if (i == j) return on
        return on.toMutableList().apply { removeAt(i); add(j, id) }
    }
}
