#include "WebUi.h"
#include "../utils/HeapSentinel.h"
#include "../link/AppLink.h"
#include "lwip/sockets.h"
#include "../cfg/SettingsJson.h"
#include "../proto/canbox/Protocol.h"
#include "Catalog.h"
#include "../cfg/SettingsRegistry.h"
#include "../keys/KeyDests.h"
#include "../utils/AllocWatch.h"
#include <ArduinoJson.h>
#include <driver/twai.h>
#include <driver/gpio.h>
#include "../diag/CanBench.h"
#include "../board/BoardProfile.h"
#include "../display/PanelRole.h"
#include "../Version.h"
#include "../app/TaskPlan.h"
#include "../app/KeyBus.h"
#include "../app/HuTask.h"
#include "../app/CarTask.h"
#include "../utils/Log.h"
#include "../utils/LogBus.h"
#include "../utils/LogRing.h"
#include <esp_system.h>
#include "../utils/Scratch.h"
#include "../utils/JsonEscape.h"
#include "../utils/Hex.h"

using namespace Keys;
#include "WebUiKit.h"

// ---- settings: the registry, the keypad map ------------------------------------

// Every destination the catalog lists (Keys::DEST_IDS), from the staged
// routing: its mask, whether it can take a key at all (`live`, and `code` when
// it cannot: the page has the words, kb.why.<code>), and `state`. For the keys
// chain of /api/health.
void WebUi::putDests(JsonObject out, const App::KeysTask::Routing& k) const
{
    auto dest = [&](Keys::Dest i, uint8_t mask, bool live, const char* code) {
        JsonObject o = out[Keys::DEST_IDS[i]].to<JsonObject>();
        o["mask"]  = mask;
        o["live"]  = live;
        o["state"] = !live ? "off" : (mask ? "ok" : "muted");
        if (!live) o["code"] = code;
    };
    // Live only while the head unit is heard: keys to a silent one go nowhere.
    // A build that cannot tell (no HuMediaSource) counts it live.
#if FEATURE_DISPLAY_CAN
    const bool heard = !_d.hu || _d.hu->heard(millis());
#else
    const bool heard = true;
#endif
    dest(Keys::DEST_UART, k.uartCls, k.uartOn && heard,
         !k.uartOn ? "uart_off" : "hu_silent");
#if FEATURE_RESISTIVE_KEYS
    dest(Keys::DEST_RES, k.resCls, k.resOn, "res_off");   // KEY1/KEY2 ladder
#else
    dest(Keys::DEST_RES, 0, false, "not_built");
#endif
#if FEATURE_USB_HID
    // Always in the chain; whether a host is plugged in is not known here.
    dest(Keys::DEST_USB, k.usbCls, true, "");
#endif
}

// The registry's values as GET /api/settings sends them, or (`forFile`) as a
// settings file carries them: on copies of what each owner holds now.
void WebUi::settingsOut(JsonObject d, bool forFile)
{
    auto& s = _cfg->s();
    // The emitter's, likewise (the hu task owns it). Per request (Scratch):
    // ~450 B with the field map, neither on httpd's stack nor static.
    Scratch<Canbox::HuConfig> huBox;
    Canbox::HuConfig* hu = _d.emitter && huBox && App::Hu::emitterCfg().peek(*huBox) ? huBox.get() : nullptr;
#if FEATURE_KNOBS
    Knobs::Config kc;
    if (_d.knobs) kc = _d.knobs->config();
    const Cfg::Model m{&s, _d.knobs ? &kc : nullptr,
                       hu ? hu->tuning : nullptr, hu ? hu->msgOn : nullptr};
#else
    const Cfg::Model m{&s, nullptr, hu ? hu->tuning : nullptr, hu ? hu->msgOn : nullptr};
#endif
    Cfg::SettingsJson::write(m, d, forFile);
}

