#include "WebUi.h"
#include "WebUiKit.h"
#include "../utils/Scratch.h"
#include <math.h>
#include <esp_heap_caps.h>
#include "../app/CarTask.h"
#include "../app/HuTask.h"
#include "../app/CarDiag.h"
#include "../app/ObdElm.h"
#include "../diag/ObdGate.h"
#include "../diag/EngStop.h"
#include "../proto/canbox/Protocol.h"
#include "../vehicle/Rules.h"
#include "../vehicle/ExprState.h"
#include "../utils/PsramJson.h"
#include "../proto/canbox/FieldView.h"
#include "../proto/canbox/Protocol.h"
#include "../vehicle/DecodeTable.h"
#include "../vehicle/Derived.h"
#include "../utils/LogBus.h"
#include "../utils/WallClock.h"
#include "../utils/Fixed.h"

// ---------------------------------------------------------------------------
// /api/map — the RAV4 map (docs/design/web-ui.md, slice 7)
// ---------------------------------------------------------------------------
// One row per field of the head-unit protocol (Canbox::activeProtocol(), served
// by /api/catalog as `raise`): what binds it on the car, its value now, and a
// test send. The protocol's own settings (units, forms) are its registry rows
// (raise.*, /api/settings), not here.
//
// Ownership: the decode map is the car task's (Car::decodeTable(), staged);
// pins and tests are commands to it; the emitter and the UART are the hu
// task's (Hu::emitterCfg() staged, Hu::sendNowWait() a request). This file
// reads State (single aligned words) and the sniffer's copies, nothing else.
//
// Replaces /api/signals, /api/signals/unpinall, /api/emitter, POST /api/canbox
// and the scale fields of the old /api/canbox/tuning (now raise.* in
// /api/settings); those went with the old pages in
// slice 8.

using Canbox::TargetView;

namespace
{
    constexpr uint32_t TEST_MS      = 30000;
    constexpr uint8_t  MAX_EDITS    = 16;     // rows in one POST
    constexpr uint32_t APPLY_WAIT_MS = 300;   // a test's pin reaching State

    // One row of a POST, checked before anything is changed.
    using Edit = Vehicle::DecodeEdit;

    // snprintf's count, cut to what is in the buffer.
    size_t fit(int n, size_t cap) { return n < 0 ? 0 : (size_t)n < cap ? (size_t)n : cap - 1; }

    // A signal as every reply writes it (the live page, the app's feed, the
    // pushed snapshot, the formulas): its value in its own units, "null"
    // without one; its age, ms since CAN last set it, "null" when never set
    // or pinned (a pin is not a reading).
    const char* valText(char* b, size_t cap, const Vehicle::State* st, uint8_t s)
    {
        if (!st || !st->has(s)) { snprintf(b, cap, "null"); return b; }
        return Fixed::text(b, cap, st->get(s), Vehicle::meta(s).decimals);
    }
    const char* ageText(char* b, size_t cap, const Vehicle::State* st, uint8_t s, uint32_t now)
    {
        const uint32_t age = st ? st->ageMs(s, now) : Vehicle::State::NEVER;
        if (!st || age == Vehicle::State::NEVER || st->pinned(s)) snprintf(b, cap, "null");
        else snprintf(b, cap, "%lu", (unsigned long)age);
        return b;
    }

    [[maybe_unused]] int bad(PsychicRequest* r, int code, const char* id, const char* why)
    {
        char b[128];
        snprintf(b, sizeof(b), "%s%s%s", id ? id : "", id ? ": " : "", why);
        return r->reply(code, "text/plain", b);
    }

