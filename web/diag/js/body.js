// The car's body and power as a list of moments: ignition, accessories, the engine, the START
// button, the key card, doors, locks, belts, standing still, and which ECUs are on the bus.
// "I drove into the garage: stopped, power off, the door opened, closed, locked" (owner, 2026-12-17).
//
// Every field is the X84 broadcast matrix's (DDT2000 `v84.05`; byte N counted from 1, bit offset
// from the MSB, width), checked there first:
//   UCH_GeneralStatus 0x60D  b1.0/5 «Etat ouvrants» (xxxx1 front left ... 1xxxx boot)
//                            b2.5/1 «Etat distribution APC (copie)»      -> key_on  (the table's row)
//                            b2.6/1 «Etat alimentation by UCH» SERV      -> key_acc (the table's row)
//                            b3.3/2 «Etat de condamnation portes et coffre» (x1 boot, 1x doors)
//                            b7.4/4 «Numéro Carte ou clef» (0001..1000 card 1..4, 1111 invalid)
//                            b8.0/5 «Affichage informations VSC»
//   UCH_SystemControl 0x35D  b1.0/2 «Mode de démarrage_UCH», b2.6/2 «UCH_Ordre de Veille
//                            Endormissement», b7.5/1 «Etat Appui Push VSC»
//   UPC_GeneralStatus 0x625  b4.6/2 «UPC_Refus de dormir»
//   ECM_GeneralStatus 0x551  b6.6/2 «Etats moteur» (0 stopped, 1 stalled, 2 running, 3 cranked)
//   AIRBAG_GeneralStatus 0x651  belts and the passenger's seat (the table's rows). No frame of the
//                            matrix carries the driver's seat.
// The ECUs' presence is the frames themselves: a sender is silent when its ids stop coming.

const M = "матриця X84 v84.05";

/** Fields the board's table has no row for; decode.js adds them to its own (EXTRA). */
export const BODY_FIELDS = [
    { name: "card_no", id: 0x60D, min: 7, f: d => d[6] & 15, unit: "", group: 10, label: "Картка-ключ (номер)",
      states: Object.assign([], { 1: "№1", 2: "№2", 4: "№3", 8: "№4", 15: "немає" }),
      note: `${M}: UCH_GeneralStatus 0x60D b7.4/4 «Numéro Carte ou clef» (1111 = invalide)` },
    { name: "vsc_msg", id: 0x60D, min: 8, f: d => d[7] >> 3, unit: "", group: 10, label: "Напис про картку на щитку",
      states: Object.assign([], { 0: "нема", 1: "ласкаво просимо", 2: "вставте картку", 3: "картку не знайдено", 4: "вільні руки: несправність",
          5: "вільні руки: несправність, див. інструкцію", 6: "картку не знайдено + зумер", 7: "натисніть STOP двічі",
          8: "зчитувач картки несправний", 9: "натисніть гальмо + START", 10: "вийміть картку + зумер", 11: "обмежений режим картки",
          14: "гальмо + START або зчеплення", 15: "коробку в P або N", 16: "нейтраль або зчеплення", 17: "вийміть картку",
          18: "запуск із відкритим багажником: вставте картку", 19: "підтвердіть зупинку двигуна", 20: "запуск…",
          21: "педаль не втримано", 22: "несправність зчитувача", 28: "екран погашено" }),
      note: `${M}: UCH_GeneralStatus 0x60D b8.0/5 «Affichage informations VSC»` },
    { name: "start_push", id: 0x35D, min: 7, f: d => (d[6] >> 2) & 1, unit: "", bool: true, group: 10, label: "Кнопка START/STOP натиснута",
      note: `${M}: UCH_SystemControl 0x35D b7.5/1 «Etat Appui Push VSC»` },
    { name: "uch_start_mode", id: 0x35D, min: 1, f: d => d[0] >> 6, unit: "", group: 10, label: "UCH: режим запуску",
      states: Object.assign([], { 0: "зупинити двигун", 1: "резерв", 2: "увімкнути +APC", 3: "запуск" }),
      note: `${M}: UCH_SystemControl 0x35D b1.0/2 «Mode de démarrage_UCH»` },
    { name: "uch_sleep", id: 0x35D, min: 2, f: d => d[1] & 3, unit: "", group: 10, label: "UCH: наказ засинати",
      states: Object.assign([], { 0: "засинати", 3: "не спати" }),
      note: `${M}: UCH_SystemControl 0x35D b2.6/2 «UCH_Ordre de Veille Endormissement» (00 endormissement demandé, 11 confirmation de réveil)` },
    { name: "upc_sleep", id: 0x625, min: 4, f: d => d[3] & 3, unit: "", group: 10, label: "UPC: готовність заснути",
      states: Object.assign([], { 1: "не готовий", 2: "готовий заснути" }),
      note: `${M}: UPC_GeneralStatus 0x625 b4.6/2 «UPC_Refus de dormir» (01 non prêt, 10 prêt à s'endormir)` },
];

