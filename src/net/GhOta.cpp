#include "GhOta.h"
#include "../utils/PsramJson.h"
#if FEATURE_GH_OTA
#include <Arduino.h>
#include <ArduinoJson.h>
#include <Preferences.h>
#include <Update.h>
#include <esp_http_client.h>
#include "../link/AppLink.h"
#include <esp_heap_caps.h>
#include <esp_ota_ops.h>
#include <mbedtls/md.h>
#include "GhRelease.h"
#include "GhRoots.h"
#include "NetJob.h"
#include "../utils/PsHeap.h"
#include "../utils/HeapSentinel.h"
#include "NetBudget.h"
#include "../Version.h"
#include "../app/OtaMode.h"
#include "../app/TaskPlan.h"
#include "../utils/LogBus.h"

#ifndef GH_OTA_REPO
#define GH_OTA_REPO "Barbedx/MegaOpen"
#endif

namespace GhOta
{
    namespace
    {
        constexpr const char* LATEST_URL = "https://api.github.com/repos/" GH_OTA_REPO "/releases/latest";
        // The test channel: the ten newest, prereleases included, newest first.
        constexpr const char* LIST_URL   = "https://api.github.com/repos/" GH_OTA_REPO "/releases?per_page=10";
        constexpr int      HOPS       = 5;       // github.com -> the asset CDN is one
        constexpr int      TIMEOUT_MS = 15000;
        // The download's read and flash-write unit, in INTERNAL RAM: a source in
        // internal RAM is written straight to flash, one in PSRAM is bounced
        // through small stack copies. 1 kB, where Arduino's Update would hold
        // a 4 kB sector buffer internal for the whole download.
        constexpr size_t   CHUNK      = 1024;
        constexpr size_t   SUMS_MAX   = 4096;    // three envs x two images: ~600 bytes
        constexpr uint32_t PAGE_SEES_REBOOT_MS = 1500;

        portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
        View s_v;                              // under s_mux
        bool s_busy = false;                   // under s_mux: a job task exists
        GhRelease::Release s_rel;              // the last check's pick; the job owns it
        // ElegantOTA's session: open, and when it last showed signs of life.
        volatile bool     s_local   = false;
        volatile uint32_t s_localAt = 0;

        // The channel, NVS "fw"/"pre": false = finals only (the default),
        // true = the newest release, an rc included. Read at the first use.
        volatile bool s_pre = false;
        bool          s_preRead = false;
        void readPre()
        {
            if (s_preRead) return;
            Preferences p;
            p.begin("fw", true);
            s_pre = p.getBool("pre", false);
            p.end();
            s_preRead = true;
        }

        // The tag the last GitHub install wrote, NVS "fw"/"tag": an rc carries
        // its final's version, so only this tells rc1 from rc2
        // (GhRelease::newer). A rollback leaves it naming the image that
        // failed, which is then not offered again: what a failed rc deserves.
        void installedTag(char* out, size_t n)
        {
            Preferences p;
            p.begin("fw", true);
            const String t = p.getString("tag", "");
            p.end();
            snprintf(out, n, "%s", t.c_str());
        }

        enum class Job : uint8_t { Check, Install };

        uint32_t heapNow() { return heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT); }

        void setPhase(Phase p)
        {
            portENTER_CRITICAL(&s_mux);
            s_v.phase = p;
            portEXIT_CRITICAL(&s_mux);
        }

        void sampleHeap()
        {
            const uint32_t h = heapNow();
            portENTER_CRITICAL(&s_mux);
            if (h < s_v.heapMin) s_v.heapMin = h;
            portEXIT_CRITICAL(&s_mux);
        }

