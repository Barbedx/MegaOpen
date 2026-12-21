import { clock, day } from "./chart.js";
import { history } from "./health.js";

const words = { ok: "✓ норма", warn: "▲ увага", bad: "⚠ проблема", none: "○ немає даних" };
const stamp = t => day(t) + " " + clock(t);
const number = v => v == null ? "—" : v.toFixed(2);
function el(tag, text = "", cls = "") {
    const node = document.createElement(tag);
    node.className = cls;
    node.textContent = text;
    return node;
}

export function indicator(level, short = false) {
    const mark = el("span", short ? words[level].split(" ")[0] : words[level], "condition " + level);
    mark.title = words[level];
    return mark;
}

// The same bus scale for the drive and the history. Leave gaps in both traces.
function plot(box, c, rows, series) {
    const canvas = el("canvas"), drive = !!series;
    const a = c.range.okMin - c.ecuOffsetV, b = c.range.okMax - c.ecuOffsetV;
    const traces = drive ? [series.get(c.signal), series.get(c.ecu)] : [];
    const { trip, topics } = rows[0], charge = topics[0];
    const label = "Зелена смуга — норма на шині " + a.toFixed(1) + "–" + b.toFixed(1) + " V";
    box.append(canvas, el("small", label + (drive ?
        " · синя лінія — шина" + (traces[1] ? " · бірюзова — ЕБУ" : "") + (series.get(c.df) ? " · жовта — клема DF генератора, % (шкала праворуч)" : "") +
        " · пунктир — " + c.lowV + " V · червоне — просідання · сіре — двигун не працює" :
        " · точки — медіани за поїздками, колір — стан зарядки · вуса — мінімум")));
    const observer = new ResizeObserver(draw);
    observer.observe(canvas);
    function draw() {
        const w = canvas.clientWidth, h = canvas.clientHeight;
        if (w < 100 || !h) return;
        const ratio = devicePixelRatio || 1, g = canvas.getContext("2d");
        canvas.width = w * ratio;
        canvas.height = h * ratio;
        g.scale(ratio, ratio);
        const css = getComputedStyle(canvas), color = key => css.getPropertyValue("--" + key).trim();
        const left = 43, right = w - 34, bottom = h - 22;
        let lo = c.lowV, hi = b;
        const include = v => {
            if (Number.isFinite(v)) { lo = Math.min(lo, v); hi = Math.max(hi, v); }
        };
        function points(s, visit) {
            if (!s) return;
            for (let i = Math.max(0, s.index(trip.start)); i < s.t.length && s.t[i] <= trip.end; i++)
                visit(s.v[i], Math.max(trip.start, s.t[i]));
        }
        for (const s of traces) points(s, include);
        for (const row of rows) { include(row.min); include(row.median); }
        lo = Math.floor(lo);
        hi = Math.ceil(hi);
        const y = v => bottom - (v - lo) / (hi - lo) * (bottom - 10);
        const x = t => left + (right - left) * (t - trip.start) / Math.max(1, trip.end - trip.start);
        function line(x1, y1, x2, y2, key) {
            g.strokeStyle = color(key);
            g.beginPath(); g.moveTo(x1, y1); g.lineTo(x2, y2); g.stroke();
        }
        g.fillStyle = color("ok");
        g.globalAlpha = 0.2;
        g.fillRect(left, y(b), right - left, y(a) - y(b));
        if (drive) for (const [spans, key] of [[charge.off, "dim"], [charge.spans, "bad"]]) {
            g.fillStyle = color(key);
            for (const s of spans) g.fillRect(x(s.t0), 10, Math.max(2, x(s.t1) - x(s.t0)), bottom - 10);
        }
        g.globalAlpha = 1;
        g.font = "11px system-ui";
        g.fillStyle = color("dim");
        for (let v = lo; v <= hi; v += Math.ceil((hi - lo) / 5)) {
            g.fillText(v + " V", 3, y(v) + 4);
            line(left, y(v), right, y(v), "grid");
        }
        g.textAlign = "center";
        if (drive) {
            g.setLineDash([5, 4]);
            line(left, y(c.lowV), right, y(c.lowV), "warn");
            g.setLineDash([]);
            const ticks = Math.max(1, Math.floor((right - left) / 90));
            for (let i = 0; i <= ticks; i++) {
                const t = trip.start + (trip.end - trip.start) * i / ticks;
                g.fillText(clock(t), x(t), h - 5);
            }
            const duty = series.get(c.df);
            if (duty) {
                const y2 = v => bottom - v / 100 * (bottom - 10);
                g.textAlign = "left";
                g.fillStyle = color("warn");
                for (const v of [0, 50, 100]) g.fillText(v + "%", right + 3, y2(v) + 4);
                g.textAlign = "center";
                g.strokeStyle = color("warn");
                g.lineWidth = 1;
                g.beginPath();
                let held = null;
                points(duty, (v, t) => {
                    if (held !== null) g.lineTo(x(t), y2(held));
                    if (Number.isFinite(v)) {
                        if (held === null) g.moveTo(x(t), y2(v)); else g.lineTo(x(t), y2(v));
                        held = v;
                    } else held = null;
                });
                g.stroke();
            }
            traces.forEach((s, i) => {
                g.strokeStyle = color(i ? "teal" : "accent");
                g.lineWidth = i ? 1 : 2;
                g.beginPath();
                let last = null;
                points(s, (v, t) => {
                    if (last !== null) g.lineTo(x(t), y(last));
                    if (Number.isFinite(v)) {
                        if (last === null) g.moveTo(x(t), y(v)); else g.lineTo(x(t), y(v));
                        last = v;
                    } else last = null;
                });
                g.stroke();
            });
        } else {
            const midnight = new Date(trip.start);
            midnight.setHours(0, 0, 0, 0);
            const start = midnight.getTime(), end = new Date(rows.at(-1).trip.start);
            end.setHours(24, 0, 0, 0);
            const pxAt = t => left + (right - left) * (t - start) / (end - start);
            let lastLabel = -Infinity, lastLine = -Infinity;
            while (midnight < end) {
                const t = midnight.getTime(), px = pxAt(t);
                midnight.setDate(midnight.getDate() + 1);
                if (px - lastLine >= 2) {
                    line(px, 10, px, bottom, "grid");
                    lastLine = px;
                }
                const center = (px + pxAt(midnight)) / 2;
                if (center - lastLabel >= 48) {
                    g.fillText(day(t).slice(5), center, h - 5);
                    lastLabel = center;
                }
            }
            rows.forEach(r => {
                const px = pxAt(r.trip.start);
                if (r.median === null) return;
                const key = r.topics[0].level;
                line(px, y(r.min), px, y(r.median), key);
                g.fillStyle = color(key);
                g.beginPath(); g.arc(px, y(r.median), 4, 0, Math.PI * 2); g.fill();
            });
        }
    }
    return () => observer.disconnect();
}

