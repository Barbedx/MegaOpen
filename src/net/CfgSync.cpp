#include "CfgSync.h"
#if FEATURE_LOG_PUSH
#include <Arduino.h>
#include <ArduinoJson.h>
#include <Preferences.h>
#include <esp_heap_caps.h>
#include <esp_http_client.h>
#include <mbedtls/base64.h>
#include "GhRoots.h"
#include "LogPush.h"
#include "NetBudget.h"
#include "NetJob.h"
#include "../cfg/CarStore.h"
#include "../link/AppLink.h"
#include "../utils/Log.h"
#include "../utils/LogBus.h"
#include "../utils/PsHeap.h"
#include "../utils/Locks.h"
#include "../utils/PsramJson.h"
#include "../Version.h"
#if FEATURE_LOGFS
#include <LittleFS.h>
#include "../utils/LogFile.h"
#endif

// A bench build may point the sync at a stand-in for GitHub's contents API
// over plain HTTP (-D CFGSYNC_BASE="\"http://192.168.1.2:8099\""): the same
// requests and answers, without a token that can write to the real repository.
#ifndef CFGSYNC_BASE
#define CFGSYNC_BASE "https://api.github.com"
#endif

namespace CfgSync
{
    namespace
    {
        constexpr int      TIMEOUT_MS  = 20000;
        constexpr uint32_t FIRST_MS    = 45000;    // after the link comes up: the log's first files go first
        constexpr uint32_t CHANGED_MS  = 60000;    // after a save: an editing session is many saves
        constexpr uint32_t RETRY_MS    = 5 * 60000;
        constexpr uint32_t PERIOD_MS   = 10 * 60000;   // the settings file: GitHub's side is asked this often
        constexpr uint32_t REBOOT_MS   = 3000;     // after a copy that needs a reboot: the log goes to flash first
        constexpr size_t   BODY_MAX    = 768 * 1024;   // GitHub's answer: the file in base64 and its JSON
        constexpr size_t   UNDO_MAX    = 384;      // the old values of the risky entries, as JSON

        enum class Want : uint8_t { None, Auto, Check, Pull, Push };

        // One file: its sides' shas, its verdict, its schedule.
        struct Chan {
            const char* name;                 // for the log
            const char* path;                 // under <device>/
            const char* nvsBase;              // NVS "cfgsync": the agreed sha
            bool        autoTake;             // takes a newer GitHub copy by itself, at every check
            uint32_t    periodMs;             // 0: only after a change and at start
            bool        absentOk = false;     // no file on the board is a state (the app's), not an error
            TextFn      text = nullptr;
            ApplyFn     apply = nullptr;
            bool        on = false;           // its switch (NVS ON_KEYS)
            char     base[SHA_LEN + 1] = "", local[SHA_LEN + 1] = "", remote[SHA_LEN + 1] = "";
            Verdict  verdict = Verdict::Unknown;
            char     err[40] = "";
            int      status = 0;
            uint32_t checkedAt = 0, pushes = 0, pulls = 0;
            bool     checked = false;
            Want     want = Want::None;       // the page's button
            bool     dueSet = false, first = true;
            uint32_t dueAt = 0;
        };

        portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
        Chan s_ch[FILES] = {
            {"car file", "config/car.json", "base", false, 0},
            {"settings", "config/settings.json", "sbase", true, PERIOD_MS},
            // The app's file: the board does not read it, so a newer copy on
            // GitHub (the owner at home, or another of the owner's tablets)
            // is taken by itself like the settings, and asked as often. The
            // app fetches it from the board (docs/design/cloud-sync.md §2.4).
            {"app file", "config/app.json", "abase", true, PERIOD_MS, true},
        };
        bool     s_auto = false;
        bool     s_busy = false;
        const Chan* s_running = nullptr;      // the channel s_busy is for
        bool     s_wasOnline = false;
        bool     s_rebootDue = false;
        uint32_t s_rebootAt = 0;

        // The trial of a risky settings change (cfg/SettingsSync.h).
        struct Trial {
            bool    active = false;
            bool    armedNow = false;         // armed during this boot: judged by the next
            uint8_t buses = 0, boots = 0;
            char    undo[UNDO_MAX] = "";
        };
        Trial       s_trial;
        AliveFn     s_alive = nullptr;
        ApplyFn     s_undo = nullptr;

