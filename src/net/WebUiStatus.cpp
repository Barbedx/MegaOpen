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
#if FEATURE_RECOVERY
#include "../boot/CrashGuard.h"
#endif
#include "../utils/Log.h"
#include "../utils/LogBus.h"
#include "../utils/LogRing.h"
#include <esp_system.h>
#include "../utils/Scratch.h"
#include "../utils/JsonEscape.h"
#include "../utils/Hex.h"

using namespace Keys;
#include "WebUiKit.h"


namespace
{
    // The full tag this image runs as (v1.12.16-rc2; "" when unknown): an rc
    // and its final share MEGAOPEN_VERSION, so `fw` alone cannot tell them.
    void putTag(JsonObject d)
    {
        char tag[24];
        snprintf(tag, sizeof(tag), "%s", MegaOpen::releaseTag());
        d["tag"] = tag;
    }
}

// GET /api/status's object.
void WebUi::statusJson(JsonObject d)
{
        // No WiFi in the main image (2.0): the radio is the recovery image's.
        d["mode"]      = "off";
        d["uptimeMs"]  = millis();
        d["fw"]        = MEGAOPEN_VERSION;
        putTag(d);
        d["build"]     = MegaOpen::buildId();
        d["boots"]     = MegaOpen::bootNo();
#if FEATURE_RECOVERY
        // The crash guard (src/boot/CrashGuard.h): fast crashes this run started with.
        d["crashes"]   = Boot::CrashGuard::count();
#endif
        {
            // The recovery image's AP name (apName + the MAC's last two bytes,
            // src/recovery/RecoveryMain.cpp): the app finds the board there.
            char ap[40];
            snprintf(ap, sizeof(ap), "%s-%04X", _cfg->s().apName.c_str(), (uint16_t)(ESP.getEfuseMac() & 0xFFFF));
            d["apName"] = ap;
        }
        d["framesSent"]= _uart->framesSent();
        d["events"]    = _engine->events();
        d["ghosts"]    = _d.ghosts ? *_d.ghosts : 0;
        d["encSteps"]  = _d.encSteps ? *_d.encSteps : 0;
        d["heap"]      = ESP.getFreeHeap();
        {
            // Failed allocations since boot (src/utils/AllocWatch.h), the last one's detail.
            AllocWatch::Snap f;
            AllocWatch::get(f);
            JsonObject o = d["allocFail"].to<JsonObject>();
            o["n"] = f.count;
            if (f.count) {
                o["size"] = f.size;
                o["caps"] = f.caps;
                o["atMs"] = f.atMs;
                o["task"] = f.task;
            }
        }
#if FEATURE_APP_LINK
        {
            AppLink::Stats a;
            AppLink::stats(a);
            d["linkVia"] = AppLink::viaName(a.via);
            // One object per transport; the counters are the session's
            // (Link::SessionStats), then what only that transport knows.
            auto session = [&](JsonObject o, const Link::SessionStats& u) {
                o["up"]      = u.up;
                o["alive"]   = u.alive;
                o["hello"]   = u.hello;
                o["open"]    = u.open;
                o["reqs"]    = u.reqs;
                o["fails"]   = u.fails;
                o["events"]  = u.events;
                o["rx"]      = u.rxFrames;
                o["tx"]      = u.txFrames;
                o["bad"]     = u.bad;
                o["txWaitMax"]   = u.txWaitMax;
                o["connectMax"]  = u.connectMax;
                o["sockSendMax"] = u.sockSendMax;
                o["cut"]         = u.cut;
                o["dropped"]     = u.dropped;
                if (u.lastRxAgoMs == UINT32_MAX) o["lastRxAgoMs"] = nullptr;
                else                             o["lastRxAgoMs"] = u.lastRxAgoMs;
            };
#if FEATURE_USB_LINK
            {
                JsonObject o = d["usb"].to<JsonObject>();
                session(o, a.usb);
                o["mounted"]     = a.bus.mounted;
                o["mounts"]      = a.bus.mounts;
                o["unmounts"]    = a.bus.unmounts;
                o["suspends"]    = a.bus.suspends;
                o["resumes"]     = a.bus.resumes;
                // The bus itself, whatever TinyUSB reported (UsbPipe.h
                // BusStats, docs/design/usb-link.md "Diagnostics").
                o["sof"]         = a.bus.sof;
                if (a.bus.sofAgoMs == UINT32_MAX) o["sofAgoMs"] = nullptr;
                else                              o["sofAgoMs"] = a.bus.sofAgoMs;
                o["busUps"]      = a.bus.busUps;
                o["addressed"]   = a.bus.addressed;
                o["suspended"]   = a.bus.suspended;
            }
#endif
        }
#endif
}

