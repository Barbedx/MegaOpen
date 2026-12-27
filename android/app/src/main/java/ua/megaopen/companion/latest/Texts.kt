package ua.megaopen.companion.latest

import java.util.Locale

/** The words of LATEST.md and the journal, Ukrainian or English (the app's language). Pure. */
class Texts(val uk: Boolean) {
    private fun s(u: String, e: String) = if (uk) u else e
    private fun n(x: Double, d: Int = 1) = String.format(Locale.ROOT, "%.${d}f", x)

    val title get() = s("Останні дані машини", "The car's latest data")
    val updated get() = s("Оновлено", "Updated")
    val board get() = s("плата", "board")
    val running get() = s("поїздка триває", "drive in progress")
    val finished get() = s("поїздка завершена", "drive finished")
    val noTrip get() = s("поїздок ще не було", "no drive yet")
    val lastTrip get() = s("Остання поїздка", "Last drive")
    val trip get() = s("Поїздка", "Drive")
    val start get() = s("Початок", "Start")
    val end get() = s("Кінець", "End")
    val duration get() = s("Тривалість", "Duration")
    val distance get() = s("Відстань (GPS)", "Distance (GPS)")
    val maxSpeed get() = s("Найбільша швидкість", "Top speed")
    val maxRpm get() = s("Найбільші оберти", "Top rpm")
    val map get() = s("карта", "map")
    val tripPage get() = s("сторінка поїздки", "drive page")
    val boardLog get() = s("лог плати", "board log")
    val appLog get() = s("лог апки", "app log")
    val onMap get() = s("на карті", "on the map")
    val eventsMap get() = s("лише події", "events only")
    val log get() = s("лог", "log")
    val codes get() = s("Коди помилок", "Fault codes")
    val noAppCodes get() = s("Апка ще не читала коди мотора", "The app has not read the engine's codes yet")
    fun noCodesAt(at: String) = s("Немає (мотор, прочитано о $at)", "None (the engine, read at $at)")
    fun codesAt(at: String) = s("Мотор, прочитано о $at:", "The engine, read at $at:")
    fun stopFrame(at: String?) = s("Стоп-кадр двигуна${at?.let { " $it" } ?: ""}: знімок того моменту, не поточні коди",
        "The engine's stop-frame${at?.let { " of $it" } ?: ""}: a snapshot of that moment, not the current codes")
    fun blockCodes(block: String, at: String) = s("$block, прочитано о $at:", "$block, read at $at:")
    val noName get() = s("назви в базі нема", "no base has its name")
    val state get() = s("Стан", "State")
    fun codeState(status: Int, uds: Boolean) = (if (ua.megaopen.companion.diag.poll.CarReads.dtcPresent(status, uds)) s("є зараз", "there now")
        else if (status and (if (uds) 0x08 else 0x40) != 0) s("збережений", "stored") else s("не підтверджений", "not confirmed")) + " (0x%02X)".format(status)
    val code get() = s("Код", "Code")
    val what get() = s("Що це", "What")
    val status get() = s("Статус", "Status")
    val journal get() = s("Журнал", "Journal")
    val noEvents get() = s("Подій не було", "Nothing happened")
    val pastTrips get() = s("Попередні поїздки", "Earlier drives")
    val values get() = s("Показники", "Values")
    val valuesNote get() = s(
        "Лише показники машини, що мають значення. «Коли» — коли плата востаннє отримала значення.",
        "Only the car's values that have one. «When»: when the board last got it.",
    )
    val sig get() = s("Показник", "Value")
    val value get() = s("Значення", "Reading")
    val whenTaken get() = s("Коли", "When")
    val from get() = s("Звідки", "From")
    val charts get() = s("Графіки поїздки", "The drive's charts")
    val km get() = s("км", "km")
    val min get() = s("хв", "min")
    val sec get() = s("с", "s")
    val ago get() = s("тому", "ago")

