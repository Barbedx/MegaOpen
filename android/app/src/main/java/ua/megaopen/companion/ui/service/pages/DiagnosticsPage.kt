package ua.megaopen.companion.ui.service.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtClient
import ua.megaopen.companion.ddt.DdtDecode
import ua.megaopen.companion.ddt.DdtIdent
import ua.megaopen.companion.ddt.WatchRow
import ua.megaopen.companion.diag.ObdReq
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.ChoiceRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.toast

/**
 * Service › «Діагностика» (docs/design/can-architecture.md §2.5, step 10b): the six ECUs of the
 * car, each opened with the DDT file named for it until «Ідентифікувати» (`21 80`) picks the
 * file by the reply; the file's read requests, each read once on a tap (`10 C0` first when the
 * file asks) and shown decoded with the raw reply; «Коди помилок» (`17 FF 00`) with the file's
 * names; «Взяти в спостереження» on an item: a row appended to the board's watch, then the
 * offer to switch the watch on. One request at a time; the work is [DdtClient]'s.
 */
@Composable
fun DiagnosticsPage(graph: AppGraph) {
    val board by graph.connection.board.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val client = graph.ddtClient

    var slot by remember { mutableStateOf(DdtIdent.CAR.first()) }
    var ecu by remember { mutableStateOf<Ddt.Ecu?>(null) }
    var loading by remember { mutableStateOf(true) }
    var ident by remember { mutableStateOf<DdtClient.Ident?>(null) }
    var busy by remember { mutableStateOf(false) }
    // the last refusal or failure, as a message; obd_off adds the adapter's button
    var fail by remember { mutableStateOf<ObdReq.Result?>(null) }
    var codes by remember { mutableStateOf<DdtClient.Got.Ok<DdtClient.Reply>?>(null) }
    val replies = remember { mutableStateMapOf<String, DdtClient.Got.Ok<DdtClient.Reply>>() }
    var watchMsg by remember { mutableStateOf<String?>(null) }
    var offerWatch by remember { mutableStateOf(false) }

    LaunchedEffect(slot) {
        loading = true; ecu = null; ident = null; fail = null; codes = null; replies.clear()
        ecu = withContext(Dispatchers.IO) { runCatching { client.fallback(slot) }.getOrNull() }
        loading = false
    }

    /** One request at a time: [work] on the main thread (its board calls through [io]), its failure shown. */
    fun ask(work: suspend () -> ObdReq.Result?) {
        if (busy) return
        busy = true; fail = null
        scope.launch {
            try {
                fail = work()
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                fail = ObdReq.Result.Lost(e.message ?: e.javaClass.simpleName)
            } finally { busy = false }
        }
    }

    fun take(e: Ddt.Ecu, req: Ddt.Request, item: Ddt.Item) {
        if (busy) return
        busy = true
        scope.launch {
            val t = try {
                withContext(Dispatchers.IO) { client.take(e.head.tx, req, item) }
            } catch (x: CancellationException) { throw x } catch (x: Exception) {
                DdtClient.Take.Refused(x.message ?: x.javaClass.simpleName)
            } finally { busy = false }
            watchMsg = when (t) {
                is DdtClient.Take.Ok -> ctx.getString(R.string.ddt_w_ok, t.row.name)
                is DdtClient.Take.No -> ctx.getString(whyText(t.why))
                is DdtClient.Take.Refused -> ctx.getString(R.string.ddt_w_refused, t.why)
            }
            offerWatch = t is DdtClient.Take.Ok && !t.watchOn
            toast(ctx, watchMsg!!)
        }
    }

    ServicePageColumn {
        Group(stringResource(R.string.page_diagnostics), first = true) {
            Line(stringResource(R.string.ddt_note))
            if (board == null) Line(stringResource(R.string.svc_no_board), main = true)
            ChoiceRow(stringResource(R.string.ddt_ecu), DdtIdent.CAR, slot, { stringResource(slotName(it.id)) }) {
                if (!busy) slot = it
            }
        }

        val e = ecu
        Group(stringResource(slotName(slot.id))) {
            when {
                loading -> Line(stringResource(R.string.ddt_loading))
                e == null -> Line(stringResource(R.string.ddt_no_file, ident?.pick?.file ?: slot.file), color = Palette.Bad)
                else -> {
                    val id = ident
                    Line(when (id?.pick?.how) {
                        null -> stringResource(R.string.ddt_file_none, e.head.file)
                        DdtIdent.How.Exact -> stringResource(R.string.ddt_file_exact, e.head.file)
                        DdtIdent.How.Close -> stringResource(R.string.ddt_file_close, e.head.file)
                        DdtIdent.How.Default -> stringResource(R.string.ddt_file_default, e.head.file)
                    }, main = true, color = if (id?.pick?.how == DdtIdent.How.Default) Palette.Warn else null)
                    id?.pick?.ident?.let { Line(stringResource(R.string.ddt_ident_ids, it.diag, it.supplier, it.soft, it.version)) }
                }
            }
            ActionRow(stringResource(R.string.ddt_identify), stringResource(if (busy) R.string.ddt_busy else R.string.ddt_identify),
                stringResource(R.string.ddt_identify_note), enabled = !busy && board != null) {
                val s = slot
                ask {
                    when (val g = io { client.identify(s) }) {
                        is DdtClient.Got.Ok -> {
                            ident = g.v
                            if (g.v.ecu != null && g.v.ecu.head.file != ecu?.head?.file) { codes = null; replies.clear() }
                            ecu = g.v.ecu
                            null
                        }
                        is DdtClient.Got.Fail -> g.r
                    }
                }
            }
            fail?.let { f ->
                Line(failText(f), main = true, color = Palette.Bad)
                if (f is ObdReq.Result.Refused && f.code == DdtClient.OBD_OFF)
                    ActionRow(stringResource(R.string.ddt_f_obd_off), stringResource(R.string.ddt_adapter_on), enabled = !busy) {
                        scope.launch {
                            val why = withContext(Dispatchers.IO) { client.adapterOn() }
                            if (why == null) fail = null
                            else toast(ctx, ctx.getString(R.string.ddt_f_refused, why))
                        }
                    }
            }
            watchMsg?.let { Line(it, main = true) }
            if (offerWatch)
                ActionRow(stringResource(R.string.ddt_w_off), stringResource(R.string.ddt_w_on), enabled = !busy) {
                    scope.launch {
                        val why = withContext(Dispatchers.IO) { client.watchOn() }
                        if (why == null) { offerWatch = false; watchMsg = ctx.getString(R.string.ddt_w_on_ok) }
                        else toast(ctx, ctx.getString(R.string.ddt_f_refused, why))
                    }
                }
        }

        if (e == null) return@ServicePageColumn

        Group(stringResource(R.string.ddt_codes)) {
            ActionRow(stringResource(R.string.ddt_codes), stringResource(R.string.ddt_codes_read), stringResource(R.string.ddt_codes_note),
                enabled = !busy && board != null) {
                ask {
                    when (val g = io { client.codes(e) }) {
                        is DdtClient.Got.Ok -> { codes = g; null }
                        is DdtClient.Got.Fail -> g.r
                    }
                }
            }
            codes?.let { c ->
                if (c.session) Line(stringResource(R.string.ddt_session_sent))
                Line(stringResource(R.string.ddt_raw, DdtDecode.hex(c.v.resp)))
                val list = c.v.dtcs.orEmpty()
                if (list.isEmpty()) Line(stringResource(R.string.ddt_codes_none), main = true, color = Palette.Ok)
                for (d in list) {
                    Line(d.codeText + (d.name?.let { " · $it" } ?: ""), main = true, color = Palette.Warn)
                    val details = d.details.filter { !it.missing }.joinToString(" · ") { v -> "${v.item.name}: ${valueText(v)}" }
                    Line(if (details.isEmpty()) d.raw else "$details · ${d.raw}")
                }
            }
        }

        Group(stringResource(R.string.ddt_reads)) {
            val reads = e.reads
            if (reads.isEmpty()) Line(stringResource(R.string.ddt_reads_none))
            for (req in reads) {
                val got = replies[req.bytes]
                val note = spaced(req.bytes) + if (req.session) " · " + stringResource(R.string.ddt_session) else ""
                ActionRow(req.name, stringResource(if (got != null) R.string.ddt_hide else R.string.ddt_read), note,
                    enabled = got != null || (!busy && board != null)) {
                    if (got != null) replies.remove(req.bytes)
                    else ask {
                        when (val g = io { client.read(e, req) }) {
                            is DdtClient.Got.Ok -> { replies[req.bytes] = g; null }
                            is DdtClient.Got.Fail -> g.r
                        }
                    }
                }
                if (got != null) Column(Modifier.padding(start = Dimens.Pad), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (got.session) Line(stringResource(R.string.ddt_session_sent))
                    Line(stringResource(R.string.ddt_raw, DdtDecode.hex(got.v.resp)))
                    for (v in got.v.values) ItemRow(v, enabled = !busy && board != null) { take(e, req, v.item) }
                }
            }
        }
    }
}

