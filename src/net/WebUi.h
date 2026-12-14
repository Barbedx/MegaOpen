#pragma once
#include <PsychicHttp.h>
#include <ArduinoJson.h>
#include "../Features.h"
#include "RequestGate.h"
namespace Vehicle { struct RuleSet; }
#include "gen/PageGz.h"      // the pages, gzipped at build time by tools/gen_pages.py

// Every JSON handler answers through this. A String whose allocation failed has
// a NULL buffer, and PsychicResponse::setContent() strlen()s it and reboots.
static inline int replyJson(PsychicRequest* r, const String& out)
{
    if (!out.c_str()) return r->reply(503, "text/plain", "no_memory");
    return r->reply(200, "application/json", out.c_str());
}

// A page gzipped at build time (tools/gen_pages.py -> src/net/gen/PageGz.cpp).
// A page in flight holds ~8 kB of lwIP send buffers per socket; gzip cuts the
// bytes and the time to a quarter.
static inline int replyPage(PsychicRequest* r, const uint8_t* gz, size_t len,
                            const char* type = "text/html")
{
    PsychicResponse res(r);
    res.setCode(200);
    res.setContentType(type);
    res.addHeader("Content-Encoding", "gzip");
    res.setContent(gz, len);
    return res.send();
}
#include "Catalog.h"
#include "../utils/PsramJson.h"
#include "../utils/PsHeap.h"
#include "../display/PanelBusWatch.h"

// A JSON body streamed in chunks from one static buffer rather than built as
// one String: httpd serves one request at a time. /api/catalog, /api/logs?since=,
// /api/map. s_buf is defined in WebUi.cpp.
class ChunkOut final : public Catalog::Out
{
public:
    explicit ChunkOut(PsychicRequest* r) : _req(r->request()), _res(r)
    {
        // The one buffer, in PSRAM (internal RAM without), at the first use.
        if (!s_buf) s_buf = (uint8_t*)PsHeap::malloc(HEAD + DATA + 2);
        if (!s_buf) _err = ESP_ERR_NO_MEM;
        _res.setContentType("application/json");
        _res.sendHeaders();
    }
    void put(const char* s, size_t len) override
    {
        if (!s_buf) return;
        while (len) {
            if (_n == DATA) flush();
            const size_t k = len < DATA - _n ? len : DATA - _n;
            memcpy(s_buf + HEAD + _n, s, k);
            _n += k; s += k; len -= k;
        }
    }
    void put(const char* s) { put(s, strlen(s)); }
    // ArduinoJson's writer: serializeJson(doc, out) streams through put().
    size_t write(uint8_t c) { put((const char*)&c, 1); return 1; }
    size_t write(const uint8_t* s, size_t n) { put((const char*)s, n); return n; }
    esp_err_t finish()
    {
        flush();
        // sendChunk has already answered 500 and closed the chunking on error.
        return _err == ESP_OK ? _res.finishChunking() : _err;
    }

    // 2 kB a chunk, each after the first in ONE write: httpd's own chunk call
    // writes the size line, the data and the CRLF separately, three TCP
    // segments with TCP_NODELAY. Over the USB link the peer is lwIP itself
    // (127.0.0.1), and 512 B chunks that way made /api/catalog 3-11 s
    // (docs/design/usb-link.md). The first chunk goes through httpd, which
    // writes the status line and the headers with it.
    static constexpr size_t HEAD = 8;       // "7ff\r\n", right-aligned before the data
    static constexpr size_t DATA = 2048;

private:
    void flush()
    {
        if (!_n || _err != ESP_OK) { _n = 0; return; }
        if (!_started) {
            _started = true;
            _err = _res.sendChunk(s_buf + HEAD, _n);
            _n = 0;
            return;
        }
        char hex[8];
        const int h = snprintf(hex, sizeof(hex), "%x\r\n", (unsigned)_n);
        uint8_t* at = s_buf + HEAD - h;
        memcpy(at, hex, (size_t)h);
        s_buf[HEAD + _n] = '\r';
        s_buf[HEAD + _n + 1] = '\n';
        size_t left = (size_t)h + _n + 2;
        while (left) {
            const int w = httpd_send(_req, (const char*)at, left);
            if (w <= 0) { _err = ESP_FAIL; break; }
            at += w;
            left -= (size_t)w;
        }
        _n = 0;
    }
    static uint8_t* s_buf;
    httpd_req_t* _req;
    PsychicResponse _res;
    esp_err_t _err = ESP_OK;
    size_t _n = 0;
    bool _started = false;
};

