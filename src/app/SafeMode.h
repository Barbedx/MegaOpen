#pragma once
#include "../cfg/Config.h"

#include "../keys/KeyEngine.h"
#include "../sinks/CanboxUartSink.h"

class WebUi;
class WifiManager;

// Safe mode's start (src/app/BootGuard.h says when): instead of the rest of
// setup(). The settings are read (the AP's name and password), nothing that
// touches the car, the panel, the keys, the head unit, the CAN recorder, the
// cloud or BLE starts. Up: the USB link to Companion, the web server with
// "/", /api/status and the OTA routes, net_svc for its pass (ElegantOTA's
// reboot after an upload) and the boot-loop guard's minute. The WiFi AP comes
// up only when no app has come over USB in AP_AFTER_MS.
namespace App
{
    namespace SafeMode
    {
        static constexpr uint32_t AP_AFTER_MS = 10000;

        void start(Cfg::Config& cfg, WebUi& web, WifiManager& wifi,
                   Keys::KeyEngine& engine, Keys::KeyMap& map, Sinks::CanboxUartSink& uart);
    }
}