        Chan& ch(File f) { return s_ch[(uint8_t)f]; }

        const char* fileName(const Chan& c)
        {
            const char* s = strrchr(c.path, '/');
            return s ? s + 1 : c.path;
        }

        // ---- the app's file on flash (APP_PATH) ---------------------------
        // Written beside it and renamed over it (littlefs renames atomically),
        // under a lock: httpd (the app's PUT) and the worker (a pulled copy).
        constexpr const char* APP_TMP = "/cfg/app.tmp";
        Locks::Mutex s_appLock;
        constexpr uint32_t APP_LOCK_MS = 2000;

        bool fsReady()
        {
#if FEATURE_LOGFS
            return LogFile::fsMounted();
#else
            return false;
#endif
        }

        // Checked whole first (CfgSyncLogic.h appCheck). nullptr: written.
        const char* appWrite(const char* json, size_t n)
        {
            JsonDocument scratch(&PsramJson::instance());
            if (const char* why = appCheck(json, n, APP_MAX, scratch)) return why;
#if FEATURE_LOGFS
            if (!fsReady()) return "sync_file";
            if (!s_appLock.take(APP_LOCK_MS)) return "sync_file";
            if (!LittleFS.exists("/cfg")) LittleFS.mkdir("/cfg");
            bool ok = false;
            fs::File f = LittleFS.open(APP_TMP, "w");
            if (f) {
                ok = f.write((const uint8_t*)json, n) == n && !f.getWriteError();
                f.close();
                ok = ok && LittleFS.rename(APP_TMP, APP_PATH);
                if (!ok) LittleFS.remove(APP_TMP);
            }
            s_appLock.give();
            return ok ? nullptr : "sync_file";
#else
            return "sync_file";
#endif
        }

        // APP_PATH's text in a PsHeap block; nullptr: none (or not readable).
        char* appRead(size_t& n)
        {
            n = 0;
#if FEATURE_LOGFS
            if (!fsReady() || !s_appLock.take(APP_LOCK_MS)) return nullptr;
            char* t = nullptr;
            fs::File f = LittleFS.open(APP_PATH, "r");
            if (f) {
                const size_t sz = f.size();
                if (sz <= APP_MAX && (t = (char*)PsHeap::malloc(sz + 1)) != nullptr) {
                    n = f.read((uint8_t*)t, sz);
                    if (n != sz) { heap_caps_free(t); t = nullptr; n = 0; }
                    else t[n] = '\0';
                }
                f.close();
            }
            s_appLock.give();
            return t;
#else
            return nullptr;
#endif
        }

        void setErr(Chan& c, const char* code, int status)
        {
            portENTER_CRITICAL(&s_mux);
            snprintf(c.err, sizeof(c.err), "%s", code ? code : "");
            c.status = status;
            portEXIT_CRITICAL(&s_mux);
        }

        void saveBase(Chan& c, const char* sha)
        {
            portENTER_CRITICAL(&s_mux);
            const bool same = !strcmp(c.base, sha);
            snprintf(c.base, sizeof(c.base), "%s", sha);
            portEXIT_CRITICAL(&s_mux);
            if (same) return;
            Preferences p;
            if (p.begin("cfgsync", false)) { p.putString(c.nvsBase, sha); p.end(); }
        }

        // ---- one request, its whole answer in PSRAM --------------------------
        struct Reply {
            int    status = -1;        // -1: no HTTP answer
            char*  body = nullptr;     // NUL-terminated, PsHeap
            size_t len = 0;
            ~Reply() { if (body) heap_caps_free(body); }
        };

        bool grow(Reply& r, size_t& cap, size_t need)
        {
            if (need + 1 <= cap) return true;
            if (need + 1 > BODY_MAX) return false;
            size_t nc = cap ? cap * 2 : 8192;
            while (nc < need + 1) nc *= 2;
            if (nc > BODY_MAX) nc = BODY_MAX;
            char* nb = (char*)PsHeap::malloc(nc);
            if (!nb) return false;
            if (r.body) { memcpy(nb, r.body, r.len); heap_caps_free(r.body); }
            r.body = nb;
            cap = nc;
            return true;
        }

