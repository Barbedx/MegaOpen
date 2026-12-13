// Cloud.h first: its Cloud::NAME_MAX meets <limits.h>'s NAME_MAX macro
// otherwise (a finding in docs/BACKLOG.md; S0's contract).
#include "Cloud.h"
#include "WebUi.h"
#include "CfgSync.h"
#if FEATURE_LOG_PUSH
#include <esp_heap_caps.h>

// ---------------------------------------------------------------------------
// /api/cloud — «Хмара»: everything the board keeps on GitHub (src/net/Cloud.h,
// docs/design/cloud-sync.md §2.2). One answer for the web page and the app;
// the shape is test/fixtures/cloud/*.json. It replaced /api/logpush and
// /api/cfgsync (no shims). Never the token, only whether one is stored. An
// error is 400 text/plain with a code (e.<code>).
// ---------------------------------------------------------------------------

void WebUi::routesCloud()
{
    route("/api/cloud", HTTP_GET, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        Cloud::json(d.to<JsonObject>());
        return replyDoc(r, d);
    });

    // {repo?, token?, name?, cats?: {<id>: {on?, autoPull?, limitMB?}}}:
    // checked whole, then each part saved by its owner.
    route("/api/cloud", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body()) || !d.is<JsonObjectConst>())
            return r->reply(400, "text/plain", Cloud::E_BODY);
        if (const char* why = Cloud::set(d.as<JsonObjectConst>())) return r->reply(400, "text/plain", why);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // {what: "sync"} or {cat, what: "check|pull|push"}: at the next pass online.
    route("/api/cloud/act", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body()) || !d.is<JsonObjectConst>())
            return r->reply(400, "text/plain", Cloud::E_BODY);
        const JsonVariantConst cat = d["cat"], what = d["what"];
        if ((!cat.isNull() && !cat.is<const char*>()) || !what.is<const char*>())
            return r->reply(400, "text/plain", Cloud::E_BODY);
        if (const char* why = Cloud::act(cat.as<const char*>(), what.as<const char*>()))
            return r->reply(400, "text/plain", why);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // The boards in the repository; ?refresh=1 starts a read of it (the
    // answer is what is known now: state "loading" until the read is done).
    route("/api/cloud/devices", HTTP_GET, [](PsychicRequest* r) {
        const bool refresh = r->hasParam("refresh") && r->getParam("refresh")->value() != "0";
        JsonDocument d(&PsramJson::instance());
        Cloud::devices(d.to<JsonObject>(), refresh);
        return replyDoc(r, d);
    });

    // The Companion app's own settings file (CfgSync::File::App): the app
    // hands it to the board, the board keeps it in step with GitHub.
    route("/api/cloud/file/app", HTTP_GET, [](PsychicRequest* r) {
        size_t n = 0;
        char* t = CfgSync::appText(n);
        if (!t) return r->reply(404, "text/plain", "none");
        const esp_err_t e = r->reply(200, "application/json", t);
        heap_caps_free(t);
        return e;
    });
    route("/api/cloud/file/app", HTTP_PUT, [](PsychicRequest* r) {
        const String& b = r->body();
        if (b.length() > Cloud::APP_FILE_MAX) return r->reply(400, "text/plain", Cloud::E_APP_BIG);
        if (const char* why = CfgSync::appPut(b.c_str(), b.length())) return r->reply(400, "text/plain", why);
        return r->reply(200, "application/json", "{\"ok\":true}");
    });
}
#endif
