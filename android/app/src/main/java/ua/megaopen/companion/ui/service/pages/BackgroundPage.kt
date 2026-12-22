package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.canview.Sources
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.diag.poll.PollConfig
import ua.megaopen.companion.diag.poll.Poller
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.ChoiceRow
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.ToggleRow
import ua.megaopen.companion.ui.settings.pages.save
import ua.megaopen.companion.ui.toast

/**
 * Service › «Фонове читання» (docs/design/can-architecture.md §2.5; the poller is the app's since
 * 2.0, diag/poll/Poller): what the app asks the car's ECUs for by itself through the board. Each
 * source with its switch, its pace and, where the block has them, its identities (VIN, part
 * numbers: Settings.ids, off by default), its state from the poller; then the values taken with
 * «Читати постійно» in «Діагностика», each with its pace and the way out. Reads only, one request
 * at a time. A change is saved at once; the poller takes it on its next turn.
 */
@Composable
fun BackgroundPage(graph: AppGraph) {
    val board by graph.connection.board.collectAsStateWithLifecycle()
    val rows by graph.poller.sources.collectAsStateWithLifecycle()
    val settings by graph.settings.values.collectAsStateWithLifecycle()
    val report by graph.poller.report.collectAsStateWithLifecycle()
    val roof by graph.poller.roof.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    // the values read constantly are a file of the app's: read again after each change made here
    var rev by remember { mutableIntStateOf(0) }

    fun change(old: Sources.Source, new: Sources.Source) {
        val ok = graph.poller.set(old.id, new.on.takeIf { it != old.on }, new.intervalMs.takeIf { it != old.intervalMs })
        if (!ok) toast(ctx, ctx.getString(R.string.mon_refused, old.id))
    }

    ServicePageColumn {
        Group(stringResource(R.string.page_background), first = true) {
            Line(stringResource(R.string.mon_note))
            if (board == null) Line(stringResource(R.string.svc_no_board), main = true)
            if (rows.isEmpty()) Line(stringResource(R.string.mon_loading))
        }
        report?.let { r -> Group(stringResource(R.string.cov_title)) { CoverageLines(r) } }
        for (s in rows) Group(sourceName(s.id)) {
            val block = Poller.blockOf(s.id)?.takeIf { Poller.readsIds(s.id) }
            SourceRow(s, block?.let { b -> (b in settings.ids) to { v: Boolean -> graph.save { setIds(b, v) } } }) { new -> change(s, new) }
            if (s.id == Poller.ROOF) roof?.let { RoofLines(it, graph.roofText) }
            if (s.id == PollConfig.DDT_WATCH) {
                val kept = remember(rev, rows) { graph.watchStore.rows() }
                if (kept.isEmpty()) Line(stringResource(R.string.mon_watch_none))
                for (r in kept) WatchLine(r, s.rows.firstOrNull { it.name == r.name },
                    setMs = { ms -> graph.watchStore.setMs(r.name, ms); rev++ },
                    remove = { graph.watchStore.remove(r.name); rev++ })
            }
        }
    }
}

/**
 * What the last drive's polling recorded (diag/poll/Coverage): the drive, then each source with its
 * answers, their rate and the longest time without one and why. A source that gave nothing is red.
 */
@Composable
private fun CoverageLines(r: ua.megaopen.companion.diag.poll.Coverage.Report) {
    val hms = { ms: Long -> ua.megaopen.companion.diag.poll.Coverage.hms(ms) }
    Line(stringResource(R.string.cov_drive, hms(r.fromMs), hms(r.toMs)), main = true)
    Line(stringResource(if (r.startSeen) R.string.cov_start_yes else R.string.cov_start_no), color = if (r.startSeen) Palette.Ok else Palette.Warn)
    for (x in r.rows) {
        val name = sourceName(x.id)
        when {
            !x.on && x.asked == 0L -> Line(stringResource(R.string.cov_off, name), color = Palette.InkDim)
            x.ok == 0L -> Line(stringResource(R.string.cov_none, name, x.asked) + whyText(x.why), color = Palette.Bad)
            else -> Line(stringResource(R.string.cov_row, name, x.ok, x.asked, x.perS, span(x.gapMs), hms(x.gapAt)) + whyText(x.gapWhy))
        }
    }
}

@Composable
private fun whyText(why: String): String = when (why) {
    "" -> ""
    ua.megaopen.companion.diag.poll.Coverage.EVENT -> " (" + stringResource(R.string.cov_why_event) + ")"
    ua.megaopen.companion.diag.poll.Coverage.UNREAD -> " (" + stringResource(R.string.cov_why_unread) + ")"
    ua.megaopen.companion.diag.poll.Coverage.RAN -> " (" + stringResource(R.string.cov_why_ran) + ")"
    ua.megaopen.companion.diag.poll.Coverage.TESTER -> " (" + stringResource(R.string.cov_why_tester) + ")"
    ua.megaopen.companion.diag.poll.Coverage.KEY_OFF -> " (" + stringResource(R.string.cov_why_key) + ")"
    "timeout" -> " (" + stringResource(R.string.cov_why_silent) + ")"
    else -> " ($why)"
}

