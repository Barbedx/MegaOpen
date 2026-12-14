#include "WebUi.h"
#include "WebUiKit.h"
#include "../utils/Scratch.h"
#include <math.h>
#include <esp_heap_caps.h>
#include "../app/CarTask.h"
#include "../app/HuTask.h"
#include "../app/CarDiag.h"
#include "../app/ObdElm.h"
#include "../diag/ClimDiag.h"
#include "../diag/ObdGate.h"
#include "../diag/Sources.h"
#include "../diag/S3000.h"
#include "../diag/Blocks.h"
#include "../proto/canbox/Protocol.h"
#include "../cfg/CarFile.h"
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

    int bad(PsychicRequest* r, int code, const char* id, const char* why)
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
            how[s] = Vehicle::fromBoard(s) ? 'h' : st.origin(s).kind == Vehicle::Origin::Diag ? 'r' : Vehicle::Derived::inputs(s, in) ? 'd' : 'o';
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
        const uint8_t oneSig = one.length() ? Vehicle::sigByName(one.c_str()) : Vehicle::SIG_COUNT;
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
// /api/diag — the climate ECU's 21 C1 and 21 90 on CAN A (src/app/CarDiag.h)
// ---------------------------------------------------------------------------
// GET: the switches, what it is doing, the last reply. POST {on?, interval?,
// probe?, uch?, uchProbe?, eng?, engProbe?, engWatch?}: on/interval/uch/eng/engWatch are saved (switching on clears a latched bus fault);
// probe = one request now, its reply in the log.
void WebUi::routesDiag()
{
    route("/api/diag", HTTP_GET, [](PsychicRequest* r) {
        App::CarDiag::View v;
        App::CarDiag::view(v);
        char hex[3 * sizeof(v.reply) + 1] = "";
        size_t k = 0;
        for (uint8_t i = 0; i < v.replyLen && k + 4 < sizeof(hex); ++i)
            k += snprintf(hex + k, sizeof(hex) - k, "%s%02X", i ? " " : "", v.reply[i]);
        JsonDocument d(&PsramJson::instance());
        d["on"]        = v.on;
        d["session"]   = v.session;
        d["inSession"] = v.inSession;
        d["interval"]  = v.intervalS;
        d["state"]     = v.state;
        d["last"]      = v.last;
        d["nrc"]       = v.nrc;
        d["reply"]     = hex;
        d["lastAgoMs"] = v.lastAgoMs;
        d["ok"]        = v.ok;
        d["timeouts"]  = v.timeouts;
        d["negatives"] = v.negatives;
        d["bad"]       = v.bad;
        d["sent"]      = v.sent;
        d["tx"]        = v.tx;
        if (v.haveValues) {
            d["cabin"] = v.cabinX10 / 10.0;
            d["sun"]   = v.sunWm2;
        }
        {                             // the indicators, UCH 0x745 (CarDiag::setUch)
            auto hx = [](const uint8_t* b, uint8_t n, char* out, size_t cap) {
                size_t k = 0; out[0] = 0;
                for (uint8_t i = 0; i < n && k + 4 < cap; ++i) k += snprintf(out + k, cap - k, "%s%02X", i ? " " : "", b[i]);
            };
            JsonObject u = d["uch"].to<JsonObject>();
            u["on"] = v.uchOn;
            u["state"] = v.uchState;
            u["last"] = v.uchLast;
            u["nrc"] = v.uchNrc;
            u["agoMs"] = v.uchAgoMs;
            u["ok"] = v.uchOk;
            u["fail"] = v.uchFail;
            char h[3 * sizeof(v.r14) + 1];
            if (v.have14) {
                hx(v.r14, v.r14Len, h, sizeof(h));
                u["r14"] = h;
                JsonObject rt = u["right"].to<JsonObject>();
                rt["open"] = v.rOpen; rt["lamp"] = v.rLamp; rt["openMem"] = v.rOpenMem;
                JsonObject lt = u["left"].to<JsonObject>();
                lt["open"] = v.lOpen; lt["lamp"] = v.lLamp; lt["openMem"] = v.lOpenMem;
            }
            if (v.have15) {
                hx(v.r15, v.r15Len, h, sizeof(h));
                u["r15"] = h;
                u["curL"] = v.curL;
                u["curR"] = v.curR;
                u["vbat"] = v.vbatX100 / 100.0;
            }
        }
        {                             // the engine's stop-frame, S3000 0x7E0 (CarDiag::setEng)
            JsonObject e = d["eng"].to<JsonObject>();
            e["on"] = v.engOn;
            e["state"] = v.engState;
            e["why"] = v.engWhy;
            e["agoMs"] = v.engAgoMs;
            e["passes"] = v.engPasses;
            e["noAnswer"] = v.engNoAnswer;
            e["flag181"] = v.engFlag181;
            e["flag551"] = v.engFlag551;
            if (v.engRun != 0xFF) e["run"] = v.engRun;
            JsonObject w = e["watch"].to<JsonObject>();
            w["on"] = v.watchOn;
            w["state"] = v.watchState;
            w["ok"] = v.watchOk;
            w["timeouts"] = v.watchTimeouts;
            // ?live=1: the last reply of every engine read (the watch's, the
            // stop-frame's), field by field with DDT's names: {pid: {name, agoMs,
            // fields: [[name, value, unit], ...]}}.
            if (r->hasParam("live")) {
                JsonObject lv = e["live"].to<JsonObject>();
                uint8_t buf[Diag::REPLY_MAX];
                for (size_t i = 0; i < S3k::reqCount(); ++i) {
                    uint8_t n = 0;
                    uint32_t ago = 0;
                    if (!App::CarDiag::live((uint8_t)i, buf, n, ago)) continue;
                    const S3k::Req& q = S3k::req(i);
                    char key[4];
                    snprintf(key, sizeof(key), "%02X", q.pid);
                    JsonObject o = lv[key].to<JsonObject>();
                    o["name"] = S3k::str(q.name);
                    o["agoMs"] = ago;
                    JsonArray fs = o["fields"].to<JsonArray>();
                    for (uint16_t k = 0; k < q.count; ++k) {
                        const S3k::Field& f = S3k::field(q.first + k);
                        char val[48];
                        if (!S3k::value(buf, n, f, val, sizeof(val))) continue;
                        JsonArray x = fs.add<JsonArray>();
                        x.add(S3k::str(f.name));
                        x.add(val);
                        x.add(S3k::str(f.unit));
                    }
                }
            }
            if (v.engBattMv) e["vbat"] = v.engBattMv / 1000.0;
            if (v.engDtcN >= 0) {
                JsonArray a = e["dtc"].to<JsonArray>();
                for (int8_t i = 0; i < v.engDtcN && i < (int8_t)App::CarDiag::ENG_DTC_VIEW; ++i) {
                    char c[8];
                    snprintf(c, sizeof(c), "P%04X", v.engDtc[i]);
                    JsonObject x = a.add<JsonObject>();
                    x["code"] = c;
                    x["name"] = Diag::engDtcName(v.engDtc[i]);
                    x["status"] = v.engDtcSt[i];
                }
            }
        }
        if (v.haveBelt) {             // 0x651 byte 2 as it came: 2-bit fields, 0 yes, 1 no, 2/3 invalid
            JsonObject b = d["belt"].to<JsonObject>();
            b["raw"] = v.belt;
            b["drv"] = v.belt & 3;
            b["seat"] = (v.belt >> 4) & 3;
            b["pass"] = (v.belt >> 6) & 3;
            b["agoMs"] = v.beltAgoMs;
        }
        if (v.have90) {               // the panel's state, DDT codes (Diag::Clim2190)
            d["set"]    = v.setX10 / 10.0;
            d["blower"] = v.blower;
            d["dist"]   = v.dist;
            d["recirc"] = v.recirc;
            d["ac"]     = v.ac;
            d["clear"]  = v.clear;
        }
        return replyDoc(r, d);
    });

    route("/api/diag", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        App::CarDiag::View v;
        App::CarDiag::view(v);
        const bool hasOn = d["on"].is<bool>(), hasIv = d["interval"].is<int>();
        if (hasOn || hasIv) {
            const int iv = hasIv ? d["interval"].as<int>() : v.intervalS;
            if (iv < App::CarDiag::INTERVAL_MIN_S || iv > App::CarDiag::INTERVAL_MAX_S)
                return r->reply(400, "text/plain", "param interval");
            if (const char* why = App::CarDiag::set(hasOn ? d["on"].as<bool>() : v.on, (uint8_t)iv))
                return r->reply(400, "text/plain", why);
        }
        if (d["session"].is<bool>())
            if (const char* why = App::CarDiag::setSession(d["session"].as<bool>()))
                return r->reply(400, "text/plain", why);
        if (d["uch"].is<bool>())
            if (const char* why = App::CarDiag::setUch(d["uch"].as<bool>()))
                return r->reply(400, "text/plain", why);
        if (d["uchProbe"] | false) App::CarDiag::uchProbe();
        if (d["eng"].is<bool>())
            if (const char* why = App::CarDiag::setEng(d["eng"].as<bool>()))
                return r->reply(400, "text/plain", why);
        if (d["engProbe"] | false) App::CarDiag::engProbe();
        if (d["engWatch"].is<bool>())
            if (const char* why = App::CarDiag::setWatch(d["engWatch"].as<bool>()))
                return r->reply(400, "text/plain", why);
        if (d["probe"] | false) App::CarDiag::probe();
        if (d["sweep"] | false) App::CarDiag::sweep();
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // ---- /api/sources — what CAN A is read for (CAN architecture §2.5, step 8) ----
    // GET: a row a source {id, ecu, on, interval?, state, agoMs, signals[], fps?};
    // POST {id, on?, intervalS?}: the setters each source always had.
    route("/api/sources", HTTP_GET, [this](PsychicRequest* r) {
        App::CarDiag::View v;
        App::CarDiag::view(v);
        JsonDocument d(&PsramJson::instance());
        JsonArray a = d["sources"].to<JsonArray>();
        for (size_t i = 0; i < Diag::Sources::count(); ++i) {
            const Diag::Sources::Row& s = Diag::Sources::row(i);
            JsonObject o = a.add<JsonObject>();
            o["id"] = s.key;
            if (s.ecu) { char e[8]; snprintf(e, sizeof(e), "%03X", (unsigned)s.ecu); o["ecu"] = e; }
            else o["ecu"] = nullptr;
            switch (s.id) {
                case Diag::Sources::Id::Broadcast:
                    if (_d.can2) { const Mcp2518Source::Status c = _d.can2->read(); o["on"] = true; o["state"] = c.fps ? "live" : "quiet"; o["fps"] = c.fps; }
                    else { o["on"] = false; o["state"] = "off"; }
                    break;
                case Diag::Sources::Id::Climate:
                    o["on"] = v.on; o["interval"] = v.intervalS; o["state"] = v.state; o["agoMs"] = v.lastAgoMs; break;
                case Diag::Sources::Id::Indicators:
                    o["on"] = v.uchOn; o["interval"] = v.uchIntervalS; o["state"] = v.uchState; o["agoMs"] = v.uchAgoMs; break;
                case Diag::Sources::Id::EngineStop:
                    o["on"] = v.engOn; o["state"] = v.engState; o["agoMs"] = v.engAgoMs; break;
                case Diag::Sources::Id::EngineWatch:
                    o["on"] = v.watchOn; o["interval"] = v.watchIntervalS; o["state"] = v.watchState; break;
                case Diag::Sources::Id::DdtWatch:
                    o["on"] = App::CarDiag::ddtOn(); o["state"] = App::CarDiag::ddtState(); break;
                default: {                    // the other blocks
                    App::CarDiag::BlockView bv;
                    App::CarDiag::blockView(Diag::Sources::block(s.id), bv);
                    o["on"] = bv.on; o["interval"] = bv.intervalS; o["state"] = bv.state;
                    if (bv.agoMs) o["agoMs"] = bv.agoMs;
                    if (bv.dtcN >= 0) o["dtc"] = bv.dtcN;
                    break;
                }
            }
            if (s.interval) { o["intervalMin"] = s.ivMin; o["intervalMax"] = s.ivMax; }
            if (s.warn) o["warn"] = s.warn;
            JsonArray sg = o["signals"].to<JsonArray>();
            for (uint8_t k = 0; k < s.nSigs; ++k) sg.add(Vehicle::meta(s.sigs[k]).name);
        }
        return replyDoc(r, d);
    });
    route("/api/sources", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        Diag::Sources::Id id;
        if (!Diag::Sources::find(d["id"] | "", id)) return r->reply(400, "text/plain", "param id");
        App::CarDiag::View v;
        App::CarDiag::view(v);
        const bool hasOn = d["on"].is<bool>();
        const bool on = d["on"] | false;
        const char* why = nullptr;
        switch (id) {
            case Diag::Sources::Id::Climate: {
                const int iv = d["intervalS"].is<int>() ? d["intervalS"].as<int>() : v.intervalS;
                if (iv < App::CarDiag::INTERVAL_MIN_S || iv > App::CarDiag::INTERVAL_MAX_S) return r->reply(400, "text/plain", "param intervalS");
                why = App::CarDiag::set(hasOn ? on : v.on, (uint8_t)iv);
                break;
            }
            case Diag::Sources::Id::Indicators:
                if (d["intervalS"].is<int>()) {
                    const int iv = d["intervalS"].as<int>();
                    if (iv < App::CarDiag::UCH_IV_MIN_S || iv > App::CarDiag::UCH_IV_MAX_S) return r->reply(400, "text/plain", "param intervalS");
                    why = App::CarDiag::setUchInterval((uint16_t)iv);
                }
                if (!why && hasOn) why = App::CarDiag::setUch(on);
                break;
            case Diag::Sources::Id::EngineStop:  if (hasOn) why = App::CarDiag::setEng(on); break;
            case Diag::Sources::Id::EngineWatch:
                if (d["intervalS"].is<int>()) {
                    const int iv = d["intervalS"].as<int>();
                    if (iv < App::CarDiag::WATCH_IV_MIN_S || iv > App::CarDiag::WATCH_IV_MAX_S) return r->reply(400, "text/plain", "param intervalS");
                    why = App::CarDiag::setWatchInterval((uint8_t)iv);
                }
                if (!why && hasOn) why = App::CarDiag::setWatch(on);
                break;
            case Diag::Sources::Id::DdtWatch:    if (hasOn) why = App::CarDiag::setDdt(on); break;
            case Diag::Sources::Id::Broadcast:   return r->reply(400, "text/plain", "param id");   // passive
            default: {                                                  // the other blocks
                const uint8_t b = Diag::Sources::block(id);
                if (d["intervalS"].is<int>()) {
                    const int iv = d["intervalS"].as<int>();
                    if (iv < Diag::Blocks::IV_MIN_S || iv > Diag::Blocks::IV_MAX_S) return r->reply(400, "text/plain", "param intervalS");
                    why = App::CarDiag::setBlockInterval(b, (uint16_t)iv);
                }
                if (!why && hasOn) why = App::CarDiag::setBlock(b, on);
                break;
            }
        }
        if (why) return r->reply(400, "text/plain", why);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // ---- /api/watch — the DDT watch's rows (CAN architecture §2.5, step 9) ----
    // GET {on, rows:[{...the car file's row..., state, value?, agoMs?}]};
    // POST {rows:[...]}: the whole set, checked (CarFile::getWatch) and saved
    // to the car file; the switch is /api/sources' ddt_watch.
    route("/api/watch", HTTP_GET, [](PsychicRequest* r) {
        Diag::Ddt::RowSet rs;
        App::CarDiag::watchRows(rs);
        App::CarDiag::WatchView v;
        App::CarDiag::watchView(v);
        JsonDocument d(&PsramJson::instance());
        d["on"] = App::CarDiag::ddtOn();
        d["state"] = App::CarDiag::ddtState();
        JsonArray a = d["rows"].to<JsonArray>();
        for (uint8_t i = 0; i < rs.n; ++i) {
            JsonObject o = a.add<JsonObject>();
            CarFile::watchRowTo(o, rs.rows[i]);
            if (i < v.n) {
                o["state"] = v.r[i].state;
                if (v.r[i].have) { o["value"] = v.r[i].v; o["agoMs"] = v.r[i].agoMs; }
            }
        }
        return replyDoc(r, d);
    });
    route("/api/watch", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        JsonDocument w(&PsramJson::instance());
        w["watch"] = d["rows"];
        Diag::Ddt::RowSet rs;
        if (const char* why = CarFile::getWatch(w.as<JsonObjectConst>(), rs)) return r->reply(400, "text/plain", why);
        // For this run only: the board keeps no car file since 2.0 (the
        // built-in rows come back at the next start; the watch moves to the app).
        App::CarDiag::setWatchRows(rs);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // ---- /api/obd — the board as an OBD adapter (docs/design/obd-adapter.md) ----
    // GET: the switch, the arm, the counters, the pair table. POST {on?, arm?}:
    // on is saved; arm (clear / write for 10 min) only standing.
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
        {                             // the ELM327 (Companion's bridge, /api/obd/elm)
            App::ObdElm::Stats s;
            App::ObdElm::stats(s);
            JsonObject e = d["elm"].to<JsonObject>();
            e["owner"] = s.owner;
            e["commands"] = s.commands;
            e["sessions"] = s.sessions;
            e["busy"] = s.busy;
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
        if (d["on"].is<bool>()) {
            if (const char* why = App::CarDiag::setObd(d["on"].as<bool>())) return r->reply(400, "text/plain", why);
            if (d["on"].as<bool>()) App::ObdElm::start();
        }
        if (d["arm"].is<bool>())
            if (const char* why = App::CarDiag::obdArm(d["arm"].as<bool>())) return r->reply(403, "text/plain", why);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // The OBD routes never wait (CAN architecture step 5): a POST hands the
    // work over and answers 202 {id}; GET ?id=N answers 202 {state:wait}
    // until the result, which it hands out once; 404 obd_gone after that, or
    // after 30 s uncollected.
    auto obdStatus = [](const char* c) {
        return !strcmp(c, "obd_param") ? 400 : !strcmp(c, "obd_busy") ? 409 :
               (!strcmp(c, "obd_quiet") || !strcmp(c, "obd_fault") || !strcmp(c, "obd_trial") ||
                !strcmp(c, "obd_tx") || !strcmp(c, "obd_mem")) ? 503 : 403;
    };
    auto accepted = [](PsychicRequest* r, uint32_t id) {
        char b[32];
        snprintf(b, sizeof(b), "{\"id\":%u}", (unsigned)id);
        return r->reply(202, "application/json", b);
    };
    auto idOf = [](PsychicRequest* r) -> uint32_t {
        return r->hasParam("id") ? (uint32_t)strtoul(r->getParam("id")->value().c_str(), nullptr, 10) : 0;
    };

    // POST {sid, cmd} | {sid, close:true}: one ELM327 command of Companion's
    // bridge, run by the ELM task (App::ObdElm); GET ?id=N: the ELM's text.
    route("/api/obd/elm", HTTP_POST, [obdStatus, accepted](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        const char* sid = d["sid"] | "";
        if (d["close"] | false) {
            App::ObdElm::httpClose(sid);
            return r->reply(200, "application/json", "{\"ok\":true}");
        }
        uint32_t id = 0;
        if (const char* why = App::ObdElm::httpSubmit(sid, d["cmd"] | "", id)) return r->reply(obdStatus(why), "text/plain", why);
        return accepted(r, id);
    });
    route("/api/obd/elm", HTTP_GET, [obdStatus, idOf](PsychicRequest* r) {
        constexpr size_t CAP = 16384;
        char* out = (char*)heap_caps_malloc(CAP + 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
        if (!out) return r->reply(503, "text/plain", "obd_mem");
        size_t len = 0;
        const char* code = "";
        const App::ObdElm::Poll p = App::ObdElm::httpPoll(idOf(r), out, CAP, len, code);
        esp_err_t e;
        if (p == App::ObdElm::Poll::Pending) e = r->reply(202, "application/json", "{\"state\":\"wait\"}");
        else if (p == App::ObdElm::Poll::Gone) e = r->reply(404, "text/plain", "obd_gone");
        else if (code[0]) e = r->reply(obdStatus(code), "text/plain", code);
        else { out[len] = 0; e = r->reply(200, "text/plain", out); }
        heap_caps_free(out);
        return e;
    });

    // POST {tx:"7E0", req:"2180", rx?:"7E8", timeoutMs?}: one request, the
    // board does ISO-TP; 202 {id}. GET ?id=N: {st, resp?, nrc?, rx?, ms} for an
    // exchange that ran; a refusal is a status and a code (CarDiag::obdSubmit).
    route("/api/obd/req", HTTP_POST, [obdStatus, accepted](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        auto hexId = [](const char* s, uint32_t& out) {
            if (!s || !*s || strlen(s) > 3) return false;
            char* e = nullptr;
            out = strtoul(s, &e, 16);
            return e && !*e;
        };
        App::CarDiag::ObdReq q;
        const char* hs = d["req"] | "";
        if (!hexId(d["tx"] | "", q.tx)) return r->reply(400, "text/plain", "obd_param");
        if (d["rx"].is<const char*>() && !hexId(d["rx"] | "", q.rx)) return r->reply(400, "text/plain", "obd_param");
        if (!strlen(hs)) return r->reply(400, "text/plain", "obd_param");
        q.timeoutMs = d["timeoutMs"] | (int)Diag::Obd::TIMEOUT_DEFAULT_MS;
        uint8_t* req = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
        if (!req) return r->reply(503, "text/plain", "obd_mem");
        const int n = parseHex(hs, req, Diag::Obd::MSG_MAX);
        if (n <= 0) { heap_caps_free(req); return r->reply(400, "text/plain", "obd_param"); }
        q.req = req;
        q.n = (uint16_t)n;
        uint32_t id = 0;
        const char* why = App::CarDiag::obdSubmit(q, id);    // copies the bytes into the ticket
        heap_caps_free(req);
        if (why) return r->reply(obdStatus(why), "text/plain", why);
        return accepted(r, id);
    });
    route("/api/obd/req", HTTP_GET, [obdStatus, idOf](PsychicRequest* r) {
        // The reply and its hex in PSRAM: up to 4095 bytes.
        uint8_t* buf = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX + 2 * Diag::Obd::MSG_MAX + 96, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
        if (!buf) return r->reply(503, "text/plain", "obd_mem");
        uint8_t* rep = buf;
        char* txt = (char*)(buf + Diag::Obd::MSG_MAX);
        App::CarDiag::ObdRes res;
        const App::CarDiag::ObdPoll p = App::CarDiag::obdPoll(idOf(r), res, rep, Diag::Obd::MSG_MAX);
        esp_err_t e;
        if (p == App::CarDiag::ObdPoll::Pending) e = r->reply(202, "application/json", "{\"state\":\"wait\"}");
        else if (p == App::CarDiag::ObdPoll::Gone) e = r->reply(404, "text/plain", "obd_gone");
        else if (res.code[0]) e = r->reply(obdStatus(res.code), "text/plain", res.code);
        else {
            size_t k = snprintf(txt, 64, "{\"st\":\"%s\",\"ms\":%u", res.st, (unsigned)res.ms);
            if (res.nrc) k += snprintf(txt + k, 16, ",\"nrc\":\"%02X\"", res.nrc);
            if (res.respId) k += snprintf(txt + k, 20, ",\"rx\":\"%03X\"", (unsigned)res.respId);
            if (res.len) {
                k += snprintf(txt + k, 12, ",\"resp\":\"");
                static const char H[] = "0123456789ABCDEF";
                for (uint16_t i = 0; i < res.len; ++i) { txt[k++] = H[rep[i] >> 4]; txt[k++] = H[rep[i] & 15]; }
                txt[k++] = '"';
            }
            txt[k++] = '}';
            txt[k] = 0;
            e = r->reply(200, "application/json", txt);
        }
        heap_caps_free(buf);
        return e;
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