/** One decoded item: its name, the value (or "not in the reply") and the raw bits, and «Взяти в спостереження». */
@Composable
private fun ItemRow(v: DdtDecode.Value, enabled: Boolean, onWatch: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(v.item.name, color = Palette.Ink, fontSize = Dimens.Body)
            val shown = if (v.missing) stringResource(R.string.ddt_item_missing) else valueText(v)
            val raw = v.raw?.let { " · " + stringResource(R.string.ddt_item_raw, "0x" + java.lang.Long.toHexString(it).uppercase()) } ?: ""
            Text(shown + raw, color = if (v.missing) Palette.Muted else Palette.Ok, fontSize = Dimens.Label)
        }
        Spacer(Modifier.width(Dimens.Gap))
        if (!v.missing) OutlinedButton(onClick = onWatch, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.ddt_watch), fontSize = Dimens.Label)
        }
    }
}

/** [block] off the main thread: the board's calls and the database. */
private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }

private fun valueText(v: DdtDecode.Value): String = if (v.unit.isEmpty()) v.text else "${v.text} ${v.unit}"

/** "21C1" as "21 C1". */
private fun spaced(hex: String): String = hex.chunked(2).joinToString(" ")

private fun slotName(id: String): Int = when (id) {
    "engine" -> R.string.ddt_slot_engine
    "climate" -> R.string.ddt_slot_climate
    "uch" -> R.string.ddt_slot_uch
    "esp" -> R.string.ddt_slot_esp
    "airbag" -> R.string.ddt_slot_airbag
    else -> R.string.ddt_slot_cluster
}