/** A gap's length: "4.2 s" under a minute, else "12 min 05 s" by the page's words. */
@Composable
private fun span(ms: Long): String =
    if (ms < 60_000) stringResource(R.string.cov_s, ms / 1000.0) else stringResource(R.string.cov_min_s, ms / 60_000, ms / 1000 % 60)

/** The roof's last read (diag/poll/Roof): its codes by name, what a movement waits for, the block's mode, its cycles without an error. */
@Composable
private fun RoofLines(r: ua.megaopen.companion.diag.poll.Roof.Read, t: ua.megaopen.companion.diag.poll.RoofText) {
    val none = stringResource(R.string.roof_not_read)
    Line(stringResource(R.string.roof_at, ua.megaopen.companion.diag.poll.Coverage.hms(r.atMs)))
    if (r.codes.isEmpty()) Line(stringResource(R.string.roof_no_codes), color = Palette.Ok)
    for (c in r.codes) Line(stringResource(if (c.now) R.string.roof_code_now else R.string.roof_code_stored, c.code, c.name.ifEmpty { stringResource(R.string.mon_dtc_unnamed) }),
        main = true, color = if (c.now) Palette.Bad else Palette.Warn)
    val unmet = r.unmet
    Line(stringResource(R.string.roof_unmet, when {
        unmet == null -> none
        unmet.isEmpty() -> stringResource(R.string.roof_unmet_none)
        else -> unmet.joinToString("; ", transform = t::unmet)
    }), color = if (unmet.isNullOrEmpty()) Palette.InkDim else Palette.Warn)
    Line(stringResource(R.string.roof_mode, r.mode?.let(t::mode) ?: none,
        r.error?.let { stringResource(if (it) R.string.roof_yes else R.string.roof_no) } ?: none), color = if (r.error == true) Palette.Bad else Palette.InkDim)
    Line(stringResource(R.string.roof_cycles, r.cycles?.toString() ?: none))
}

/** One value read constantly: its name and what it reads now, its pace, «Не читати». */
@Composable
private fun WatchLine(r: WatchRow.Row, live: Sources.Row?, setMs: (Int) -> Unit, remove: () -> Unit) {
    val value = live?.value ?: stringResource(if (live?.state == "parked") R.string.mon_watch_parked else R.string.mon_watch_wait)
    ActionRow(r.label.ifEmpty { r.name }, stringResource(R.string.mon_watch_remove),
        stringResource(R.string.mon_watch_where, value, r.tx, r.req.chunked(2).joinToString(" ")), onClick = remove)
    ChoiceRow(stringResource(R.string.mon_interval), (WatchRow.INTERVALS + r.ms).distinct().sorted(), r.ms, { interval(it.toLong()) }, pick = setMs)
}

/** One source: its state line, the switch (not for the broadcast), its pace, its identities' switch ([ids]: on now, and the setter), its signals. */
@Composable
private fun SourceRow(s: Sources.Source, ids: Pair<Boolean, (Boolean) -> Unit>?, set: (Sources.Source) -> Unit) {
    val facts = listOfNotNull(
        s.ecuText?.let { stringResource(R.string.mon_ecu, it) },
        stateWord(s.state),
        s.why,
        s.agoMs?.let { age(it) },
        s.fps?.let { stringResource(R.string.mon_fps, it) },
        s.dtc?.let { stringResource(R.string.mon_dtc, s.dtcNow ?: 0, it - (s.dtcNow ?: 0)) },
        s.reqPerS?.let { stringResource(R.string.mon_rate, it) },
        s.replyMs?.let { stringResource(R.string.mon_reply_ms, it) },
    ).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Line(facts, main = true, color = when (Sources.tone(s.state)) {
            Sources.Tone.Ok -> Palette.Ok
            Sources.Tone.Busy -> Palette.Warn
            Sources.Tone.Bad -> Palette.Bad
            Sources.Tone.Idle -> Palette.InkDim
        })
        // every code the block gave, by its number and name (the roof's are in its own lines: RoofLines)
        if (s.id != Poller.ROOF) for (c in s.codes) {
            val name = c.name.ifEmpty { stringResource(R.string.mon_dtc_unnamed) }
            Line(stringResource(if (c.now) R.string.roof_code_now else R.string.roof_code_stored, c.code, name) +
                (if (c.rest) " (" + stringResource(R.string.mon_dtc_rest) + ")" else if (c.noFault) " (" + stringResource(R.string.mon_dtc_no_fault) + ")" else ""),
                color = if (c.rest || c.noFault) Palette.InkDim else if (c.now) Palette.Bad else Palette.Warn)
        }
        s.warn?.let { Line(warnText(it), color = Palette.Warn) }
        // the engine's misfires this trip, by cylinder: detections of the ECU's flags (MisfireWatch.LIMIT)
        s.misfires?.let { m ->
            Line(stringResource(R.string.mon_misfires, m[0], m[1], m[2], m[3]), color = if (m.any { it > 0 }) Palette.Warn else Palette.InkDim)
            Line(stringResource(R.string.mon_misfire_hint))
        }
        if (s.switchable) ToggleRow(stringResource(R.string.mon_on), s.on) { set(s.copy(on = it)) }
        else Line(stringResource(R.string.mon_passive))
        s.intervalMs?.let { cur ->
            ChoiceRow(stringResource(R.string.mon_interval), Sources.intervals(cur, s.intervals), cur,
                { interval(it) }) { set(s.copy(intervalMs = it)) }
        }
        ids?.let { (on, setIds) -> ToggleRow(stringResource(R.string.pb_ids), on, stringResource(R.string.pb_ids_note), setIds) }
        if (s.signals.isNotEmpty() && s.id != PollConfig.DDT_WATCH) Line(s.signals.joinToString(", "))
    }
}