    // ?live=1: every signal, in enum order (the meta's order), as
    // [value, ageMs, src, verified, confirm, car, origin]: value null when there is none,
    // age null when CAN never set it or pinned; src c=can k=const p=pinned d=derived
    // f=a formula o=off; confirm 1 = a CAN hypothesis the owner may ✓, 2 = ✓ by the owner
    // (the factory row is a hypothesis), may be taken back, 0 = neither; car 1 =
    // the car's side of «Сигнали» (Vehicle::fromCar of the binding, a pin aside),
    // 0 = the head unit's alone; origin as State recorded it (Vehicle::Origin::text: "A 0x354",
    // "A diag 0x744", "formula", ...; "" none). Compact on purpose: the live page polls it every 1.5 s.
    void putLive(ChunkOut& out, const Vehicle::State& st, uint32_t now)
    {
        uint8_t how[Vehicle::SIG_COUNT], conf[Vehicle::SIG_COUNT] = {};
        for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
            const uint8_t* in = nullptr;
            how[s] = Vehicle::fromBoard(s) ? 'h' : st.origin(s).kind == Vehicle::Origin::App ? 'a' : st.origin(s).kind == Vehicle::Origin::Diag ? 'r' : Vehicle::Derived::inputs(s, in) ? 'd' : 'o';
        }
        // A formula over Derived's math; a row or a constant over both.
        const Expr::SigSet ft = App::Car::formulaTargets();
        for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) if (ft.has(s)) how[s] = 'f';
        App::Car::decodeTable().read([&](const Vehicle::DecodeTable& t) {
            for (uint16_t i = 0; i < t.row.size(); ++i) if (t.row[i].sig < Vehicle::SIG_COUNT) how[t.row[i].sig] = 'c';
            for (uint16_t i = 0; i < t.k.size(); ++i)   if (t.k[i].sig < Vehicle::SIG_COUNT) how[t.k[i].sig] = 'k';
            for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s)
                if (how[s] == 'c') conf[s] = t.measured(s) ? 2 : 1;
        });
        // Outside the staging mutex: the factory table is flash.
        for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s)
            if (conf[s] == 2 && Vehicle::DecodeTable::factoryMeasured(s)) conf[s] = 0;
        char b[96], v[16], a[12], o[20];
        out.put(",\"sigs\":[");
        for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
            const char h = st.pinned(s) && how[s] != 'k' ? 'p' : (char)how[s];
            out.put(b, fit(snprintf(b, sizeof(b), "%s[%s,%s,\"%c\",%d,%u,%d,\"%s\"]", s ? "," : "",
                                    valText(v, sizeof(v), &st, s), ageText(a, sizeof(a), &st, s, now), h, Vehicle::verified(s) ? 1 : 0, (unsigned)conf[s],
                                    Vehicle::fromCar((char)how[s]) ? 1 : 0, st.origin(s).text(o, sizeof(o))), sizeof(b)));
        }
        const App::Car::RuleStats as = App::Car::ruleStats();
        out.put(b, fit(snprintf(b, sizeof(b), "],\"ruleStats\":{\"fired\":%lu,\"shown\":%lu,\"dropped\":%lu}",
                                (unsigned long)as.fired, (unsigned long)as.shown, (unsigned long)as.dropped), sizeof(b)));
    }

    // ?meta=1: what the live page needs once — every signal's name, unit,
    // decimals, yes/no, group, range, and an empty slot where its Ukrainian
    // label was (the page has the words: k.sig, k.raise). The alert rules are a settings-registry
    // table: GET/POST /api/settings `alerts`, described by the catalog.
    void putMeta(ChunkOut& out)
    {
        char b[224], lo[16], hi[16];
        out.put(",\"meta\":[");
        for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
            const Vehicle::Meta& m = Vehicle::meta(s);
            out.put(b, fit(snprintf(b, sizeof(b), "%s[\"%s\",\"%s\",%u,%d,%u,%s,%s,\"%s\"]", s ? "," : "", m.name, m.unit,
                                    (unsigned)m.decimals, m.boolean ? 1 : 0, (unsigned)m.group,
                                    Fixed::text(lo, sizeof(lo), m.min, m.decimals), Fixed::text(hi, sizeof(hi), m.max, m.decimals),
                                    ""),   // the name: the page's (k.sig / k.raise in web/i18n)
                           sizeof(b)));
        }
        out.put("]");
    }
}