        void requestLink(const char* method, const char* url, const char* tok, const char* body, size_t len, Reply& r)
        {
            char auth[LogPush::TOKEN_MAX + 16];
            snprintf(auth, sizeof(auth), "Bearer %s", tok);
            const char* hdr[] = {"Authorization", auth, "Accept", "application/vnd.github+json",
                                 "X-GitHub-Api-Version", "2022-11-28", "Content-Type", "application/json",
                                 "User-Agent", "MegaOpen/" MEGAOPEN_VERSION, nullptr};
            Link::NetHead head;
            const char* why = "";
            const bool ok = AppLink::netOpen(method, url, hdr, (const uint8_t*)body, len, TIMEOUT_MS, head, why);
            memset(auth, 0, sizeof(auth));
            if (!ok) { LOGI("sync", "through the app (%s): %s", AppLink::viaName(AppLink::via()), why); return; }
            size_t cap = 0;
            uint8_t buf[512];
            int n;
            bool fits = true;
            while ((n = AppLink::netRead(buf, sizeof(buf), TIMEOUT_MS)) > 0) {
                if (!fits) continue;                     // drained to the end all the same
                if (!grow(r, cap, r.len + (size_t)n)) { fits = false; continue; }
                memcpy(r.body + r.len, buf, (size_t)n);
                r.len += (size_t)n;
            }
            AppLink::netClose();
            if (n < 0 || !fits) return;                  // cut short: no answer to trust
            if (r.body) r.body[r.len] = '\0';
            r.status = head.status;
        }

        void requestWifi(esp_http_client_method_t method, const char* url, const char* tok, const char* body,
                         size_t len, Reply& r)
        {
            esp_http_client_config_t cfg = {};
            cfg.url            = url;
            if (!strncmp(url, "https://", 8)) cfg.cert_pem = GH_ROOTS_PEM;
            cfg.timeout_ms     = TIMEOUT_MS;
            cfg.method         = method;
            cfg.buffer_size    = 4608;     // in PSRAM at this size (LogPush.cpp)
            cfg.buffer_size_tx = 4608;
            cfg.user_agent     = "MegaOpen/" MEGAOPEN_VERSION;
            esp_http_client_handle_t c = esp_http_client_init(&cfg);
            if (!c) return;
            char auth[LogPush::TOKEN_MAX + 16];
            snprintf(auth, sizeof(auth), "Bearer %s", tok);
            esp_http_client_set_header(c, "Authorization", auth);
            esp_http_client_set_header(c, "Accept", "application/vnd.github+json");
            esp_http_client_set_header(c, "X-GitHub-Api-Version", "2022-11-28");
            if (len) esp_http_client_set_header(c, "Content-Type", "application/json");
            bool ok = esp_http_client_open(c, (int)len) == ESP_OK;
            for (size_t at = 0; ok && at < len;) {
                const int w = esp_http_client_write(c, body + at, (int)(len - at));
                if (w <= 0) ok = false; else at += (size_t)w;
            }
            if (ok) ok = esp_http_client_fetch_headers(c) >= 0;
            int st = ok ? esp_http_client_get_status_code(c) : -1;
            size_t cap = 0;
            while (ok) {
                char buf[512];
                const int n = esp_http_client_read(c, buf, sizeof(buf));
                if (n < 0) { ok = false; break; }
                if (n == 0) break;
                if (!grow(r, cap, r.len + (size_t)n)) { ok = false; break; }
                memcpy(r.body + r.len, buf, (size_t)n);
                r.len += (size_t)n;
            }
            esp_http_client_close(c);
            esp_http_client_cleanup(c);
            memset(auth, 0, sizeof(auth));
            if (!ok) return;
            if (r.body) r.body[r.len] = '\0';
            r.status = st;
        }

        void request(bool put, const char* url, const char* tok, const char* body, size_t len, Reply& r)
        {
            if (AppLink::netFirst()) requestLink(put ? "PUT" : "GET", url, tok, body, len, r);
            else                     requestWifi(put ? HTTP_METHOD_PUT : HTTP_METHOD_GET, url, tok, body, len, r);
        }

        const char* httpCode(int st)
        {
            switch (st) {
                case -1:  return "sync_net";
                case 401: return "push_token";
                case 403: return "push_denied";
                case 404: return "push_repo";
                case 409: return "sync_moved";     // GitHub's copy changed under the PUT
                case 422: return "sync_moved";
                default:  return "sync_http";
            }
        }