// A document straight into the chunked reply: no String of the whole body
// in internal heap (75 routes built one, 2 kB realloc steps each, under the
// settings lock: most of httpd's heap churn). The status is 200, so decide
// the refusals before building the document. The document's pools are in
// PSRAM (PsramJson): declare it `JsonDocument d(&PsramJson::instance())`.
static inline esp_err_t replyDoc(PsychicRequest* r, JsonDocument& d)
{
    ChunkOut out(r);
    serializeJson(d, out);
    return out.finish();
}
// The same for a part of a document (an object or an array inside it).
static inline esp_err_t replyDoc(PsychicRequest* r, JsonVariantConst v)
{
    ChunkOut out(r);
    serializeJson(v, out);
    return out.finish();
}
#if FEATURE_DISPLAY_CAN
#include "../display/AffaPort.h"
#include "../display/PanelOps.h"
#include "../display/PanelStatus.h"
#include "../utils/Snapshot.h"
#include "../display/MediaScreen.h"
#include "../display/MediaPane.h"
#include "../keys/AffaMap.h"
#include "../keys/AffaKeySource.h"
#include "../keys/KeyDests.h"
#include "../media/MediaRouter.h"
#include "../media/HuMediaSource.h"
#include "../media/AppMediaSource.h"
#include "../app/UiTask.h"
#include "../utils/Mirror.h"
#endif
#include "../cfg/Config.h"
#include "../cfg/SettingsJson.h"
#include "../cfg/SettingsSync.h"
#include "WifiManager.h"
#include "../keys/KeyEngine.h"
#include "../keys/GestureEngine.h"
#include "../sinks/CanboxUartSink.h"
#include "../sinks/UartTx.h"
#if FEATURE_RESISTIVE_KEYS
#include "../sinks/ResistiveKeySink.h"
#endif
#if FEATURE_BLE
#include "../sinks/BleKeyProxy.h"
#endif
#include "../app/KeysTask.h"
#include "../utils/Staged.h"
#if FEATURE_KNOBS
#include "../knobs/KnobService.h"
#endif
#if FEATURE_CAN2
#include "../bus/Mcp2518Source.h"
#endif
#include "../vehicle/VehicleState.h"
#include "../proto/canbox/Protocol.h"
#include "../proto/canbox/Protocol.h"
#if FEATURE_VEHICLE_CAN
#include "../vehicle/CanSniffer.h"
#endif

// HTTP surface: the page, the JSON API and OTA. Holds no state of its own.
//
// It runs on httpd (core 0, priority 2), never on a task that owns anything a
// key or the head-unit link uses (docs/design/event-tasks.md, Step 2): it posts
// keys to the KeyBus and frames to the hu task, stages its edits for the owner
// to apply (Staged<T>), and asks the hu task for answers (Request/Reply). It
// never takes the UART mutex and never runs the sink chain.
class WebUi {
public:
    struct Stats {
        uint32_t (*ghosts)(void*) = nullptr;
        void* ctx = nullptr;
    };

    void begin(Cfg::Config& cfg, Keys::KeyEngine& engine, Keys::KeyMap& map,
               Sinks::CanboxUartSink& uart, bool safe = false);   // safe: App::SafeMode's few routes
    void loop();   // ElegantOTA's reboot after an upload

    // ---- what the routes read, set once before begin() (main.cpp) -------------
    // Every pointer and hook the web is handed, in one place. Null = not in
    // this build or not live (the route reports that, never guesses).
    using PhoneStateFn = bool (*)();
    using BleStatusFn  = String (*)();   // pointers, so WebUi compiles with FEATURE_BLE off
    using BleUnbondFn  = void (*)();
    using Can2RateFn   = void (*)(uint32_t bps);
    using HuDumpFn     = void (*)(bool inOnly, Catalog::Out& out);
    using ArmPopupFn   = void (*)(uint32_t ms);
    using ClearFn      = void (*)();

#if FEATURE_DISPLAY_CAN
    // The render policy: the now-playing screen, the 48x48 pane, the splash,
    // the clock push and the glass hold, all the ui task's (App::Ui, Step 4).
    // httpd never touches the live objects: it edits the staged settings
    // (applied by the ui task on its next pass), reads the ui's counters, and
    // composes its previews from the copies the ui refreshes every pass.
    // The key popup and the glass-hold length are single-writer words (httpd
    // writes, the keys and ui tasks read), as since Step 2.
    struct UiView {
        Staged<App::Ui::MediaSettings>*      settings = nullptr;
        Staged<App::Ui::PaneBits>*           paneBits = nullptr;   // the Custom picture
        const Snapshot<App::Ui::UiStatus>*   status   = nullptr;
        const Mirror<MegaOpen::MediaScreen>* media    = nullptr;
        const Mirror<MegaOpen::MediaPane>*   pane     = nullptr;
        void (*splashNow)()    = nullptr;   // fire the track splash now
        void (*releaseGlass)() = nullptr;   // hand the glass back to the repaints
        void (*manualClock)(uint16_t hm) = nullptr;   // /api/display/clock posted this
        bool*     keyPopup    = nullptr;
        uint16_t* keyPopupMs  = nullptr;
        uint32_t* glassHoldMs = nullptr;
    };
#endif