        // Failed: `code` (with its args, "gh_http 503") goes to the page, which
        // has the words (web/i18n e.<code>); the detail, in English, to the log.
        void fail(const char* code, const char* fmt = nullptr, ...)
        {
            char d[sizeof(s_v.err) + 64] = "";
            if (fmt) {
                va_list ap;
                va_start(ap, fmt);
                vsnprintf(d, sizeof(d), fmt, ap);
                va_end(ap);
            }
            portENTER_CRITICAL(&s_mux);
            s_v.phase = Phase::Failed;
            snprintf(s_v.err, sizeof(s_v.err), "%s", code);
            portEXIT_CRITICAL(&s_mux);
            LOGI("ota", "github: %s%s%s", code, *d ? ": " : "", d);
        }

        // mbedTLS itself goes to PSRAM for the job (the worker, NetJob).
        // Everything else the job allocates and could keep in PSRAM: the
        // download chunk, SHA256SUMS, the JSON pools. Internal RAM when there
        // is no PSRAM (heap_caps_free frees either).
        constexpr uint32_t CAP_PS = MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT;
        constexpr uint32_t CAP_IN = MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT;

        PsramJson& s_json = PsramJson::instance();   // the JSON pools (utils/PsramJson.h)

        // Internal heap at the points of a job, for the log: what the task, the
        // client and the handshake each cost.
        void stage(uint32_t View::*at)
        {
            const uint32_t h = heapNow();
            portENTER_CRITICAL(&s_mux);
            s_v.*at = h;
            if (h < s_v.heapMin) s_v.heapMin = h;
            portEXIT_CRITICAL(&s_mux);
        }

        // The host of a URL, for a log line: at most `n` bytes.
        void hostOf(const char* url, char* out, size_t n)
        {
            const char* h = strstr(url, "://");
            h = h ? h + 3 : url;
            snprintf(out, n, "%.*s", (int)strcspn(h, "/?#"), h);
        }

        // A GET that follows redirects (a release asset is a 302 to the CDN,
        // with a ~1 kB Location: hence the buffers). Every URL, the first and
        // each redirect's, must be GitHub over https (GhRelease::trustedUrl).
        // The open client, headers read, status 200; nullptr after fail().
        esp_http_client_handle_t getWifi(const char* url, bool api, int64_t& len)
        {
            if (!GhRelease::trustedUrl(url)) {
                char h[48];
                hostOf(url, h, sizeof(h));
                fail("gh_host", "refused %s: not GitHub over https", h);
                return nullptr;
            }
            esp_http_client_config_t cfg = {};
            cfg.url            = url;
            cfg.cert_pem       = GH_ROOTS_PEM;
            cfg.timeout_ms     = TIMEOUT_MS;
            // Above CONFIG_SPIRAM_MALLOC_ALWAYSINTERNAL (4096), so the client's
            // malloc puts both in PSRAM; at 2048 they took 4 kB of internal heap.
            cfg.buffer_size    = 4608;
            cfg.buffer_size_tx = 4608;
            cfg.user_agent     = "MegaOpen/" MEGAOPEN_VERSION;   // the API refuses none
            esp_http_client_handle_t c = esp_http_client_init(&cfg);
            if (!c) { fail("no_memory", "for the HTTP client"); return nullptr; }
            HEAP_CHECK("ota init");
            stage(&View::heapClient);
            if (api) esp_http_client_set_header(c, "Accept", "application/vnd.github+json");

            int hop = 0;
            for (; hop < HOPS; ++hop) {
                const esp_err_t e = esp_http_client_open(c, 0);
                if (e != ESP_OK) {
                    fail("gh_connect", "%s: no internet, or TLS", esp_err_to_name(e));
                    break;
                }
                stage(&View::heapTls);
                len = esp_http_client_fetch_headers(c);
                HEAP_CHECK("ota headers");
                const int st = esp_http_client_get_status_code(c);
                if (st == 200) return c;
                if (st == 301 || st == 302 || st == 303 || st == 307 || st == 308) {
                    // A new host closes the connection inside set_url.
                    esp_http_client_set_redirection(c);
                    esp_http_client_close(c);
                    // Where it now points, read back: a Location cut short
                    // (split across reads) or off GitHub stops here.
                    constexpr size_t URL_MAX = 2048;
                    char* u = (char*)PsHeap::malloc(URL_MAX);
                    if (!u) { fail("no_memory", "for the redirect"); break; }
                    const bool got = esp_http_client_get_url(c, u, URL_MAX) == ESP_OK;
                    char h[48];
                    hostOf(got ? u : "", h, sizeof(h));
                    LOGI("ota", "github: %d -> %s (%u bytes)", st, h, got ? (unsigned)strlen(u) : 0u);
                    const bool ok = got && GhRelease::trustedUrl(u);
                    heap_caps_free(u);
                    if (!ok) { fail("gh_host", "redirect to %s refused: not GitHub over https", got ? h : "?"); break; }
                    continue;
                }
                if (st == 403 || st == 429)
                    fail("gh_rate", "GitHub said %d: 60 checks an hour per address", st);
                else if (st == 404)
                    fail("gh_none", "GitHub said 404: no published release yet");
                else
                    { char code[24]; snprintf(code, sizeof(code), "gh_http %d", st); fail(code); }
                break;
            }
            if (hop == HOPS) fail("gh_redirects");
            esp_http_client_close(c);
            HEAP_CHECK("ota pre-cleanup");
            esp_http_client_cleanup(c);
            return nullptr;
        }

