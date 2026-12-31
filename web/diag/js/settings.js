// The settings files of megaopen-logs/<board>/config/ as data: what each is, who reads it, the
// schema of the one that is taken back (Companion's app.json), checks, the difference, the
// commit's words. Pure: no page, no network.
//
// Who syncs what (checked in the code, 2.0.x):
//   app.json       Companion, both ways (android/.../cloud/AppSync.kt): a check at start, every
//                  10 min and 60 s after a change in the app. GitHub's copy is taken unless the
//                  app's own settings changed too since the last agreement (then the app's win).
//                  A file broken anywhere changes nothing (settings/SettingsFile.kt decode).
//   settings.json  the board's NVS settings, Companion, both ways (cloud/BoardSync.kt): while the
//                  board is on USB, every 10 min; only the keys changed on GitHub go to the board.
//   car.json       a board before 2.0 wrote it; nobody writes or reads it now.

export const FILES = [
    { id: "app", name: "app.json", title: "Companion", editable: true,
      about: "Налаштування апки Companion. Синхронізуються в обидва боки: апка перевіряє GitHub при старті і кожні 10 хв. "
           + "Зміну звідси вона забере, якщо за цей час налаштування не міняли ще й у самій апці (тоді перемагає апка)." },
    { id: "settings", name: "settings.json", title: "Плата", editable: false,
      about: "Налаштування плати (NVS). Носить їх Companion, поки плата на USB: зміну на платі пише у файл, правку файла на GitHub передає платі. "
           + "Файл із версією прошивки 1.23.x ще старий: його Companion перепише станом плати. Тут поки лише перегляд (беклог W21)." },
    { id: "car", name: "car.json", title: "Конфіг авто", editable: false,
      about: "Прив'язки сигналів, формули, правила (файл авто). З 2.0 файл на платі не живе й не синхронізується: лише перегляд останньої копії." },
];

const ALERTS = "назва сигналу попередження, напр. drive_handbrake";

/**
 * app.json, version 3 (SettingsFile.kt). type: bool | int | num | enum | text | color | list | map | plate | json.
 * min/max are the limits the app itself applies; a value outside is refused here, not cut silently.
 */