function historyTable(box, data, jump) {
    const table = el("table", "", "plain"), head = el("tr");
    for (const text of ["День / час", "Поїздок", "Шина, V", "Просідання, с", "Коди", "Стирання", "Пропуски", "Стан"])
        head.append(el("th", text));
    table.append(head);
    function add(row, trip, date) {
        const tr = el("tr", "", date ? "daily" : "");
        const button = el("button", date || clock(trip.start)), cell = el("td");
        cell.append(button);
        const codes = el("td");
        // one line a code: there now first, then its stored statuses
        const byCode = new Map();
        for (const r of row.records) byCode.set(r.code, [...(byCode.get(r.code) || []), r]);
        for (const [code, list] of byCode) {
            const now = list.filter(r => r.present), kept = list.filter(r => !r.present);
            const words = [now.length ? "присутній зараз (" + now.map(r => r.status).join(" ") + ")" : "",
                           kept.length ? (kept[0].status ? "збережений (" + kept.map(r => r.status).join(" ") + ")" : "статус невідомий") : ""];
            codes.append(el("div", list[0].label.split(" — ")[0] + " — " + words.filter(Boolean).join(", "), now.length ? "condition bad" : ""));
            if (date) codes.append(el("small", "уперше в завантажених даних: " + stamp(data.first.get(code))));
        }
        if (!row.records.length) codes.textContent = (date ? row.trips : [row]).some(x => x.topics[2].level === "ok") ? "Немає" : "—";
        const value = number(row.median) + (date && row.median !== null ? " (" + number(row.min) + "–" + number(row.max) + ")" : "");
        const state = el("td");
        state.append(indicator(row.level));
        tr.append(cell, el("td", row.trips?.length ?? ""), el("td", value), el("td", row.lowMs / 1000), codes,
            el("td", row.clears.map(t => clock(t)).join(", ") || "—"), el("td", row.misfires), state);
        tr.onclick = () => jump(trip);
        table.append(tr);
    }
    for (const d of data.days) {
        add(d, d.trips.at(-1).trip, d.date);
        for (const r of [...d.trips].reverse()) add(r, r.trip);
    }
    box.append(table);
}

