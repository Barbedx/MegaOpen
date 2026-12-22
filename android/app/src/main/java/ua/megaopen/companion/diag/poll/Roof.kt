package ua.megaopen.companion.diag.poll

import ua.megaopen.companion.ddt.Ddt
import ua.megaopen.companion.ddt.DdtDecode

/**
 * The CC's roof block (UCT, 0x74B) by its DDT file `UCT_E84_SERIE_3`: reads only. After the codes
 * (`17 FF 00`), in the same pass:
 *  - `21 0F`, the request «Last Error» that DDT shows on its screen «Current Error»: the
 *    conditions («Precond ...») a roof movement needs, a bit each, 1 = met by the items' names
 *    ("... OK"; the file gives the bit no list of words);
 *  - `21 04` «general system infos», denied outside a session: «Operating Control Mode», «Global
 *    Error», «Roof Cycles without Error».
 * Every byte comes from the file's items, found here by their names. Pure: RoofTest.
 */
object Roof {
    const val CONDITIONS = "210F"
    const val GENERAL = "2104"

    data class Code(val code: String, val name: String, val now: Boolean)

    /**
     * One pass at [atMs] (wall clock). [unmet]: the conditions not met, by DDT's names; [mode]: the
     * mode's number in DDT's list. Null: that read gave nothing ([missed]: the request and why).
     * [raw]: the whole replies in hex, by request: the car's block is version 0004, the file describes
     * 0000..0002, so the log keeps the bytes to check the cut values against.
     */
    data class Read(
        val atMs: Long, val codes: List<Code>, val unmet: List<String>?,
        val mode: Int?, val error: Boolean?, val cycles: Int?, val missed: Map<String, String> = emptyMap(),
        val raw: Map<String, String> = emptyMap(),
    ) {
        /** The log's line, every pass. */
        fun line(t: RoofText): String = "poll: blk_roof read: " + listOf(
            "cycles without error ${cycles ?: "?"}",
            "mode " + (mode?.let(t::mode) ?: "?"),
            "global error " + when (error) { null -> "?"; true -> "yes"; false -> "no" },
            "conditions not met: " + (unmet?.let { u -> if (u.isEmpty()) "none" else u.joinToString("; ", transform = t::unmet) } ?: "?"),
        ).joinToString(", ") + missed.entries.joinToString("") { ", ${it.key} not read (${it.value})" } +
            raw.entries.joinToString("") { ", raw ${it.key}: ${it.value}" }
    }

    /** [replies]: request -> the positive reply; [reads]: the file's requests. */
    fun read(atMs: Long, codes: List<Code>, replies: Map<String, ByteArray>, missed: Map<String, String>, reads: List<Ddt.Request>): Read {
        fun raw(req: String, name: String): Int? {
            val i = CarReads.request(reads, req)?.items?.firstOrNull { it.name == name } ?: return null
            return replies[req]?.let { DdtDecode.raw(it, i) }?.toInt()
        }
        val conditions = CarReads.request(reads, CONDITIONS)?.items.orEmpty().filter { it.name.startsWith("Precond ") }
        val bits = conditions.map { it.name to raw(CONDITIONS, it.name) }
        return Read(
            atMs, codes,
            unmet = if (bits.isEmpty() || bits.any { it.second == null }) null else bits.filter { it.second == 0 }.map { it.first },
            mode = raw(GENERAL, "Operating Control Mode"),
            error = raw(GENERAL, "Global Error")?.let { it != 0 },
            cycles = raw(GENERAL, "Roof Cycles without Error"),
            missed = missed,
            raw = replies.mapValues { (_, b) -> b.joinToString("") { "%02X".format(it.toInt() and 0xFF) } },
        )
    }
}

/** The roof file's words for a person, Ukrainian or DDT's own English ([uk] false). Pure: RoofTest. */
class RoofText(val uk: Boolean) {
    /** A code's name from its DDT text ([ddt], the file's `FirstDTC` list). */
    fun code(ddt: String): String = if (!uk) ddt else CODES[ddt] ?: timeout(ddt) ?: ddt

    /** A condition of `21 0F` that is not met. */
    fun unmet(ddt: String): String = if (uk) UNMET[ddt] ?: ddt else ddt.substringAfter(": ") + ": no"

    fun mode(n: Int): String = (if (uk) MODES_UK else MODES).getOrNull(n) ?: n.toString()

    /** `Timeout Close trunklid P2 (cl. roof) 3`: the step that did not end in its time. P1, P2 and the numbers are DDT's. */
    private fun timeout(ddt: String): String? {
        val m = STEP.matchEntire(ddt) ?: return null
        val (act, part, phase, way, n) = m.destructured
        val a = when (act) { "Open" -> "відкривання"; "Close" -> "закривання"; else -> "відмикання / відкривання" }
        return "Час вийшов: $a " + (if (part == "roof") "даху" else "кришки багажника") + (if (phase.isEmpty()) "" else " $phase") +
            (if (way == "op") " (дах відкривається)" else " (дах закривається)") + (if (n.isEmpty()) "" else " $n")
    }