// POST /api/settings and the settings half of POST /api/config: check every
// key, then (unless `dry`) apply and hand each part to the task that owns it.
// `file`: a settings file, whose volatile entries are skipped. Returns the
// HTTP status; `out`/`type` are the body.
int WebUi::settingsPost(JsonObjectConst d, bool dry, bool file, String& out, const char*& type,
                        const Cfg::SettingsJson::Errors* extra)
{
        auto& s = _cfg->s();
        // The AP password, which is also the OTA password. Empty = unchanged.
        // Never from a file (SettingsJson::read refuses it there).
        const String apPass = file ? String() : String(d["apPass"] | "");
        if (apPass.length() && (apPass.length() < 8 || apPass.length() > 63))
            { out = "apPass: pass_len"; return 400; }

        // The emitter's settings are edited on a copy of what the hu task
        // holds now (cells not sent keep their values); the copy goes back
        // only when something in it changed. Per request (Scratch): ~450 B
        // with the field map.
        Scratch<Canbox::HuConfig> huBox;
        if (!huBox) { out = "no_memory"; return 503; }
        Canbox::HuConfig& hu = *huBox;
        const bool huOk = _d.emitter && App::Hu::emitterCfg().peek(hu);
        static uint8_t huWas[Canbox::HuConfig::TUNING_MAX];
        memcpy(huWas, hu.tuning, sizeof(huWas));
    #if FEATURE_KNOBS
        // Read here, set whole at the end: safe because this handler holds the
        // settings lock throughout, as the menu's knob commits do (dispatch()).
        Knobs::Config kc;
        if (_d.knobs) kc = _d.knobs->config();
        Cfg::Model m{&s, _d.knobs ? &kc : nullptr, huOk ? hu.tuning : nullptr, huOk ? hu.msgOn : nullptr};
#else
        Cfg::Model m{&s, nullptr, huOk ? hu.tuning : nullptr, huOk ? hu.msgOn : nullptr};
#endif
        // A file skips what this board does not have, so a part that is
        // merely busy (its owner held it for the peek) must not pass for
        // missing: retry before anything is read or applied.
        if (file && _d.emitter && !huOk) { out = "busy"; return 503; }

        // Everything that can be refused is checked before anything is applied
        // (the /api/map rule): a 400 lists every refusal and leaves the
        // settings as they were. Keys the registry does not know (apPass,
        // huForget, a newer file's) are not refused. The ~5 kB of working
        // space lives only for this request, in PSRAM where there is some
        // (Scratch): not for httpd's stack, and not static (internal RAM).
        struct Work {
            Cfg::SettingsJson::Read   rd;
            Cfg::SettingsJson::Errors er;
            char err[Cfg::SettingsJson::Errors::MAX * Cfg::SettingsJson::Errors::LEN];
        };
        Scratch<Work> w;
        if (!w) { out = "no_memory"; return 503; }
        Cfg::SettingsJson::Read& rd = w->rd;
        Cfg::SettingsJson::Errors& er = w->er;
        Cfg::SettingsJson::read(m, d, rd, er, file);
        // The caller's own refusals (a file's knobs), in the same list.
        if (extra) {
            for (uint8_t i = 0; i < extra->n; ++i) er.add("%s", extra->line[i]);
            er.more = (uint16_t)(er.more + extra->more);
        }
        if (er.any()) {
            er.join(w->err, sizeof(w->err));
            out = w->err;
            return 400;
        }

        // A dry run: what would change, nothing applied (the table copies are
        // this handler's own).
        if (dry) {
            JsonDocument o(&PsramJson::instance());
            o["ok"] = true;
            bool reboot = false;
            JsonArray chg = o["changes"].to<JsonArray>();
            for (uint8_t i = 0; i < rd.n; ++i)
                if (Cfg::SettingsJson::differs(m, rd.ch[i])) {
                    chg.add(rd.ch[i].e->id);
                    if (rd.ch[i].e->apply & Cfg::AP_REBOOT) reboot = true;
                }
            for (uint8_t i = 0; i < rd.nTables; ++i) chg.add(rd.tables[i]->id);
            o["reboot"]  = reboot;
            o["unknown"] = rd.unknown;
            JsonArray sk = o["skipped"].to<JsonArray>();
            for (uint8_t i = 0; i < rd.nSkipped; ++i) sk.add(rd.skipped[i]->id);
            serializeJson(o, out);
            type = "application/json";
            return 200;
        }

        const bool huFirst = s.huTitleFirst;
        const auto src = s.mediaSource;


        uint8_t ap = 0;
        Cfg::SettingsJson::apply(m, rd, &ap);
        bool restart = (ap & Cfg::AP_REBOOT) != 0;

        // The emitter, for the hu task: the tuning as a whole block (replace,
        // not merge, so a concurrent edit is never half-applied) and the
        // message switches (RAM only). The tuning goes to NVS when it changed.
        bool huBusy = false;
        if (ap & Cfg::AP_HU) {
            huBusy = !App::Hu::emitterCfg().edit([&](Canbox::HuConfig& c) {
                memcpy(c.tuning, hu.tuning, sizeof(c.tuning));
                memcpy(c.msgOn, hu.msgOn, sizeof(c.msgOn));
            });
            if (huBusy) LOGW("cfg", "settings: the head-unit emitter was busy, its part not applied");
            else if (memcmp(hu.tuning, huWas, sizeof(huWas))) {
                _cfg->saveTuning(Canbox::activeProtocol(), hu.tuning);
                LOGI("cfg", "canbox tuning saved (survives a power cycle)");
            }
        }

        // Staged for the tasks that own them: the debounce timing and the
        // encoder direction for the matrix sweep; the pulse, the links and
        // the class masks for the keys task.
        if (ap & Cfg::AP_KEYS) {
            if (_d.st.keymap) {
                const Input::KeyDebouncer::Params t = s.timing;
                const bool inv = s.encInverted;
                _d.st.keymap->edit([&](App::KeysTask::KeyMapCfg& k) { k.timing = t; k.encInverted = inv; });
            }
            if (_d.st.routing) {
                const uint16_t pulse = s.pulseMs;
                const bool on = s.uartEnabled, resOn = s.resEnabled;
                const uint8_t u = s.routeUart, rs = s.routeRes, us = s.routeUsb;
                if (!_d.st.routing->edit([&](App::KeysTask::Routing& k) {
                        k.pulseMs = pulse; k.uartOn = on; k.resOn = resOn;
                        k.uartCls = u; k.resCls = rs; k.usbCls = us;
                    }))
                    LOGW("cfg", "settings: the keys task's routing was busy, applied at the next change");
                LOGI("key", "routing: uart=0x%02X res=0x%02X usb=0x%02X", u, rs, us);
            }
#if FEATURE_RESISTIVE_KEYS
            // A rung held under a mask just changed would never see its Release.
            if (_d.res && _d.st.resAllOff) _d.st.resAllOff();
#endif
            App::KeyBus::kick();
        }

#if FEATURE_DISPLAY_CAN
        // The screen, the pane and the key popup, live.
        if ((ap & Cfg::AP_UI) && !App::Ui::stageFrom(s))
            LOGW("cfg", "settings: the screen's were busy, applied at the next change");

        // Where the now-playing text comes from: live, so sources can be
        // compared with the panel in view. Which commands carry it is the
        // protocol's (raise.titleCmd, applied by the hu task).
        if (ap & Cfg::AP_MEDIA) {
            if (_d.router && s.mediaSource != src) _d.router->setMode(MediaRouter::modeFromStr(s.mediaSource.c_str()));
            if (_d.hu && s.huTitleFirst != huFirst) _d.hu->setTitleFirst(s.huTitleFirst);
        }
        // "Throw away what you learned and watch again", for when the learner
        // latched onto a status frame that happened to look like text.
        if (!file && (d["huForget"] | false)) {
            if (_d.huRx) _d.huRx->forgetText();
            if (_d.hu) _d.hu->forget();
        }
#endif

#if FEATURE_KNOBS
        if ((ap & Cfg::AP_KNOBS) && _d.knobs) {
            _d.knobs->setConfig(kc);
            _cfg->saveKnobs(kc);
        }
#endif


        if (apPass.length()) { restart = restart || apPass != s.apPass.c_str(); s.apPass = apPass; }

        _cfg->save();
        LOGI("cfg", "settings saved: %u value(s)%s%s", (unsigned)rd.n, file ? " from a file" : "",
                       restart ? ", pending reboot" : "");
        // A file reports a part that did not take as part of a 200, so its
        // caller still applies the knobs and the page says exactly what
        // stayed behind; the form keeps its statuses.
        if (file) {
            JsonDocument o(&PsramJson::instance());
            o["ok"] = true;
            if (restart) o["pendingReboot"] = true;
            if (huBusy) o["partial"].to<JsonArray>().add("hu_busy");
            serializeJson(o, out);
            type = "application/json";
            return 200;
        }
        if (huBusy) { out = "hu_busy"; return 503; }   // its part not applied; the rest saved
        type = "application/json";
        out = restart ? "{\"ok\":true,\"pendingReboot\":true}" : "{\"ok\":true}";
        return 200;

}