        // {"message":..,"content":<base64>,"sha":<the copy it replaces>}; PsHeap.
        char* putBody(const char* text, size_t n, const char* msg, const char* sha, size_t& len)
        {
            const size_t cap = 4 * ((n + 2) / 3) + strlen(msg) + 128;
            char* b = (char*)PsHeap::malloc(cap);
            if (!b) return nullptr;
            int at = snprintf(b, cap, "{\"message\":\"%s\",\"content\":\"", msg);
            size_t olen = 0;
            if (mbedtls_base64_encode((unsigned char*)b + at, cap - at, &olen, (const unsigned char*)text, n)) {
                heap_caps_free(b);
                return nullptr;
            }
            at += (int)olen;
            if (sha[0]) at += snprintf(b + at, cap - at, "\",\"sha\":\"%s\"}", sha);
            else        at += snprintf(b + at, cap - at, "\"}");
            len = (size_t)at;
            return b;
        }

        // The board's file as text and its sha. The text is PsHeap's.
        char* localText(Chan& c, size_t& n, char sha[SHA_LEN + 1])
        {
            char* t = c.text ? c.text(n) : nullptr;
            if (t) blobSha((const uint8_t*)t, n, sha);
            return t;
        }

        // No file on the board (the app's, before the app first hands it
        // over): GitHub's copy, when there is one, is newer; else nothing to say.
        Verdict verdictOf(const char* base, const char* local, const char* remote)
        {
            if (!local[0]) return remote[0] ? Verdict::Pull : Verdict::Unknown;
            return decide(base, local, remote);
        }

        void publish(Chan& c, const char* local, const char* remote, bool checked)
        {
            portENTER_CRITICAL(&s_mux);
            snprintf(c.local, sizeof(c.local), "%s", local);
            snprintf(c.remote, sizeof(c.remote), "%s", remote);
            c.verdict = verdictOf(c.base, c.local, c.remote);
            if (checked) { c.checked = true; c.checkedAt = millis(); }
            portEXIT_CRITICAL(&s_mux);
        }

        void rebootSoon(const char* why)
        {
            portENTER_CRITICAL(&s_mux);
            s_rebootDue = true;
            s_rebootAt = millis() + REBOOT_MS;
            portEXIT_CRITICAL(&s_mux);
            LOGI("sync", "rebooting in %u s: %s", (unsigned)(REBOOT_MS / 1000), why);
        }