        // Where a response comes from: the board's own TLS over WiFi, or the
        // app on the link (src/link/AppLink.h, "the app's internet"), which
        // makes the same request on the head unit's network.
        struct Src {
            esp_http_client_handle_t h = nullptr;
            bool link = false;
            explicit operator bool() const { return h || link; }
        };

        // The same GET through the app. It follows the redirects itself and
        // says where it ended up: that URL must be GitHub over https too.
        Src getLink(const char* url, bool api, int64_t& len)
        {
            const char* hdr[] = {"Accept", api ? "application/vnd.github+json" : "application/octet-stream",
                                 "User-Agent", "MegaOpen/" MEGAOPEN_VERSION, nullptr};
            Link::NetHead head;
            const char* why = "";
            if (!AppLink::netOpen("GET", url, hdr, nullptr, 0, TIMEOUT_MS, head, why)) {
                fail("gh_connect", "through the app (%s): %s", AppLink::viaName(AppLink::via()), why);
                return Src{};
            }
            char h[48];
            hostOf(head.url, h, sizeof(h));
            if (head.url[0] && !GhRelease::trustedUrl(head.url)) {
                AppLink::netClose();
                fail("gh_host", "redirect to %s refused: not GitHub over https", h);
                return Src{};
            }
            const int st = head.status;
            if (st == 200) {
                len = head.len;
                LOGI("ota", "github: through the app (%s, %s)", AppLink::viaName(AppLink::via()), h[0] ? h : "?");
                return Src{nullptr, true};
            }
            AppLink::netClose();
            if (st == 403 || st == 429)
                fail("gh_rate", "GitHub said %d: 60 checks an hour per address", st);
            else if (st == 404)
                fail("gh_none", "GitHub said 404: no published release yet");
            else
                { char code[24]; snprintf(code, sizeof(code), "gh_http %d", st); fail(code); }
            return Src{};
        }

        Src get(const char* url, bool api, int64_t& len)
        {
            if (!GhRelease::trustedUrl(url)) return Src{getWifi(url, api, len)};   // refuses and says why
            if (AppLink::netFirst()) return getLink(url, api, len);
            return Src{getWifi(url, api, len)};
        }

        int readSrc(Src& c, char* b, int n)
        {
            if (c.link) return AppLink::netRead((uint8_t*)b, (size_t)n, TIMEOUT_MS);
            return esp_http_client_read(c.h, b, n);
        }

        void done(Src& c)
        {
            if (c.link) {
                AppLink::netClose();
            } else if (c.h) {
                esp_http_client_close(c.h);
                HEAP_CHECK("ota pre-cleanup");
                esp_http_client_cleanup(c.h);
                HEAP_CHECK("ota cleanup");
            }
            c = Src{};
        }

