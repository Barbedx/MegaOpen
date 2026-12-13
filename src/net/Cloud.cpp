#include "Cloud.h"
#if FEATURE_LOG_PUSH
#include <Arduino.h>
#include <WiFi.h>
#include <esp_heap_caps.h>
#include <esp_http_client.h>
#include <freertos/FreeRTOS.h>
#include <freertos/semphr.h>
#include "CloudModel.h"
#include "CfgSync.h"
#include "GhRoots.h"
#include "LogPush.h"
#include "NetBudget.h"
#include "NetJob.h"
#include "../link/AppLink.h"
#include "../utils/Log.h"
#include "../utils/PsHeap.h"
#include "../Version.h"

// The same stand-in for GitHub's contents API a bench build gives CfgSync
// (-D CFGSYNC_BASE="\"http://192.168.1.2:8099\"").
#ifndef CFGSYNC_BASE
#define CFGSYNC_BASE "https://api.github.com"
#endif

static_assert(Cloud::LIMIT_MB_MAX == LogPush::CAN_MB_MAX, "the CAN limit is LogPush's");
static_assert(Cloud::REPO_LEN == LogPush::REPO_MAX, "the repository is LogPush's");
static_assert(Cloud::DEVICE_MAX + 1 == sizeof(LogPush::View::device), "the folder is LogPush's");
static_assert(Cloud::APP_FILE_MAX == CfgSync::APP_MAX, "the app's file limit is CfgSync's");

// ---------------------------------------------------------------------------
// The owners' parts that cloud S2 writes (docs/design/cloud-sync.md §4; the
// board's name agreed in S-NAME). Declared here as S2 declares them; the weak
// definitions below only let this package link alone. S2's real ones replace
// them at link time without a change here; once S2 is merged, delete this
// block (and the declarations, which LogPush.h then carries).
// ---------------------------------------------------------------------------
namespace LogPush
{
    const char* name();
    const char* setName(const char* n);
}
// S1 stub, S2 replaces: no name stored.
__attribute__((weak)) const char* LogPush::name() { return ""; }
// S1 stub, S2 replaces: nothing to store it in.
__attribute__((weak)) const char* LogPush::setName(const char* n)
{
    if (const char* why = Cloud::nameCheck(n)) return why;
    return "busy";
}
// S1 stub, S2 replaces: one switch for the car and the settings file (today's
// CfgSync), none yet for the app's file.
__attribute__((weak)) const char* CfgSync::set(File f, const bool* on, const bool* autoPull)
{
    if (autoPull && f != File::Car) return Cloud::E_CAT;
    if (f == File::App) return "busy";
    return set(on, autoPull);
}
// S1 stub, S2 replaces: no app file yet.
__attribute__((weak)) char* CfgSync::appText(size_t& n) { n = 0; return nullptr; }
__attribute__((weak)) const char* CfgSync::appPut(const char*, size_t) { return "busy"; }

namespace Cloud
{
    namespace
    {
        // The way out a request would take now (AppLink::netFirst picks the app
        // first when it should, as CfgSync's and LogPush's requests do).
        Via viaNow()
        {
            if (AppLink::netFirst()) return Via::App;
            if (WiFi.isConnected()) return Via::Wifi;
            if (AppLink::netAvailable()) return Via::App;
            return Via::None;
        }