export const APP_SCHEMA = [
    { group: "Голос і попередження", fields: [
        { path: "voiceOn", type: "bool", label: "Голосові попередження", desc: "Апка озвучує попередження плати. Поки ввімкнено, працює її сервіс." },
        { path: "voiceLang", type: "enum", options: [["uk", "українська"], ["en", "англійська"], ["", "як у системі"]], label: "Мова голосу" },
        { path: "volume", type: "int", min: 0, max: 100, unit: "%", label: "Гучність голосу" },
        { path: "others", type: "bool", label: "Озвучувати й інші попередження", desc: "Попередження, для яких в апки немає своєї фрази, читаються текстом плати." },
        { path: "notify", type: "bool", label: "Сповіщення Android", desc: "Кожне попередження ще й сповіщенням, поки воно триває." },
        { path: "window", type: "bool", label: "Вікно поверх інших апок", desc: "Кожне попередження на мить показується вікном поверх інших застосунків." },
        { path: "off", type: "list", item: /^[a-z0-9_]{1,40}$/, label: "Вимкнені попередження", desc: "Через кому: " + ALERTS + "." },
        { path: "phrases", type: "map", key: /^[a-z0-9_]{1,40}$/, value: "text", label: "Свої фрази", desc: "Рядок на попередження: сигнал = фраза. " + ALERTS + "." },
        { path: "repeat", type: "map", key: /^[a-z0-9_]{1,40}$/, value: "int", min: 0, max: 600, label: "Повтор, с", desc: "Рядок на попередження: сигнал = секунди між повторами (0 = один раз)." },
    ] },
    { group: "Апка", fields: [
        { path: "autostart", type: "bool", label: "Автозапуск", desc: "Запускатися разом із головним пристроєм." },
        { path: "pre", type: "bool", label: "Оновлення: канал rc", desc: "Брати й передрелізні збірки." },
        { path: "overview", type: "list", options: ["trip", "tyres", "engine", "dynamics"], label: "Блоки огляду", desc: "Через кому, у порядку показу: trip, tyres, engine, dynamics." },
    ] },
    { group: "Машинка", fields: [
        { path: "car.body", type: "enum", options: [["estate", "універсал"], ["sedan", "седан"], ["cc", "CC, дах складено"]], label: "Кузов" },
        { path: "car.paint", type: "color", label: "Колір кузова" },
        { path: "car.finish", type: "enum", options: [["METALLIC", "металік"], ["PEARL", "перламутр"], ["SOLID", "емаль"], ["MATTE", "мат"]], label: "Покриття" },
        { path: "car.rims", type: "color", label: "Колір дисків" },
        { path: "car.head", type: "enum", options: [["WARM", "теплі"], ["COLD", "холодні"]], label: "Фари" },
        { path: "car.position", type: "enum", options: [["WARM", "теплі"], ["COLD", "холодні"]], label: "Габарити" },
        { path: "car.plate", type: "plate", label: "Номерний знак", desc: "Текст і код країни; порожній текст = без знака." },
        { path: "car.road", type: "enum", options: [["A", "A: як раніше"], ["B", "B: спокійна"], ["C", "C: дві нерухомі лінії"], ["D", "D: без дороги"]], label: "Дорога під час руху" },
        { path: "car.autoPip", type: "bool", label: "Авто-PiP" },
        { path: "car.slotCar", type: "bool", label: "У слоті лаунчера — машинка", desc: "Апка в малому вікні лаунчера відкриває машинку, а не меню." },
        { path: "car.demo", type: "bool", label: "Демо-поїздка" },
        { path: "car.dev", type: "bool", label: "Режим розробника", desc: "Сервіс › Машинка вручну, лічильник кадрів, демо." },
    ] },
    { group: "Вікно дверей і картки", fields: [
        { path: "car.doorWhen", type: "enum", options: [["always", "завжди"], ["auto", "коли екран машинки не видно"], ["off", "ніколи"]], label: "Машинка поверх апок, коли відчинено двері" },
        { path: "car.doorSize", type: "int", min: 40, max: 100, unit: "%", label: "Висота вікна дверей" },
        { path: "car.doorCarOnly", type: "bool", label: "У вікні лише машинка", desc: "Без дороги, неба й туману." },
        { path: "car.doorOpacity", type: "int", min: 30, max: 100, unit: "%", label: "Непрозорість вікна дверей" },
        { path: "car.pageOpacity", type: "int", min: 30, max: 100, unit: "%", label: "Непрозорість карток огляду" },
    ] },
    { group: "Графіка", fields: [
        { path: "gfx.preset", type: "enum", options: [["auto", "авто"], ["low", "низька"], ["mid", "середня"], ["high", "висока"], ["ultra", "ультра"]], label: "Якість" },
        { path: "gfx.backend", type: "enum", options: [["vulkan", "Vulkan"], ["gles", "OpenGL ES"]], label: "Рушій" },
        { path: "gfx.small", type: "enum", options: [["eco", "економно"], ["same", "як у великому"]], label: "У малому вікні" },
        { path: "gfx.scene", type: "text", pattern: /^[a-z0-9_-]{1,32}$/, label: "Сцена", desc: "Ідентифікатор сцени (малі латинські літери, цифри, _ і -), напр. auto, studio." },
        { path: "gfx.over", type: "json", label: "Закріплені вручну параметри", desc: "Лише перегляд: їх міняють в апці." },
    ] },
    { group: "Тиск шин (iTPMS)", fields: [
        { path: "itpms.watchPct", type: "num", min: 0.1, max: 3.0, step: 0.05, unit: "%", label: "Поріг «стежити»", desc: "Різниця швидкості колеса, з якої апка починає стежити." },
        { path: "itpms.lowPct", type: "num", min: 0.1, max: 3.0, step: 0.05, unit: "%", label: "Поріг «низький тиск»", desc: "Має бути щонайменше на 0,05 більший за поріг «стежити»." },
        { path: "itpms.learnKm", type: "int", min: 5, max: 100, unit: "km", label: "Навчання" },
    ] },
];