        // ArduinoJson's custom reader over the open response.
        struct BodyReader {
            Src& c;
            char buf[256];
            int  n = 0, i = 0;
            int read()
            {
                if (i >= n) {
                    n = readSrc(c, buf, sizeof(buf));
                    i = 0;
                    if (n <= 0) { n = 0; return -1; }
                }
                return (uint8_t)buf[i++];
            }
            size_t readBytes(char* d, size_t k)
            {
                size_t m = 0;
                for (int ch; m < k && (ch = read()) >= 0;) d[m++] = (char)ch;
                return m;
            }
        };

        void runCheck()
        {
            // The test channel reads the list (an rc is never "latest"); the
            // stable one reads the latest final alone.
            const bool pre = s_pre;
            int64_t len = 0;
            Src c = get(pre ? LIST_URL : LATEST_URL, true, len);
            if (!c) return;
            JsonDocument f(&s_json), doc(&s_json);
            if (pre) GhRelease::filterList(f);
            else     GhRelease::filter(f);
            BodyReader rd{c};
            const DeserializationError je = deserializeJson(doc, rd, DeserializationOption::Filter(f));
            done(c);
            if (je) { fail("gh_json", "%s", je.c_str()); return; }

            GhRelease::Release r;
            const GhRelease::Pick p =
                pre ? GhRelease::pickNewest(doc.as<JsonArrayConst>(), MegaOpen::envName(), true, r)
                    : GhRelease::pick(doc.as<JsonVariantConst>(), MegaOpen::envName(), r);
            portENTER_CRITICAL(&s_mux);
            snprintf(s_v.latest, sizeof(s_v.latest), "%s", r.tag);
            snprintf(s_v.asset, sizeof(s_v.asset), "%s", r.asset);
            s_v.size = r.size;
            // The link only for an accepted pick, and only a GitHub one: the
            // page puts it in an href.
            const bool link = p == GhRelease::Pick::OK && GhRelease::trustedUrl(r.binUrl);
            snprintf(s_v.url, sizeof(s_v.url), "%s", link ? r.binUrl : "");
            portEXIT_CRITICAL(&s_mux);
            if (p != GhRelease::Pick::OK) { fail(GhRelease::pickText(p)); return; }

            char installed[24];
            installedTag(installed, sizeof(installed));
            const char* running = GhRelease::runningTag(MegaOpen::releaseTag(), installed);
            const bool newer = GhRelease::newer(r.ver, MEGAOPEN_VERSION, running);
            s_rel = r;
            setPhase(newer ? Phase::Available : Phase::Current);
            LOGI("ota", "github: %s %s, this %s (installed as %s): %s", pre ? "newest" : "latest",
                           r.tag, MEGAOPEN_VERSION, running && running[0] ? running : "?",
                           newer ? "update available" : "up to date");
        }

        bool fetchSum(uint8_t want[32])
        {
            int64_t len = 0;
            Src c = get(s_rel.sumsUrl, false, len);
            if (!c) return false;
            char* b = (char*)PsHeap::malloc(SUMS_MAX);
            if (!b) { done(c); fail("no_memory", "for SHA256SUMS"); return false; }
            size_t n = 0;
            for (int k; n < SUMS_MAX && (k = readSrc(c, b + n, SUMS_MAX - n)) > 0;) n += k;
            done(c);
            const bool ok = GhRelease::sumFor(b, n, s_rel.asset, want);
            heap_caps_free(b);
            if (!ok) fail("gh_no_sum_line", "SHA256SUMS has no line for %s", s_rel.asset);
            return ok;
        }

