#include "WebUi.h"
#include "LogPush.h"
#include "CfgSync.h"
#include "../Version.h"
#include "../utils/Log.h"
#include "../app/CarTask.h"
#include "../display/PanelRole.h"
#if FEATURE_LOG_PUSH

// ---------------------------------------------------------------------------
// /api/logpush — the log to a private GitHub repository (src/net/LogPush.h)
// ---------------------------------------------------------------------------
// GET is the state the Плата page shows; never the token, only whether one is
// stored. POST {on?, token?, repo?, now?}: saves what it carries (an empty
// token keeps the stored one); now = push at the next pass when online.

void WebUi::routesLogPush()
{
    route("/api/logpush", HTTP_GET, [](PsychicRequest* r) {
        LogPush::View v;
        LogPush::view(v);
        JsonDocument d(&PsramJson::instance());
        d["state"]    = LogPush::stateId(v.state);
        d["on"]       = v.on;
        d["hasToken"] = v.hasToken;
        d["repo"]     = v.repo;
        d["device"]   = v.device;
        if (v.err[0]) d["err"] = v.err;
        d["status"]   = v.lastStatus;
        d["files"]    = v.files;
        d["sent"]     = v.sentBytes;
        d["lost"]     = v.lostBytes;
        d["queued"]   = v.queuedBytes;
        d["spool"]    = v.spoolBytes;
        d["okAgoMs"]  = v.lastOkAgoMs;
        d["nextInMs"] = v.nextInMs;
        d["heapMin"]  = v.heapMin;
        d["held"]     = v.held;
        d["can"]      = v.canOn;
        d["canMB"]    = v.canMB;
        d["canToday"] = v.canToday;
        d["canFile"]  = v.canFile;
        d["canBudget"] = v.canBudget;
        return replyDoc(r, d);
    });

    route("/api/logpush", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        bool on = false;
        const bool hasOn = d["on"].is<bool>();
        if (hasOn) on = d["on"].as<bool>();
        const char* tok  = d["token"].is<const char*>() ? d["token"].as<const char*>() : nullptr;
        const char* repo = d["repo"].is<const char*>() ? d["repo"].as<const char*>() : nullptr;
        if (hasOn || tok || repo) {
            const char* why = LogPush::set(hasOn ? &on : nullptr, tok, repo);
            if (why) return r->reply(400, "text/plain", why);
        }
        const bool hasCan = d["can"].is<bool>();
        const bool can = hasCan && d["can"].as<bool>();
        // From the page's field it may come as text.
        const bool hasMB = d["canMB"].is<int>() || d["canMB"].is<const char*>();
        uint32_t mb = 0;
        if (d["canMB"].is<int>()) mb = d["canMB"].as<int>() > 0 ? (uint32_t)d["canMB"].as<int>() : 0;
        else if (hasMB) mb = (uint32_t)strtoul(d["canMB"].as<const char*>(), nullptr, 10);
        if (hasCan || hasMB) {
            const char* why = LogPush::setCan(hasCan ? &can : nullptr, hasMB ? &mb : nullptr);
            if (why) return r->reply(400, "text/plain", why);
        }
        if (d["now"] | false) LogPush::pushSoon();
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // /api/cfgsync — the car file and its copy on GitHub (src/net/CfgSync.h).
    // GET: the switches, which side is newer, the three shas. POST {on?,
    // auto?, do?}: do = "check" | "pull" | "push", at the next pass online.
    route("/api/cfgsync", HTTP_GET, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        auto fill = [](JsonObject o, CfgSync::File f) {
            CfgSync::View v;
            CfgSync::view(f, v);
            o["on"]      = v.on;
            o["auto"]    = v.autoPull;
            o["ready"]   = v.ready;
            o["busy"]    = v.busy;
            o["verdict"] = CfgSync::verdictId(v.verdict);
            o["base"]    = v.base;
            o["local"]   = v.local;
            o["remote"]  = v.remote;
            if (v.err[0]) o["err"] = v.err;
            o["status"]  = v.lastStatus;
            o["checkedAgoMs"] = v.checkedAgoMs;
            o["pushes"]  = v.pushes;
            o["pulls"]   = v.pulls;
            o["path"]    = v.path;
            if (v.trial) o["trial"] = true;
        };
        // The car file at the top (the page's first card), the settings file under "settings".
        fill(d.to<JsonObject>(), CfgSync::File::Car);
        fill(d["settings"].to<JsonObject>(), CfgSync::File::Settings);
        return replyDoc(r, d);
    });

    route("/api/cfgsync", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        const bool hasOn = d["on"].is<bool>(), hasAuto = d["auto"].is<bool>();
        const bool on = hasOn && d["on"].as<bool>(), au = hasAuto && d["auto"].as<bool>();
        if (hasOn || hasAuto) {
            const char* why = CfgSync::set(hasOn ? &on : nullptr, hasAuto ? &au : nullptr);
            if (why) return r->reply(400, "text/plain", why);
        }
        if (d["do"].is<const char*>()) {
            // file: "car" (default) or "settings"
            const bool st = !strcmp(d["file"] | "car", "settings");
            const char* why = CfgSync::act(st ? CfgSync::File::Settings : CfgSync::File::Car, d["do"].as<const char*>());
            if (why) return r->reply(400, "text/plain", why);
        }
        return r->reply(200, "application/json", "{\"ok\":true}");
    });
}