export const fieldsOf = schema => schema.flatMap(g => g.fields);
export const get = (o, path) => path.split(".").reduce((a, k) => (a && typeof a === "object" ? a[k] : undefined), o);
export function set(o, path, v) {
    const keys = path.split(".");
    let a = o;
    for (const k of keys.slice(0, -1)) { if (typeof a[k] !== "object" || a[k] === null) a[k] = {}; a = a[k]; }
    a[keys[keys.length - 1]] = v;
}

/** Android's colour int (signed ARGB) <-> "#rrggbb". */
export const colorHex = n => "#" + ((n >>> 0) & 0xFFFFFF).toString(16).padStart(6, "0");
export const colorInt = hex => (0xFF000000 | parseInt(hex.slice(1), 16)) | 0;

const isInt = v => typeof v === "number" && Number.isInteger(v);
const isObj = v => typeof v === "object" && v !== null && !Array.isArray(v);

/** Why a field's value would be refused, or "" (the app reads strictly: one wrong type breaks the whole file). */
export function checkField(f, v) {
    if (v === undefined) return "";                                           // a key left out keeps the app's value
    const range = () => (f.min !== undefined && v < f.min) || (f.max !== undefined && v > f.max) ? `має бути від ${f.min} до ${f.max}` : "";
    switch (f.type) {
        case "bool": return typeof v === "boolean" ? "" : "має бути так/ні";
        case "int": return isInt(v) ? range() : "має бути ціле число";
        case "num": return typeof v === "number" && Number.isFinite(v) ? range() : "має бути число";
        case "enum": return f.options.some(o => o[0] === v) ? "" : "немає такого варіанта";
        case "text": return typeof v !== "string" ? "має бути текст" : f.pattern && !f.pattern.test(v) ? "недопустимі символи" : "";
        case "color": return isInt(v) && v >= -2147483648 && v <= 2147483647 ? "" : "має бути колір";
        case "list":
            if (!Array.isArray(v) || v.some(x => typeof x !== "string")) return "має бути список слів";
            if (f.options) { const bad = v.find(x => !f.options.includes(x)); if (bad !== undefined) return `немає «${bad}»: є ${f.options.join(", ")}`; }
            if (f.item) { const bad = v.find(x => !f.item.test(x)); if (bad !== undefined) return `«${bad}» не схоже на назву сигналу`; }
            return new Set(v).size === v.length ? "" : "є повтори";
        case "map":
            if (!isObj(v)) return "має бути набір «сигнал = значення»";
            for (const [k, x] of Object.entries(v)) {
                if (!f.key.test(k)) return `«${k}» не схоже на назву сигналу`;
                if (f.value === "text" ? typeof x !== "string" : !isInt(x)) return `${k}: має бути ${f.value === "text" ? "текст" : "ціле число"}`;
                if (f.value === "int" && (x < f.min || x > f.max)) return `${k}: має бути від ${f.min} до ${f.max}`;
            }
            return "";
        case "plate":
            if (v === null) return "";
            return isObj(v) && typeof (v.text ?? "") === "string" && typeof (v.country ?? "") === "string" ? "" : "має бути текст і країна";
        case "json": return isObj(v) ? "" : "має бути об'єкт";
    }
    return "";
}

/** Everything wrong with the whole file: [{path, msg}]. Empty: Companion will take it. */
export function validate(obj, schema = APP_SCHEMA) {
    if (!isObj(obj)) return [{ path: "", msg: "файл має бути об'єктом JSON" }];
    const out = [];
    for (const f of fieldsOf(schema)) { const msg = checkField(f, get(obj, f.path)); if (msg) out.push({ path: f.path, msg }); }
    for (const k of ["car", "gfx", "itpms"]) if (obj[k] !== undefined && !isObj(obj[k])) out.push({ path: k, msg: "має бути об'єктом" });
    if (obj.v !== undefined && !isInt(obj.v)) out.push({ path: "v", msg: "версія має бути цілим числом" });
    const w = get(obj, "itpms.watchPct"), l = get(obj, "itpms.lowPct");
    if (typeof w === "number" && typeof l === "number" && l < w + 0.05 - 1e-9) out.push({ path: "itpms.lowPct", msg: "має бути щонайменше на 0,05 більший за поріг «стежити»" });
    return out;
}

