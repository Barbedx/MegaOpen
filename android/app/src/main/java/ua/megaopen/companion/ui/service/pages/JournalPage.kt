package ua.megaopen.companion.ui.service.pages

import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ua.megaopen.companion.AppGraph
import ua.megaopen.companion.R
import ua.megaopen.companion.car.Sig
import ua.megaopen.companion.journal.Entry
import ua.megaopen.companion.journal.Journal
import ua.megaopen.companion.journal.Kind
import ua.megaopen.companion.journal.Span
import ua.megaopen.companion.journal.Status
import ua.megaopen.companion.ui.ActionRow
import ua.megaopen.companion.ui.Dimens
import ua.megaopen.companion.ui.Palette
import ua.megaopen.companion.ui.settings.pages.cloudQueueLine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Service › «Журнал авто» (journal/): the found refuels, oil top-ups and service resets to
 * confirm (a card each: what changed, the fields, two buttons), «Додати вручну», and the journal,
 * newest first, each entry editable. Where the confirmed ones are on their way to GitHub.
 */
@Composable
fun JournalPage(graph: AppGraph) {
    val list by graph.journal.entries.collectAsStateWithLifecycle()
    val frame by graph.car.frames.collectAsStateWithLifecycle()
    val focus by graph.journal.focus.id.collectAsStateWithLifecycle()
    var lit by remember { mutableStateOf<String?>(null) }   // the card a tap led to, framed while the page is open
    var adding by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    val pending = list.filter { it.status == Status.Pending }
    val done = list.filter { it.status == Status.Confirmed }
    val liveOdo = frame?.takeIf { it.source == "board" }?.values?.let { (it[Sig.ODO_CLUSTER] ?: it[Sig.ODOMETER])?.toLong() }

    ServicePageColumn {
        Group(stringResource(R.string.page_journal), first = true) {
            Line(stringResource(R.string.journal_note))
            val queue = cloudQueueLine(graph, ua.megaopen.companion.cloud.Cloud.Cat.Journal)
            Line(queue ?: stringResource(R.string.journal_cloud_ok), main = queue != null)
        }
        if (pending.isNotEmpty()) Group(stringResource(R.string.journal_confirm)) {
            for (e in pending) key(e.id) { Card(e.id == lit, e.id == focus, { lit = e.id; graph.journal.focus.done(e.id) }) {
                Line("${kindTitle(e.kind)} · ${when_(e.atMs)}", main = true)
                for (l in facts(e)) Line(l)
                if (e.noise) Line(stringResource(R.string.journal_noise), color = Palette.Warn)
                if (e.kind == Kind.Oil) Line(stringResource(R.string.journal_oil_unverified))
                Form(e, e.kind,
                    save = stringResource(confirmLabel(e)),
                    cancel = stringResource(if (e.noise) R.string.journal_accept else R.string.journal_not),
                    onSave = { x -> graph.journal.save(e.id) { x } },
                    onCancel = { graph.journal.drop(e.id) })
            } }
        }
        Group(stringResource(R.string.journal_add)) {
            val a = adding?.let { Kind.of(it) }
            if (a == null) Row(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
                for (k in Kind.entries) OutlinedButton(onClick = { adding = k.id }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(addLabel(k)), fontSize = Dimens.Label)
                }
            } else Card {
                Line(kindTitle(a), main = true)
                Form(Entry("", a, 0, odoKm = liveOdo), a,
                    save = stringResource(R.string.journal_save), cancel = stringResource(R.string.journal_cancel),
                    onSave = { x ->
                        graph.journal.addByHand(a, x.odoKm, x.litres, x.pricePerL, x.oilMl, x.note)
                        adding = null
                    },
                    onCancel = { adding = null })
            }
        }
        Group(stringResource(R.string.journal_list)) {
            if (done.isEmpty()) Line(stringResource(R.string.journal_empty))
            for (e in done) {
                if (editing == e.id) Card {
                    Line("${kindTitle(e.kind)} · ${when_(e.atMs)}", main = true)
                    for (l in facts(e)) Line(l)
                    Form(e, e.kind, save = stringResource(R.string.journal_save), cancel = stringResource(R.string.journal_cancel),
                        onSave = { x -> graph.journal.save(e.id) { x }; editing = null },
                        onCancel = { editing = null },
                        delete = stringResource(R.string.journal_delete) to { graph.journal.drop(e.id); editing = null })
                } else ActionRow("${when_(e.atMs)} · ${kindTitle(e.kind)}", stringResource(R.string.journal_edit),
                    note = summary(e) + if (e.unsent) " · " + stringResource(R.string.journal_unsent) else "") { editing = e.id }
            }
        }
    }
}