/** Who sends what (the matrix's frame names): a sender is on the bus while any of its ids comes. */
export const NODES = [
    { key: "esp", name: "ABS/ESP", ids: [0x284, 0x285, 0x2A0, 0x354, 0x244] },
    { key: "ecm", name: "ЕБУ двигуна", ids: [0x181, 0x1F9, 0x551, 0x511, 0x161, 0x061] },
    { key: "uch", name: "UCH (блок кузова)", ids: [0x60D, 0x35D, 0x500, 0x505] },
    { key: "upc", name: "UPC (блок під капотом)", ids: [0x625, 0x215] },
    { key: "cluster", name: "Щиток приладів", ids: [0x5C5, 0x645, 0x715] },
    { key: "airbag", name: "Блок подушок", ids: [0x651] },
    { key: "eps", name: "Підсилювач керма", ids: [0x5E4] },
    { key: "angle", name: "Датчик кута керма", ids: [0x0C2] },
    { key: "clim", name: "Блок клімату", ids: [0x374] },
    { key: "roof", name: "Блок даху", ids: [0x684] },
    { key: "escl", name: "Замок керма", ids: [0x581] },
];

/** The ring keeps an unchanged frame once in 5 s: a sender is gone when none came for longer. */
export const IDLE_MS = 7000;
const STILL_MS = 3000;

/** Spans [[a, b]] merged; those closer than `join` become one. */
export function merge(spans, join = 0) {
    const out = [];
    for (const s of [...spans].sort((x, y) => x[0] - y[0])) {
        const p = out[out.length - 1];
        if (p && s[0] - p[1] <= join) p[1] = Math.max(p[1], s[1]); else out.push([s[0], s[1]]);
    }
    return out;
}

/**
 * When each sender was on the bus: [{key, name, spans}], from the ids' own spans (Decoder.seen).
 * A span is [first, last, slack]: `slack` ms is how late the true end may be. The ring keeps a
 * frame that did not change only once in 5 s, so a sender whose last frames were such keyframes
 * may have gone on for up to that long after the last one kept.
 */
export function nodeSpans(seen) {
    return NODES.map(n => {
        const own = n.ids.flatMap(id => seen.get(id) || []);
        const spans = merge(own, IDLE_MS).map(([a, b]) => {
            const lasts = own.filter(s => s[1] === b);                      // the id(s) that came last
            const gap = Math.min(...lasts.map(s => s[1] - (s[2] ?? s[1])));
            return [a, b, gap > 1000 ? 5000 : 0];
        });
        return { key: n.key, name: n.name, spans };
    }).filter(n => n.spans.length);
}

/** The value changes of a series: [t, from, to]; the first value after a silence is not a change. */
export function changes(s) {
    const out = [];
    if (!s) return out;
    let prev = null;
    for (let i = 0; i < s.t.length; i++) {
        const v = s.v[i];
        if (Number.isNaN(v)) { prev = null; continue; }
        if (prev !== null && v !== prev) out.push([s.t[i], prev, v]);
        prev = v;
    }
    return out;
}

const DOORS = [["door_fl", "Двері водія"], ["door_fr", "Двері пасажира"], ["door_rl", "Задні ліві двері"], ["door_rr", "Задні праві двері"], ["boot", "Багажник"]];
export const KIND_COLOR = { ign: "#d9a514", acc: "#7b8794", eng: "#2e9e5b", key: "#c77dff", door: "#4c9bff", lock: "#ff7b54", belt: "#2ec4c6",
                            move: "#9aa8b8", node: "#e0392b", data: "#5b6472" };

/**
 * Everything that happened to the body and the power, in order: [{t, kind, text}].
 * `spans`: the stretches of data [[a, b]] (a boot's ring each), to tell a sender that went silent
 * from the data that ended.
 */