    fun gone(what: String) = s("Зникло: $what", "Gone: $what")
    fun level(what: String, a: Double, b: Double) = "$what: ${n(a, 0)} → ${n(b, 0)}"
    fun refuel(what: String, a: Double, b: Double) = s("Заправка", "Refuel") + ": $what ${n(a, 0)} → ${n(b, 0)} L"
    fun dip(minV: Double, secs: Long) = s("Провал напруги до ${n(minV, 2)} V, $secs с", "Voltage dip to ${n(minV, 2)} V, $secs s")
    fun dtcOn(code: String, name: String) = s("Код з'явився", "Code appeared") + ": $code" + if (name.isNotEmpty()) " ($name)" else ""
    fun dtcOff(code: String) = s("Код зник", "Code gone") + ": $code"
    fun dtcPresent(code: String, name: String) = s("Несправність знову є зараз", "The fault is there again") + ": $code" + if (name.isNotEmpty()) " ($name)" else ""
    fun dtcStored(code: String, name: String) = s("Несправності зараз немає, код лишився в пам'яті", "The fault is not there now, the code stays stored") + ": $code" + if (name.isNotEmpty()) " ($name)" else ""
    /** A code's line with its block in front and its status bytes behind; [before]: the block's read before, "" none. */
    fun ofBlock(block: String, text: String, statuses: String, before: String) = "$block. $text" +
        (if (statuses.isEmpty()) "" else s(", статус ", ", status ") + statuses) +
        (if (before.isEmpty()) "" else s("; попереднє читання о ", "; the read before at ") + before)
    /** A polled source for a person: the block's own title for its codes. */
    fun source(id: String, title: String?) = when (id) {
        "engine_watch" -> s("Мотор: параметри", "Engine: values")
        "blk_engine" -> s("Мотор: коди помилок", "Engine: fault codes")
        "climate" -> s("Клімат: параметри", "Climate: values")
        "indicators" -> s("UCH: поворотники та параметри", "UCH: indicators and values")
        "ddt_watch" -> s("«Читати постійно»", "Values read constantly")
        else -> (title ?: id.removePrefix("blk_")) + s(": коди помилок", ": fault codes")
    }
    val covTitle = s("Що записано", "What was recorded")
    fun covDrive(from: String, to: String, start: Boolean) = s("Читання блоків $from – $to. Запуск мотора ", "Block reads $from – $to. The engine start ") +
        if (start) s("записано.", "is recorded.") else s("**не записано** (мотор уже працював, коли почалось читання).", "is **not recorded** (the engine already ran when the reads began).")
    val covHead = s("| джерело | відповідей / запитів | за секунду | найдовша перерва | від | причина |", "| source | answers / requests | a second | longest gap | from | why |")
    val covOff = s("вимкнено", "off")
    val covNone = s("**жодної відповіді**", "**no answer**")
    fun covWhy(why: String) = when (why) {
        "read with the ignition on before the start and after the stop only" -> s("читається з увімкненим запалюванням до заведення і після глушіння", "read with the ignition on before the start and after the stop")
        "the engine already ran when the reads began: next after the stop" -> s("мотор уже працював, коли почалось читання: наступне читання після глушіння", "the engine already ran when the reads began: the next read is after the stop")
        "not read: the key went off or the engine started before its turn" -> s("не прочитано: запалювання згасло або мотор завели раніше; наступного разу перший", "not read: the key went off or the engine started first; it goes first next time")
        "a tester has the block" -> s("блок зайняла «Діагностика»", "«Діагностика» had the block")
        "the key is off" -> s("запалювання вимкнене", "the ignition is off")
        "timeout" -> s("блок мовчав", "the block was silent")
        else -> why
    }
    fun covGap(ms: Long) = if (ms < 60_000) n(ms / 1000.0) + s(" с", " s") else "${ms / 60_000}" + s(" хв ", " min ") + "${ms / 1000 % 60}" + s(" с", " s")
    /** The ECU's lamp's state, as the board names it. */
    fun milState(m: String) = when (m) {
        "off" -> s("вимкнена", "off")
        "on" -> s("горить", "on")
        "blinking" -> s("блимає", "blinking")
        "lamp test" -> s("перевірка лампи", "lamp test")
        else -> m
    }
    fun mil(from: String, to: String, blinks: Int, secs: Long) =
        "Check Injection: ${milState(from)} → ${milState(to)}" +
            if (blinks > 0) s(" (блимала $blinks×, $secs с за поїздку)", " (blinked $blinks×, $secs s this drive)") else ""
    fun misfire(cyl: Int, n: Int, perMin: Int, rpm: Int?, coolant: Int?) =
        s("Пропуск запалювання, циліндр $cyl", "Misfire, cylinder $cyl") +
            s(" ($n за поїздку, $perMin за хвилину", " ($n this drive, $perMin in a minute") +
            (rpm?.let { s(", $it об/хв", ", $it rpm") } ?: "") + (coolant?.let { ", $it °C" } ?: "") + ")"
    val misfires get() = s("Пропуски 1/2/3/4", "Misfires 1/2/3/4")
    /** What the misfire count is (MisfireWatch.LIMIT, the English its own words). */
    val misfireHint get() = s(
        "виявлення, а не кожен пропуск: мотор дає прапорець на циліндр, апка читає його кожні ~0,75 с " +
            "(~0,25 с протягом хвилини після пропуску, ~0,5 с на старті); частіші пропуски рахуються один раз",
        ua.megaopen.companion.diag.poll.MisfireWatch.LIMIT,
    )
    val milBlinked get() = s("Check Injection блимала", "Check Injection blinked")
    val notRead get() = s("не читалось", "not read")
    fun blinks(k: Int, secs: Long) = s("$k× ($secs с)", "$k× ($secs s)")