/** A card: a thin frame around a found entry or the form; a [lit] one is framed brighter; [seek]: scrolled into view, then [onSeen]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Card(lit: Boolean = false, seek: Boolean = false, onSeen: () -> Unit = {}, content: @Composable () -> Unit) {
    val view = remember { BringIntoViewRequester() }
    LaunchedEffect(seek) {
        if (!seek) return@LaunchedEffect
        withFrameNanos { }   // laid out first
        try { view.bringIntoView() } finally { onSeen() }   // a finger on the page stops the scroll: done too
    }
    Column(
        Modifier.fillMaxWidth().bringIntoViewRequester(view)
            .border(if (lit) 2.dp else 1.dp, if (lit) Palette.Ink else Palette.Muted, RoundedCornerShape(12.dp)).padding(Dimens.Gap * 1.5f),
        verticalArrangement = Arrangement.spacedBy(Dimens.Gap / 2),
    ) { content() }
}

/**
 * The fields of [kind] over [e]'s values: a refuel's litres and price a litre, a top-up's
 * millilitres, the odometer, a note; [onSave] gets [e] with them.
 */
@Composable
private fun Form(e: Entry, kind: Kind, save: String, cancel: String, onSave: (Entry) -> Unit, onCancel: () -> Unit,
                 delete: Pair<String, () -> Unit>? = null) {
    var litres by remember(e.id) { mutableStateOf(e.litres?.let { fmt1(it) } ?: "") }
    var price by remember(e.id) { mutableStateOf(e.pricePerL?.let { fmt2(it) } ?: "") }
    var ml by remember(e.id) { mutableStateOf(e.oilMl?.toString() ?: "") }
    var odo by remember(e.id) { mutableStateOf(e.odoKm?.toString() ?: "") }
    var note by remember(e.id) { mutableStateOf(e.note) }
    val num = KeyboardOptions(keyboardType = KeyboardType.Decimal)
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        if (kind == Kind.Refuel) {
            OutlinedTextField(litres, { litres = it }, label = { Text(stringResource(R.string.journal_litres)) },
                singleLine = true, keyboardOptions = num, modifier = Modifier.weight(1f))
            OutlinedTextField(price, { price = it }, label = { Text(stringResource(R.string.journal_price)) },
                singleLine = true, keyboardOptions = num, modifier = Modifier.weight(1f))
        }
        if (kind == Kind.Oil)
            OutlinedTextField(ml, { ml = it }, label = { Text(stringResource(R.string.journal_oil_ml)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
        OutlinedTextField(odo, { odo = it }, label = { Text(stringResource(R.string.journal_odo)) },
            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
    }
    val l = Journal.number(litres)
    val p = Journal.number(price)
    if (kind == Kind.Refuel && l != null && p != null) Line(stringResource(R.string.journal_total, fmt2(l * p)))
    OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.journal_note_field)) },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.Gap)) {
        FilledTonalButton(onClick = {
            onSave(e.copy(litres = if (kind == Kind.Refuel) l else null, pricePerL = if (kind == Kind.Refuel) p else null,
                oilMl = if (kind == Kind.Oil) Journal.number(ml)?.toInt() else null,
                odoKm = Journal.number(odo)?.toLong(), note = note.trim()))
        }, modifier = Modifier.heightIn(min = 48.dp)) { Text(save, fontSize = Dimens.Label) }
        OutlinedButton(onClick = onCancel, modifier = Modifier.heightIn(min = 48.dp)) { Text(cancel, fontSize = Dimens.Label) }
        if (delete != null)
            OutlinedButton(onClick = delete.second, modifier = Modifier.heightIn(min = 48.dp)) { Text(delete.first, fontSize = Dimens.Label, color = Palette.Bad) }
    }
}

