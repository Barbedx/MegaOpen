package ua.megaopen.companion.ui.shell

import androidx.annotation.StringRes
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.flow.Flow
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.carpane.CarPaneScreen
import ua.megaopen.companion.ui.gfx.CompareScreen
import ua.megaopen.companion.ui.overview.OverviewScreen
import ua.megaopen.companion.ui.service.ServiceScreen
import ua.megaopen.companion.ui.settings.SettingsScreen

/**
 * MainActivity's frame (architecture §3.2, §3.3): the rail (landscape) or the bar
 * (portrait, [OverviewLayout]), the NavHost of the four sections, and the one scene,
 * which the shell itself puts where [StageSlot.of] says; a section's screen draws only
 * its own part and never the scene.
 *
 * - [stage]: the scene (P02: CarStageView of MainActivity's one CarStage), called with the
 *   modifier of its box and `hudTop`: how far down from the scene's top the screen lies over
 *   it ([StageSlot.Under]: the screen's measured height; 0 for every other slot), so CarHud
 *   goes below it. Composed only while the slot is not [StageSlot.None], so it stops drawing
 *   when it has no place.
 * - [links]: addresses to open (the `dest` extra at start and on each new intent).
 * - [onStage]: the slot whenever it changes (MainActivity: presence Main = resumed and not None).
 *
 * The screens it hosts, by contract: `OverviewScreen(graph)`, `CarPaneScreen(graph)`,
 * `SettingsScreen(graph, page)`, `ServiceScreen(graph, page)`. Everything under the shell
 * gets [LocalNav] and [LocalShell].
 *
 * The NavHost, the scene and the rail/bar are the three children of one Layout that never
 * changes shape, so turning the window or moving the scene never rebuilds the NavHost (its
 * back stack and screens stay) nor moves the scene's view to another parent.
 */
@Composable
fun AppShell(
    graph: AppGraph,
    stage: @Composable (Modifier, hudTop: Dp) -> Unit,
    links: Flow<Dest>,
    onStage: (StageSlot) -> Unit = {},
) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val here = entry?.let { destOf(it.destination.route, it.arguments?.getString(ARG), it.arguments?.getString(SUB)) } ?: Dest.START
    val navigator = remember(nav) { ShellNav(nav) }
    navigator.here = here
    LaunchedEffect(links) { links.collect { navigator.go(it) } }
    UpdateOffer(graph) { navigator.go(Dest.Settings(SettingsPage.Updates)) }

    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = OverviewLayout.of(maxWidth.value.toInt(), maxHeight.value.toInt())
        val slot = StageSlot.of(here, layout)
        val report by rememberUpdatedState(onStage)
        LaunchedEffect(slot) { report(slot) }
        val density = LocalDensity.current
        val railPx = with(density) { Dimens.RailWidth.roundToPx() }
        // Under: the screen's height over the scene, measured below, read by the scene (a frame later)
        var underPx by remember { mutableIntStateOf(0) }
        val hudTop = if (slot == StageSlot.Under) with(density) { underPx.toDp() } else 0.dp

        CompositionLocalProvider(LocalNav provides navigator, LocalShell provides ShellFrame(layout, slot)) {
            Layout(
                contents = listOf(
                    { if (slot != StageSlot.None) stage(Modifier.fillMaxSize(), hudTop) },
                    { Sections(nav, graph) },
                    { NavUi(layout, here.section) { navigator.go(Dest.of(it)) } },
                ),
                modifier = Modifier.fillMaxSize(),
            ) { (stageM, contentM, navM), c ->
                val w = c.maxWidth
                val h = c.maxHeight
                // the rail at the left, or the bar at the bottom at its own height
                val navP = navM.map {
                    if (layout == OverviewLayout.Rail) it.measure(Constraints.fixed(railPx, h))
                    else it.measure(Constraints(minWidth = w, maxWidth = w, maxHeight = h))
                }
                val navW = if (layout == OverviewLayout.Rail) railPx else 0
                val navH = if (layout == OverviewLayout.Rail) 0 else navP.maxOfOrNull { it.height } ?: 0
                val areaX = navW
                val areaW = w - navW
                val areaH = h - navH
                val r = rects(slot, areaW, areaH)
                val stageP = stageM.map { it.measure(Constraints.fixed(r.sw.coerceAtLeast(0), r.sh.coerceAtLeast(0))) }
                val contentP = contentM.map {
                    // Under: the screen at its own height at the top, at most UNDER_MAX of the area
                    if (slot == StageSlot.Under) it.measure(Constraints(minWidth = r.cw, maxWidth = r.cw, minHeight = 0,
                        maxHeight = (r.ch * StageSlot.UNDER_MAX).toInt()))
                    else it.measure(Constraints.fixed(r.cw.coerceAtLeast(0), r.ch.coerceAtLeast(0)))
                }
                if (slot == StageSlot.Under) (contentP.maxOfOrNull { it.height } ?: 0).let { if (it != underPx) underPx = it }
                layout(w, h) {
                    // placed in this order: the screen over the scene for Full and Under
                    stageP.forEach { it.place(areaX + r.sx, r.sy) }
                    contentP.forEach { it.place(areaX + r.cx, r.cy) }
                    navP.forEach { it.place(0, if (layout == OverviewLayout.Rail) 0 else areaH) }
                }
            }
        }
    }
}