    // The configs the web edits and another task applies (Staged<T>, §3.1).
    // The routes write the staged copy and save it to NVS; the owner swaps it
    // in on its next pass.
    struct Staging {
        Staged<App::KeysTask::Routing>*   routing = nullptr;   // the keys task
        Staged<App::KeysTask::KeyMapCfg>* keymap  = nullptr;   // the scan task, or keys
        Staged<Keys::GestureTable>*         gestures = nullptr;   // the keys task
#if FEATURE_DISPLAY_CAN
        Staged<Keys::AffaMap>*            affa    = nullptr;   // the keys task
#endif
        // The keys task's volume fallback is on (Keys::volumeToAms). Any task.
        bool (*volToAms)() = nullptr;
        // Ask the keys task to let go of every ladder rung (and end a learn).
        void (*resAllOff)() = nullptr;
#if FEATURE_RESISTIVE_KEYS
        // The ladder's ohms, rungs and timing: the keys task applies them, and
        // releases every rung as it does (a held key must not resolve its
        // Release against a different rung).
        Staged<Sinks::ResistiveMap>*      resMap  = nullptr;
        // A learn hold, run by the keys task (it drives the rung pins).
        void (*resLearn)(const App::KeysTask::ResLearn& q) = nullptr;
#endif
    };

    struct Deps {
        // The scan brackets the radio mode, which only WifiManager does safely next to BLE.
        WifiManager*    wifi = nullptr;
        const uint32_t* ghosts = nullptr;
        const uint32_t* encSteps = nullptr;
        Staging         st;
        // Ungated: the CAN diagnostics page reports it too.
        const uint32_t* canRx = nullptr;
        // Read-only counters for /api/health, each written by one task.
        const uint32_t* ancsCount = nullptr;
        const uint32_t* keyEvents = nullptr;
        // The keypad page works with no CAN transceiver: the canbox console sends
        // 0x20 key frames and reports what the head unit sent back. `emitter`:
        // the head-unit protocol's live one, null when none was made.
        Vehicle::State*        state = nullptr;
        const Canbox::Emitter* emitter = nullptr;
        UartTx*                tx = nullptr;
        Sinks::CanboxUartSink* keySink = nullptr;
        Canbox::Decoder*       huRx = nullptr;   // the protocol's, inbound (forgetText from here)
        // The head-unit UART ring as JSON, streamed; app/HuLink owns the storage.
        HuDumpFn               huDump = nullptr;
        // Arm the popup's take-down `ms` from now (the ui's render state; this only asks).
        ArmPopupFn             armPopup = nullptr;
        // /api/display/clear.
        ClearFn                clear  = nullptr;
        // Who else is on the panel bus (health `panel`).
        const MegaOpen::PanelBusWatch* panelWatch = nullptr;
#if FEATURE_DISPLAY_CAN
        // The OEM display: httpd renders through PanelOps and reads the status
        // the panel task publishes after every poll(), never the library's own.
        const Snapshot<MegaOpen::PanelStatus>* panel = nullptr;   // a copy, never the library
        MegaOpen::PanelOps*    ops = nullptr;       // every render goes through here
        // The stalk mapping, the source that reports codes with no row, and the
        // last key as the keys task resolved it (a snapshot, copied).
        Keys::AffaMap*         affaMap = nullptr;
        Keys::AffaKeySource*   affaSrc = nullptr;
        const Snapshot<Keys::PanelKeyLast>* keyLast = nullptr;
        UiView                 ui;
        // Phone connected, for /api/media status; the router between the sources.
        PhoneStateFn           phoneConnected = nullptr;
        MediaRouter*           router = nullptr;
        // BLE status string and bond reset.
        BleStatusFn            bleStatus = nullptr;
        BleUnbondFn            bleUnbond = nullptr;
        // The head unit and the app as media sources, changeable live.
        HuMediaSource*         hu = nullptr;
        AppMediaSource*        appMedia = nullptr;
#endif
#if FEATURE_BLE
        // The two BLE key sinks, for /api/health keys.dest. Null when not in the
        // chain: the endpoint reports that rather than accepting a mask for a
        // missing sink. Read only: their masks are staged (st) and the keys task sets them.
        Sinks::BleKeyProxy*    amsSink = nullptr;
        Sinks::BleKeyProxy*    hidSink = nullptr;
#endif
#if FEATURE_VEHICLE_CAN
        Vehicle::CanSniffer*   sniffer = nullptr;
#endif
#if FEATURE_CAN2
        // CAN A (/api/can2): the car task's snapshot, and a hand-set rate passed
        // to it (0 = find it). The SPI is the car task's; httpd only reads copies.
        const Snapshot<Mcp2518Source::Status>* can2 = nullptr;
        Can2RateFn             can2Rate = nullptr;
#endif
#if FEATURE_RESISTIVE_KEYS
        // KEY1/KEY2: the sink, read only (its live state, for /api/res/live).
        const Sinks::ResistiveKeySink* res = nullptr;
#endif
#if FEATURE_KNOBS
        // Front-panel knobs: only the Service (the decoder and lights are the knob task's).
        Knobs::Service*        knobs = nullptr;
#endif
    };
    void attach(const Deps& d) { _d = d; }