/** What the detector saw: the tank, the range, the oil, the service counter, the stop. */
@Composable
private fun facts(e: Entry): List<String> = buildList {
    when (e.kind) {
        Kind.Refuel -> { spanText(e.fuel, R.string.journal_fact_fuel)?.let(::add); spanText(e.range, R.string.journal_fact_range)?.let(::add) }
        Kind.Oil -> spanText(e.oil, R.string.journal_fact_oil)?.let(::add)
        Kind.Service -> spanText(e.service, R.string.journal_fact_service)?.let(::add)
    }
    val parts = ArrayList<String>()
    e.parkedS?.let { parts += stringResource(R.string.journal_fact_parked, parked(it)) }
    e.odoKm?.let { parts += stringResource(R.string.journal_fact_odo, it) }
    if (parts.isNotEmpty()) add(parts.joinToString(" · "))
}

/** «before → after» of [s] in [res]; null when neither is known. */
@Composable
private fun spanText(s: Span, @StringRes res: Int): String? =
    if (s.before == null && s.after == null) null
    else stringResource(res, s.before?.let { fmt0(it) } ?: "?", s.after?.let { fmt0(it) } ?: "?")

/** One line of a confirmed entry. */
@Composable
private fun summary(e: Entry): String = buildList {
    e.odoKm?.let { add(stringResource(R.string.journal_fact_odo, it)) }
    when (e.kind) {
        Kind.Refuel -> {
            e.litres?.let { add(stringResource(R.string.journal_sum_litres, fmt1(it))) }
            e.total?.let { add(stringResource(R.string.journal_sum_total, fmt2(it))) }
        }
        Kind.Oil -> e.oilMl?.let { add(stringResource(R.string.journal_sum_ml, it)) }
        Kind.Service -> e.service.after?.let { add(stringResource(R.string.journal_fact_service, e.service.before?.let { b -> fmt0(b) } ?: "?", fmt0(it))) }
    }
    if (e.note.isNotBlank()) add(e.note)
}.joinToString(" · ")

@Composable private fun kindTitle(k: Kind) = stringResource(kindName(k))

/** A kind's name (the alert window says it too). */
@StringRes
fun kindName(k: Kind): Int = when (k) {
    Kind.Refuel -> R.string.journal_kind_refuel
    Kind.Oil -> R.string.journal_kind_oil
    Kind.Service -> R.string.journal_kind_service
}

@StringRes
private fun addLabel(k: Kind): Int = when (k) {
    Kind.Refuel -> R.string.journal_add_refuel
    Kind.Oil -> R.string.journal_add_oil
    Kind.Service -> R.string.journal_add_service
}

@StringRes
private fun confirmLabel(e: Entry): Int = when (e.kind) {
    Kind.Refuel -> if (e.noise) R.string.journal_real_refuel else R.string.journal_yes_refuel
    Kind.Oil -> R.string.journal_yes_oil
    Kind.Service -> R.string.journal_yes_service
}

private fun when_(ms: Long) = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(ms))
@Composable
private fun parked(s: Long): String = when {
    s < 60 -> stringResource(R.string.journal_dur_s, s)
    s < 3600 -> stringResource(R.string.journal_dur_min, s / 60)
    else -> stringResource(R.string.journal_dur_h, s / 3600, s % 3600 / 60)
}
private fun fmt0(x: Double) = String.format(Locale.US, "%.0f", x)
private fun fmt1(x: Double) = String.format(Locale.US, "%.1f", x).removeSuffix(".0")
private fun fmt2(x: Double) = String.format(Locale.US, "%.2f", x).removeSuffix(".00")