        void run(Chan& c, Want mode, bool first)
        {
            char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
            if (!LogPush::creds(tok, repo, dev)) { setErr(c, "sync_no_token", 0); return; }
            struct Wipe { char* t; size_t n; ~Wipe() { memset(t, 0, n); } } wipe{tok, sizeof(tok)};
            char url[260];
            snprintf(url, sizeof(url), CFGSYNC_BASE "/repos/%s/contents/%s/%s", repo, dev, c.path);

            size_t n = 0;
            char local[SHA_LEN + 1] = "";
            char* text = localText(c, n, local);
            if (!text && !c.absentOk) { setErr(c, "sync_file", 0); return; }
            struct Free { char*& p; ~Free() { if (p) heap_caps_free(p); } } freeText{text};

            // GitHub's copy: its sha and its text.
            char remote[SHA_LEN + 1] = "";
            Reply get;
            request(false, url, tok, nullptr, 0, get);
            JsonDocument doc(&PsramJson::instance());
            const char* content = nullptr;
            if (get.status == 200) {
                JsonDocument filter;
                filter["sha"] = true;
                filter["content"] = true;
                filter["encoding"] = true;
                if (deserializeJson(doc, get.body, get.len, DeserializationOption::Filter(filter)) ||
                    !shaOk(doc["sha"] | "")) {
                    setErr(c, "sync_answer", 200);
                    LOGW("sync", "GitHub's answer for %s does not read", url);
                    return;
                }
                snprintf(remote, sizeof(remote), "%s", doc["sha"].as<const char*>());
                if (!strcmp(doc["encoding"] | "", "base64")) content = doc["content"] | (const char*)nullptr;
            } else if (get.status != 404) {
                setErr(c, httpCode(get.status), get.status);
                LOGI("sync", "GitHub said %d reading the %s (%s)", get.status, c.name, httpCode(get.status));
                return;
            }
            // 404 with a token that reads the repository: no copy yet. (A wrong
            // repository answers 404 too; the PUT below then says so.)

            portENTER_CRITICAL(&s_mux);
            char base[SHA_LEN + 1];
            memcpy(base, c.base, sizeof(base));
            const bool autoPull = s_auto;
            portEXIT_CRITICAL(&s_mux);
            const Verdict v = verdictOf(base, local, remote);
            publish(c, local, remote, true);

            const bool pull = mode == Want::Pull ||
                              (mode == Want::Auto && v == Verdict::Pull && (c.autoTake || (autoPull && first)));
            const bool push = mode == Want::Push || (mode == Want::Auto && v == Verdict::Push);
            if (v == Verdict::Same) { saveBase(c, local); setErr(c, "", get.status); }

            if (pull) {
                if (!remote[0]) { setErr(c, "sync_none", 404); return; }
                if (v == Verdict::Same) return;
                if (!content || !c.apply) { setErr(c, "sync_answer", 200); return; }
                const size_t cl = strlen(content);
                char* raw = (char*)PsHeap::malloc(cl * 3 / 4 + 4);
                if (!raw) { setErr(c, "no_memory", 0); return; }
                size_t rn = 0;
                const int e = mbedtls_base64_decode((unsigned char*)raw, cl * 3 / 4 + 3, &rn, (const unsigned char*)content, cl);
                const char* why = e ? "sync_answer" : nullptr;
                bool reboot = false;
                if (!why) {
                    raw[rn] = '\0';
                    if (&c == &ch(File::Car) && !CarStore::backup())
                        LOGW("sync", "/cfg/car.prev not written: taking GitHub's copy all the same");
                    why = c.apply(raw, rn, reboot);
                }
                heap_caps_free(raw);
                if (why) {
                    setErr(c, why, 200);
                    LOGW("sync", "GitHub's %s %.7s refused: %s; the board keeps its own", c.name, remote, why);
                    return;
                }
                // Agreed on GitHub's text; the board's wording of it may differ,
                // and then goes up on the next check.
                saveBase(c, remote);
                heap_caps_free(text);
                text = localText(c, n, local);
                publish(c, text ? local : "", remote, true);
                portENTER_CRITICAL(&s_mux);
                ++c.pulls;
                portEXIT_CRITICAL(&s_mux);
                setErr(c, "", 200);
                LOGI("sync", "took GitHub's %s %.7s (%s)", c.name, remote,
                     mode == Want::Pull ? "the button" : (first ? "at start" : "automatically"));
                if (reboot) rebootSoon("a setting is read once at boot");
                return;
            }

            if (push) {
                if (v == Verdict::Same) return;
                if (!text) { setErr(c, "sync_file", 0); return; }    // nothing on the board to send
                char msg[96];
                snprintf(msg, sizeof(msg), "%s config %s (" MEGAOPEN_VERSION ")", dev, fileName(c));
                size_t len = 0;
                char* body = putBody(text, n, msg, remote, len);
                if (!body) { setErr(c, "no_memory", 0); return; }
                Reply put;
                request(true, url, tok, body, len, put);
                heap_caps_free(body);
                if (put.status != 200 && put.status != 201) {
                    setErr(c, httpCode(put.status), put.status);
                    LOGI("sync", "GitHub said %d writing the %s (%s)", put.status, c.name, httpCode(put.status));
                    return;
                }
                saveBase(c, local);
                publish(c, local, local, true);
                portENTER_CRITICAL(&s_mux);
                ++c.pushes;
                portEXIT_CRITICAL(&s_mux);
                setErr(c, "", put.status);
                LOGI("sync", "%s/%s: %u bytes up, %.7s%s", dev, c.path, (unsigned)n, local,
                     mode == Want::Push ? " (the button: the board's copy wins)" : "");
                return;
            }

            if (v == Verdict::Pull)
                LOGI("sync", "GitHub's %s %.7s is newer than the board's: the button takes it", c.name, remote);
            else if (v == Verdict::Conflict)
                LOGW("sync", "the %s changed on both sides (board %.7s, GitHub %.7s, agreed %.7s): nothing overwritten",
                     c.name, local, remote, base[0] ? base : "none");
            if (v != Verdict::Same) setErr(c, "", get.status);
        }