// ---------------------------------------------------------------------------
// The settings file on GitHub (cfg/SettingsSync.h)
// ---------------------------------------------------------------------------
char* WebUi::settingsSyncText(size_t& n)
{
    Cfg::Config::Guard cfgLock(*_cfg);
    JsonDocument all(&PsramJson::instance()), d(&PsramJson::instance());
    settingsOut(all.to<JsonObject>(), true);
    d["v"]  = Cfg::SettingsSync::FORMAT_V;
    d["fw"] = MEGAOPEN_VERSION;
    uint8_t dropped = 0;
    Cfg::SettingsSync::keep(all.as<JsonObjectConst>(), d["settings"].to<JsonObject>(), dropped);
    Cfg::SettingsSync::meta(d["meta"].to<JsonObject>());
    const size_t need = measureJsonPretty(d);
    char* b = (char*)PsHeap::malloc(need + 1);
    if (!b) return nullptr;
    const size_t w = serializeJsonPretty(d, b, need + 1);
    // One line ending, so a person editing the copy and the page agree on it.
    size_t k = 0;
    for (size_t i = 0; i < w; ++i) if (b[i] != '\r') b[k++] = b[i];
    b[k] = '\0';
    n = k;
    return b;
}

// `arm`: a pulled copy, whose risky changes go on a trial first. Not for the
// old values coming back. Under the settings lock.
const char* WebUi::settingsApplySync(JsonObjectConst settings, bool arm, bool& reboot)
{
    String out;
    const char* type = "text/plain";
    // All of it is checked before any of it is applied (settingsPost), and
    // what would change says which risky entries it touches.
    int st = settingsPost(settings, true, true, out, type);
    if (st != 200) {
        LOGW("sync", "settings copy refused: %s", out.c_str());
        return st == 503 ? "busy" : "sync_settings";
    }
    uint8_t buses = 0;
    if (arm) {
        JsonDocument pv(&PsramJson::instance()), cur(&PsramJson::instance()), undo(&PsramJson::instance());
        deserializeJson(pv, out);
        settingsOut(cur.to<JsonObject>(), true);
        JsonObject uo = undo.to<JsonObject>();
        for (JsonVariantConst id : pv["changes"].as<JsonArrayConst>()) {
            const char* k = id | "";
            if (const uint8_t b = Cfg::SettingsSync::risk(k)) { buses = (uint8_t)(buses | b); uo[k] = cur[k]; }
        }
        if (buses) {
            String us;
            serializeJson(undo, us);
            CfgSync::armTrial(us.c_str(), buses);
        }
    }
    out = "";
    st = settingsPost(settings, false, true, out, type);
    if (st != 200) {
        if (buses) CfgSync::disarmTrial();
        LOGW("sync", "settings copy not applied: %s", out.c_str());
        return st == 503 ? "busy" : "sync_settings";
    }
    JsonDocument o(&PsramJson::instance());
    deserializeJson(o, out);
    reboot = o["pendingReboot"] | false;
    return nullptr;
}

const char* WebUi::settingsFromText(const char* json, size_t n, bool& reboot)
{
    Cfg::Config::Guard cfgLock(*_cfg);
    JsonDocument d(&PsramJson::instance()), f(&PsramJson::instance());
    if (deserializeJson(d, json, n) || !d.is<JsonObjectConst>()) return "bad_json";
    if ((d["v"] | 0) != Cfg::SettingsSync::FORMAT_V) return "sync_format";
    if (!d["settings"].is<JsonObjectConst>()) return "sync_empty";
    uint8_t dropped = 0;
    Cfg::SettingsSync::keep(d["settings"].as<JsonObjectConst>(), f.to<JsonObject>(), dropped);
    if (dropped) LOGI("sync", "settings copy: %u key(s) not synced, left alone", (unsigned)dropped);
    return settingsApplySync(f.as<JsonObjectConst>(), true, reboot);
}

const char* WebUi::settingsUndo(const char* json, size_t n, bool& reboot)
{
    Cfg::Config::Guard cfgLock(*_cfg);
    JsonDocument d(&PsramJson::instance());
    if (deserializeJson(d, json, n) || !d.is<JsonObjectConst>()) return "bad_json";
    return settingsApplySync(d.as<JsonObjectConst>(), false, reboot);
}

// What the trial of a risky change asks: does each bus show life. The same
// readings /api/health reports, as the counters behind them.
bool WebUi::busesAlive(Cfg::SettingsSync::Alive& a)
{
    a.car = App::Car::stats().frames > 0;
    a.hu  = _d.huRx && _d.huRx->stats().frames > 0;
#if FEATURE_DISPLAY_CAN
    const MegaOpen::PanelStatus ps = _d.panel ? _d.panel->read() : MegaOpen::PanelStatus{};
    const bool ext = ps.role == (uint8_t)MegaOpen::PanelRole::Extension;
    a.panel = (ps.attached && ps.registered) || (ext && _d.canRx && *_d.canRx > 0);
#else
    a.panel = false;
#endif
    return true;
}
#endif