void WebUi::routesSettings()
{
#if FEATURE_MATRIX


#endif

    // ---- every setting the registry describes (src/cfg/SettingsRegistry.h) ----
    // The same table the panel menu draws: a key here is a registry id, a
    // Bool is true/false, an Int a number, an Enum its stored id. A Table is
    // a list of rows, each a list of cells in column order (the catalog's
    // `cols`), cells as above; a scaled Int has its decimal point placed.
    route("/api/settings", HTTP_GET, [this](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        settingsOut(d.to<JsonObject>(), false);
        // Not settings: the build.
        // fw is the build; cfgVer is the NVS schema version, not a build version.
        d["fw"]             = MEGAOPEN_VERSION;
        d["build"]          = MegaOpen::buildId();
        d["cfgVer"]         = _cfg->version();
        d["cfgVerWas"]      = _cfg->migratedFrom();
        return replyDoc(r, d);
    });

    // How to draw each setting (the registry's labels, types, ranges, enum
    // rows): Companion's Settings › Board, which edits GET/POST /api/settings.
    route("/api/settings/meta", HTTP_GET, [](PsychicRequest* r) {
        ChunkOut out(r);
        Catalog::writeSettings(out);
        return out.finish();
    });

    route("/api/settings", HTTP_POST, [this](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body()) || !d.is<JsonObjectConst>())
            return r->reply(400, "text/plain", "bad_json");
        String out;
        const char* type = "text/plain";
        const int st = settingsPost(d.as<JsonObjectConst>(), paramStr(r, "dry") == "1", false, out, type);
        return r->reply(st, type, out.c_str());
    });


}

