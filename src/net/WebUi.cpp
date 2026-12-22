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
#include <soc/twai_struct.h>   // TWAI.error_code_capture_reg, for /api/can/ecc
#include <driver/gpio.h>
#include "../diag/CanBench.h"
#include "../board/BoardProfile.h"
#include "../display/PanelRole.h"
#include "../Version.h"
#include "../app/TaskPlan.h"
#if FEATURE_RECOVERY
#include "../boot/CrashGuard.h"
#endif
#include "../app/KeyBus.h"
#include "../app/HuTask.h"
#include "../app/CarTask.h"
#include "../utils/Log.h"
#include "../utils/LogBus.h"
#include "../utils/LogRing.h"
#include <esp_system.h>
#include <esp_core_dump.h>
#include <esp_partition.h>
#include "../app/Rings.h"
#include "../utils/FlashGate.h"
#include "../utils/Scratch.h"
#include "../utils/JsonEscape.h"
#include "../utils/Hex.h"

using namespace Keys;
#include "WebUiKit.h"


// One /api/health verdict: a stable code for the page, an English why for people.

// The only restarts httpd does (/api/reboot, /api/factory): the
// reply goes out first, the 300 ms lets it leave, then the restart.
static esp_err_t replyAndRestart(PsychicRequest* r, const char* json)
{
    r->reply(200, "application/json", json);
    delay(300);
    ESP.restart();
    return ESP_OK;
}


uint8_t* ChunkOut::s_buf = nullptr;

// GET /api/logs?since=N: {lines:[{n,t,l,tag,msg}], next, lost, more, dropped,
// boot}. The lines after N from the LogBus ring; `lost` lines were evicted
// before this reader got to them; `dropped` = lines the full ring refused since
// boot (LogBus::dropped()). At most 200 lines or ~8 kB a reply: `more` says the
// page should ask again at once. `boot` changes every boot: the page restarts
// at since=0 instead of reading a new boot's numbers as the old one's.
static esp_err_t logLines(PsychicRequest* r, uint32_t since)
{
    static char s_line[LogBus::MAX_LINE + 1];
    static const uint32_t s_boot = esp_random();   // first call: WiFi is up, the RNG is real
    ChunkOut out(r);
    LogBus::Cursor c = LogBus::after(since);
    uint32_t ms = 0, lost = 0, bytes = 0;
    unsigned lines = 0;
    int len = -1;
    char h[112];
    out.put("{\"lines\":[");
    while (lines < 200 && bytes < 8192 && (len = LogBus::read(c, s_line, ms, lost)) >= 0) {
        const LogLine p = LogLine::parse(s_line, (uint32_t)len);
        if (p.level > (uint8_t)Log::sinkLevel(Log::SINK_WEB)) continue;
        out.put(h, snprintf(h, sizeof(h), "%s{\"n\":%lu,\"t\":%lu,\"l\":\"%s\",\"tag\":\"%s\",\"msg\":\"",
                            lines ? "," : "", (unsigned long)(c.n - 1), (unsigned long)ms,
                            Log::LEVEL_NAMES[p.level], Log::TAG_ROWS[p.tag].tag));
        Json::escape(s_line + p.msg, (size_t)(len - (int)p.msg),
                     [](const char* s, size_t n, void* c) { ((ChunkOut*)c)->put(s, n); }, &out);
        out.put("\"}");
        bytes += (uint32_t)len;
        ++lines;
    }
    out.put(h, snprintf(h, sizeof(h), "],\"next\":%lu,\"lost\":%lu,\"more\":%s,\"dropped\":%lu,\"boot\":%lu}",
                        (unsigned long)(c.n - 1), (unsigned long)lost,
                        c.n <= LogBus::lines() ? "true" : "false",
                        (unsigned long)LogBus::dropped(), (unsigned long)s_boot));
    return out.finish();
}