    fun tripStart() = s("Початок поїздки", "Drive started")
    fun tripEnd(km: Double, mins: Long) = s("Кінець поїздки", "Drive ended") + ": ${n(km)} ${this.km}, $mins ${this.min}"

    /** Where a value came from, by the board's letter. */
    fun source(src: Char, origin: String): String {
        val k = when (src) {
            'c' -> s("кадр CAN", "CAN frame")
            'r' -> s("діагностика", "diagnostic read")
            'f' -> s("формула", "formula")
            'd' -> s("обчислено", "derived")
            'k' -> s("стала", "constant")
            'p' -> s("закріплено", "pinned")
            'h' -> s("плата", "the board")
            'a' -> s("апка", "the app")
            else -> "—"
        }
        return if (origin.isNotEmpty() && origin != "formula") "$k · `$origin`" else k
    }

    /** The headings of the values, in the page's order ([Groups]). */
    fun group(g: Groups.G): String = when (g) {
        Groups.G.Power -> s("Акумулятор і бортмережа", "Battery and power")
        Groups.G.Engine -> s("Мотор", "Engine")
        Groups.G.Temps -> s("Температури", "Temperatures")
        Groups.G.Levels -> s("Рівні та пальне", "Levels and fuel")
        Groups.G.Warnings -> s("Лампи й несправності", "Lamps and faults")
        Groups.G.Drive -> s("Рух", "Driving")
        Groups.G.Body -> s("Кузов, двері, світло", "Body, doors, lights")
        Groups.G.Climate -> s("Клімат", "Climate")
        Groups.G.Tyres -> s("Колеса", "Wheels")
        Groups.G.Own -> s("Мої показники", "My own values")
        Groups.G.Board -> s("Плата", "The board")
        Groups.G.Other -> s("Інше", "Other")
    }
}

/** Which heading a signal goes under. Pure. */
object Groups {
    enum class G { Power, Engine, Temps, Levels, Warnings, Drive, Body, Climate, Tyres, Own, Board, Other }

    // the board's groups (src/vehicle/Signals.h Group)
    private const val DRIVE = 0; private const val BODY = 1; private const val LIGHTS = 2; private const val TRIP = 3
    private const val CLIMATE = 4; private const val TPMS = 6; private const val ENGINE = 9; private const val SAFETY = 10
    private const val DYNAMICS = 11; private const val USER = 12; private const val BOARD = 13

    fun of(s: Snap.Sig): G {
        val n = s.name
        return when {
            n.startsWith("batt") || n.contains("volt") || s.unit == "V" -> G.Power
            n in EventWatch.WARN || n.contains("fault") || n == "oil_press_sw" -> G.Warnings
            s.unit == "C" && s.group != CLIMATE -> G.Temps
            n.endsWith("_level") || n.startsWith("fuel") || n == "range" || s.group == TRIP -> G.Levels
            s.group == ENGINE -> G.Engine
            n.startsWith("wheel") || s.group == TPMS -> G.Tyres
            s.group == DRIVE || s.group == DYNAMICS -> G.Drive
            s.group == BODY || s.group == LIGHTS || s.group == SAFETY -> G.Body
            s.group == CLIMATE -> G.Climate
            s.group == USER -> G.Own
            s.group == BOARD -> G.Board
            else -> G.Other
        }
    }
}
