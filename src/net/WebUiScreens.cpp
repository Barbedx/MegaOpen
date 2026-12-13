#include "WebUi.h"
#if FEATURE_DISPLAY_CAN
#include <LittleFS.h>
#include <new>
#include <stdio.h>
#include <string.h>
#include "WebUiKit.h"
#include "../app/ScreenStore.h"
#include "../utils/PsHeap.h"
#include "../utils/PsramJson.h"

// The screen profiles (docs/screen-profile.md, schema 1 and 2), «Дисплей ›
// Екрани з редактора»:
//   GET  /api/screens          {active, ready, builtin, bytes, profiles:[{id, name, mode}]}
//   GET  /api/screens?file=1   the file itself, as the editor exported it; the
//                              built-in one (docs/screen-profiles.default.json) when none
//   POST /api/screens          body = the editor's file: checked against
//                              schema 1 (400 {error:"schema", errors:[...],
//                              count} with the editor's words), then stored
//   POST /api/screens?active=<id>   that profile on the glass; active= (empty)
//                              gives the glass back to the firmware's screens
void WebUi::routesScreens()
{
    route("/api/screens", HTTP_GET, [](PsychicRequest* r) {
        if (paramBool(r, "file")) {
            // None of the owner's: the built-in one, to start from.
            if (!LittleFS.exists(App::Screens::PATH)) return r->reply(200, "application/json", App::Screens::defaultText());
            PsychicFileResponse resp(r, LittleFS, App::Screens::PATH, "application/json", false);
            return resp.send();
        }
        JsonDocument d(&PsramJson::instance());
        char id[25];
        App::Screens::active(id, sizeof(id));
        d["active"] = id;
        d["ready"] = App::Screens::ready();
        d["builtin"] = App::Screens::builtin();
        JsonArray list = d["profiles"].to<JsonArray>();
        File f = App::Screens::ready() ? LittleFS.open(App::Screens::PATH, "r") : File();
        // Only the fields the list needs: the rest of the file stays on flash.
        JsonDocument filter(&PsramJson::instance());
        filter["profiles"][0]["id"] = true;
        filter["profiles"][0]["name"] = true;
        filter["profiles"][0]["mode"] = true;
        JsonDocument file(&PsramJson::instance());
        if (f) d["bytes"] = (uint32_t)f.size();
        else   d["bytes"] = (uint32_t)strlen(App::Screens::defaultText());
        {
            const bool bad = f ? (bool)deserializeJson(file, f, DeserializationOption::Filter(filter))
                               : (bool)deserializeJson(file, App::Screens::defaultText(), DeserializationOption::Filter(filter));
            if (!bad)
                for (JsonObjectConst p : file["profiles"].as<JsonArrayConst>()) {
                    JsonObject o = list.add<JsonObject>();
                    o["id"] = p["id"];
                    o["name"] = p["name"];
                    o["mode"] = p["mode"];
                }
            if (f) f.close();
        }
        return replyDoc(r, d);
    });

    route("/api/screens", HTTP_POST, [](PsychicRequest* r) {
        if (r->hasParam("active")) {
            const String id = r->getParam("active")->value();
            if (const char* why = App::Screens::select(id.c_str()))
                return r->reply(!strcmp(why, "no_profile") || !strcmp(why, "no_file") ? 404 : 503, "text/plain", why);
            return r->reply(200, "application/json", "{\"ok\":true}");
        }
        const String& body = r->body();
        if (!body.length()) return r->reply(400, "text/plain", "param body");
        // The editor's words for a refused file (4 kB): PSRAM, once; httpd
        // serves one request at a time.
        static MegaOpen::Screen::Errors* s_e = nullptr;
        if (!s_e) {
            void* m = PsHeap::malloc(sizeof(MegaOpen::Screen::Errors));
            if (!m) return r->reply(503, "text/plain", "no_memory");
            s_e = new (m) MegaOpen::Screen::Errors();
        }
        MegaOpen::Screen::Errors& e = *s_e;
        e.count = 0;
        uint16_t count = 0;
        const char* why = App::Screens::save(body.c_str(), body.length(), e, count);
        if (why && !strcmp(why, "schema")) {
            JsonDocument d(&PsramJson::instance());
            d["error"] = "schema";
            d["count"] = e.count;
            JsonArray a = d["errors"].to<JsonArray>();
            for (uint16_t i = 0; i < e.count && i < MegaOpen::Screen::Errors::MAX; ++i) a.add(e.text[i]);
            String out;
            serializeJson(d, out);
            return r->reply(400, "application/json", out.c_str());
        }
        if (why) {
            const int code = !strcmp(why, "bad_json") || !strcmp(why, "too_big") ? 400 : 503;
            return r->reply(code, "text/plain", why);
        }
        char b[64];
        snprintf(b, sizeof(b), "{\"ok\":true,\"count\":%u}", (unsigned)count);
        return r->reply(200, "application/json", b);
    });
}
#endif