void WebUi::begin(Cfg::Config& cfg, KeyEngine& engine, KeyMap& map,
                  Sinks::CanboxUartSink& uart)
{
    _cfg = &cfg; _engine = &engine; _map = &map; _uart = &uart;

    // No handler registers with esp_http_server: the routes go through
    // dispatch() (see Route in WebUi.h).
    _server.config.max_uri_handlers = 4;

    // Required: PsychicHttp leaves LRU purging off without ENABLE_ASYNC, and then
    // a full socket table (aborted requests) stops answering SYNs until a
    // power cycle. With it on, the oldest idle socket is dropped.
    _server.config.lru_purge_enable = true;

    // Down from 7: each socket costs ~8 kB of lwIP buffers at runtime. Measured
    // 47 kB free idle, 13.4 kB with four pages fetched in parallel.
    _server.config.max_open_sockets = 4;

    // Below the loop, on core 0. HTTPD_DEFAULT_CONFIG runs the server at
    // priority 5 on either core, so every request preempted the task that owns
    // the panel and the keys. On core 0 it shares with lwIP instead, which is
    // above it, and nothing on the key path is there.
    _server.config.task_priority = App::Plan::HTTPD_PRIO;
    _server.config.core_id       = App::core(App::Plan::HTTPD_CORE);
    _server.config.stack_size    = App::Plan::HTTPD_STACK;

    // A phone that stops reading holds httpd in send() for this long, not the
    // default 5 s. Seconds.
    _server.config.send_wait_timeout = 2;
    // The app's cover art (/api/app/art) is the biggest body. Buffered by
    // malloc, in PSRAM at this size.
    _server.maxRequestBodySize = 64 * 1024;

    // [mem] marks per step of begin() (serial only; memMark is app/BootLog's).
    auto mem = [](const char* what) {
        LOGI("mem", "web.%-8s free=%6u big=%6u\n", what,
                      (unsigned)ESP.getFreeHeap(), (unsigned)ESP.getMaxAllocHeap());
    };
    mem("start");
    {
        Cfg::Config::Guard g(*_cfg);
        snprintf(_bootName, sizeof(_bootName), "%s", _cfg->s().mdnsName.c_str());
    }
    // Port 80 on every interface lwIP has, and with no WiFi in the image the
    // only one is loopback: the app reaches it through the USB link
    // (LinkSession's socket to 127.0.0.1:80). Nothing else can.
    _server.listen(80);
    mem("listen");
    // No Nagle on the server's sockets: httpd sends the headers and the body
    // as two writes, and the second waited for the ACK of the first. Over the
    // USB link the peer is lwIP itself (127.0.0.1), whose delayed ACK made
    // every small reply 250 ms (docs/design/usb-link.md).
    _server.onOpen([](PsychicClient* c) {
        int one = 1;
        setsockopt(c->socket(), IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
    });
    routes();
    // The one handler for the whole table — see Route in WebUi.h.
    _server.onNotFound([this](PsychicRequest* r) { return dispatch(r); });
    mem("routes");
    if (_routesLost)
        LOGI("web", "%u route(s) did not fit the table — raise ROUTE_MAX\n", _routesLost);
}

RequestGate::Why WebUi::gateWhy(PsychicRequest* r)
{
    // The name is the boot's copy: nothing renames it (it is not in the
    // registry), so no lock here.
    const http_method m = r->method();
    return RequestGate::check(r->host().c_str(), _bootName,
                              m == HTTP_GET || m == HTTP_HEAD, r->path().c_str(),
                              r->header(RequestGate::HEADER).c_str());
}

void WebUi::route(const char* path, http_method method, PsychicHttpRequestCallback fn)
{
    if (_nRoutes >= ROUTE_MAX) { ++_routesLost; return; }
    _routes[_nRoutes++] = Route{path, method, fn};
}

#if HEAP_SENTINEL
// The diagnostic build (src/utils/HeapSentinel.h): a heap walk before and
// after every route, the step naming the request.
static volatile uint32_t s_huntReqs = 0;
static char s_huntLast[48] = "";
static void huntCheck(const char* when, const char* path)
{
    char w[112];
    snprintf(w, sizeof(w), "web %s %s (req %u, last %s)", when, path, (unsigned)s_huntReqs, s_huntLast);
    HeapSentinel::check(w);
}
#endif

esp_err_t WebUi::dispatch(PsychicRequest* r)
{
    // Path without the query, method exact. Linear over ~100 rows is microseconds.
    const String path = r->path();
    const http_method m = r->method();
    // Every handler runs under the settings lock (Cfg::Config::lock): the
    // panel menu writes Settings from net_svc, and a String read or assigned
    // here while it does is a use-after-free.
    Cfg::Config::Guard cfgLock(*_cfg);
    // Before any route: the Host, and the header on a change (RequestGate.h).
    const RequestGate::Why why = gateWhy(r);
    if (why != RequestGate::Why::Ok) {
        LOGI("web", "refused %s %s: %s", http_method_str(m), path.c_str(),
                       why == RequestGate::Why::Host ? "host" : "no X-MegaOpen");
        if (why == RequestGate::Why::Host) {
            // Say where it IS reachable: the address this request came in on.
            static char w[96];
            const String ip = r->client()->localIP().toString();
            snprintf(w, sizeof(w), "%s http://%s/", RequestGate::whyText(why), ip.c_str());
            return r->reply(403, "text/plain", w);
        }
        return r->reply(403, "text/plain", RequestGate::whyText(why));
    }
#if HEAP_SENTINEL
    huntCheck("before", path.c_str());
    ++s_huntReqs;
    esp_err_t res = ESP_OK;
    bool hit = false;
    for (uint8_t i = 0; i < _nRoutes && !hit; ++i)
        if (_routes[i].method == m && path == _routes[i].path) { res = _routes[i].fn(r); hit = true; }
    if (!hit) res = r->reply(404, "text/plain", "not_found");
    huntCheck("after", path.c_str());
    snprintf(s_huntLast, sizeof(s_huntLast), "%s", path.c_str());
    return res;
#else
    for (uint8_t i = 0; i < _nRoutes; ++i)
        if (_routes[i].method == m && path == _routes[i].path)
            return _routes[i].fn(r);
    return r->reply(404, "text/plain", "not_found");
#endif
}

void WebUi::routes()
{
    // The app's routes only (MegaOpen 2.0, docs/design/megaopen-2.0.md §14):
    // no page, no config editors. The log threshold is the registry's
    // `logLevel` (RAM only, boot is INF): GET/POST /api/settings, and the
    // panel menu's Service group.

    // What the head unit is, as MegaOpen Companion says it once per
    // connection (android board/DeviceInfo.kt): model, Android, the firmware
    // build's date, its own apps' versions. One [app] line each; the log push
    // carries it out of the car. Folded and cut like a page error.
    route("/api/app/info", HTTP_POST, [](PsychicRequest* r) {
        static uint32_t s_lastMs = 0;
        const uint32_t now = millis();
        if (now - s_lastMs < 300) return r->reply(200, "text/plain", "OK");
        s_lastMs = now;
        String msg = paramStr(r, "msg");
        msg.replace('\n', ' ');
        msg.replace('\r', ' ');
        if (msg.length() > 200) msg.remove(200);
        if (!msg.length()) return r->reply(400, "text/plain", "param msg");
        LOGI("app", "%s", msg.c_str());
        return r->reply(200, "text/plain", "OK");
    });

    route("/api/logs", HTTP_GET, [](PsychicRequest* r) {
        if (r->hasParam("since")) return logLines(r, paramU32(r, "since", "0", 10));
        JsonDocument d(&PsramJson::instance());
        d["lines"]    = LogBus::lines();
        d["dropped"]  = LogBus::dropped();   // non-zero: the ring overflowed
        d["ringSize"] = LogBus::ringSize();
        return replyDoc(r, d);
    });

    route("/api/status", HTTP_GET, [this](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        statusJson(d.to<JsonObject>());
        return replyDoc(r, d);
    });

    routesSettings();        // WebUiSettings.cpp: GET/POST /api/settings

    // ?mode=recovery: the recovery image, entered by hand (src/boot/CrashGuard.h).
    route("/api/reboot", HTTP_POST, [](PsychicRequest* r) {
#if FEATURE_RECOVERY
        const bool rec = r->hasParam("mode") && r->getParam("mode")->value() == "recovery";
#else
        const bool rec = false;
#endif
        LOGI("sys", "reboot requested by the app%s", rec ? " (recovery)" : "");
        if (!rec) return replyAndRestart(r, "{\"ok\":true}");
#if FEATURE_RECOVERY
        r->reply(200, "application/json", "{\"ok\":true}");
        delay(300);
        Boot::CrashGuard::restartRecovery();   // returns only with no recovery image
#endif
        return ESP_OK;
    });

    // ---- does it all work together -------------------------------------------
    // Each entry is a chain with one verdict and, when not "ok", the link that
    // broke it.
    route("/api/health", HTTP_GET, [this](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        healthJson(d.to<JsonObject>());
        return replyDoc(r, d);
    });

    routesCrash();           // below: /api/coredump, /api/rings

#if FEATURE_DISPLAY_CAN
    routesMedia();           // WebUiMedia.cpp: /api/app/media, art, beat
#endif
#if FEATURE_VEHICLE_CAN
    routesCan();             // WebUiCan.cpp: /api/can/ids, /api/can/sniff
#endif
#if FEATURE_DIAG
    routesDiag();            // WebUiMap.cpp: /api/diag (the stop-frame), /api/obd
#endif
    routesAlerts();          // WebUiMap.cpp: /api/live, /api/alerts/test
    routesCanbox();          // WebUiCan.cpp: /api/messages, /api/canbox/last
    routesMap();             // WebUiMap.cpp: GET /api/map
}

// ---- the last crash and the rings (megaopen-2.0.md §13) ---------------------
// The coredump partition (the prebuilt SDK writes an ELF coredump there on
// every panic) as it is, for the app to take over the link and send home:
//   esp-coredump info_corefile -t raw -c coredump.bin firmware.elf
// 404 when none. It stays until the app erases it (POST /api/coredump/erase)
// or the next crash writes over it.
void WebUi::routesCrash()
{
    route("/api/coredump", HTTP_GET, [](PsychicRequest* r) {
        size_t addr = 0, size = 0;
        if (esp_core_dump_image_check() != ESP_OK || esp_core_dump_image_get(&addr, &size) != ESP_OK || !size)
            return r->reply(404, "application/json", "{\"err\":\"none\"}");
        const esp_partition_t* p =
            esp_partition_find_first(ESP_PARTITION_TYPE_DATA, ESP_PARTITION_SUBTYPE_DATA_COREDUMP, nullptr);
        if (!p || addr < p->address || addr + size > p->address + p->size)
            return r->reply(500, "application/json", "{\"err\":\"partition\"}");
        ChunkOut out(r, "application/octet-stream");
        static char s_piece[1024];
        for (size_t at = 0; at < size;) {
            const size_t k = size - at < sizeof(s_piece) ? size - at : sizeof(s_piece);
            if (esp_partition_read(p, addr - p->address + at, s_piece, k) != ESP_OK) break;
            out.put(s_piece, k);
            at += k;
        }
        return out.finish();
    });
    route("/api/coredump/erase", HTTP_POST, [](PsychicRequest* r) {
        FlashGate::wait(FlashGate::SAVE_MS);
        const esp_err_t e = esp_core_dump_image_erase();
        LOGI("crash", "coredump erased by the app (%s)", esp_err_to_name(e));
        return r->reply(e == ESP_OK ? 200 : 500, "application/json", e == ESP_OK ? "{\"ok\":true}" : "{\"ok\":false}");
    });
#if FEATURE_RINGS
    // The CAN ring's mode for this run (not saved): ?mode=change|full.
    route("/api/rings", HTTP_GET, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        d["mode"] = App::Rings::mode() ? "full" : "change";
        d["live"] = App::Rings::liveOn();
        for (uint8_t id = 0; id < 2; ++id) {
            Link::RingInfo i;
            if (!App::Rings::info(id, i)) continue;
            JsonObject o = d[id ? "log" : "can"].to<JsonObject>();
            o["size"] = App::Rings::ringBytes(id);
            o["oldest"] = i.oldest;
            o["newest"] = i.newest;
            o["newestLen"] = i.newestLen;
            o["lost"] = i.lost;
            o["lostFrames"] = i.lostFrames;
            o["ackedUpTo"] = i.ackedUpTo;
        }
        return replyDoc(r, d);
    });
    route("/api/rings", HTTP_POST, [](PsychicRequest* r) {
        const String m = paramStr(r, "mode");
        if (m != "change" && m != "full") return r->reply(400, "application/json", "{\"err\":\"mode\"}");
        App::Rings::setMode(m == "full" ? 1 : 0);
        LOGI("rings", "CAN ring mode %s", m.c_str());
        return r->reply(200, "application/json", "{\"ok\":true}");
    });
#endif
}