private fun whyText(w: WatchRow.Why): Int = when (w) {
    WatchRow.Why.Text -> R.string.ddt_w_text
    WatchRow.Why.Wide -> R.string.ddt_w_wide
    WatchRow.Why.LittleEndian -> R.string.ddt_w_little
    WatchRow.Why.Request -> R.string.ddt_w_request
    WatchRow.Why.Scale -> R.string.ddt_w_scale
    WatchRow.Why.Full -> R.string.ddt_w_full
    WatchRow.Why.Taken -> R.string.ddt_w_taken
    WatchRow.Why.Already -> R.string.ddt_w_already
}

/** A failed request in words: the board's refusal codes it knows, the ECU's NRC, no answer. */
@Composable
private fun failText(f: ObdReq.Result): String = when (f) {
    is ObdReq.Result.Refused -> when (f.code) {
        DdtClient.OBD_OFF -> stringResource(R.string.ddt_f_obd_off)
        "obd_busy" -> stringResource(R.string.ddt_f_busy)
        "obd_quiet" -> stringResource(R.string.ddt_f_quiet)
        else -> stringResource(R.string.ddt_f_refused, f.code)
    }
    is ObdReq.Result.Negative -> stringResource(R.string.ddt_f_negative, "%02X".format(f.nrc))
    ObdReq.Result.NoAnswer -> stringResource(R.string.ddt_f_no_answer)
    ObdReq.Result.Bad -> stringResource(R.string.ddt_f_bad)
    is ObdReq.Result.Lost -> stringResource(R.string.ddt_f_lost, f.code)
    is ObdReq.Result.Ok -> ""
}
