#include "SafeMode.h"
#include <Arduino.h>
#include "BootGuard.h"
#include "Housekeeping.h"
#include "../net/WebUi.h"
#include "../net/WifiManager.h"
#include "../link/AppLink.h"
#include "../utils/Log.h"

// The core's lwIP start (WiFiGeneric.cpp), idempotent. Normally WiFi's first
// mode() runs it; here the web server listens before any WiFi (the USB link
// reaches it on 127.0.0.1), and maybe no WiFi ever comes.
extern bool tcpipInit();

namespace App
{
    namespace SafeMode
    {
        namespace
        {
            WebUi* s_web = nullptr;
            WifiManager* s_wifi = nullptr;
            bool s_apDone = false;

            void hkWeb(uint32_t) { s_web->loop(); }

            void hkWifi(uint32_t now)
            {
                if (s_apDone || now < AP_AFTER_MS) return;
                s_apDone = true;
                if (AppLink::via() == AppLink::Via::Usb) {
                    LOGI("boot", "safe mode: the app is on USB, no WiFi");
                    return;
                }
                s_wifi->startApOnly();
                LOGW("boot", "safe mode: no app on USB in %us, WiFi AP \"%s\" at http://192.168.4.1/ (OTA only)",
                     (unsigned)(AP_AFTER_MS / 1000), s_wifi->apSsid().c_str());
            }
        }

        void start(Cfg::Config& cfg, WebUi& web, WifiManager& wifi,
                   Keys::KeyEngine& engine, Keys::KeyMap& map, Sinks::CanboxUartSink& uart)
        {
            s_web = &web;
            s_wifi = &wifi;
            tcpipInit();
            wifi.prepare(cfg);
            WebUi::Deps d;
            d.wifi = &wifi;
            web.attach(d);
            web.begin(cfg, engine, map, uart, true);
            AppLink::begin(wifi.apSsid().c_str());
            Housekeeping::Hooks h;
            h.web = hkWeb;
            h.wifi = hkWifi;
            Housekeeping::start(h);
            LOGW("boot", "safe mode up: USB link, OTA, /api/status");
        }
    }
}
