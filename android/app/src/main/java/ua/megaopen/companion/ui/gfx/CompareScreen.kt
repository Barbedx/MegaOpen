package ua.megaopen.companion.ui.gfx

import android.graphics.Bitmap
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.megaopen.carview.CarModel
import ua.megaopen.carview.CompareView
import ua.megaopen.carview.ThumbCache
import ua.megaopen.carview.gfx.GfxConfig
import ua.megaopen.carview.gfx.GpuClass
import ua.megaopen.carview.gfx.Preset
import ua.megaopen.carview.gfx.Resolve
import ua.megaopen.carview.gfx.Surface
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.CarLook
import ua.megaopen.companion.car.stage.LookApplier
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.shell.LocalNav

/**
 * «Машинка › Порівняти» (`car/compare`, docs/design/companion-graphics.md §4): tiles A | B live,
 * one engine and one model ([CompareView]), the same camera angle in both (a drag on either
 * turns both); landscape side by side, portrait one over the other. Under them: each tile's
 * scene, preset, fps and «Застосувати». Beside them (under them in portrait) the grid: every
 * scene by every preset, pictures of the user's car drawn off screen one by one and cached
 * ([ThumbCache], keyed by the body, colour and params). Tap: apply; long tap: into A or B.
 *
 * The shell gives it no stage (StageSlot.None): the stage's car view is detached meanwhile, so
 * the compare's model is the only one in memory. The signature is the shell's contract.
 */
@Composable
fun CompareScreen(graph: AppGraph) {
    val nav = LocalNav.current
    val s by graph.settings.values.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.Row), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }, modifier = Modifier.heightIn(min = Dimens.Row).width(Dimens.Row)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.shell_back))
            }
            Text(stringResource(R.string.gfx_compare_page), color = Palette.Ink, fontSize = Dimens.Title)
        }
        if (s.loaded) CompareBody(graph, s.gfx, s.car)
    }
}