        // The app's file coming down: checked whole, written; no reboot.
        const char* appApply(const char* json, size_t n, bool& reboot)
        {
            reboot = false;
            return appWrite(json, n);
        }

        struct JobArg { Chan* c; Want mode; bool first; };
        JobArg s_arg;

        void job(void*)
        {
            run(*s_arg.c, s_arg.mode, s_arg.first);
            portENTER_CRITICAL(&s_mux);
            s_busy = false;
            s_running = nullptr;
            portEXIT_CRITICAL(&s_mux);
        }

        void trialStore()
        {
            Preferences p;
            if (!p.begin("cfgsync", false)) return;
            if (s_trial.active) {
                p.putString("undo", s_trial.undo);
                p.putUChar("tbus", s_trial.buses);
                p.putUChar("tboots", s_trial.boots);
            } else {
                p.remove("undo");
                p.remove("tbus");
                p.remove("tboots");
            }
            p.end();
        }

        // net_svc, every pass: judge a trial once the board has been up long
        // enough. The old values go back through the same path a pulled copy
        // takes, and the board reboots on them.
        void judgeTrial(uint32_t now)
        {
            if (!s_trial.active || s_trial.armedNow || s_rebootDue || s_busy) return;
            Cfg::SettingsSync::Alive a;
            if (s_alive) s_alive(a);
            const auto v = Cfg::SettingsSync::trial(s_trial.buses, a, now / 1000, s_trial.boots);
            if (v == Cfg::SettingsSync::Trial::Wait) return;
            if (v == Cfg::SettingsSync::Trial::Confirm) {
                s_trial.active = false;
                trialStore();
                LOGI("sync", "the risky settings held (CAN %d, panel %d, head unit %d alive): kept",
                     (int)a.car, (int)a.panel, (int)a.hu);
                return;
            }
            LOGW("sync", "the risky settings did not hold (CAN %d, panel %d, head unit %d alive, boot %u of %u): old values back",
                 (int)a.car, (int)a.panel, (int)a.hu, (unsigned)s_trial.boots, (unsigned)Cfg::SettingsSync::MAX_BOOTS);
            bool reboot = false;
            const char* why = s_undo ? s_undo(s_trial.undo, strlen(s_trial.undo), reboot) : "sync_undo";
            if (why) LOGW("sync", "the old values were refused: %s", why);
            s_trial.active = false;
            trialStore();
            rebootSoon("the old settings back");
        }
    }

    void begin()
    {
        s_ch[(uint8_t)File::Car].text = [](size_t& n) { return CarStore::text(n); };
        ch(File::App).text = appRead;
        ch(File::App).apply = appApply;
        Preferences p;
        p.begin("cfgsync", true);
        bool on[FILES];
        for (uint8_t i = 0; i < FILES; ++i) on[i] = p.getBool(ON_KEYS[i], ON_DEFAULT[i]);
        const bool au = p.getBool("auto", false);
        String bases[FILES];
        for (uint8_t i = 0; i < FILES; ++i) bases[i] = p.getString(s_ch[i].nvsBase, "");
        const String undo = p.getString("undo", "");
        const uint8_t tbus = p.getUChar("tbus", 0), tboots = p.getUChar("tboots", 0);
        p.end();
        portENTER_CRITICAL(&s_mux);
        for (uint8_t i = 0; i < FILES; ++i) s_ch[i].on = on[i];
        s_auto = au;
        for (uint8_t i = 0; i < FILES; ++i)
            snprintf(s_ch[i].base, sizeof(s_ch[i].base), "%s", shaOk(bases[i].c_str()) ? bases[i].c_str() : "");
        portEXIT_CRITICAL(&s_mux);
        if (undo.length() && undo.length() < UNDO_MAX) {
            s_trial.active = true;
            s_trial.buses = tbus;
            s_trial.boots = (uint8_t)(tboots + 1);
            snprintf(s_trial.undo, sizeof(s_trial.undo), "%s", undo.c_str());
            trialStore();   // the boot is counted before it is judged
            LOGI("sync", "a risky settings change is on trial (boot %u of %u at most): judged %u s after start",
                 (unsigned)s_trial.boots, (unsigned)Cfg::SettingsSync::MAX_BOOTS, (unsigned)Cfg::SettingsSync::TRIAL_S);
        }
        CarStore::onSaved([] { changed(File::Car); });
    }