        void runInstall()
        {
            uint8_t want[32];
            if (!fetchSum(want)) return;

            int64_t len = 0;
            Src c = get(s_rel.binUrl, false, len);
            if (!c) return;
            if (len <= 0 || (s_rel.size && (uint64_t)len != s_rel.size)) {
                done(c);
                fail("gh_size", "the image is %lld bytes, the release says %u", (long long)len, (unsigned)s_rel.size);
                return;
            }
            // esp_ota_* and not Arduino's Update (which the page's upload
            // keeps): no 4 kB internal sector buffer. Sequential writes erase
            // one sector as the image reaches it, as Update does, never the
            // whole slot up front with the cache off for seconds.
            const esp_partition_t* part = esp_ota_get_next_update_partition(nullptr);
            if (!part || (uint64_t)len > part->size) {
                done(c);
                fail("gh_slot", part ? "the image does not fit the OTA slot" : "no OTA slot");
                return;
            }
            uint8_t* buf = (uint8_t*)heap_caps_malloc(CHUNK, CAP_IN);
            if (!buf) { done(c); fail("no_memory", "for the download"); return; }
            esp_ota_handle_t ota = 0;
            const esp_err_t be = esp_ota_begin(part, OTA_WITH_SEQUENTIAL_WRITES, &ota);
            if (be != ESP_OK) {
                heap_caps_free(buf);
                done(c);
                fail("gh_slot", "cannot open the OTA slot (%s)", esp_err_to_name(be));
                return;
            }
            portENTER_CRITICAL(&s_mux);
            s_v.phase = Phase::Downloading;
            s_v.size  = (uint32_t)len;
            s_v.got   = 0;
            portEXIT_CRITICAL(&s_mux);
            LOGI("ota", "github: downloading %s (%u bytes)", s_rel.asset, (unsigned)len);
            App::OtaMode::progress(0, (uint32_t)len, millis());   // the glass and the car task stand aside

            mbedtls_md_context_t md;
            mbedtls_md_init(&md);
            mbedtls_md_setup(&md, mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), 0);
            mbedtls_md_starts(&md);

            uint32_t got = 0;
            const char* broke = nullptr;
            // Per tenth of the image: the lowest internal heap seen, ours and
            // the allocator's own low-water mark, and its duration.
            constexpr uint32_t CAPS = MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT;
            uint8_t  step = 0;
            uint32_t stepLow = heapNow(), stepBig = 0, stepAt = millis();
            uint32_t sysLow = heap_caps_get_minimum_free_size(CAPS);
            portENTER_CRITICAL(&s_mux);
            memset(s_v.stepMin, 0, sizeof(s_v.stepMin));
            memset(s_v.stepMs, 0, sizeof(s_v.stepMs));
            portEXIT_CRITICAL(&s_mux);
            while (got < (uint32_t)len) {
                const int k = readSrc(c, (char*)buf, CHUNK);
                if (k <= 0) { broke = "the download broke off"; break; }
                mbedtls_md_update(&md, buf, (size_t)k);
                const esp_err_t we = esp_ota_write(ota, buf, (size_t)k);
                if (we != ESP_OK) { broke = esp_err_to_name(we); break; }
                got += (uint32_t)k;
                sampleHeap();
                const uint32_t h = heapNow();
                if (h < stepLow) { stepLow = h; stepBig = heap_caps_get_largest_free_block(CAPS); }
                portENTER_CRITICAL(&s_mux);
                s_v.got = got;
                portEXIT_CRITICAL(&s_mux);
                App::OtaMode::progress(got, (uint32_t)len, millis());
                const uint8_t tenth = (uint8_t)((uint64_t)got * 10 / (uint64_t)len);   // 0..10
                while (step < tenth && step < 10) {
                    // A low-water mark that moved during this tenth was a dip
                    // this task did not see (it was waiting for the network).
                    const uint32_t sys = heap_caps_get_minimum_free_size(CAPS);
                    const uint32_t low = sys < sysLow ? sys : stepLow;
                    const uint32_t now = millis();
                    portENTER_CRITICAL(&s_mux);
                    s_v.stepMin[step] = low;
                    s_v.stepMs[step]  = now - stepAt;
                    if (low < s_v.heapMin) s_v.heapMin = low;
                    portEXIT_CRITICAL(&s_mux);
                    LOGI("ota", "github: %u%%, internal heap now %u, low %u%s (largest block %u), %u ms",
                                   (unsigned)(step + 1) * 10, (unsigned)h, (unsigned)low,
                                   sys < sysLow ? " system" : "", (unsigned)stepBig,
                                   (unsigned)(now - stepAt));
                    sysLow  = sys;
                    stepLow = h;
                    stepBig = 0;
                    stepAt  = now;
                    ++step;
                }
            }
            uint8_t have[32];
            mbedtls_md_finish(&md, have);
            mbedtls_md_free(&md);
            heap_caps_free(buf);
            done(c);