/** A field's text in the form and back: list and map are typed as text. Returns {value} or {error}. */
export function parseInput(f, text) {
    const t = String(text).trim();
    if (f.type === "int" || f.type === "num") {
        if (!/^-?\d+([.,]\d+)?$/.test(t)) return { error: "має бути число" };
        const n = +t.replace(",", ".");
        return f.type === "int" && !Number.isInteger(n) ? { error: "має бути ціле число" } : { value: n };
    }
    if (f.type === "list") return { value: t ? t.split(",").map(s => s.trim()).filter(Boolean) : [] };
    if (f.type === "map") {
        const o = {};
        for (const line of t.split("\n").map(s => s.trim()).filter(Boolean)) {
            const i = line.indexOf("=");
            if (i < 1) return { error: `рядок «${line}»: потрібно «сигнал = значення»` };
            const k = line.slice(0, i).trim(), v = line.slice(i + 1).trim();
            if (f.value === "int") { if (!/^-?\d+$/.test(v)) return { error: `${k}: має бути ціле число` }; o[k] = +v; }
            else if (v) o[k] = v;                                              // an empty phrase is no phrase (the app drops it too)
        }
        return { value: o };
    }
    return { value: text };
}
export function showInput(f, v) {
    if (v === undefined || v === null) return "";
    if (f.type === "list") return v.join(", ");
    if (f.type === "map") return Object.entries(v).map(([k, x]) => `${k} = ${x}`).join("\n");
    if (f.type === "json") return JSON.stringify(v);
    return String(v);
}

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

/** What differs between two files, leaf by leaf: [{path, from, to}] (undefined: the key is not there). */
export function diff(a, b, path = "") {
    if (isObj(a) && isObj(b)) {
        const out = [];
        for (const k of new Set([...Object.keys(a), ...Object.keys(b)])) out.push(...diff(a[k], b[k], path ? path + "." + k : k));
        return out;
    }
    return same(a, b) ? [] : [{ path, from: a, to: b }];
}

/** A value as the difference and the commit show it. */
export function show(v, f) {
    if (v === undefined) return "(немає)";
    if (f?.type === "color" && typeof v === "number") return colorHex(v);
    if (typeof v === "string") return JSON.stringify(v);
    return JSON.stringify(v);
}

/** The schema's field for a difference's path (a map's or a plate's inner key belongs to its field). */
export function fieldAt(path, schema = APP_SCHEMA) {
    return fieldsOf(schema).find(f => path === f.path || path.startsWith(f.path + "."));
}

/** The commit's message: what changed, from what to what, and that it came from this page. */
export function commitMessage(device, file, changes, schema = APP_SCHEMA) {
    const line = c => `${c.path}: ${show(c.from, fieldAt(c.path, schema))} -> ${show(c.to, fieldAt(c.path, schema))}`;
    const head = changes.length === 1 ? `${device} config/${file}: ${line(changes[0])}` : `${device} config/${file}: ${changes.length} settings changed`;
    const first = head.length <= 72 ? head : `${device} config/${file}: ${changes.length === 1 ? changes[0].path + " changed" : changes.length + " settings changed"}`;
    return first + "\n\n" + changes.map(line).join("\n") + "\n\nEdited on the diagnostic page (web/diag).\n";
}

/** The file's text as it is committed: the object's own key order, two spaces, a final newline. */
export const encode = obj => JSON.stringify(obj, null, 2) + "\n";

/** UTF-8 text as the base64 GitHub's contents API wants. */
export function base64(text) {
    const b = new TextEncoder().encode(text);
    let s = "";
    for (let i = 0; i < b.length; i += 0x8000) s += String.fromCharCode(...b.subarray(i, i + 0x8000));
    return btoa(s);
}

/** A flat list of a read-only file's leaves for the table: [[path, text]]. Arrays of objects are counted, not opened. */
export function leaves(v, path = "", out = []) {
    if (isObj(v)) { for (const [k, x] of Object.entries(v)) leaves(x, path ? path + "." + k : k, out); return out; }
    if (Array.isArray(v) && v.some(x => typeof x === "object" && x !== null)) { out.push([path, `${v.length} записів`]); return out; }
    out.push([path, typeof v === "string" ? v : JSON.stringify(v)]);
    return out;
}