    void setApply(ApplyFn car) { ch(File::Car).apply = car; }

    void setSettings(TextFn text, ApplyFn apply, AliveFn alive, ApplyFn undo)
    {
        ch(File::Settings).text = text;
        ch(File::Settings).apply = apply;
        s_alive = alive;
        s_undo = undo;
    }

    void armTrial(const char* undoJson, uint8_t buses)
    {
        if (!undoJson || strlen(undoJson) >= UNDO_MAX) return;
        // Two risky changes in a row before the first was judged: the older
        // old values stay (they are the ones the board had working).
        if (!s_trial.active) snprintf(s_trial.undo, sizeof(s_trial.undo), "%s", undoJson);
        s_trial.active = true;
        s_trial.armedNow = true;
        s_trial.buses = (uint8_t)(s_trial.buses | buses);
        s_trial.boots = 0;
        trialStore();
        LOGI("sync", "risky settings change: old values kept for a trial (buses 0x%02X)", (unsigned)s_trial.buses);
    }

    void disarmTrial()
    {
        s_trial.active = false;
        s_trial.armedNow = false;
        trialStore();
    }

    void changed(File f)
    {
        Chan& c = ch(f);
        portENTER_CRITICAL(&s_mux);
        c.dueAt = millis() + CHANGED_MS;
        c.dueSet = true;
        portEXIT_CRITICAL(&s_mux);
    }

    void tick(uint32_t now, bool online)
    {
        char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
        const bool creds = LogPush::creds(tok, repo, dev);
        memset(tok, 0, sizeof(tok));

        // A copy that needs a reboot, or the old values after a failed trial.
        // No gate on the car moving (the owner's call, 2026-12-02).
        portENTER_CRITICAL(&s_mux);
        const bool rb = s_rebootDue && (int32_t)(now - s_rebootAt) >= 0 && !s_busy;
        portEXIT_CRITICAL(&s_mux);
        if (rb) {
            LOGI("sync", "rebooting now");
            LogBus::flushAndWait(500);
            ESP.restart();
            return;
        }
        judgeTrial(now);

        Chan* pick = nullptr;
        Want w = Want::None;
        const bool carReady = CarStore::ready();
        portENTER_CRITICAL(&s_mux);
        for (uint8_t i = 0; i < FILES; ++i) {
            Chan& c = s_ch[i];
            // The boot's first check, once the link is up.
            if (online && !s_wasOnline && c.first && !c.dueSet) { c.dueAt = now + FIRST_MS; c.dueSet = true; }
        }
        s_wasOnline = online;
        if (creds && online && !s_busy && !s_rebootDue) {
            for (uint8_t i = 0; i < FILES && !pick; ++i) {
                Chan& c = s_ch[i];
                if (!c.on) continue;
                if (i == (uint8_t)File::Car && !carReady) continue;
                if (!c.text) continue;      // the settings file, until NetHooks gives it its text
                if (c.want != Want::None) { pick = &c; w = c.want; }
                else if (c.dueSet && (int32_t)(now - c.dueAt) >= 0) { pick = &c; w = Want::Auto; }
            }
        }
        portEXIT_CRITICAL(&s_mux);
        if (!pick) return;
        if (NetJob::busy() || !NetBudget::admit()) return;      // the next pass asks again

        portENTER_CRITICAL(&s_mux);
        s_busy = true;
        s_running = pick;
        s_arg = JobArg{pick, w, pick->first};
        if (w == Want::Auto) pick->dueSet = false; else pick->want = Want::None;
        portEXIT_CRITICAL(&s_mux);
        if (!NetJob::post("cfgsync", job, nullptr)) {
            portENTER_CRITICAL(&s_mux);
            s_busy = false;
            s_running = nullptr;
            pick->dueAt = now + RETRY_MS;
            pick->dueSet = true;
            portEXIT_CRITICAL(&s_mux);
            return;
        }
        portENTER_CRITICAL(&s_mux);
        if (w == Want::Auto) {
            pick->first = false;
            // The settings file is asked again, so a change made at home arrives.
            if (pick->periodMs) { pick->dueAt = now + pick->periodMs; pick->dueSet = true; }
        }
        portEXIT_CRITICAL(&s_mux);
    }

