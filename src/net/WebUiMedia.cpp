#include "WebUi.h"
#include "../utils/HeapSentinel.h"
#include "../link/AppLink.h"
#include "../media/AppBeat.h"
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
#include "../app/KeyBus.h"
#include "../app/HuTask.h"
#include "../app/CarTask.h"
#include "../utils/Log.h"
#include "../utils/LogBus.h"
#include "../utils/LogRing.h"
#include <esp_system.h>
#include "../utils/Scratch.h"
#include "../utils/JsonEscape.h"
#include "../utils/Hex.h"

using namespace Keys;
#include "WebUiKit.h"

#if FEATURE_DISPLAY_CAN
// ---- the now-playing screen ---------------------------------------------------
// The newest settings, applied or not: what the page should show.
bool WebUi::mediaSettings(App::Ui::MediaSettings& out) const
{
    return _d.ui.settings && _d.ui.settings->peek(out);
}

void WebUi::routesMedia()
{


    // ---- now playing from the head unit's app (docs/design/companion-media.md)
    // MegaOpen Companion posts what plays on the head unit, on every change
    // and every 20 s; the same over USB, BLE and WiFi (it is plain HTTP).
    route("/api/app/media", HTTP_POST, [this](PsychicRequest* r) {
        if (!_d.appMedia) return r->reply(503, "text/plain", "not_built media");
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        const char* st = d["state"] | "";
        AppMediaSource::Update u;
        if      (!strcmp(st, "playing")) u.state = AppMediaSource::State::Playing;
        else if (!strcmp(st, "paused"))  u.state = AppMediaSource::State::Paused;
        else if (!strcmp(st, "none"))    u.state = AppMediaSource::State::None;
        else return r->reply(400, "text/plain", "param state");
        u.app    = d["app"] | "";
        u.title  = d["title"] | "";
        u.artist = d["artist"] | "";
        u.album  = d["album"] | "";
        const int64_t pos = d["pos"] | (int64_t)0, dur = d["dur"] | (int64_t)0;
        u.posMs  = pos < 0 ? 0 : pos > 0x7FFFFFFF ? 0x7FFFFFFF : (uint32_t)pos;
        u.durMs  = dur < 0 ? 0 : dur > 0x7FFFFFFF ? 0x7FFFFFFF : (uint32_t)dur;
        u.rate   = d["rate"] | 1.0f;
        const char* art = d["art"] | "";
        if (art[0]) {
            char* end = nullptr;
            const unsigned long h = strtoul(art, &end, 16);
            if (strlen(art) != 8 || !end || *end) return r->reply(400, "text/plain", "param art");
            u.artHash = (uint32_t)h;
        }
        const bool needArt = _d.appMedia->post(u, millis());
        return r->reply(200, "application/json", needArt ? "{\"ok\":true,\"needArt\":true}"
                                                         : "{\"ok\":true,\"needArt\":false}");
    });

    // The cover the last post named: 48x48, one bit (MediaPane.h format, 576
    // hex), its CRC-32 as `h`. Refused when the bits do not match `h` or the
    // track has moved on.
    route("/api/app/art", HTTP_POST, [this](PsychicRequest* r) {
        if (!_d.appMedia) return r->reply(503, "text/plain", "not_built media");
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        const char* h = d["h"] | "";
        char* end = nullptr;
        const unsigned long hash = strtoul(h, &end, 16);
        if (strlen(h) != 8 || !end || *end) return r->reply(400, "text/plain", "param h");
        uint8_t bits[AppMediaSource::ART_BYTES];
        if (!MegaOpen::MediaPane::fromHex(d["bits"] | "", bits)) return r->reply(400, "text/plain", "param bits");
        if (!_d.appMedia->putArt((uint32_t)hash, bits)) return r->reply(409, "text/plain", "art_stale");
        return r->reply(200, "application/json", "{\"ok\":true}");
    });

    // The music's level and bands over WiFi (USB and BLE carry the link's
    // BEAT frame instead): {"l":0..255,"b":[8 x 0..255]}, ~8 a second.
    route("/api/app/beat", HTTP_POST, [](PsychicRequest* r) {
        JsonDocument d(&PsramJson::instance());
        if (deserializeJson(d, r->body())) return r->reply(400, "text/plain", "bad_json");
        JsonArrayConst b = d["b"].as<JsonArrayConst>();
        if (b.size() != AppBeat::BANDS) return r->reply(400, "text/plain", "param b");
        uint8_t p[AppBeat::PAYLOAD];
        p[0] = (uint8_t)constrain(d["l"] | 0, 0, 255);
        for (uint8_t i = 0; i < AppBeat::BANDS; ++i) p[1 + i] = (uint8_t)constrain(b[i] | 0, 0, 255);
        AppBeat::feed(p, sizeof(p), millis());
        return r->reply(200, "application/json", "{\"ok\":true}");
    });


}
#endif