            if (broke) {
                esp_ota_abort(ota);
                char code[40];
                snprintf(code, sizeof(code), "gh_broke %u %u", (unsigned)got, (unsigned)len);
                App::OtaMode::end(false, "gh_broke", millis());
                fail(code, "%s", broke);
                return;
            }
            if (memcmp(have, want, 32) != 0) {
                App::OtaMode::end(false, "gh_sha", millis());
                esp_ota_abort(ota);
                fail("gh_sha", "SHA-256 does not match SHA256SUMS: nothing was changed");
                return;
            }
            // end() checks the image itself (header, chip, its own hash).
            const esp_err_t ee = esp_ota_end(ota);
            if (ee != ESP_OK) { App::OtaMode::end(false, "gh_verify", millis()); fail("gh_verify", "%s", esp_err_to_name(ee)); return; }
            const esp_err_t se = esp_ota_set_boot_partition(part);
            if (se != ESP_OK) { App::OtaMode::end(false, "gh_boot", millis()); fail("gh_boot", "cannot set the boot partition (%s)", esp_err_to_name(se)); return; }
            {
                Preferences p;
                p.begin("fw", false);
                p.putString("tag", s_rel.tag);
                p.end();
            }

            // The done line never comes after a good install: the stack's
            // headroom is reported here, at the deepest point it will reach.
            const uint32_t stackFree = uxTaskGetStackHighWaterMark(nullptr);
            portENTER_CRITICAL(&s_mux);
            s_v.phase     = Phase::Written;
            s_v.stackFree = stackFree;
            portEXIT_CRITICAL(&s_mux);
            App::OtaMode::end(true, nullptr, millis());
            LOGI("ota", "github: %s written, SHA-256 matches; internal heap min %u of %u; "
                           "stack %u of %u unused; rebooting into the trial",
                           s_rel.tag, (unsigned)s_v.heapMin, (unsigned)s_v.heapStart,
                           (unsigned)stackFree, (unsigned)App::Plan::NETJOB_STACK);
            // Into the flash log now, not at the reboot: the car turned off
            // while waiting boots the new image with no shutdown handler run.
            LogBus::flushAndWait(500);
        }

        // After a good install, with mbedTLS back on its own allocator (the
        // worker's `after` hook): the reboot into the trial at once, as after
        // a file upload. No gate on the car moving (the owner's call,
        // 2026-11-02: he updates on the move, and the trial runs anywhere).
        [[noreturn]] void rebootNow()
        {
            setPhase(Phase::Rebooting);
            LOGI("ota", "github: rebooting into the trial");
            vTaskDelay(pdMS_TO_TICKS(PAGE_SEES_REBOOT_MS));   // the page's next poll shows it
            LogBus::flushAndWait(300);
            ESP.restart();
            for (;;) vTaskDelay(pdMS_TO_TICKS(1000));   // restart() does not return
        }

        // One job, on the network worker (NetJob), after whatever was queued
        // before it (the log push's part): mbedTLS in PSRAM for it.
        void runJob(void* arg)
        {
            const Job job = (Job)(uintptr_t)arg;
            const bool ps = NetJob::tlsInPsram();
            portENTER_CRITICAL(&s_mux);
            s_v.queued = false;
            s_v.tlsInPsram = ps;
            portEXIT_CRITICAL(&s_mux);
            stage(&View::heapTask);
            HEAP_CHECK("ota turn");
            if (job == Job::Check) runCheck();
            else                   runInstall();
            HEAP_CHECK("ota done");
        }

        // Right after runJob, mbedTLS back on its own allocator.
        void afterJob(void* arg)
        {
            const Job job = (Job)(uintptr_t)arg;
            View v;
            view(v);
            if (v.phase == Phase::Written) rebootNow();
            // ESP-IDF counts the high-water mark in bytes.
            const uint32_t stackFree = uxTaskGetStackHighWaterMark(nullptr);
            LOGI("ota", "github: %s done; internal heap %u, queued %u, running %u, "
                           "client %u, after TLS %u, min %u (TLS in %s); stack %u of %u unused",
                           job == Job::Check ? "check" : "install", (unsigned)s_v.heapStart,
                           (unsigned)s_v.heapCreated, (unsigned)s_v.heapTask,
                           (unsigned)s_v.heapClient, (unsigned)s_v.heapTls,
                           (unsigned)s_v.heapMin, s_v.tlsInPsram ? "PSRAM" : "internal RAM",
                           (unsigned)stackFree, (unsigned)App::Plan::NETJOB_STACK);
            portENTER_CRITICAL(&s_mux);
            s_v.stackFree = stackFree;
            s_busy = false;
            portEXIT_CRITICAL(&s_mux);
        }

        const char* start(Job job)
        {
            const bool queued = NetJob::busy();
            // The owner asked (the page's check or install; there is no
            // periodic check): never held in silence. It runs now, or the
            // page says why at once (NetBudget.h).
            NetBudget::Sample b;
            const bool fits = NetBudget::admit(&b);
            portENTER_CRITICAL(&s_mux);
            if (s_busy) {
                const bool written = s_v.phase == Phase::Written;
                portEXIT_CRITICAL(&s_mux);
                return written ? "fw_written" : "fw_running";
            }
            if (job == Job::Install && s_v.phase != Phase::Available) {
                portEXIT_CRITICAL(&s_mux);
                return "fw_no_newer";   // check first
            }
            if (!fits) {
                portEXIT_CRITICAL(&s_mux);
                LOGI("ota", "github: %s refused: heap free=%u big=%u need=%u (%s)",
                     job == Job::Check ? "check" : "install", (unsigned)b.free, (unsigned)b.big,
                     (unsigned)b.need, b.path == NetBudget::Path::App ? "app" : "wifi");
                return "heap_low";
            }
            // The log push may be mid-upload (one part, seconds): the job
            // queues behind it on the worker and goes next.
            s_v.queued   = queued;
            s_busy       = true;
            s_v.phase    = job == Job::Check ? Phase::Checking : Phase::Downloading;
            s_v.err[0]   = 0;
            s_v.got      = 0;
            s_v.heapStart = s_v.heapMin = heapNow();
            s_v.heapCreated = s_v.heapTask = s_v.heapClient = s_v.heapTls = 0;
            portEXIT_CRITICAL(&s_mux);

            if (!NetJob::post(job == Job::Check ? "check" : "install", runJob, (void*)(uintptr_t)job,
                              afterJob)) {
                portENTER_CRITICAL(&s_mux);
                s_v.queued = false;
                s_busy    = false;
                s_v.phase = Phase::Failed;
                snprintf(s_v.err, sizeof(s_v.err), "fw_running");
                portEXIT_CRITICAL(&s_mux);
                return "fw_running";
            }
            // Right after the post, still on httpd. The job's own first
            // sample comes when the worker gets to it.
            stage(&View::heapCreated);
            return nullptr;
        }
    }

    const char* phaseId(Phase p)
    {
        switch (p) {
            case Phase::Idle:        return "idle";
            case Phase::Checking:    return "checking";
            case Phase::Current:     return "current";
            case Phase::Available:   return "available";
            case Phase::Downloading: return "downloading";
            case Phase::Written:     return "written";
            case Phase::Rebooting:   return "rebooting";
            case Phase::Failed:      return "failed";
        }
        return "?";
    }

    void view(View& out)
    {
        readPre();
        portENTER_CRITICAL(&s_mux);
        out = s_v;
        out.pre = s_pre;
        portEXIT_CRITICAL(&s_mux);
    }

    const char* repo() { return GH_OTA_REPO; }

    void runningTag(char* out, size_t n)
    {
        char installed[24];
        installedTag(installed, sizeof(installed));
        snprintf(out, n, "%s", GhRelease::shownTag(MegaOpen::releaseTag(), installed, MEGAOPEN_VERSION));
    }

    const char* check()
    {
        readPre();
        return start(Job::Check);
    }

    bool pre()
    {
        readPre();
        return s_pre;
    }

    const char* setPre(bool on)
    {
        readPre();
        portENTER_CRITICAL(&s_mux);
        const bool busy = s_busy;
        portEXIT_CRITICAL(&s_mux);
        if (busy) return "fw_running";   // the running job read the old channel
        Preferences p;
        if (!p.begin("fw", false)) return "nvs";
        p.putBool("pre", on);
        p.end();
        s_pre = on;
        // The last check answered for the other channel: ask again.
        portENTER_CRITICAL(&s_mux);
        if (s_v.phase == Phase::Current || s_v.phase == Phase::Available || s_v.phase == Phase::Failed) {
            s_v.phase = Phase::Idle;
            s_v.latest[0] = s_v.asset[0] = s_v.err[0] = s_v.url[0] = 0;
            s_v.size = 0;
        }
        portEXIT_CRITICAL(&s_mux);
        LOGI("ota", "github: channel %s", on ? "test (rc included)" : "stable");
        return nullptr;
    }

    const char* install()
    {
        if (Update.isRunning()) {
            // A /ota/start with no upload after it holds Update open for ever.
            if (s_local && (uint32_t)(millis() - s_localAt) < LOCAL_STALE_MS)
                return "fw_upload";   // an upload from the page is running
            Update.abort();
            s_local = false;
            LOGI("ota", "github: cleared a local upload session left open");
        }
        return start(Job::Install);
    }

    bool busy()
    {
        portENTER_CRITICAL(&s_mux);
        const bool b = s_busy;
        portEXIT_CRITICAL(&s_mux);
        return b;
    }

    // A page upload saturates core 0 (WiFi, lwIP, httpd, and every 64 kB
    // erase stops the cache): IDLE0 got no turn for 5 s and the task watchdog
    // rebooted the board mid-upload, in httpd or in wifi (bench boots 76 and
    // 84, the car on 1.6.0-rc1). Its IDLE0 check is off while an upload runs,
    // back at the end, or by localTick() once the session goes stale.
    namespace
    {
        volatile bool s_wdtOff = false;
        void wdtOff()
        {
            if (s_wdtOff) return;
            s_wdtOff = true;
            disableCore0WDT();
            LOGI("ota", "page upload: core 0 idle watchdog off until it ends");
        }
        void wdtOn()
        {
            if (!s_wdtOff) return;
            s_wdtOff = false;
            enableCore0WDT();
            LOGI("ota", "page upload over: core 0 idle watchdog back on");
        }
    }

    void localStart() { s_localAt = millis(); s_local = true; wdtOff(); }
    void localChunk() { s_localAt = millis(); }
    void localEnd()   { s_local = false; wdtOn(); }
    void localTick()
    {
        if (s_wdtOff && (!s_local || (uint32_t)(millis() - s_localAt) >= LOCAL_STALE_MS)) wdtOn();
    }
}
#endif