/** A row's warning by the board's key; an unknown key is shown raw. */
@Composable
private fun warnText(key: String): String = when (key) {
    "cluster_reboot" -> stringResource(R.string.mon_warn_cluster_reboot)
    else -> key
}

/** A source's name; an id the app does not know is shown as the board says it. */
@Composable
internal fun sourceName(id: String): String = when (id) {
    "broadcast" -> stringResource(R.string.mon_src_broadcast)
    "climate" -> stringResource(R.string.mon_src_climate)
    "indicators" -> stringResource(R.string.mon_src_indicators)
    "engine_stop" -> stringResource(R.string.mon_src_engine_stop)
    "engine_watch" -> stringResource(R.string.mon_src_engine_watch)
    "blk_engine" -> stringResource(R.string.mon_src_blk_engine)
    "ddt_watch" -> stringResource(R.string.mon_src_ddt_watch)
    "blk_abs" -> stringResource(R.string.mon_src_blk_abs)
    "blk_dae" -> stringResource(R.string.mon_src_blk_dae)
    "blk_cluster" -> stringResource(R.string.mon_src_blk_cluster)
    "blk_climate" -> stringResource(R.string.mon_src_blk_climate)
    "blk_uch" -> stringResource(R.string.mon_src_blk_uch)
    "blk_roof" -> stringResource(R.string.mon_src_blk_roof)
    "blk_upc" -> stringResource(R.string.mon_src_blk_upc)
    "blk_escl" -> stringResource(R.string.mon_src_blk_escl)
    "blk_airbag" -> stringResource(R.string.mon_src_blk_airbag)
    "blk_fpa" -> stringResource(R.string.mon_src_blk_fpa)
    "blk_gearbox" -> stringResource(R.string.mon_src_blk_gearbox)
    "blk_lpg" -> stringResource(R.string.mon_src_blk_lpg)
    else -> id
}

/** A state's word; one the app does not know is shown raw. */
@Composable
private fun stateWord(state: String): String = when (state) {
    "off" -> stringResource(R.string.mon_st_off)
    "idle" -> stringResource(R.string.mon_st_idle)
    "waiting" -> stringResource(R.string.mon_st_waiting)
    "quiet" -> stringResource(R.string.mon_st_quiet)
    "backoff" -> stringResource(R.string.mon_st_backoff)
    "unread" -> stringResource(R.string.mon_st_unread)
    "stopped" -> stringResource(R.string.mon_st_stopped)
    "fault" -> stringResource(R.string.mon_st_fault)
    "refused" -> stringResource(R.string.mon_st_refused)
    "sweep" -> stringResource(R.string.mon_st_sweep)
    "pass" -> stringResource(R.string.mon_st_pass)
    "live" -> stringResource(R.string.mon_st_live)
    "obd" -> stringResource(R.string.mon_st_obd)
    else -> state
}

/** "150 ms", "5 s", "2 min". */
@Composable
private fun interval(ms: Long): String = when {
    ms < 1000 -> stringResource(R.string.mon_ms, ms.toInt())
    ms >= 120_000 && ms % 60_000 == 0L -> stringResource(R.string.mon_minutes, (ms / 60_000).toInt())
    else -> stringResource(R.string.mon_seconds, (ms / 1000).toInt())
}

/** "12 s ago", "3 min ago", "2 h ago". */
@Composable
private fun age(ms: Long): String = when {
    ms < 60_000 -> stringResource(R.string.mon_ago_s, (ms / 1000).toInt())
    ms < 3_600_000 -> stringResource(R.string.mon_ago_min, (ms / 60_000).toInt())
    else -> stringResource(R.string.mon_ago_h, (ms / 3_600_000).toInt())
}