void WebUi::routesMap()
{
    // {send, uart, rows:[{id, src, can, k, v, how, left, raw}]}.
    // The field's name, unit, range and fw are the catalog's (`raise`); the
    // page joins the two by id. Values have the decimal point placed.
    route("/api/map", HTTP_GET, [this](PsychicRequest* r) {
        // ~450 B with the field map: per request (Scratch), not on httpd's 4 kB stack.
        Scratch<Canbox::HuConfig> cfgBox;
        if (!cfgBox) return r->reply(503, "text/plain", "no_memory");
        Canbox::HuConfig& cfg = *cfgBox;
        if (!App::Hu::emitterCfg().peek(cfg)) return r->reply(503, "text/plain", "busy");
        const uint32_t now = millis();
        // ?live=1: the live-car page's poll, every signal and no Raise rows;
        // ?meta=1: the signals' descriptions, once.
        const bool live = r->hasParam("live"), meta = r->hasParam("meta");
        // ?sig=<name>: that one car signal's binding (the signals page's
        // editor), as one row; any signal, not only a head-unit field.
        const String one = r->hasParam("sig") ? r->getParam("sig")->value() : String();
        const uint8_t oneSig = one.length() ? Vehicle::sigByName(one.c_str()) : (uint8_t)Vehicle::SIG_COUNT;
        if (one.length() && oneSig >= Vehicle::SIG_COUNT) return r->reply(404, "text/plain", "not_found");
        ChunkOut out(r);
        char b[320], v[16], k[16];
        out.put(b, fit(snprintf(b, sizeof(b), "{\"send\":%s,\"uart\":%s,\"rows\":[",
                            cfg.enabled ? "true" : "false", _cfg->s().uartEnabled ? "true" : "false"), sizeof(b)));
        const Canbox::Protocol& P = Canbox::activeProtocol();
        const uint8_t nRows = oneSig < Vehicle::SIG_COUNT ? 1 : P.fieldCount();
        for (uint8_t i = 0; !live && i < nRows; ++i) {
            struct { const char* id; uint8_t sig; uint8_t dec; } t;
            if (oneSig < Vehicle::SIG_COUNT) {
                const Vehicle::Meta& mt = Vehicle::meta(oneSig);
                t = {mt.name, oneSig, mt.decimals};
            } else {
                const TargetView rt = P.field(i);
                t = {rt.id, rt.sig, rt.dec};
            }
            // The binding, copied out under the staging mutex (the newest edit).
            Vehicle::DecodeRow row{};
            int32_t kv = 0;
            uint8_t src = Vehicle::SRC_OFF;
            if (t.sig < Vehicle::SIG_COUNT)
                App::Car::decodeTable().read([&](const Vehicle::DecodeTable& d) {
                    const int ri = d.rowOf(t.sig), ki = d.constOf(t.sig);
                    if (ri >= 0)      { row = d.row[(uint16_t)ri]; src = Vehicle::SRC_CAN; }
                    else if (ki >= 0) { kv = d.k[(uint16_t)ki].value; src = Vehicle::SRC_CONST; }
                });
            const uint32_t left = t.sig < Vehicle::SIG_COUNT ? App::Car::testLeftMs(t.sig, now) : 0;
            const bool has = _d.state && t.sig < Vehicle::SIG_COUNT && _d.state->has(t.sig);
            const char* how = left ? "test" : uiId(Vehicle::MAP_SRC, src);

            out.put(b, fit(snprintf(b, sizeof(b), "%s{\"id\":\"%s\",\"src\":\"%s\",\"k\":%s,\"v\":%s,\"how\":\"%s\"",
                                i ? "," : "", t.id, uiId(Vehicle::MAP_SRC, src),
                                Fixed::text(k, sizeof(k), kv, t.dec),
                                has ? Fixed::text(v, sizeof(v), _d.state->get(t.sig), t.dec) : "null", how), sizeof(b)));
            if (left) out.put(b, fit(snprintf(b, sizeof(b), ",\"left\":%lu", (unsigned long)((left + 999) / 1000)), sizeof(b)));
            // Computed by the board (avg speed, trip time, gear...): unbound, the
            // page says "board -> HU"; bound, its editor offers that to go back.
            if (t.sig < Vehicle::SIG_COUNT) {
                const uint8_t* in = nullptr;
                if (Vehicle::Derived::inputs(t.sig, in)) out.put(",\"calc\":true");
            }
            if (src == Vehicle::SRC_CAN) {
                out.put(",\"can\":");
                out.put(b, (size_t)Vehicle::DecodeJson::canJson(b, sizeof(b), row));
#if FEATURE_VEHICLE_CAN
                // The id's last frame, when the ID table (/api/can/sniff) has it.
                const bool ext = (row.flags & Vehicle::DF_EXT) != 0;
                const uint32_t key = ext ? (row.canId | 0x80000000u) : row.canId;
                Vehicle::CanSniffer::Entry e;
                for (uint8_t s = 0; _d.sniffer && s < _d.sniffer->count(); ++s) {
                    if (!_d.sniffer->copyAt(s, e) || !e.used || e.id != key) continue;
                    int n = snprintf(b, sizeof(b), ",\"raw\":\"0x%0*lX:", ext ? 8 : 3, (unsigned long)row.canId);
                    for (uint8_t j = 0; j < e.len && j < 8; ++j) n += snprintf(b + n, sizeof(b) - n, " %02X", e.last[j]);
                    n += snprintf(b + n, sizeof(b) - n, "\"");
                    out.put(b, (size_t)n);
                    break;
                }
#endif
            } else {
                out.put(",\"can\":null");
            }
            out.put("}");
        }
        out.put("]");
        if (live && _d.state) putLive(out, *_d.state, now);
        if (meta) putMeta(out);
        out.put("}");
        return out.finish();
    });







}

