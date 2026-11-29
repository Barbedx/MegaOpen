#include "WebUi.h"
#include "LogPush.h"
#include "CfgSync.h"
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
        CfgSync::View v;
        CfgSync::view(v);
        JsonDocument d(&PsramJson::instance());
        d["on"]      = v.on;
        d["auto"]    = v.autoPull;
        d["ready"]   = v.ready;
        d["busy"]    = v.busy;
        d["verdict"] = CfgSync::verdictId(v.verdict);
        d["base"]    = v.base;
        d["local"]   = v.local;
        d["remote"]  = v.remote;
        if (v.err[0]) d["err"] = v.err;
        d["status"]  = v.lastStatus;
        d["checkedAgoMs"] = v.checkedAgoMs;
        d["pushes"]  = v.pushes;
        d["pulls"]   = v.pulls;
        d["path"]    = v.path;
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
            const char* why = CfgSync::act(d["do"].as<const char*>());
            if (why) return r->reply(400, "text/plain", why);
        }
        return r->reply(200, "application/json", "{\"ok\":true}");
    });
}
#endif