        void snapshot(Snapshot& s)
        {
            LogPush::View lp;
            LogPush::view(lp);
            s.hasToken   = lp.hasToken;
            s.stopped    = lp.state == LogPush::State::Stopped;
            s.jobBusy    = NetJob::busy();
            s.via        = viaNow();
            snprintf(s.repo, sizeof(s.repo), "%s", lp.repo);
            snprintf(s.device, sizeof(s.device), "%s", lp.device);
            snprintf(s.name, sizeof(s.name), "%s", LogPush::name());
            snprintf(s.err, sizeof(s.err), "%s", lp.err);
            s.lastStatus = lp.lastStatus;
            s.logOn      = lp.on;
            const bool pushing = lp.state == LogPush::State::Pushing;
            s.logPushing = pushing && !lp.canFile;
            s.logOkAgoMs = lp.lastOkAgoMs;
            s.queuedB    = lp.queuedBytes;
            s.lostB      = lp.lostBytes;
            s.files      = lp.files;
            s.canOn      = lp.canOn;
            s.canSending = pushing && lp.canFile;
            s.canBudget  = lp.canBudget;
            s.canMB      = lp.canMB;
            s.canTodayB  = lp.canToday;
            for (uint8_t i = 0; i < CfgSync::FILES; ++i) {
                CfgSync::View v;
                CfgSync::view((CfgSync::File)i, v);
                FileIn& f = s.file[i];
                f.on       = v.on;
                f.autoPull = i == (uint8_t)CfgSync::File::Car && v.autoPull;
                f.busy     = v.busy;
                f.trial    = v.trial;
                f.verdict  = v.verdict;
                memcpy(f.sha, v.local, sizeof(f.sha));
                snprintf(f.err, sizeof(f.err), "%s", v.err);
                f.status   = v.lastStatus;
                f.okAgoMs  = v.checkedAgoMs;
            }
        }

        bool fileOn(Cat c)
        {
            CfgSync::View v;
            CfgSync::view((CfgSync::File)fileOf(c), v);
            return v.on;
        }

        struct BoardSetter final : Setter {
            const char* conn(const char* token, const char* repo) override { return LogPush::set(nullptr, token, repo); }
            const char* name(const char* n) override { return LogPush::setName(n); }
            const char* file(Cat c, const bool* on, const bool* autoPull) override
            {
                return CfgSync::set((CfgSync::File)fileOf(c), on, autoPull);
            }
            const char* logs(const bool* on) override { return LogPush::set(on, nullptr, nullptr); }
            const char* can(const bool* on, const uint32_t* mb) override { return LogPush::setCan(on, mb); }
        };

        struct BoardActor final : Actor {
            bool on(Cat c) override
            {
                if (isFile(c)) return fileOn(c);
                LogPush::View v;
                LogPush::view(v);
                return c == Cat::Logs ? v.on : v.canOn;
            }
            const char* file(Cat c, const char* what) override { return CfgSync::act((CfgSync::File)fileOf(c), what); }
            void logsNow() override { LogPush::pushSoon(); }
        };

        // ---- the devices' list (§2.6) ------------------------------------
        constexpr int    TIMEOUT_MS = 20000;
        constexpr size_t ROOT_MAX   = 32 * 1024;    // the root's listing: a board folder is ~120 bytes of it
        constexpr size_t CARD_MAX   = 2 * 1024;     // a device.json

        StaticSemaphore_t s_lockBuf;
        SemaphoreHandle_t s_lock = nullptr;         // the list; the job writes, httpd reads
        DevState  s_state = DevState::Idle;
        char      s_err[ERR_MAX] = "";
        uint32_t  s_doneAt = 0;                     // millis of the last list, 0 none
        DeviceRow s_rows[DEVICES_MAX];
        uint8_t   s_n = 0;
        DeviceRow s_work[DEVICES_MAX];              // the job's, published whole

        struct Lock {
            Lock()  { xSemaphoreTake(s_lock, portMAX_DELAY); }
            ~Lock() { xSemaphoreGive(s_lock); }
        };

        void finish(DevState st, const char* err, uint8_t n)
        {
            Lock l;
            s_state = st;
            snprintf(s_err, sizeof(s_err), "%s", err ? err : "");
            if (st == DevState::Ok) {
                memcpy(s_rows, s_work, sizeof(DeviceRow) * n);
                s_n = n;
                s_doneAt = millis() | 1;
            }
        }

        // One GET, its whole answer (at most `cap`) in PSRAM. -1: no answer.
        struct Reply {
            int    status = -1;
            char*  body = nullptr;
            size_t len = 0;
            ~Reply() { if (body) heap_caps_free(body); }
        };

        bool keep(Reply& r, size_t cap, const void* p, size_t n)
        {
            if (!r.body && !(r.body = (char*)PsHeap::malloc(cap + 1))) return false;
            if (r.len + n > cap) return false;
            memcpy(r.body + r.len, p, n);
            r.len += n;
            return true;
        }