#if FEATURE_DIAG
// ---------------------------------------------------------------------------
// /api/diag — the engine's stop-frame (src/app/CarDiag.h, decision 9)
// ---------------------------------------------------------------------------
// GET: the switch, the flags, the last read (its codes, its reply raw).
// POST {eng?}: the switch, saved (on also clears a latched bus fault). Every
// other read is the app's (DIAG_REQ over the link, mo-protocol-2.0.md §10).
void WebUi::routesDiag()
{
    route("/api/diag", HTTP_GET, [](PsychicRequest* r) {
        App::CarDiag::StopView v;
        App::CarDiag::stopView(v);
        JsonDocument d(&PsramJson::instance());
        d["on"] = v.on;
        d["state"] = v.state;
        d["reads"] = v.reads;
        d["event"] = v.event;
        d["upMs"] = v.upMs;
        d["st"] = v.st;
        d["flag181"] = v.flag181;
        d["flag551"] = v.flag551;
        if (v.run != Diag::Eng::RUN_UNKNOWN) d["run"] = v.run;
        else d["run"] = nullptr;
        {
            uint8_t b[Diag::REPLY_MAX];
            const uint16_t n = App::CarDiag::stopReply(b, sizeof(b));
            char h[3 * Diag::REPLY_MAX + 1];
            size_t k = 0;
            h[0] = 0;
            for (uint16_t i = 0; i < n && k + 4 < sizeof(h); ++i) k += snprintf(h + k, sizeof(h) - k, "%s%02X", i ? " " : "", b[i]);
            d["reply"] = h;
        }
        JsonArray dtc = d["dtc"].to<JsonArray>();
        for (int8_t i = 0; i < v.dtcN && i < (int8_t)App::CarDiag::STOP_DTC_VIEW; ++i) {
            JsonObject o = dtc.add<JsonObject>();
            char c[8];
            snprintf(c, sizeof(c), "P%04X", (unsigned)v.dtc[i]);
            o["code"] = c;
            o["status"] = v.dtcSt[i];
            o["name"] = Diag::engDtcName(v.dtc[i]);
        }
        return replyDoc(r, d);
    });

    route("/api/diag", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        if (d["eng"].is<bool>())
            if (const char* why = App::CarDiag::setEng(d["eng"].as<bool>())) return r->reply(400, "text/plain", why);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // ---- /api/obd — the board as an OBD adapter (docs/design/obd-adapter.md) ----
    // GET: the switch, the arm, the counters, the pair table. POST {on?, arm?}:
    // on is saved; arm (clear / write for 10 min) only standing. The requests
    // themselves come over the link (DIAG_REQ, the ELM channel).
    route("/api/obd", HTTP_GET, [](PsychicRequest* r) {
        App::CarDiag::ObdView v;
        App::CarDiag::obdView(v);
        JsonDocument d(&PsramJson::instance());
        d["on"] = v.on;
        d["armed"] = v.armed;
        d["armLeftS"] = v.armLeftS;
        if (v.standing >= 0) d["standing"] = v.standing == 1;
        else d["standing"] = nullptr;
        d["state"] = v.state;
        d["ok"] = v.ok;
        d["neg"] = v.neg;
        d["timeouts"] = v.timeouts;
        d["refused"] = v.refused;
        d["bad"] = v.bad;
        if (v.lastTx) {
            char t[8];
            snprintf(t, sizeof(t), "%03X", (unsigned)v.lastTx);
            d["lastTx"] = t;
            d["lastAgoMs"] = v.lastAgoMs;
        }
        {                             // the ELM channel (the app's TCP 35000 over the link)
            App::ObdElm::Stats s;
            App::ObdElm::stats(s);
            JsonObject e = d["elm"].to<JsonObject>();
            e["open"] = s.open;
            e["commands"] = s.commands;
            e["sessions"] = s.sessions;
            e["busy"] = s.busy;
            e["dropped"] = s.dropped;
        }
        JsonArray ids = d["ids"].to<JsonArray>();
        for (size_t i = 0; i < Diag::Obd::pairCount(); ++i) {
            char t[16];
            const uint32_t tx = Diag::Obd::pairTx(i);
            snprintf(t, sizeof(t), "%03X/%03X", (unsigned)tx, (unsigned)Diag::Obd::replyId(tx));
            ids.add(t);
        }
        return replyDoc(r, d);
    });

    route("/api/obd", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        if (d["on"].is<bool>())
            if (const char* why = App::CarDiag::setObd(d["on"].as<bool>())) return r->reply(400, "text/plain", why);
        if (d["arm"].is<bool>())
            if (const char* why = App::CarDiag::obdArm(d["arm"].as<bool>())) return r->reply(403, "text/plain", why);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });
}
#endif