export function healthView(ds, rules, jump, focus, older) {
    const box = document.getElementById("health"), tab = document.getElementById("tab-health");
    const data = history(rules, ds), rows = new Map(data.trips.map(r => [r.trip, r]));
    box.hidden = !rows.size;
    box.replaceChildren();
    tab.replaceChildren(el("p", "Історія охоплює лише завантажені дані. Дата відкриває останню поїздку дня."));
    if (older) {
        const button = el("button", "Дочитати старіші поїздки");
        button.onclick = older;
        tab.append(button);
    }
    let stopTrend, stopPlot, current;
    if (rows.size) {
        stopTrend = plot(tab, rules.charge, data.trips);
        historyTable(tab, data, jump);
    }
    function select(trip) {
        const row = rows.get(trip) || data.trips.at(-1);
        if (!row || row === current) return;
        current = row;
        stopPlot?.();
        const head = el("summary", "Здоров'я машини"), cards = el("div", "", "topics"), details = el("div", "", "readings");
        head.append(indicator(row.level), el("time", stamp(row.trip.start)));
        box.replaceChildren(head, cards, details);
        box.scrollTop = 0;
        function expand(item, button) {
            stopPlot?.();
            details.replaceChildren();
            const open = button.getAttribute("aria-expanded") !== "true";
            for (const b of cards.children) b.setAttribute("aria-expanded", String(open && b === button));
            box.scrollTop = 0;
            if (!open) return;
            const close = el("button", "Згорнути");
            close.onclick = () => { expand(item, button); button.focus(); };
            details.append(el("strong", item.title + " · " + words[item.level]), close);
            if (item.id === "charge") stopPlot = plot(details, rules.charge, [row], ds.series);
            for (const line of item.details.length ? item.details : [item.text]) details.append(el("div", line));
            for (const s of item.spans) {
                const b = el("button", clock(s.t0) + " – " + clock(s.t1) + " · " + (s.t1 - s.t0) / 1000 + " с · " + number(s.min) + " V");
                b.onclick = () => focus(s);
                details.append(b);
            }
        }
        for (const item of row.topics) {
            const b = el("button");
            b.append(el("strong", item.title), indicator(item.level), el("b", item.value), el("small", item.text));
            b.title = item.text;
            b.setAttribute("aria-expanded", "false");
            b.onclick = () => expand(item, b);       // the cards stay in view above the details
            cards.append(b);
        }
    }
    return { select, badge: trip => indicator(rows.get(trip).level, true),
             destroy() { stopPlot?.(); stopTrend?.(); } };
}
