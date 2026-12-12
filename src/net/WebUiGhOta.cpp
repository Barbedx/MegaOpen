#include "WebUi.h"
#include "GhOta.h"
#include "../app/OtaMode.h"
#if FEATURE_GH_OTA
#include <WiFi.h>
#include <ElegantOTA.h>
#include "../Version.h"
#include "../link/AppLink.h"

// ---------------------------------------------------------------------------
// /api/fw — firmware updates from GitHub Releases (src/net/GhOta.h)
// ---------------------------------------------------------------------------
// GET is the state the Плата page polls; check and install are POST and only
// ever start a job, so httpd never waits on the network. Never automatic.

// A way to GitHub: the board's WiFi, or MegaOpen Companion on the link (USB or
// BLE) that offered its internet (AppLink::netFirst picks which one goes).
static bool online() { return WiFi.isConnected() || AppLink::netAvailable(); }

static int fwBusy(PsychicRequest* r, const char* why)
{
    JsonDocument d(&PsramJson::instance());
    d["error"] = why;
    String out;
    serializeJson(d, out);
    return r->reply(409, "application/json", out.c_str());
}

void WebUi::routesGhOta()
{
    route("/api/fw", HTTP_GET, [](PsychicRequest* r) {
        GhOta::View v;
        GhOta::view(v);
        JsonDocument d(&PsramJson::instance());
        d["fw"]     = MEGAOPEN_VERSION;
        char tag[24];
        GhOta::runningTag(tag, sizeof(tag));
        d["tag"]    = tag;   // the full tag (v1.12.16-rc2), "" when unknown
        d["env"]    = MegaOpen::envName();
        d["phase"]  = GhOta::phaseId(v.phase);
        d["latest"] = v.latest;
        d["asset"]  = v.asset;
        d["repo"]   = GhOta::repo();
        if (v.url[0]) d["url"] = v.url;   // the image's link, for a phone (see View::url)
        d["size"]   = v.size;
        d["got"]    = v.got;
        if (v.queued) d["queued"] = true;   // waiting for the log push's part to finish
        if (v.err[0]) d["err"] = v.err;
        d["heapStart"]  = v.heapStart;
        d["heapMin"]    = v.heapMin;
        d["heapCreated"] = v.heapCreated;
        d["heapTask"]   = v.heapTask;
        d["heapClient"] = v.heapClient;
        d["heapTls"]    = v.heapTls;
        d["stackFree"]  = v.stackFree;
        JsonArray sm = d["stepMin"].to<JsonArray>();
        JsonArray st = d["stepMs"].to<JsonArray>();
        for (int i = 0; i < 10; ++i) { sm.add(v.stepMin[i]); st.add(v.stepMs[i]); }
        d["tlsInPsram"] = v.tlsInPsram;
        d["pre"]        = v.pre;
        return replyDoc(r, d);
    });

    // {pre: bool}: the test channel (an rc too) or finals only.
    route("/api/fw/channel", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body()) || !d["pre"].is<bool>())
            return r->reply(400, "text/plain", "param pre");
        const char* why = GhOta::setPre(d["pre"].as<bool>());
        return why ? fwBusy(r, why) : r->reply(200, "application/json", "{\"ok\":true}");
    });

    route("/api/fw/check", HTTP_POST, [](PsychicRequest* r) {
        if (!online())
            return fwBusy(r, "fw_ap");   // on its own AP, no app with internet: join a WiFi network
        const char* why = GhOta::check();
        return why ? fwBusy(r, why) : r->reply(200, "application/json", "{\"ok\":true}");
    });

    route("/api/fw/install", HTTP_POST, [](PsychicRequest* r) {
        if (!online())
            return fwBusy(r, "fw_ap");   // on its own AP, no app with internet: join a WiFi network
        const char* why = GhOta::install();
        return why ? fwBusy(r, why) : r->reply(200, "application/json", "{\"ok\":true}");
    });

    // Only reached when gateLocalOta()'s filter turned ElegantOTA's own
    // handlers away (PsychicHttp hands a filtered request to onNotFound).
    // The file upload on the page shows this text as its error.
    auto refused = [](PsychicRequest* r) {
        GhOta::View v;
        GhOta::view(v);
        return fwBusy(r, v.phase == GhOta::Phase::Written
                             ? "fw_written"     // a GitHub update is rebooting
                             : "fw_running");   // a GitHub check or download is running
    };
    route("/ota/start", HTTP_GET, refused);
    route("/ota/upload", HTTP_POST, refused);
}

void WebUi::gateLocalOta()
{
    // One OTA owner: ElegantOTA's routes stand down while a GitHub job runs or
    // waits to reboot into its image (their filter, WebUi::gateOta()), and a
    // GitHub install asks whether a local session is alive.
    ElegantOTA.onStart([]() { GhOta::localStart(); });
    // After every chunk (8 kB) a tick for IDLE on this core: httpd writes the
    // upload as fast as it arrives, and each 64 kB erase stops the cache, so a
    // fast link kept IDLE0 out for 5 s and the task watchdog rebooted the board
    // mid-upload (coredump, boot 76 on the bench; the car's task_wdt on 1.6.0-rc1).
    // From the first chunk the board is in its update mode (App::OtaMode):
    // the car task and the screens stand aside, the glass shows the progress.
    ElegantOTA.onProgress([](size_t cur, size_t total) {
        App::OtaMode::progress((uint32_t)cur, (uint32_t)total, millis());
        GhOta::localChunk();
        vTaskDelay(1);
    });
    ElegantOTA.onEnd([](bool ok) {
        GhOta::localEnd();
        // Only an upload that began (a chunk came) ends one; ElegantOTA's md5 or
        // write failure is the "upload" error.
        if (App::OtaMode::state() == App::OtaMode::State::Running) App::OtaMode::end(ok, "upload", millis());
    });
}
#endif