        void getLink(const char* url, const char* tok, const char* accept, size_t cap, Reply& r)
        {
            char auth[LogPush::TOKEN_MAX + 16];
            snprintf(auth, sizeof(auth), "Bearer %s", tok);
            const char* hdr[] = {"Authorization", auth, "Accept", accept, "X-GitHub-Api-Version", "2022-11-28",
                                 "User-Agent", "MegaOpen/" MEGAOPEN_VERSION, nullptr};
            Link::NetHead head;
            const char* why = "";
            const bool ok = AppLink::netOpen("GET", url, hdr, nullptr, 0, TIMEOUT_MS, head, why);
            memset(auth, 0, sizeof(auth));
            if (!ok) { LOGI("sync", "devices through the app: %s", why); return; }
            uint8_t buf[512];
            int n;
            bool fits = true;
            while ((n = AppLink::netRead(buf, sizeof(buf), TIMEOUT_MS)) > 0)
                if (fits && !keep(r, cap, buf, (size_t)n)) fits = false;   // drained to the end all the same
            AppLink::netClose();
            if (n < 0 || !fits) return;
            if (r.body) r.body[r.len] = '\0';
            r.status = head.status;
        }

        void getWifi(const char* url, const char* tok, const char* accept, size_t cap, Reply& r)
        {
            esp_http_client_config_t cfg = {};
            cfg.url            = url;
            if (!strncmp(url, "https://", 8)) cfg.cert_pem = GH_ROOTS_PEM;
            cfg.timeout_ms     = TIMEOUT_MS;
            cfg.method         = HTTP_METHOD_GET;
            cfg.buffer_size    = 4608;     // in PSRAM at this size (LogPush.cpp)
            cfg.buffer_size_tx = 4608;
            cfg.user_agent     = "MegaOpen/" MEGAOPEN_VERSION;
            esp_http_client_handle_t c = esp_http_client_init(&cfg);
            if (!c) return;
            char auth[LogPush::TOKEN_MAX + 16];
            snprintf(auth, sizeof(auth), "Bearer %s", tok);
            esp_http_client_set_header(c, "Authorization", auth);
            esp_http_client_set_header(c, "Accept", accept);
            esp_http_client_set_header(c, "X-GitHub-Api-Version", "2022-11-28");
            bool ok = esp_http_client_open(c, 0) == ESP_OK && esp_http_client_fetch_headers(c) >= 0;
            const int st = ok ? esp_http_client_get_status_code(c) : -1;
            while (ok) {
                char buf[512];
                const int n = esp_http_client_read(c, buf, sizeof(buf));
                if (n < 0) { ok = false; break; }
                if (n == 0) break;
                if (!keep(r, cap, buf, (size_t)n)) { ok = false; break; }
            }
            esp_http_client_close(c);
            esp_http_client_cleanup(c);
            memset(auth, 0, sizeof(auth));
            if (!ok) return;
            if (r.body) r.body[r.len] = '\0';
            r.status = st;
        }

        void get(const char* url, const char* tok, const char* accept, size_t cap, Reply& r)
        {
            if (AppLink::netFirst()) getLink(url, tok, accept, cap, r);
            else                     getWifi(url, tok, accept, cap, r);
        }

        const char* httpCode(int st)
        {
            switch (st) {
                case -1:  return "sync_net";
                case 401: return "push_token";
                case 403: return "push_denied";
                case 404: return "push_repo";
                default:  return "sync_http";
            }
        }