/** The scene's and the content's boxes inside the content area, in px. */
private class Rects(val sx: Int, val sy: Int, val sw: Int, val sh: Int, val cx: Int, val cy: Int, val cw: Int, val ch: Int)

private fun rects(slot: StageSlot, w: Int, h: Int): Rects = when (slot) {
    StageSlot.None -> Rects(0, 0, 0, 0, 0, 0, w, h)
    StageSlot.Full, StageSlot.Under -> Rects(0, 0, w, h, 0, 0, w, h)
    is StageSlot.Side -> {
        val sw = (w * slot.fraction).toInt()
        if (slot.atStart) Rects(0, 0, sw, h, sw, 0, w - sw, h) else Rects(w - sw, 0, sw, h, 0, 0, w - sw, h)
    }
    is StageSlot.Top -> {
        val sh = (h * slot.fraction).toInt()
        Rects(0, 0, w, sh, 0, sh, w, h - sh)
    }
}

private const val ARG = "page"
private const val SUB = "sub"

/** The NavHost's routes: a section's id, `<section>/{page}`, `settings/{page}/{sub}` (a sub-page), `car/compare`. */
private fun destOf(route: String?, page: String?, sub: String? = null): Dest? =
    route?.let { Dest.parse(it.replace("{$ARG}", page.orEmpty()).replace("{$SUB}", sub.orEmpty())) }

@Composable
private fun Sections(nav: NavHostController, graph: AppGraph) {
    // no size of its own: the Layout gives every screen the whole area, except Under (its own height)
    NavHost(nav, startDestination = Dest.START.path,
        enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None }) {
        composable(Section.Overview.id) { OverviewScreen(graph) }
        composable(Section.Car.id) { CarPaneScreen(graph) }
        composable(Dest.CarCompare.path) { CompareScreen(graph) }
        composable(Section.Settings.id) { SettingsScreen(graph, null) }
        composable("${Section.Settings.id}/{$ARG}", listOf(navArgument(ARG) { type = NavType.StringType })) { e ->
            SettingsScreen(graph, (destOf(e.destination.route, e.arguments?.getString(ARG)) as? Dest.Settings)?.page)
        }
        composable("${Section.Settings.id}/{$ARG}/{$SUB}",
            listOf(navArgument(ARG) { type = NavType.StringType }, navArgument(SUB) { type = NavType.StringType })) { e ->
            SettingsScreen(graph, (destOf(e.destination.route, e.arguments?.getString(ARG), e.arguments?.getString(SUB)) as? Dest.Settings)?.page)
        }
        composable(Section.Service.id) { ServiceScreen(graph, null) }
        composable("${Section.Service.id}/{$ARG}", listOf(navArgument(ARG) { type = NavType.StringType })) { e ->
            ServiceScreen(graph, (destOf(e.destination.route, e.arguments?.getString(ARG)) as? Dest.Service)?.page)
        }
    }
}