// ---------------------------------------------------------------------------
// /api/alerts — the panel alerts for the phone and tablet apps (voice)
// ---------------------------------------------------------------------------
// GET ?since=N: the alerts shown after number N (the last 16 at most), oldest
// first, and `last`, the newest number. `upMs` lets an app see a reboot (the
// numbers start again from 1). POST /api/alerts/test {sig?}: a test entry.
void WebUi::routesAlerts()
{



    route("/api/alerts", HTTP_GET, [](PsychicRequest* r) {
        const uint32_t since = r->hasParam("since") ? (uint32_t)strtoul(r->getParam("since")->value().c_str(), nullptr, 10) : 0;
        // t: the app's clock (ms since 1970), the board's date (src/utils/WallClock.h).
        if (r->hasParam("t")) WallClock::fromApp(strtoll(r->getParam("t")->value().c_str(), nullptr, 10), "wifi");
        struct List { App::Car::AlertEntry e[App::Car::ALERT_LOG]; };
        Scratch<List> list;
        if (!list) return r->reply(503, "text/plain", "heap_low");
        uint32_t last = 0;
        const uint8_t n = App::Car::alertsSince(since, list->e, App::Car::ALERT_LOG, last);
        const uint32_t now = millis();
        JsonDocument d(&PsramJson::instance());
        d["last"] = last;
        d["upMs"] = now;
        JsonArray a = d["alerts"].to<JsonArray>();
        for (uint8_t i = 0; i < n; ++i) App::Car::alertJson(a.add<JsonObject>(), list->e[i], now);
        return replyDoc(r, d);
    });

    // GET /api/live?names=speed,door_fl,...: the app's live feed (Companion's
    // CarFeed, 1.12.18): only the signals asked for, by name, as
    // {"t":ms,"v":{"speed":[value|null, ageMs|null], ...}} (value in the
    // signal's own units; age null while pinned or never set). A name this
    // firmware does not have is left out. Replaces /api/signal and the app's
    // use of the 242-signal /api/map?live=1 (which stays for the page and the
    // CAN screen).
    route("/api/live", HTTP_GET, [this](PsychicRequest* r) {
        if (!r->hasParam("names")) return r->reply(400, "text/plain", "param names");
        char want[640];
        snprintf(want, sizeof(want), "%s", r->getParam("names")->value().c_str());
        struct Out { char s[4096]; };
        Scratch<Out> mem;
        if (!mem) return r->reply(503, "text/plain", "heap_low");
        char (&out)[4096] = mem->s;
        const uint32_t now = millis();
        size_t n = (size_t)snprintf(out, sizeof(out), "{\"t\":%lu,\"v\":{", (unsigned long)now);
        bool first = true;
        char* save = nullptr;
        for (char* tok = strtok_r(want, ",", &save); tok; tok = strtok_r(nullptr, ",", &save)) {
            const uint8_t sig = Vehicle::sigByName(tok);
            if (sig >= Vehicle::SIG_COUNT) continue;
            char v[16], a[12];
            const int k = snprintf(out + n, sizeof(out) - n, "%s\"%s\":[%s,%s]", first ? "" : ",", Vehicle::meta(sig).name,
                                   valText(v, sizeof(v), _d.state, sig), ageText(a, sizeof(a), _d.state, sig, now));
            if (k < 0 || (size_t)k >= sizeof(out) - n - 4) return r->reply(413, "text/plain", "too_many");
            n += (size_t)k;
            first = false;
        }
        snprintf(out + n, sizeof(out) - n, "}}");
        return r->reply(200, "application/json", out);
    });

    route("/api/alerts/test", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        deserializeJson(d, r->body());
        // `sig`: the rule's name, the key the app's phrases know (fuel_low ...).
        const char* name = d["sig"] | "drive_no_lights";
        if (!name[0] || strlen(name) > Vehicle::RULE_NAME) return r->reply(400, "text/plain", "param sig");
        char text[48];
        snprintf(text, sizeof(text), "%s: 1", name);
        App::Car::injectAlert(name, 1, text);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });
}