// GET /api/health's object.
void WebUi::healthJson(JsonObject d)
{
        d["fw"] = MEGAOPEN_VERSION;
        putTag(d);
        // Which flash: the version above is the same in every image.
        d["build"] = MegaOpen::buildId();
        JsonArray chains = d["chains"].to<JsonArray>();

        // "ok" it works right now · "idle" wired up, nothing to do · "off"
        // deliberately switched off · "broken" should work and does not.
        // `code` is stable and the only explanation sent: the page has the
        // words for it in both languages (web/i18n/*.json, "w.<code>").
        auto chain = [&](const char* id, const char* state, const char* code) {
            JsonObject o = chains.add<JsonObject>();
            o["id"] = id;
            o["state"] = state;
            o["code"] = code;
            return o;
        };

        const bool phone = false;   // no Bluetooth since 2.0: no phone link
        (void)phone;

#if FEATURE_DISPLAY_CAN
        // The panel task's copy: httpd never asks the library itself. The ui
        // task's counters, settings and screen likewise: copies only.
        const MegaOpen::PanelStatus ps = _d.panel ? _d.panel->read() : MegaOpen::PanelStatus{};
        const App::Ui::UiStatus us = _d.ui.status ? _d.ui.status->read() : App::Ui::UiStatus{};
        App::Ui::MediaSettings ms;
        const bool haveMs = mediaSettings(ms);
        // ~320 bytes, not on the stack and not static: for this request only
        // (Scratch). No memory reads as no media; every use checks haveMedia.
        Scratch<MegaOpen::MediaScreen> box;
        const bool haveMedia = box && _d.ui.media && _d.ui.media->copy(*box);
        // 1. The panel. Registered is the health signal; PeerAlive is omitted
        // because it toggles every second (sync 0x0A and 0x08 are both healthy).
        {
            static constexpr const char* W[] = {
                "panel_off",
                "panel_unregistered",
                "panel_ok",
                "panel_foreign_master",
                "panel_cluster_only",
                "panel_beside_radio",
                "panel_no_radio"};
            const bool reg = ps.attached && ps.registered;
            // What the bus says against the role (display/PanelRole.h).
            // Extension: the stock radio's sync is the expected bus, and its
            // absence means nothing of ours shows. Emulator: another master's
            // sync means two radios fight over one panel; a lone cluster
            // means no AFFA panel to register with.
            const bool extension = ps.role == (uint8_t)MegaOpen::PanelRole::Extension;
            const bool foreign = _d.panelWatch && _d.panelWatch->foreignMaster(millis());
            const bool cluster = !reg && _d.panelWatch && _d.panelWatch->clusterOnly();
            const uint8_t i = !ps.attached ? 0
                            : extension    ? (foreign ? 5 : 6)
                            : foreign      ? 3 : reg ? 2 : cluster ? 4 : 1;
            JsonObject o = chain("panel", i == 0 ? "off" : (i == 2 || i == 5) ? "ok" : "broken", W[i]);
            o["role"] = MegaOpen::PanelRoles::id((MegaOpen::PanelRole)ps.role);
            if (_d.panelWatch) {
                o["foreignMasters"] = _d.panelWatch->masters();
                o["clusterPings"]   = _d.panelWatch->clusterPings();
            }
            o["rxFrames"] = _d.canRx ? *_d.canRx : 0;
            o["rxPin"]    = (int)Board::PIN_CAN_RX;
            o["txPin"]    = (int)Board::PIN_CAN_TX;
            // How often the link has dropped, and how long ago.
            if (_d.ui.status) o["resyncs"] = us.resyncs;
            if (us.lastResyncMs)
                o["sinceResyncMs"] = (uint32_t)(millis() - us.lastResyncMs);
            // Shut while nothing on the bus ACKs us (the panel task's TX gate).
            o["txGated"] = ps.txGated;
        }

        // 2. Phone metadata onto the glass; `why` names the first missing precondition.
        {
            const bool on    = haveMs && ms.mediaAuto;
            const bool reg   = ps.attached && ps.registered;
            const bool haveT = haveMedia && box->title()[0];
            // The source the router picked (the app, the head unit or the phone)
            // is heard from: not "no phone" while the app or the head unit talks.
            const bool live  = _d.router ? _d.router->active() : phone;
            static constexpr const char* W[] = {
                "media_off",
                "media_no_panel",
                "media_no_source",
                "media_no_track",
                "media_ok"};
            const uint8_t i = !on ? 0 : !reg ? 1 : !live ? 2 : !haveT ? 3 : 4;
            JsonObject o = chain("media", !on ? "off" : i < 4 ? "idle" : "ok", W[i]);
            if (haveMedia) {
                o["title"]  = box->title();
                o["artist"] = box->artist();
                o["clock"]  = box->clock();
            }
            o["delivered"]  = ps.delivered;
            o["superseded"] = ps.superseded;
            o["failed"]     = ps.failed;
        }

        // 3. The clock. Separate from media: the panel draws its clock even with
        //    the display off.
        {
            //    Sources: the phone and the head unit's 0x9D (ClockHealth.h).
            const App::Ui::ClockHealth h =
                App::Ui::clockHealth(haveMs && ms.autoTime, phone, us.clockSrc, millis() - us.clockSetMs);
            JsonObject o = chain("clock", h.state, h.code);
            o["src"] = App::Ui::clockSrcName(us.clockSrc);
            if (haveMedia) o["hhmm"] = box->clock();
        }
#endif

        // 4. Keys, one entry per destination.
        {
            const bool any = _d.keyEvents && *_d.keyEvents;
            JsonObject o = chain("keys", any ? "ok" : "idle",
                                 any ? "keys_ok" : "keys_none");
            if (_d.keyEvents) o["events"] = *_d.keyEvents;
            App::KeysTask::Routing k;
            if (_d.st.routing && _d.st.routing->peek(k)) putDests(o["dest"].to<JsonObject>(), k);
        }

        // 5. Notifications.
        {
            chain("ancs", "off", "ancs_off");
        }

        // 6. The head unit on the UART: alive while a frame came within
        //    HuMediaSource's link timeout. Builds without the panel have no
        //    HuMediaSource: hu_seen, a frame since boot, recency unknown.
        {
            static constexpr const char* W[] = {
                "hu_off",
                "hu_silent",
                "hu_quiet",
                "hu_ok",
                "hu_seen",
                "hu_dialect_vw"};
            const Canbox::DecoderStats rs = _d.huRx ? _d.huRx->stats() : Canbox::DecoderStats{};
            const uint32_t n = rs.frames;
#if FEATURE_DISPLAY_CAN
            const uint8_t live = !_d.hu ? 4 : _d.hu->heard(millis()) ? 3 : 2;
#else
            const uint8_t live = 4;
#endif
            // Wired and talking, but in a profile the protocol does not speak:
            // nothing it sends is understood and nothing we send is shown
            // (Raise: set the unit's canbox profile to Toyota RAV4).
            const bool vw = _d.huRx && _d.huRx->wrongDialect();
            const uint8_t i = !_cfg->s().uartEnabled ? 0 : !n ? 1 : vw ? 5 : live;
            JsonObject o = chain("hu", i == 0 ? "off" : i == 3 ? "ok" : i == 5 ? "broken" : "idle", W[i]);
            o["rxFrames"] = n;
            if (_d.huRx) {
                o["dialect"] = _d.huRx->dialect();
                // Frames of ours the unit says it does not support (Raise 0xF3).
                o["notSupported"] = rs.notSupported;
            }
            // The protocol's own counters (Raise: climateChanges, 0x28 frames
            // that changed, each may pop the climate overlay). Read as is.
            if (_d.emitter)
                for (uint8_t k = 0; k < _d.emitter->statCount(); ++k) {
                    const Canbox::EmitterStat st = _d.emitter->stat(k);
                    o[st.id] = st.value;
                }
            // Wiring check: nothing at all = wrong pin or no ground; junk and
            // no frames = wired, wrong speed or dialect; bad checksums = noise.
            o["junk"]   = rs.junkBytes;
            o["badCs"]  = rs.badChecksums;
        }

#if FEATURE_KNOBS
        // 6b. The knobs and their rings, for plugging them in one at a time.
        if (_d.knobs) {
            const Knobs::Service::Live v = _d.knobs->live();
            const Knobs::Config c = _d.knobs->config();
            const bool found = !Board::KNOBS_I2C || v.expAddr;
            JsonObject o = chain("knobs", found ? "ok" : "broken",
                                 found ? "knobs_ok"
                                       : "knobs_no_expander");
            o["addr"]      = v.expAddr;
            o["i2cErrors"] = v.expErrors;
            o["right"]     = v.pos[0];
            o["left"]      = v.pos[1];
            o["clicks"]    = v.clicks + v.clicks2;
            o["lineErrors"] = v.encErrors + v.enc2Errors;

            JsonObject l = chain("lights", !c.ledEnabled ? "off" : v.stripOk ? "ok" : "broken",
                                 !c.ledEnabled ? "lights_off"
                                 : v.stripOk   ? "lights_ok"
                                               : "lights_fail");
            l["leds"]   = v.leds;
            l["frames"] = v.frames;
        }
#endif

#if FEATURE_APP_LINK
        // 6c. MegaOpen Companion: on which link it is, and what it posted.
        {
            const AppLink::Via via = AppLink::via();
            JsonObject o = chain("app", via != AppLink::Via::None ? "ok" : "idle",
                                 via == AppLink::Via::Usb ? "app_usb" : "app_none");
            o["via"] = AppLink::viaName(via);
            if (_d.appMedia) {
                o["mediaPosts"] = _d.appMedia->posts();
                const uint32_t last = _d.appMedia->lastPostMs();
                if (_d.appMedia->posts()) o["mediaAgoMs"] = millis() - last;
                else                    o["mediaAgoMs"] = nullptr;
            }
        }
#endif

        // 7. The phone link: none since 2.0 (no Bluetooth in the image).
        chain("phone", "off", "phone_ble_off");
}