    void view(File f, View& v)
    {
        Chan& c = ch(f);
        char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
        v.ready = LogPush::creds(tok, repo, dev);
        memset(tok, 0, sizeof(tok));
        snprintf(v.path, sizeof(v.path), "%s/%s/%s", repo, dev, c.path);
        portENTER_CRITICAL(&s_mux);
        v.on = c.on;
        v.autoPull = f == File::Car && s_auto;
        v.busy = (s_busy && s_running == &c) || c.want != Want::None;
        v.verdict = c.verdict;
        memcpy(v.base, c.base, sizeof(v.base));
        memcpy(v.local, c.local, sizeof(v.local));
        memcpy(v.remote, c.remote, sizeof(v.remote));
        memcpy(v.err, c.err, sizeof(v.err));
        v.lastStatus = c.status;
        v.checkedAgoMs = c.checked ? (millis() - c.checkedAt) | 1 : 0;
        v.pushes = c.pushes;
        v.pulls = c.pulls;
        v.trial = f == File::Settings && s_trial.active;
        portEXIT_CRITICAL(&s_mux);
    }

    const char* set(File f, const bool* on, const bool* autoPull)
    {
        if ((uint8_t)f >= FILES) return "cl_cat";
        if (autoPull && f != File::Car) return "cl_cat";
        if (!on && !autoPull) return nullptr;
        Preferences p;
        if (!p.begin("cfgsync", false)) return "nvs";
        if (on) p.putBool(ON_KEYS[(uint8_t)f], *on);
        if (autoPull) p.putBool("auto", *autoPull);
        p.end();
        Chan& c = ch(f);
        portENTER_CRITICAL(&s_mux);
        if (on) {
            const bool was = c.on;
            c.on = *on;
            if (!*on) c.want = Want::None;
            // Switched on: checked soon, as after a change.
            else if (!was) { c.dueAt = millis() + CHANGED_MS; c.dueSet = true; }
        }
        if (autoPull) s_auto = *autoPull;
        const bool nowOn = c.on, au = s_auto;
        portEXIT_CRITICAL(&s_mux);
        if (f == File::Car)
            LOGI("sync", "the %s to GitHub %s, taking GitHub's at start %s", c.name, nowOn ? "on" : "off", au ? "on" : "off");
        else
            LOGI("sync", "the %s to GitHub %s", c.name, nowOn ? "on" : "off");
        return nullptr;
    }

    // Only /api/cfgsync (WebUiLogPush.cpp) calls this: it goes with that
    // route (cloud S1 removes it). The old shared switch was both config files'.
    const char* set(const bool* on, const bool* autoPull)
    {
        if (const char* why = set(File::Car, on, autoPull)) return why;
        return set(File::Settings, on, nullptr);
    }

    char* appText(size_t& n) { return appRead(n); }

    const char* appPut(const char* json, size_t n)
    {
        const char* why = appWrite(json, n);
        if (why) {
            LOGI("sync", "the app's file refused (%u bytes): %s", (unsigned)n, why);
            return why;
        }
        LOGI("sync", "the app's file saved: %u bytes", (unsigned)n);
        changed(File::App);
        return nullptr;
    }

    const char* act(File f, const char* what)
    {
        if ((uint8_t)f >= FILES) return "cl_cat";
        if (!what) return "cl_what";
        Want w = Want::None;
        if (!strcmp(what, "check")) w = Want::Check;
        else if (!strcmp(what, "pull")) w = Want::Pull;
        else if (!strcmp(what, "push")) w = Want::Push;
        else return "cl_what";
        char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
        const bool creds = LogPush::creds(tok, repo, dev);
        memset(tok, 0, sizeof(tok));
        if (!creds) return "sync_no_token";
        portENTER_CRITICAL(&s_mux);
        const bool on = ch(f).on;
        if (on) ch(f).want = w;
        portEXIT_CRITICAL(&s_mux);
        if (!on) return "sync_off";
        LOGI("sync", "%s of the %s asked from the page", what, ch(f).name);
        return nullptr;
    }
}
#endif
