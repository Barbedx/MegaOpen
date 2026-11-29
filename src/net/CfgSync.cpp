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
#include "../utils/PsHeap.h"
#include "../utils/PsramJson.h"
#include "../Version.h"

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
        constexpr size_t   BODY_MAX    = 768 * 1024;   // GitHub's answer: the file in base64 and its JSON

        enum class Want : uint8_t { None, Auto, Check, Pull, Push };

        portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
        bool     s_on = true, s_auto = false;
        char     s_base[SHA_LEN + 1] = "", s_local[SHA_LEN + 1] = "", s_remote[SHA_LEN + 1] = "";
        Verdict  s_verdict = Verdict::Unknown;
        char     s_err[40] = "";
        int      s_status = 0;
        uint32_t s_checkedAt = 0, s_pushes = 0, s_pulls = 0;
        bool     s_checked = false;
        bool     s_busy = false;
        Want     s_want = Want::None;      // the page's button
        bool     s_dueSet = false, s_first = true;
        uint32_t s_dueAt = 0;
        bool     s_wasOnline = false;
        ApplyFn  s_apply = nullptr;

        void setErr(const char* code, int status)
        {
            portENTER_CRITICAL(&s_mux);
            snprintf(s_err, sizeof(s_err), "%s", code ? code : "");
            s_status = status;
            portEXIT_CRITICAL(&s_mux);
        }

        void saveBase(const char* sha)
        {
            portENTER_CRITICAL(&s_mux);
            const bool same = !strcmp(s_base, sha);
            snprintf(s_base, sizeof(s_base), "%s", sha);
            portEXIT_CRITICAL(&s_mux);
            if (same) return;
            Preferences p;
            if (p.begin("cfgsync", false)) { p.putString("base", sha); p.end(); }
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
        char* localText(size_t& n, char sha[SHA_LEN + 1])
        {
            char* t = CarStore::text(n);
            if (t) blobSha((const uint8_t*)t, n, sha);
            return t;
        }

        void publish(const char* local, const char* remote, bool checked)
        {
            portENTER_CRITICAL(&s_mux);
            snprintf(s_local, sizeof(s_local), "%s", local);
            snprintf(s_remote, sizeof(s_remote), "%s", remote);
            s_verdict = decide(s_base, s_local, s_remote);
            if (checked) { s_checked = true; s_checkedAt = millis(); }
            portEXIT_CRITICAL(&s_mux);
        }

        void run(Want mode, bool first)
        {
            char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
            if (!LogPush::creds(tok, repo, dev)) { setErr("sync_no_token", 0); return; }
            struct Wipe { char* t; size_t n; ~Wipe() { memset(t, 0, n); } } wipe{tok, sizeof(tok)};
            char url[260];
            snprintf(url, sizeof(url), CFGSYNC_BASE "/repos/%s/contents/%s/config/car.json", repo, dev);

            size_t n = 0;
            char local[SHA_LEN + 1] = "";
            char* text = localText(n, local);
            if (!text) { setErr("sync_file", 0); return; }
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
                    setErr("sync_answer", 200);
                    LOGW("sync", "GitHub's answer for %s does not read", url);
                    return;
                }
                snprintf(remote, sizeof(remote), "%s", doc["sha"].as<const char*>());
                if (!strcmp(doc["encoding"] | "", "base64")) content = doc["content"] | (const char*)nullptr;
            } else if (get.status != 404) {
                setErr(httpCode(get.status), get.status);
                LOGI("sync", "GitHub said %d reading the copy (%s)", get.status, httpCode(get.status));
                return;
            }
            // 404 with a token that reads the repository: no copy yet. (A wrong
            // repository answers 404 too; the PUT below then says so.)

            portENTER_CRITICAL(&s_mux);
            char base[SHA_LEN + 1];
            memcpy(base, s_base, sizeof(base));
            const bool autoPull = s_auto;
            portEXIT_CRITICAL(&s_mux);
            const Verdict v = decide(base, local, remote);
            publish(local, remote, true);

            const bool pull = mode == Want::Pull || (mode == Want::Auto && v == Verdict::Pull && autoPull && first);
            const bool push = mode == Want::Push || (mode == Want::Auto && v == Verdict::Push);
            if (v == Verdict::Same) { saveBase(local); setErr("", get.status); }

            if (pull) {
                if (!remote[0]) { setErr("sync_none", 404); return; }
                if (v == Verdict::Same) return;
                if (!content || !s_apply) { setErr("sync_answer", 200); return; }
                const size_t cl = strlen(content);
                char* raw = (char*)PsHeap::malloc(cl * 3 / 4 + 4);
                if (!raw) { setErr("no_memory", 0); return; }
                size_t rn = 0;
                const int e = mbedtls_base64_decode((unsigned char*)raw, cl * 3 / 4 + 3, &rn, (const unsigned char*)content, cl);
                const char* why = e ? "sync_answer" : nullptr;
                if (!why) {
                    raw[rn] = '\0';
                    if (!CarStore::backup()) LOGW("sync", "/cfg/car.prev not written: taking GitHub's copy all the same");
                    why = s_apply(raw, rn);
                }
                heap_caps_free(raw);
                if (why) {
                    setErr(why, 200);
                    LOGW("sync", "GitHub's copy %.7s refused: %s; the board keeps its own", remote, why);
                    return;
                }
                // Agreed on GitHub's text; the board's wording of it may differ,
                // and then goes up on the next check.
                saveBase(remote);
                heap_caps_free(text);
                text = localText(n, local);
                publish(text ? local : "", remote, true);
                portENTER_CRITICAL(&s_mux);
                ++s_pulls;
                portEXIT_CRITICAL(&s_mux);
                setErr("", 200);
                LOGI("sync", "took GitHub's copy %.7s (%s)", remote, mode == Want::Pull ? "the button" : "automatically at start");
                return;
            }

            if (push) {
                if (v == Verdict::Same) return;
                char msg[96];
                snprintf(msg, sizeof(msg), "%s config car.json (" MEGAOPEN_VERSION ")", dev);
                size_t len = 0;
                char* body = putBody(text, n, msg, remote, len);
                if (!body) { setErr("no_memory", 0); return; }
                Reply put;
                request(true, url, tok, body, len, put);
                heap_caps_free(body);
                if (put.status != 200 && put.status != 201) {
                    setErr(httpCode(put.status), put.status);
                    LOGI("sync", "GitHub said %d writing the copy (%s)", put.status, httpCode(put.status));
                    return;
                }
                saveBase(local);
                publish(local, local, true);
                portENTER_CRITICAL(&s_mux);
                ++s_pushes;
                portEXIT_CRITICAL(&s_mux);
                setErr("", put.status);
                LOGI("sync", "%s/config/car.json: %u bytes up, %.7s%s", dev, (unsigned)n, local,
                     mode == Want::Push ? " (the button: the board's copy wins)" : "");
                return;
            }

            if (v == Verdict::Pull)
                LOGI("sync", "GitHub's copy %.7s is newer than the board's: «Взяти з GitHub» takes it", remote);
            else if (v == Verdict::Conflict)
                LOGW("sync", "the car file changed on both sides (board %.7s, GitHub %.7s, agreed %.7s): nothing overwritten",
                     local, remote, base[0] ? base : "none");
            if (v != Verdict::Same) setErr("", get.status);
        }

        struct JobArg { Want mode; bool first; };
        JobArg s_arg;

        void job(void*)
        {
            run(s_arg.mode, s_arg.first);
            portENTER_CRITICAL(&s_mux);
            s_busy = false;
            portEXIT_CRITICAL(&s_mux);
        }
    }

    void begin()
    {
        Preferences p;
        p.begin("cfgsync", true);
        const bool on = p.getBool("on", true);
        const bool au = p.getBool("auto", false);
        const String base = p.getString("base", "");
        p.end();
        portENTER_CRITICAL(&s_mux);
        s_on = on;
        s_auto = au;
        snprintf(s_base, sizeof(s_base), "%s", shaOk(base.c_str()) ? base.c_str() : "");
        portEXIT_CRITICAL(&s_mux);
        CarStore::onSaved(changed);
    }

    void setApply(ApplyFn fn) { s_apply = fn; }

    void changed()
    {
        portENTER_CRITICAL(&s_mux);
        s_dueAt = millis() + CHANGED_MS;
        s_dueSet = true;
        portEXIT_CRITICAL(&s_mux);
    }

    void tick(uint32_t now, bool online)
    {
        char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
        const bool creds = LogPush::creds(tok, repo, dev);
        memset(tok, 0, sizeof(tok));
        portENTER_CRITICAL(&s_mux);
        // The boot's first check, once the link is up.
        if (online && !s_wasOnline && s_first && !s_dueSet) { s_dueAt = now + FIRST_MS; s_dueSet = true; }
        s_wasOnline = online;
        Want w = Want::None;
        if (s_on && creds && online && !s_busy && CarStore::ready()) {
            if (s_want != Want::None) w = s_want;
            else if (s_dueSet && (int32_t)(now - s_dueAt) >= 0) w = Want::Auto;
        }
        portEXIT_CRITICAL(&s_mux);
        if (w == Want::None) return;
        if (NetJob::busy() || !NetBudget::admit()) return;      // the next pass asks again

        portENTER_CRITICAL(&s_mux);
        s_busy = true;
        s_arg = JobArg{w, s_first};
        if (w == Want::Auto) s_dueSet = false; else s_want = Want::None;
        portEXIT_CRITICAL(&s_mux);
        if (!NetJob::post("cfgsync", job, nullptr)) {
            portENTER_CRITICAL(&s_mux);
            s_busy = false;
            s_dueAt = now + RETRY_MS;
            s_dueSet = true;
            portEXIT_CRITICAL(&s_mux);
            return;
        }
        portENTER_CRITICAL(&s_mux);
        if (w == Want::Auto) s_first = false;
        portEXIT_CRITICAL(&s_mux);
    }

    void view(View& v)
    {
        char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
        v.ready = LogPush::creds(tok, repo, dev);
        memset(tok, 0, sizeof(tok));
        snprintf(v.path, sizeof(v.path), "%s/%s/config/car.json", repo, dev);
        portENTER_CRITICAL(&s_mux);
        v.on = s_on;
        v.autoPull = s_auto;
        v.busy = s_busy || s_want != Want::None;
        v.verdict = s_verdict;
        memcpy(v.base, s_base, sizeof(v.base));
        memcpy(v.local, s_local, sizeof(v.local));
        memcpy(v.remote, s_remote, sizeof(v.remote));
        memcpy(v.err, s_err, sizeof(v.err));
        v.lastStatus = s_status;
        v.checkedAgoMs = s_checked ? (millis() - s_checkedAt) | 1 : 0;
        v.pushes = s_pushes;
        v.pulls = s_pulls;
        portEXIT_CRITICAL(&s_mux);
    }

    const char* set(const bool* on, const bool* autoPull)
    {
        Preferences p;
        if (!p.begin("cfgsync", false)) return "nvs";
        if (on) p.putBool("on", *on);
        if (autoPull) p.putBool("auto", *autoPull);
        p.end();
        portENTER_CRITICAL(&s_mux);
        if (on) s_on = *on;
        if (autoPull) s_auto = *autoPull;
        portEXIT_CRITICAL(&s_mux);
        LOGI("sync", "car file to GitHub %s, taking GitHub's copy at start %s", s_on ? "on" : "off", s_auto ? "on" : "off");
        return nullptr;
    }

    const char* act(const char* what)
    {
        Want w = Want::None;
        if (!strcmp(what, "check")) w = Want::Check;
        else if (!strcmp(what, "pull")) w = Want::Pull;
        else if (!strcmp(what, "push")) w = Want::Push;
        else return "do: param";
        char tok[LogPush::TOKEN_MAX + 1], repo[LogPush::REPO_MAX + 1], dev[16];
        const bool creds = LogPush::creds(tok, repo, dev);
        memset(tok, 0, sizeof(tok));
        if (!creds) return "sync_no_token";
        portENTER_CRITICAL(&s_mux);
        const bool on = s_on;
        if (on) s_want = w;
        portEXIT_CRITICAL(&s_mux);
        if (!on) return "sync_off";
        LOGI("sync", "%s asked from the page", what);
        return nullptr;
    }
}
#endif