export function bodyEvents(series, seen, spans) {
    const ev = [];
    const add = (t, kind, text) => ev.push({ t, kind, text });
    const onoff = (name, kind, on, off) => { for (const [t, , to] of changes(series.get(name))) add(t, kind, to ? on : off); };

    onoff("key_on", "ign", "Запалювання увімкнено (+APC)", "Запалювання вимкнено (+APC знято)");
    onoff("key_acc", "acc", "Живлення аксесуарів увімкнено (SERV)", "Живлення аксесуарів вимкнено (SERV)");
    for (const [t, from, to] of changes(series.get("eng_state")))
        add(t, "eng", to === 3 ? "Стартер крутить двигун" : to === 2 ? "Двигун заведено" : to === 1 ? "Двигун зупиняється" : from === 3 ? "Двигун не завівся" : "Двигун заглушено");
    for (const [t, , to] of changes(series.get("start_push"))) if (to) add(t, "key", "Натиснуто кнопку START/STOP");
    for (const [t, , to] of changes(series.get("uch_start_mode")))
        if (to !== 1) add(t, "key", "UCH: " + ["запит зупинити двигун", "", "запит увімкнути запалювання", "запит запуску двигуна"][to]);
    for (const [t, , to] of changes(series.get("card_no")))
        add(t, "key", to === 15 ? "Картку-ключ більше не видно" : `Картку-ключ ${series.get("card_no").meta.states[to] || to} розпізнано`);
    const vsc = series.get("vsc_msg");
    for (const [t, , to] of changes(vsc)) if (to) add(t, "key", `Напис на щитку: «${vsc.meta.states[to] || to}»`);
    for (const [name, word] of DOORS) onoff(name, "door", `${word}: відчинено`, `${word}: зачинено`);
    for (const [t, from, to] of changes(series.get("locked"))) {
        if ((from ^ to) & 2) add(t, "lock", to & 2 ? "Двері замкнено" : "Двері відімкнено");
        if ((from ^ to) & 1) add(t, "lock", to & 1 ? "Багажник замкнено" : "Багажник відімкнено");
    }
    onoff("belt_drv", "belt", "Ремінь водія пристебнуто", "Ремінь водія відстебнуто");
    onoff("belt_pass", "belt", "Ремінь пасажира пристебнуто", "Ремінь пасажира відстебнуто");
    onoff("pass_present", "belt", "Пасажир сів на сидіння", "Сидіння пасажира порожнє");
    onoff("handbrake", "move", "Ручник затягнуто", "Ручник відпущено");
    onoff("reverse", "move", "Задню передачу ввімкнено", "Задню передачу вимкнено");
    for (const [t, , to] of changes(series.get("uch_sleep"))) if (to === 0) add(t, "node", "UCH наказує шині засинати");
    for (const [t, , to] of changes(series.get("upc_sleep"))) if (to === 2) add(t, "node", "UPC готовий заснути");

    // standing and moving: the speed at zero for STILL_MS is a stop, the first speed after one is a start
    const sp = series.get("speed");
    if (sp) {
        let still = null, moving = null;
        for (let i = 0; i < sp.t.length; i++) {
            const v = sp.v[i], t = sp.t[i];
            if (Number.isNaN(v)) { if (moving === true && still !== null) add(still, "move", "Машина зупинилась"); still = null; moving = null; continue; }
            if (v > 0) { if (moving === false) add(t, "move", "Машина рушила"); moving = true; still = null; continue; }
            if (still === null) still = t;
            if (moving === true && t - still >= STILL_MS) { add(still, "move", "Машина зупинилась"); moving = false; }
            else if (moving === null && t - still >= STILL_MS) moving = false;
        }
        if (moving === true && still !== null) add(still, "move", "Машина зупинилась");     // the data ended with the car at zero
    }

    // who is on the bus: a sender whose frames stop while others go on went silent; all at once is the data's end
    const ends = spans.map(s => s[1]), starts = spans.map(s => s[0]);
    const atEnd = t => ends.some(e => e - t < IDLE_MS && e >= t), atStart = t => starts.some(s => t - s < IDLE_MS && t >= s);
    for (const n of nodeSpans(seen)) for (const [a, b, slack] of n.spans) {
        if (!atStart(a)) add(a, "node", `${n.name}: з'явився на шині`);
        if (!atEnd(b)) add(b, "node", `${n.name}: замовк (останній кадр${slack ? "; кадр без змін пишеться раз на 5 с, тож до 5 с пізніше" : ""})`);
    }
    for (const [a, b] of spans) { add(a, "data", "Початок даних кільця CAN"); add(b, "data", "Кінець даних кільця CAN"); }
    return ev.sort((x, y) => x.t - y.t);
}
