#include "WebUi.h"
#include "../utils/HeapSentinel.h"
#include "../link/AppLink.h"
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

#if FEATURE_VEHICLE_CAN
// ---- CAN status + sniffer ------------------------------------------------------
void WebUi::routesCan()
{


    // Per-id table. `changed`: a bit per byte that differed since the baseline.
    route("/api/can/ids", HTTP_GET, [this](PsychicRequest* r) {
        if (!_d.sniffer) return r->reply(503, "text/plain", "not_built can");
        JsonDocument d(&PsramJson::instance());
        d["overflow"] = _d.sniffer->overflow();
        JsonArray a = d["ids"].to<JsonArray>();
        // copyAt: the panel task writes these rows while this runs on httpd.
        const uint8_t rows = _d.sniffer->count();
        for (uint8_t i = 0; i < rows; ++i) {
            Vehicle::CanSniffer::Entry e;
            if (!_d.sniffer->copyAt(i, e) || !e.used) continue;
            JsonObject o = a.add<JsonObject>();
            o["id"]      = e.id;
            o["count"]   = e.count;
            o["len"]     = e.len;
            o["changed"] = e.changed;
            char hex[24] = "";      // a DLC-0 frame writes nothing below
            int n = 0;
            for (uint8_t b = 0; b < e.len && b < 8; ++b)
                n += snprintf(hex + n, sizeof(hex) - n, "%02X", e.last[b]);
            o["data"] = hex;
        }
        return replyDoc(r, d);
    });



    // The per-id table on or off (?on=1|0). Off by default on the T-2CAN, where
    // the recorder is the tool and a busy car bus would pay a table search per
    // frame; on elsewhere. Not saved: every boot starts at the default.
    route("/api/can/sniff", HTTP_POST, [this](PsychicRequest* r) {
        if (!_d.sniffer) return r->reply(503, "text/plain", "not_built can");
        const bool on = paramStr(r, "on") == "1";
        _d.sniffer->setEnabled(on);
        LOGI("can", "sniffer %s", on ? "on" : "off");
        return r->reply(200, "application/json", on ? "{\"ok\":true,\"sniff\":true}"
                                                    : "{\"ok\":true,\"sniff\":false}");
    });
}
#endif

// ---- the head unit's Raise link --------------------------------------------
//
// Profile messages with their bytes, arbitrary frames, keys, and what the head
// unit says back.
void WebUi::routesCanbox()
{
    // The emitter is the hu task's: its settings are read from the staged copy
    // (the newest edit) and previews are built on this handler's stack.
    route("/api/messages", HTTP_GET, [this](PsychicRequest* r) {
        Scratch<Canbox::HuConfig> cfgBox;   // ~450 B: not on httpd's 4 kB stack
        if (!cfgBox) return r->reply(503, "text/plain", "no_memory");
        Canbox::HuConfig& cfg = *cfgBox;
        if (!App::Hu::emitterCfg().peek(cfg)) return r->reply(503, "text/plain", "busy");
        JsonDocument d(&PsramJson::instance());
        JsonArray a = d["messages"].to<JsonArray>();
        const Canbox::Protocol& proto = Canbox::activeProtocol();
        for (uint8_t i = 0; i < proto.messageCount(); ++i) {
            const Canbox::MessageView mv = proto.message(i);
            JsonObject o = a.add<JsonObject>();
            o["id"]       = i;
            o["name"]     = mv.name;
            o["cmd"]      = mv.cmd;
            o["interval"] = mv.intervalMs;
            o["enabled"]  = i < Canbox::HuConfig::MAX_MESSAGES && cfg.msgOn[i];
            o["conf"]     = mv.conf;
            o["note"]     = mv.note;

            // The bytes it would send now; ready=false when none of its signals
            // is known (the emitter stays silent).
            uint8_t frame[Canbox::HU_FRAME_MAX];
            uint8_t len = 0;
            if (App::Hu::preview(i, frame, len)) {
                String hex; appendHex(hex, frame, len);
                o["ready"] = true;
                o["bytes"] = hex;
            } else {
                o["ready"] = false;
            }
        }
        return replyDoc(r, d);
    });


    // Switching a message on or off: the registry's `huMessages` table
    // (RAM only), POST /api/settings.

    // The last frames on the head-unit UART, both directions, with ASCII.
    // 'J' rows are bytes outside any frame: a different dialect shows up there
    // while rxFrames stays 0.
    route("/api/canbox/last", HTTP_GET, [this](PsychicRequest* r) {
        if (!_d.huDump) return r->reply(503, "text/plain", "not_built uart_ring");
        // ?in=1: the head unit's frames alone, kept apart from ours.
        ChunkOut out(r);
        _d.huDump(paramStr(r, "in") == "1", out);
        return out.finish();
    });

    // The Raise tuning (every value the sources disagree about, persisted:
    // they are resolved in the car, where every ignition cycle is a reboot)
    // is the registry's raise.* entries: GET/POST /api/settings.


}