    // Not feature-gated: App::RuleActions reports effects this build lacks.

    PsychicHttpServer& server() { return _server; }
    // GET /api/status and /api/health, into `d`: the routes, and the status
    // snapshot LogPush sends to GitHub (app/NetHooks logPushSnapshot). Reads
    // the same copies the routes read; safe beside httpd.
    void statusJson(JsonObject d);
    void healthJson(JsonObject d);
    // The car as the board has it now, for the pushed status: `sigs` every
    // signal with a value, `hu` what each field of the head unit is sent,
    // `huFrom` the fields that do not take their own signal.
    void carJson(JsonObject d);

    // /api/display's body.
    void fillDisplay(JsonObject d);

private:
    void routes();
    void routesSafe();           // safe mode (App::SafeMode): "/", /api/status; OTA is ElegantOTA's

    // ---- Route table ----
    // Each _server.on() costs ~345 B of heap (34.5 kB for all routes). Instead
    // the routes live in this BSS table (~3 kB) and the not-found handler walks
    // it. ElegantOTA's /update is still registered normally and matches first.
    // Sized to the largest build plus headroom: t2can registers 102 (ui-v2
    // slice 8). A route past the end is counted and logged at boot, not served.
    struct Route {
        const char*                 path;
        http_method                 method;
        PsychicHttpRequestCallback  fn;
    };
    static constexpr uint8_t ROUTE_MAX = 128;
    Route   _routes[ROUTE_MAX];
    uint8_t _nRoutes = 0;
    uint8_t _routesLost = 0;      // registrations past ROUTE_MAX, logged by begin()
    void route(const char* path, http_method method, PsychicHttpRequestCallback fn);
    esp_err_t dispatch(PsychicRequest* r);
    void routesSettings();       // WebUiSettings.cpp
    void routesWifi();           // WebUiSettings.cpp
    void routesCanbox();         // WebUiCan.cpp
    void routesMap();            // WebUiMap.cpp
    void routesAlerts();         // WebUiMap.cpp, /api/alerts (MegaOpen Companion)
#if FEATURE_DIAG
    void routesDiag();           // WebUiMap.cpp, /api/diag
#endif
    // The car's tables in the settings file (WebUiMap.cpp): `decode`, `hu`,
    // `formulas` and `rules`, the car file's own shape (CarFile, by signal
    // name). mapFromFile checks every part the file carries and, unless dry,
    // applies and saves them; nullptr or a refusal code. `in` says which parts
    // the file carried (the import preview names them).
    struct FileParts {
        bool map = false, hu = false, formulas = false, rules = false, watch = false;
        bool any() const { return map || hu || formulas || rules || watch; }
    };
    void mapToFile(ChunkOut& out);
    const char* mapFromFile(JsonObjectConst file, bool dry, FileParts& in);
public:
    // A copy of the car file from GitHub (net/CfgSync.h), as text: checked
    // whole, then applied and saved like a settings file's car part. nullptr
    // or a refusal code. Any task but httpd: takes the settings lock itself.
    const char* carFromText(const char* json, size_t n);
    // The settings file on GitHub (cfg/SettingsSync.h, net/CfgSync.h): the
    // board's file as text (a PsHeap block, freed by the caller; nullptr: busy
    // or no memory); a copy from GitHub applied and saved (reboot: a setting
    // read once at boot changed); the old values of a failed trial put back;
    // which buses show life. Any task but httpd: they take the settings lock.
    char* settingsSyncText(size_t& n);
    const char* settingsFromText(const char* json, size_t n, bool& reboot);
    const char* settingsUndo(const char* json, size_t n, bool& reboot);
    bool busesAlive(Cfg::SettingsSync::Alive& out);
private:
    const char* settingsApplySync(JsonObjectConst settings, bool arm, bool& reboot);

