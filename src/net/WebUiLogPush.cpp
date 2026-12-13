#include "WebUi.h"
#include "LogPush.h"
#include "CfgSync.h"
#include "../Version.h"
#include "../utils/Log.h"
#include "../app/CarTask.h"
#include "../display/PanelRole.h"
#if FEATURE_LOG_PUSH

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