        // On the network worker: the root's board folders, then each one's card.
        // Another board's folder is read no further than its device.json.
        void devicesJob(void*)
        {
            char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
            if (!LogPush::creds(tok, repo, dev)) { memset(tok, 0, sizeof(tok)); finish(DevState::Err, "sync_no_token", 0); return; }
            char url[220];
            snprintf(url, sizeof(url), CFGSYNC_BASE "/repos/%s/contents/", repo);
            int n = 0;
            const char* err = nullptr;
            char ids[DEVICES_MAX][DEVICE_MAX + 1];
            {
                Reply r;
                get(url, tok, "application/vnd.github+json", ROOT_MAX, r);
                if (r.status != 200) err = httpCode(r.status);
                else if ((n = rootDirs(r.body, r.len, dev, ids, DEVICES_MAX)) < 0) err = "sync_http";
            }
            for (int i = 0; i < n && !err; ++i) {
                DeviceRow& row = s_work[i];
                row = DeviceRow{};
                snprintf(row.id, sizeof(row.id), "%s", ids[i]);
                snprintf(url, sizeof(url), CFGSYNC_BASE "/repos/%s/contents/%s/%s", repo, ids[i], DEVICE_FILE);
                Reply r;
                get(url, tok, "application/vnd.github.raw+json", CARD_MAX, r);
                if (r.status == -1) { err = "sync_net"; break; }
                // No card (a board before 1.21, or none written yet): the id only.
                deviceCard(r.status == 200 ? r.body : nullptr, r.status == 200 ? r.len : 0, row);
            }
            memset(tok, 0, sizeof(tok));
            if (err) {
                LOGI("sync", "devices in %s: %s", repo, err);
                finish(DevState::Err, err, 0);
                return;
            }
            // This board before its first card: what it knows of itself.
            bool self = false;
            for (int i = 0; i < n; ++i) self |= !strcmp(s_work[i].id, dev);
            if (!self) {
                const int at = n < DEVICES_MAX ? n++ : DEVICES_MAX - 1;
                DeviceRow& row = s_work[at];
                row = DeviceRow{};
                snprintf(row.id, sizeof(row.id), "%s", dev);
                snprintf(row.name, sizeof(row.name), "%s", LogPush::name());
                snprintf(row.env, sizeof(row.env), "%s", MegaOpen::envName());
                snprintf(row.fw, sizeof(row.fw), "%s", MEGAOPEN_VERSION);
                row.boots = MegaOpen::bootNo();
                if (!row.name[0]) snprintf(row.name, sizeof(row.name), "%s", dev);
            }
            LOGI("sync", "devices in %s: %d", repo, n);
            finish(DevState::Ok, "", (uint8_t)n);
        }
    }

    void json(JsonObject out)
    {
        Snapshot s;
        snapshot(s);
        build(s, out);
    }

    const char* set(JsonObjectConst body)
    {
        BoardSetter s;
        return applySet(body, s);
    }

    const char* act(const char* cat, const char* what)
    {
        BoardActor a;
        return applyAct(cat, what, a);
    }

    void devices(JsonObject out, bool refresh)
    {
        if (!s_lock) s_lock = xSemaphoreCreateMutexStatic(&s_lockBuf);   // httpd only: no race
        if (refresh) {
            char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
            const bool creds = LogPush::creds(tok, repo, dev);
            memset(tok, 0, sizeof(tok));
            const char* why = nullptr;
            bool start = false;
            {
                Lock l;
                if (s_state != DevState::Loading) {
                    if (!creds) why = "sync_no_token";
                    else if (viaNow() == Via::None) why = "sync_net";
                    else if (!NetBudget::admit()) why = "heap_low";     // a user's read: said at once
                    else { s_state = DevState::Loading; s_err[0] = 0; start = true; }
                    if (why) { s_state = DevState::Err; snprintf(s_err, sizeof(s_err), "%s", why); }
                }
            }
            if (start && !NetJob::post("cloud-dev", devicesJob, nullptr)) finish(DevState::Err, "busy", 0);
        }
        char self[16];
        {
            LogPush::View v;
            LogPush::view(v);
            snprintf(self, sizeof(self), "%s", v.device);
        }
        // The rows are copied out under the lock, the JSON built after it.
        DeviceRow* rows = (DeviceRow*)PsHeap::malloc(sizeof(DeviceRow) * DEVICES_MAX);
        DevState st;
        char err[ERR_MAX];
        uint32_t ago;
        uint8_t n;
        {
            Lock l;
            st = s_state;
            memcpy(err, s_err, sizeof(err));
            ago = s_doneAt ? (millis() - s_doneAt) | 1 : 0;
            n = rows ? s_n : 0;
            if (rows) memcpy(rows, s_rows, sizeof(DeviceRow) * n);
        }
        buildDevices(st, err, ago, rows, n, self, out);
        if (rows) heap_caps_free(rows);
    }
}
#endif
