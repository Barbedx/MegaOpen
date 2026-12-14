#include "Cloud.h"
#include "WebUi.h"
#include "CfgSync.h"
#include "LogPush.h"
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
        if (CLOUD_PAUSED) return r->reply(409, "text/plain", Cloud::E_PAUSED);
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
        if (!t) return r->reply(404, "text/plain", "not_found");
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

    // A file the app hands over for the board's folder (Cloud::UP_*, the
    // «Тест графіки» report and pictures; the car journal's entries):
    // ?path=gfx/<stamp>/<name>.json|jpg or journal/<month>/<name>.json,
    // the body the file in base64. 202 {"ok":true,"queued":N}: LogPush sends
    // it as <repo>/<device>/<path> with the next jobs. Else a code: 400
    // cl_up_path / cl_up_body, 413 cl_up_big, 409 cl_up_off («logs» off) /
    // cl_up_token (no token), 503 cl_up_full / no_memory (try later).
    route("/api/cloud/upload", HTTP_PUT, [](PsychicRequest* r) {
        if (CLOUD_PAUSED) return r->reply(409, "text/plain", Cloud::E_PAUSED);
        const String path = r->hasParam("path") ? r->getParam("path")->value() : String();
        const String& b = r->body();
        size_t raw = 0;
        if (const char* why = Cloud::upCheck(path.c_str(), b.c_str(), b.length(), raw))
            return r->reply(why == Cloud::E_UP_BIG ? 413 : 400, "text/plain", why);
        if (const char* why = LogPush::upload(path.c_str(), b.c_str(), b.length())) {
            const int st = why == Cloud::E_UP_OFF || why == Cloud::E_UP_TOKEN ? 409
                         : why == Cloud::E_UP_BODY || why == Cloud::E_UP_PATH ? 400 : 503;
            return r->reply(st, "text/plain", why);
        }
        char ok[40];
        snprintf(ok, sizeof(ok), "{\"ok\":true,\"queued\":%u}", (unsigned)LogPush::uploadsQueued());
        return r->reply(202, "application/json", ok);
    });
}
#endif