@Composable
private fun ColumnScope.CompareBody(graph: AppGraph, stored: GfxConfig, look: CarLook) {
    val gfx = graph.gfx
    val ctx = LocalContext.current
    val cls = gfx.deviceClass.collectAsStateWithLifecycle().value?.cls ?: GpuClass.UNKNOWN
    val thermal by gfx.thermal.collectAsStateWithLifecycle()
    val night by gfx.night.collectAsStateWithLifecycle()

    var a by remember { mutableStateOf(CompareChoice.of(stored)) }
    var b by remember { mutableStateOf(CompareChoice.next(a, gfx.scenes, night)) }
    // what «Авто» found on this unit
    val held = gfx.autoAt(Surface.TILE)?.level
    val pa = remember(a, stored, cls, night, thermal, held) { Compare.tileParams(gfx.presets, gfx.scenes, stored, a, cls, night, thermal, held) }
    val pb = remember(b, stored, cls, night, thermal, held) { Compare.tileParams(gfx.presets, gfx.scenes, stored, b, cls, night, thermal, held) }
    var fps by remember { mutableIntStateOf(0) }
    var view by remember { mutableStateOf<CompareView?>(null) }

    val cells = remember { Compare.cells(gfx.scenes) }
    val pics = remember(look) { mutableStateMapOf<CompareCell, ImageBitmap>() }
    // the pictures: from the cache, else drawn by the view one by one (and cached)
    LaunchedEffect(view, look, stored.backend, stored.small) {
        val v = view ?: return@LaunchedEffect
        val cache = withContext(Dispatchers.IO) { ThumbCache.open(ctx.applicationContext) }
        try {
            for (cell in cells) {
                val p = Compare.cellParams(gfx.presets, gfx.scenes, stored, cell)
                val k = Compare.key(look, p)
                val bmp: Bitmap? = withContext(Dispatchers.IO) { cache.get(k) }
                if (bmp != null) { pics[cell] = bmp.asImageBitmap(); continue }
                v.thumb(p) { drawn ->
                    if (drawn == null) return@thumb
                    pics[cell] = drawn.asImageBitmap()
                    graph.scope.launch(Dispatchers.IO) { cache.put(k, drawn) }
                }
            }
            awaitCancellation()
        } finally {
            v.cancelThumbs()
        }
    }

    val applyChoice = { c: CompareChoice -> a = c; graph.editGfx { c.config(it) } }
    val tiles = @Composable { m: Modifier ->
        Box(m) {
            key(look.body) {
                AndroidView(
                    factory = { c ->
                        CompareView(c).also { v ->
                            v.car.model = CarModel.load(c.assets, look.body)
                            v.onFps = { fps = it }
                            view = v
                        }
                    },
                    update = { v ->
                        v.a = pa
                        v.b = pb
                        LookApplier.apply(v.car, look, v.context.assets, pa, LookApplier.LIVE - LookApplier.Part.Gfx)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
    val captions = @Composable { m: Modifier ->
        Row(m.padding(vertical = Dimens.Gap), horizontalArrangement = Arrangement.spacedBy(Dimens.Pad)) {
            val drawn = { c: CompareChoice -> Resolve.preset(gfx.presets, gfx.scenes, c.config(stored), cls, Surface.TILE, held, thermal) }
            TileCaption(stringResource(R.string.gfx_cmp_a), a, stored, drawn(a), fps, Modifier.weight(1f)) { applyChoice(a) }
            TileCaption(stringResource(R.string.gfx_cmp_b), b, stored, drawn(b), fps, Modifier.weight(1f)) { applyChoice(b) }
        }
    }
    val grid = @Composable { m: Modifier ->
        Grid(cells, pics, stored, a, b, m, onApply = { applyChoice(CompareChoice.of(it)) },
            onPutA = { a = CompareChoice.of(it) }, onPutB = { b = CompareChoice.of(it) })
    }

    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).padding(horizontal = Dimens.Pad)) {
        if (maxWidth >= maxHeight) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(Dimens.Pad)) {
                Column(Modifier.weight(3f).fillMaxHeight()) {
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        tiles(Modifier.fillMaxSize())
                        TileMarks(side = true)
                    }
                    captions(Modifier.fillMaxWidth())
                }
                grid(Modifier.weight(2f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().weight(1.2f)) {
                    tiles(Modifier.fillMaxSize())
                    TileMarks(side = false)
                }
                captions(Modifier.fillMaxWidth())
                grid(Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

/** «А» and «Б» in the tiles' corners and the line between them; touches go through to the view. */
@Composable
private fun TileMarks(side: Boolean) {
    val mark = @Composable { t: String ->
        Text(t, color = Palette.Ink, fontSize = Dimens.Body,
            modifier = Modifier.padding(Dimens.Gap).background(Palette.GlassChip, RoundedCornerShape(Dimens.Gap))
                .padding(horizontal = Dimens.Gap, vertical = 2.dp))
    }
    if (side) Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) { mark(stringResource(R.string.gfx_cmp_a)) }
        Box(Modifier.width(2.dp).fillMaxHeight().background(Palette.Page))
        Box(Modifier.weight(1f).fillMaxHeight()) { mark(stringResource(R.string.gfx_cmp_b)) }
    } else Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) { mark(stringResource(R.string.gfx_cmp_a)) }
        Box(Modifier.height(2.dp).fillMaxWidth().background(Palette.Page))
        Box(Modifier.weight(1f).fillMaxWidth()) { mark(stringResource(R.string.gfx_cmp_b)) }
    }
}

/** «А: Студія · Висока · 58 fps» and «Застосувати А» (greyed while it is the stored config). */
@Composable
private fun TileCaption(tile: String, c: CompareChoice, stored: GfxConfig, drawn: Preset, fps: Int, modifier: Modifier, onApply: () -> Unit) {
    var quality = qualityName(c.config(stored))
    // «Авто» names the preset it stands on here (Resolve.preset: the class, the heat)
    if (c.preset == Preset.AUTO) quality += " (" + stringResource(presetName(drawn)) + ")"
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        Text(stringResource(R.string.gfx_cmp_caption, tile, sceneName(c.scene), quality) + " · " +
            stringResource(R.string.gfx_st_fps, fps.toString()), color = Palette.Ink, fontSize = Dimens.Body)
        val now = c.isStored(stored)
        FilledTonalButton(onClick = onApply, enabled = !now, modifier = Modifier.heightIn(min = Dimens.Target)) {
            Text(if (now) stringResource(R.string.gfx_cmp_stored) else stringResource(R.string.gfx_cmp_apply, tile), fontSize = Dimens.Body)
        }
    }
}

/** Scenes down, presets across; each picture a target: tap applies, long tap puts it into A or B. */
@Composable
private fun Grid(cells: List<CompareCell>, pics: Map<CompareCell, ImageBitmap>, stored: GfxConfig, a: CompareChoice, b: CompareChoice,
                 modifier: Modifier, onApply: (CompareCell) -> Unit, onPutA: (CompareCell) -> Unit, onPutB: (CompareCell) -> Unit) {
    val rows = cells.groupBy { it.scene }.entries.toList()
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        item {
            Text(stringResource(R.string.gfx_cmp_grid), color = Palette.Ink, fontSize = Dimens.Title)
            Text(stringResource(R.string.gfx_cmp_grid_hint), color = Palette.Muted, fontSize = Dimens.Label)
        }
        items(rows, key = { it.key }) { (scene, row) ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(sceneName(scene), color = Palette.InkDim, fontSize = Dimens.Body)
                Row(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                    row.forEach { cell ->
                        val choice = CompareChoice.of(cell)
                        Cell(cell, pics[cell], choice.isStored(stored), choice == a, choice == b, Modifier.weight(1f),
                            onApply, onPutA, onPutB)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Cell(cell: CompareCell, pic: ImageBitmap?, stored: Boolean, inA: Boolean, inB: Boolean, modifier: Modifier,
                 onApply: (CompareCell) -> Unit, onPutA: (CompareCell) -> Unit, onPutB: (CompareCell) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Dimens.Gap)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().heightIn(min = Dimens.Row).aspectRatio(THUMB_ASPECT).clip(shape).background(Palette.GlassChip)
            .border(if (stored) 3.dp else 0.dp, if (stored) Palette.Ok else Palette.GlassChip, shape)
            .combinedClickable(onClick = { onApply(cell) }, onLongClick = { menu = true })) {
            if (pic != null) Image(pic, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            val marks = listOfNotNull(stringResource(R.string.gfx_cmp_a).takeIf { inA }, stringResource(R.string.gfx_cmp_b).takeIf { inB })
            if (marks.isNotEmpty()) Text(marks.joinToString(" "), color = Palette.Ink, fontSize = Dimens.Label,
                modifier = Modifier.align(Alignment.TopStart).padding(4.dp).background(Palette.Glass, RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp))
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.gfx_cmp_into, stringResource(R.string.gfx_cmp_a)), fontSize = Dimens.Body) },
                    onClick = { menu = false; onPutA(cell) }, modifier = Modifier.heightIn(min = Dimens.Row))
                DropdownMenuItem(text = { Text(stringResource(R.string.gfx_cmp_into, stringResource(R.string.gfx_cmp_b)), fontSize = Dimens.Body) },
                    onClick = { menu = false; onPutB(cell) }, modifier = Modifier.heightIn(min = Dimens.Row))
            }
        }
        Text(stringResource(presetName(cell.preset)), color = if (stored) Palette.Ok else Palette.InkDim, fontSize = Dimens.Label)
    }
}

/** The pictures' shape (Thumbs: 320 x 200). */
private const val THUMB_ASPECT = 1.6f