    void routesRules();          // WebUiRules.cpp
    // A checked rule set into the car task, the keys task and the car file:
    // nullptr, "busy", "file_failed" (WebUiRules.cpp; POST /api/rules, /api/config).
    const char* applyRules(const Vehicle::RuleSet& set, bool factory, uint8_t& gestures);
#if FEATURE_RESISTIVE_KEYS
    void routesRes();            // WebUiRes.cpp
    // The keypad's buttons, best-separated rungs first. Shared by the config
    // document and auto-assign so they cannot disagree.
    uint8_t resWantedActions(Keys::Action* out, uint8_t cap) const;
#endif
#if FEATURE_KNOBS
    void routesKnobs();          // WebUiKnobs.cpp
#endif
#if FEATURE_DISPLAY_CAN
    void routesDisplay();
    void routesAffaMap();
    void routesMedia();
    void routesScreens();        // WebUiScreens.cpp: the screen editor's profiles
#endif
#if FEATURE_VEHICLE_CAN
    void routesCan();
#endif
#if FEATURE_CAN2
    void routesCan2();
#endif
#if FEATURE_CAPTURE
    void routesCap();            // WebUiCap.cpp
#endif
#if FEATURE_GH_OTA
    void routesGhOta();          // WebUiGhOta.cpp
    void gateLocalOta();         // after ElegantOTA.begin(): one OTA owner
#endif
#if FEATURE_LOG_PUSH
    void routesCloud();          // WebUiCloud.cpp: /api/cloud* («Хмара», Cloud.h)
#endif
    // Host and X-MegaOpen (RequestGate.h), for dispatch() and the OTA filter.
    RequestGate::Why gateWhy(PsychicRequest* r);
    // The board's name (Settings::mdnsName), copied at boot: nothing renames it (it is not in the registry).
    char _bootName[33] = {0};
    void gateOta();              // after ElegantOTA.begin(): its endpoints gated too

    PsychicHttpServer      _server;
    Cfg::Config*           _cfg = nullptr;
    Keys::KeyEngine*       _engine = nullptr;
    Keys::KeyMap*          _map = nullptr;
    Sinks::CanboxUartSink* _uart = nullptr;
    Deps                   _d;   // attach(): every route's pointers and hooks

#if FEATURE_DISPLAY_CAN
    // `last` as JSON, for both /api/affamap shapes.
    void keyLastJson(char* out, size_t cap) const;
#endif
    // The routing destinations, for /api/health (keys.dest).
    void putDests(JsonObject out, const App::KeysTask::Routing& k) const;
    // The registry's values (GET /api/settings; a settings file with forFile).
    void settingsOut(JsonObject out, bool forFile);
    // POST /api/settings and POST /api/config's settings: the HTTP status,
    // body in out/type. dry: check and preview only; file: skip RAM-only keys.
    // `extra`: the caller's own refusals, listed with the registry's.
    int settingsPost(JsonObjectConst d, bool dry, bool file, String& out, const char*& type,
                     const Cfg::SettingsJson::Errors* extra = nullptr);
#if FEATURE_KNOBS
    // GET /api/knobs's document, and what POST /api/knobs (or a file) sets.
    void knobsJson(const Knobs::Config& c, JsonObject out) const;
    uint16_t knobsFromJson(JsonVariantConst in, Knobs::Config& c,
                           Cfg::SettingsJson::Errors* err = nullptr) const;
#endif
#if FEATURE_DISPLAY_CAN
    // The newest settings (applied or not), for a reader; false when busy.
    bool mediaSettings(App::Ui::MediaSettings& out) const;
#endif
};
