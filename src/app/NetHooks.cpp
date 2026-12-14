#include "Rings.h"
#include "Blackbox.h"
#include "NetHooks.h"
#include <ArduinoJson.h>
#include "Housekeeping.h"
#include "CarTask.h"
#include "HuLink.h"
#include "KeyPath.h"
#include "LoopTask.h"
#include "ScreenStore.h"
#include "../Version.h"
#include "Supervisor.h"
#include "../utils/AllocWatch.h"
#include "../utils/LogQ.h"
#include "../net/WebUi.h"
#include "../sinks/UartTx.h"
#include "../utils/Log.h"
#include "../utils/PsramJson.h"
#if FEATURE_DISPLAY_CAN
#include "Media.h"
#endif
#if FEATURE_DISPLAY_CAN
#include "PanelMenu.h"
#include "UiTask.h"
#endif
#if FEATURE_CAN2
#include "../bus/Mcp2518Source.h"
#endif

namespace App
{
    namespace NetHooks
    {
        namespace
        {
            Cfg::Config* s_cfg  = nullptr;
            WebUi*       s_web  = nullptr;

            // ---------------------------------------------------------------------------
            // Web servicing, on net_svc (src/app/Housekeeping.h)
            // ---------------------------------------------------------------------------
            // The loop task owns the panel's deadlines, so the web's periodic work runs on
            // net_svc instead: priority 1, on core 0, never in front of the panel or a key.
            static void hkWeb(uint32_t now)
            {
                (void)now;
#if FEATURE_DISPLAY_CAN
                // Values chosen in the panel menu: stored here, with every other setting.
                App::PanelMenu::applyPending();
                // A profile the knob stepped to (#371): read and stored here.
                App::Screens::applyPending();
#endif
            }

            // The failed-alloc hook's line, here on a task (R1). The hook was WiFi's
            // pass until 2.0 (no WiFi in the main image).
            static void hkWifi(uint32_t now)
            {
                AllocWatch::report(now);
            }

            // httpd: the web server's own task, where every route runs; found by name
            // once it exists (the server starts after hkBeat's first pass). Never deleted.
            static TaskHandle_t s_httpdTask = nullptr;

            // [win] ctx= at each new heap minimum (App::Housekeeping::Hooks::ctx): plain
            // reads, no lock, no lookup. httpd idles in select(), blocked or suspended:
            // ready or running is a request being served (one held in a send() or a
            // Request/Reply wait reads as idle).
            static uint32_t hkCtx()
            {
                using namespace App::Housekeeping;
                uint32_t c = 0;
                const TaskHandle_t h = s_httpdTask;
                if (h) {
                    const eTaskState st = eTaskGetState(h);
                    if (st == eRunning || st == eReady) c |= CTX_HTTP;
                }
                return c;
            }

