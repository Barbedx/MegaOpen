// Presentation only. Series names stay identical to the names used in the logs and CSV.
const ECUS = { engine: "Двигун", climate: "Клімат", uch: "UCH", esp: "ABS/ESP", airbag: "Подушки безпеки", cluster: "Панель приладів" };
export const SOURCES = { can: "CAN", diag: "DDT", raw: "Байти", gps: "GPS", log: "Журнал", derived: "Розрахунок" };
const LABELS = {
    out_temp: "Зовнішня температура", intake_temp: "Температура повітря на впуску",
    eng_temp: "Температура охолоджувальної рідини", clim_evap: "Температура випарника",
    clim_air_set: "Температура повітря на виході",
};

export function labelOf(s) { return LABELS[s.name] || s.meta.label || s.name; }
export function frameId(id) { return "0x" + id.toString(16).toUpperCase().padStart(3, "0"); }

export function origin(s) {
    const m = s.meta;
    if (m.source === "diag") return ECUS[m.ecu] + " " + m.request;
    if (m.id !== undefined) return "CAN " + frameId(m.id);
    return SOURCES[m.source];
}

// DDT2000 X84: UCH_84_J84_05_00, Climatisation_regulee_Redesign_P0_X84_SERIE
// and Clim_X84_SERIE. This explains existing values without rescaling them.
export function temperatureNote(s) {
    if (s.samples) return "Точки — виміри температури в салоні. Пунктир показує останнє відоме значення до нової відповіді або кінця поїздки. Час біля значення вказує, коли блок передав вимір. У CSV додаткові значення не записуються.";
    if (s.name === "out_temp") return "Основний показник температури надворі. Автомобіль передає його без діагностичного запиту.";
    const m = s.meta;
    if (m.source !== "diag") return "";
    switch (m.original) {
        case "Température extérieure trame C1":
            return "За описом UCH це та сама зовнішня температура, що в кадрі CAN. Відповіді на запити можуть надходити рідше.";
        case "Température extérieure (16 bits, °C)":
            return "Сире значення. У назві DDT є °C, але опис не уточнює масштаб. Не порівнюй це число напряму з градусами.";
        case "Température extérieure (8 bits, °C)":
            return "Температура в даних UCH для кондиціонера й обігріву скла. DDT подає цей байт без зсуву.";
        case "Température extérieure":
            return m.ecu === "climate" ? "Зовнішня температура, яку бачить блок клімату. Це поле не свідчить про окремий датчик." : "";
        case "depBA Temperature Ext":
            return "Зовнішня температура у звіті про обмін між частинами кліматичної системи. Для цього запиту сайт використовує додатковий опис Clim_X84_SERIE.";
        default: return "";
    }
}

export function groupOf(s) {
    const { source, ecu, group: g, unit: u } = s.meta, n = s.name;
    if (source === "raw") return [13, "Байти CAN"];
    if (source === "gps") return [12, "Навігація"];
    if (source === "log") return [14, "Лічильники плати"];
    if (source === "derived") return [10, "Пальне"];
    if (source === "diag") return [15 + Object.keys(ECUS).indexOf(ecu), ECUS[ecu]];
    if (n.startsWith("batt") || n.startsWith("alt_") || u === "V") return [0, "Акумулятор і бортмережа"];
    if (["mil", "mil_lamp", "limp_551", "limp_181", "fuel_low", "oil_press_sw"].includes(n) || n.includes("fault")) return [4, "Лампи й несправності"];
    if (u === "C" && g !== 4) return [2, "Температури"];
    if (n.endsWith("_level") || n.startsWith("fuel") || g === 3) return [3, "Рівні та пальне"];
    if (g === 9) return [1, "Двигун"];
    if (n.startsWith("wheel") || g === 6) return [8, "Колеса"];
    if (g === 0 || g === 11) return [5, "Рух"];
    if (g === 1 || g === 2 || g === 10) return [6, "Кузов, двері, світло"];
    if (g === 4) return [7, "Клімат"];
    return [11, "Інше"];
}

// The samples are separate from the raw series. A null reply explicitly ends the hold.
export function sampleIndex(samples, t) {
    let lo = 0, hi = samples.length;
    while (lo < hi) {
        const m = (lo + hi) >>> 1;
        if (samples[m].t <= t) lo = m + 1; else hi = m;
    }
    return lo - 1;
}

export function lastReading(s, t) {
    if (!s.samples || t === null) return null;
    const p = s.samples[sampleIndex(s.samples, t)];
    return p && p.v !== null && t <= p.end ? p : null;
}

export function displayValue(s, t, point = lastReading(s, t)) {
    if (point) return point.v;
    return s.samples || t === null ? null : s.at(t);
}

// Count a reading held across the left edge, never a silence or an old boot's final point.
// Stop at the first qualifying sample, even for long, dense captures.
export function inWindow(s, a, b, changesOnly) {
    if ((!s.samples && s.end < a) || s.start > b) return false;
    let first = displayValue(s, a);
    if (first !== null && !changesOnly) return true;
    for (let i = s.index(a) + 1; i < s.t.length && s.t[i] <= b; i++) {
        const v = s.v[i];
        if (!Number.isFinite(v)) continue;
        if (!changesOnly || (first !== null && v !== first)) return true;
        first = v;
    }
    return false;
}

const fold = text => text.toLowerCase().normalize("NFD").replace(/([a-z])[\u0300-\u036f]+/g, "$1").normalize("NFC");

export function signalGroups(series, { query, source, scope, selected, a, b }) {
    const words = fold(query.trim()).split(/\s+/).filter(Boolean);
    const groups = new Map();
    for (const s of series.values()) {
        const m = s.meta;
        if (source && m.source !== source) continue;
        if (scope === "selected" && !selected.includes(s.name)) continue;
        const [order, title] = groupOf(s);
        if (words.length) {
            const alias = s.name === "out_temp" ? "ext temp зовні" : "";
            const haystack = fold([labelOf(s), m.label, s.name, title, SOURCES[m.source], origin(s), m.file,
                m.id !== undefined ? frameId(m.id) : "", m.unit, alias].join(" "));
            if (!words.every(w => haystack.includes(w))) continue;
        }
        if ((scope === "window" || scope === "changes") && !inWindow(s, a, b, scope === "changes")) continue;
        if (!groups.has(order)) groups.set(order, { order, title, source: m.source, list: [] });
        groups.get(order).list.push(s);
    }
    return [...groups.values()].sort((a, b) => a.order - b.order);
}