    companion object {
        private val STEP = Regex("""Timeout (Unlock / Open|Open|Close) (trunklid|roof)(?: (P\d))? \((op|cl)\. roof\)(?: (\d+))?""")

        /** «Operating Control Mode»'s list, 0..5. */
        val MODES = listOf("Defect", "Stop Mode", "ModeDegradee", "Closable", "Full Mode", "Init Mode")
        private val MODES_UK = listOf("несправність", "зупинено", "обмежений", "можна закрити", "повний", "запуск блока")

        val UNMET = mapOf(
            "Precond 1: HS driver magnetic valves OK" to "силовий ключ електроклапанів несправний",
            "Precond 1: Operating voltage" to "напруга живлення поза межами",
            "Precond 1: Runtime StopMode OK" to "час у режимі зупинки вичерпано",
            "Precond 1: Valve 1 OK" to "електроклапан 1 несправний",
            "Precond 1: Valve 2 OK" to "електроклапан 2 несправний",
            "Precond 2: HS driver hydraulic pump OK" to "силовий ключ гідронасоса несправний",
            "Precond 2: Relais 1 OK" to "реле 1 несправне",
            "Precond 2: Relais 2 OK" to "реле 2 несправне",
            "Precond 2: Servitude ON" to "живлення «servitude» вимкнене",
            "Precond 3: Hall sensors OK" to "датчики Холла несправні",
            "Precond 3: No roof timeout" to "рух даху не вклався в час",
            "Precond 3: Position switches OK" to "кінцеві вимикачі несправні",
            "Precond 3: Rollbar retracted" to "дуги безпеки не складені",
            "Precond 3: Roof in known position" to "положення даху невідоме",
            "Precond 3: Trunklid closed" to "багажник не закритий",
            "Precond 3: Vehicle speed <3km/h" to "швидкість 3 км/год або більше",
            "Precond 4: Rollo closed" to "шторка багажника не закрита",
            "Precond 4: Runtime Hydraulic Pump OK" to "час роботи гідронасоса вичерпано",
        )

        private val CODES = mapOf(
            "Timing EEPROM defect" to "Дефект EEPROM: часи",
            "Error EEPROM defect" to "Дефект EEPROM: помилки",
            "Supply voltage low" to "Низька напруга живлення",
            "Supply voltage high" to "Висока напруга живлення",
            "Copy NWM Bus Off" to "Шина CAN: блок вимкнувся з шини (Bus Off)",
            "Copy NWM Mute Module" to "Шина CAN: блок даху мовчить",
            "Copy NWM Prod Abs UCH" to "Шина CAN: нема даних від UCH",
            "Copy NWM Prod Abs TdB" to "Шина CAN: нема даних від щитка приладів",
            "Copy NWM Prod Abs ECM" to "Шина CAN: нема даних від блока мотора",
            "Copy NWM Prod Abs ABS" to "Шина CAN: нема даних від ABS",
            "Copy NWM Prod Abs 5" to "Шина CAN: нема даних від блока 5",
            "Timeout StopMode Magn Valves" to "Час вийшов: режим зупинки, електроклапани",
            "Timeout StopMode Hydr Pump" to "Час вийшов: режим зупинки, гідронасос",
            "Timeout Button Roof" to "Кнопка даху постійно натиснута",
            "Timeout Button Windows" to "Кнопка вікон постійно натиснута",
            "Invalid roof position" to "Неможливе положення даху",
            "Hallsensor roof open" to "Датчик Холла «дах відкритий»",
            "Hallsensor trunklid open" to "Датчик Холла «багажник відкритий»",
            "HS driver magnetic valves" to "Силовий ключ електроклапанів",
            "HS driver hydraulic pump" to "Силовий ключ гідронасоса",
            "Relais trunklid 1" to "Реле кришки багажника 1",
            "Relais trunklid 2" to "Реле кришки багажника 2",
            "Magnetic valve 1" to "Електроклапан 1",
            "Magnetic valve 2" to "Електроклапан 2",
            "Switch 'Roof closed'" to "Вимикач «дах закритий»",
            "Switch 'Roof bolted'" to "Вимикач «дах замкнений»",
            "Switch 'Rollbar'" to "Вимикач дуг безпеки",
            "Switch 'Trunklid bolted left'" to "Вимикач «багажник замкнений зліва»",
            "Switch 'Trunklid bolted right'" to "Вимикач «багажник замкнений справа»",
            "Switch 'Windows up'" to "Вимикач «вікна вгору»",
            "Switch 'Windows down'" to "Вимикач «вікна вниз»",
            "Switch 'Rollo closed'" to "Вимикач «шторка багажника закрита»",
            "Switch 'Rollbar ECU'" to "Сигнал блока дуг безпеки",
            "Rollbar Error" to "Несправність дуг безпеки",
            "Rollbar ECU Error" to "Несправність блока дуг безпеки",
            "Mode Degrade used" to "Блок працював в обмеженому режимі",
        )
    }
}