            // Every 10 s, after [win] and [task]: the lines nobody else owns.
            static void hkBeat(uint32_t now)
            {
                const uint32_t s = now / 1000;
                App::Car::setGears(s_cfg->s().gearRatio);
                App::Car::store();   // the odometer, the service edge: NVS from this task
                // Our tasks' stacks are in [task]; the guard here covers the ones we do
                // not register: httpd and the core's own (S6). It logs only when low.
                if (!s_httpdTask) s_httpdTask = xTaskGetHandle("httpd");
                if (s_httpdTask) App::Housekeeping::stackGuard("httpd", (uint32_t)uxTaskGetStackHighWaterMark(s_httpdTask));
                App::Housekeeping::guardCoreStacks();
                // [hu] and [key] are logged by the hu and keys tasks themselves, [car]
                // by the car task, and [can], [panel], [stall] and [loop] by the loop,
                // each from its own window.
#if FEATURE_CAN2
                // CAN A, from the car task's snapshot: no SPI from here. A silent car bus
                // and a deaf chip look the same without these. bps = 500k while live.
                {
                    const Mcp2518Source::Status c = Mcp2518Source::instance().status().read();
                    LOGS("can2", "live=%u bps=%lu fps=%lu frames=%lu hwOvf=%lu ringPeak=%lu/256 "
                         "fd=%lu rtr=%lu intKicks=%lu maskMaxUs=%lu rec=%lu tec=%lu flags=0x%02lX "
                         "bdiag1=0x%08lX restarts=%lu err=0x%lX",
                         (unsigned)c.live, (unsigned long)c.bps,
                         (unsigned long)c.fps, (unsigned long)c.frames, (unsigned long)c.hwOverflows,
                         (unsigned long)c.ringPeak, (unsigned long)c.fdDropped,
                         (unsigned long)c.remoteDropped, (unsigned long)c.intKicks,
                         (unsigned long)c.maskMaxUs, (unsigned long)(c.trec & 0xFF),
                         (unsigned long)((c.trec >> 8) & 0xFF), (unsigned long)((c.trec >> 16) & 0x3F),
                         (unsigned long)c.bdiag1, (unsigned long)c.restarts, (unsigned long)c.beginErr);
                }
#endif
#if FEATURE_DISPLAY_CAN
                // lockMiss = head-unit frames that found a reader holding the media
                // mutex and were applied a pass later; lost = of those, stash overflow.
                LOGS("media", "hu frames=%u text=%u lockMiss=%u lost=%u",
                     (unsigned)App::Media::hu().frames(), (unsigned)(App::HuLink::decoder() ? App::HuLink::decoder()->stats().textFrames : 0),
                     (unsigned)App::Media::hu().lockMisses(), (unsigned)App::Media::hu().stashDropped());
#endif
#if FEATURE_RINGS
                {
                    char rl[200];
                    App::Rings::statusLine(rl, sizeof(rl));
                    LOGS("rings", "%s", rl + 8);   // past "[rings] "
                }
#endif
#if FEATURE_BLACKBOX
                {
                    char bl[160];
                    App::Blackbox::statusLine(bl, sizeof(bl));
                    LOGS("bb", "%s", bl + 5);      // past "[bb] "
                }
#endif
                // logq drops = LOGQ records (foreign contexts, utils/LogQ.h) lost to a
                // full queue since boot.
                LOGS("hb", "up=%02u:%02u:%02u heap=%u min=%u big=%u canrx=%u keys=%u tx=%u/%u logq drops=%u",
                     (unsigned)(s / 3600), (unsigned)((s / 60) % 60), (unsigned)(s % 60),
                     (unsigned)ESP.getFreeHeap(), (unsigned)ESP.getMinFreeHeap(),
                     (unsigned)ESP.getMaxAllocHeap(),
#if FEATURE_DISPLAY_CAN || FEATURE_VEHICLE_CAN
                     (unsigned)*App::Loop::canRx(),
#else
                     0u,
#endif
                     (unsigned)App::KeyPath::engine().events(),
                     (unsigned)App::HuLink::tx().keyFrames(), (unsigned)App::HuLink::tx().vehicleFrames(),
                     (unsigned)LogQ::dropped());
            }

        }

        void bind(Cfg::Config& cfg, WebUi& web)
        {
            s_cfg  = &cfg;
            s_web  = &web;
        }

        void start()
        {
            // Started after every attach(): it calls into g_web immediately. The web,
            // WiFi, the heartbeat and the OTA verdict: none of them on the
            // panel's task any more (src/app/Housekeeping.h).
            {
                App::Housekeeping::Hooks h;
                h.web      = hkWeb;
                h.wifi     = hkWifi;
                h.beat     = hkBeat;
                h.ctx      = hkCtx;
                // net_svc checks every critical task's age from its first pass, and
                // this one has been in setup() for seconds without a beat.
                App::Loop::beat();
                App::Housekeeping::start(h);
                // From here a task late past its Plan::LATE_LIMITS is logged.
                App::Supervisor::begin();
            }
        }

    }
}