private class ShellNav(private val nav: NavHostController) : Nav {
    override var here: Dest = Dest.START

    override fun go(dest: Dest) {
        val root = Dest.of(dest.section).path
        // the section's root right above the overview, then its page (back: page → list → overview)
        nav.navigate(root) {
            popUpTo(Dest.START.path)
            launchSingleTop = true
        }
        // a sub-page over its parent page (back: sub-page → page → list → overview)
        val parent = (dest as? Dest.Settings)?.page?.parent?.let { Dest.Settings(it).path }
        if (parent != null) nav.navigate(parent) {
            popUpTo(root)
            launchSingleTop = true
        }
        val deeper = when (dest) {
            is Dest.Settings -> dest.page != null
            is Dest.Service -> dest.page != null
            Dest.CarCompare -> true
            else -> false
        }
        if (deeper) nav.navigate(dest.path) {
            // a sub-page goes on its parent, which was just put right above the root
            if (parent == null) popUpTo(root)
            launchSingleTop = true
        }
    }

    override fun back() { nav.popBackStack() }
}

private class Item(val section: Section, @StringRes val label: Int, val icon: ImageVector)

private val ITEMS = listOf(
    Item(Section.Overview, R.string.sec_overview, Icons.Filled.Dashboard),
    Item(Section.Car, R.string.sec_car, Icons.Filled.DirectionsCar),
    Item(Section.Settings, R.string.sec_settings, Icons.Filled.Settings),
    Item(Section.Service, R.string.sec_service, Icons.Filled.Build),
)

@Composable
private fun NavUi(layout: OverviewLayout, current: Section, go: (Section) -> Unit) {
    if (layout == OverviewLayout.Rail) {
        NavigationRail(Modifier.width(Dimens.RailWidth).fillMaxHeight()) {
            for (t in ITEMS) NavigationRailItem(
                selected = current == t.section, onClick = { go(t.section) },
                icon = { Icon(t.icon, null) }, label = { Text(stringResource(t.label), fontSize = Dimens.Label) },
                modifier = Modifier.heightIn(min = Dimens.Target),
            )
        }
    } else {
        NavigationBar(Modifier.fillMaxWidth().heightIn(min = Dimens.BarHeight)) {
            for (t in ITEMS) NavigationBarItem(
                selected = current == t.section, onClick = { go(t.section) },
                icon = { Icon(t.icon, null) }, label = { Text(stringResource(t.label), fontSize = Dimens.Label) },
            )
        }
    }
}

/**
 * «Є 2.0.x. Оновити?» in the shell only (never over the car screen while driving: there the notification asks, UpdateNotice), when the app's own check found a release (UpdateRunner.offer,
 * owner 2026-12-15: no button to press first). «Оновити» starts the same run as the Updates page
 * and opens it, so its steps are seen; «Пізніше» asks again at the next own check.
 */
@Composable
fun UpdateOffer(graph: AppGraph, open: () -> Unit) {
    val plan by graph.update.offer.collectAsStateWithLifecycle()
    val p = plan ?: return
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { graph.update.later() },
        title = { Text(stringResource(ua.megaopen.companion.R.string.update_offer_title, p.tag)) },
        text = {
            Text(listOfNotNull(
                p.app?.let { stringResource(ua.megaopen.companion.R.string.update_will_app, it.tag) },
                p.board?.let { stringResource(ua.megaopen.companion.R.string.update_offer_board, it.tag) },
            ).joinToString("\n"))
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = { graph.update.take(); open() }) {
                Text(stringResource(ua.megaopen.companion.R.string.update_go))
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { graph.update.later() }) {
                Text(stringResource(ua.megaopen.companion.R.string.update_later))
            }
        },
    )
}
