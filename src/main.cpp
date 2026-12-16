// The wiring: the shared objects (the settings, the car's State, the web
// server the app's link reaches, the per-ID table), and setup() as the order things start in. Each
// module owns its objects and its task's work (docs/design/main-split.md):
//   app/LogSetup, app/BootLog   the log's sinks, the boot and crash evidence
//   app/KeyPath                 every key object; the keys and scan tasks' hooks
//   app/HuLink                  the head unit's UART, frames and ring
//   app/Media                   now-playing (head unit, phone)
//   app/LoopTask                the loop: TWAI, the panel's construction, the pass
//   app/RuleActions             what a rule does, from the car task
//   app/NetHooks                net_svc: the web server's pass, the heartbeat lines
//   ble/BleService              the phone side and ble_svc
#include <Arduino.h>
#include "Features.h"
#include "Version.h"
#include "board/BoardProfile.h"
#include "cfg/Config.h"
#include "cfg/CarDefaults.h"
#include "proto/canbox/Protocol.h"
#include "vehicle/VehicleState.h"
#include "net/WebUi.h"
#include "link/AppLink.h"
#include "link/UsbPage.h"
#include "esp_netif.h"     // lwIP without WiFi: the app's link reaches httpd on loopback
#include "utils/Log.h"
#include "utils/LogBus.h"
#include "utils/HeapSentinel.h"
#include "utils/AllocWatch.h"
#include "app/Rings.h"
#include "app/Blackbox.h"
#include "app/Supervisor.h"
#include "app/Rt.h"
#include "app/BootLog.h"
#include "app/WdtTrace.h"
#include "app/LogSetup.h"
#include "app/KeyBus.h"
#include "app/KeysTask.h"
#include "app/KeyPath.h"
#include "app/HuTask.h"
#include "app/HuLink.h"
#include "app/Media.h"
#include "app/LoopTask.h"
#include "app/RuleActions.h"
#include "app/CarTask.h"
#if MO_CANPROBE
#include <SPI.h>
#include "canprobe/CanProbe.h"
#include "board/BoardProfile.h"
#endif
#include "app/CarDiag.h"
#include "app/ObdElm.h"
#include "app/NetHooks.h"
#if FEATURE_RECOVERY
#include "boot/CrashGuard.h"
#endif
#include "app/TestCrash.h"
#include "app/HuBright.h"
#include "app/ScreenStore.h"
#if FEATURE_VEHICLE_CAN
#include "vehicle/CanSniffer.h"
#include "bus/TwaiVehicleSource.h"
#endif
#if FEATURE_KNOBS
#include "knobs/KnobService.h"
#endif
#if FEATURE_CAN2
#include "bus/Mcp2518Source.h"
#endif
#if FEATURE_DISPLAY_CAN
#include "app/PanelOwner.h"
#include "app/UiTask.h"
#include "app/PanelMenu.h"
#endif

using App::Boot::memMark;

static Cfg::Config           g_cfg;
#if FEATURE_KNOBS
// The two knobs and their LEDs. A source: its events go onto the KeyBus.
static Knobs::Service        g_knobs;
#endif
static Vehicle::State        g_state;
static WebUi                 g_web;

// Task registry ids (src/app/TaskRegistry.h): each task beats its own, and the
// [task] heartbeat line and the OTA verdict read them all. -1 = not running.
static int g_logbusTaskId = -1;

#if FEATURE_VEHICLE_CAN
static Vehicle::CanSniffer g_sniffer;
#endif

#if FEATURE_VEHICLE_CAN
// On the car task, after a set of formulas is applied: the car screen's rows,
// saved by name, find their (possibly moved) signals. Under the settings lock,
// since save() on httpd writes the same fields; never waits for it (a hot
// task): false, and the car task asks again on its next pass.
static bool onSignalsRenamed()
{
    if (!g_cfg.tryLock()) return false;
    g_cfg.resolveCarSigs();
    g_cfg.unlock();
    return true;
}
#endif

void setup()
{
#if FEATURE_RECOVERY
    // The crash guard first: a third fast crash restarts into the recovery
    // image before anything else can crash again (src/boot/CrashGuard.h).
    Boot::CrashGuard::begin();
#endif
    AllocWatch::begin();   // counts only, from the first allocation on
#if HEAP_SENTINEL
    HeapSentinel::begin();
#endif
    // The log ring into PSRAM before anything logs (LogBus::grow()).
    const bool ringGrown = LogBus::grow();
    // The PSRAM rings, fixed sizes, once; the last run's words out of RTC RAM
    // before this run logs over them (src/app/Rings.h).
    App::Rings::begin();
    Serial.begin(115200);
#if ARDUINO_USB_CDC_ON_BOOT && ARDUINO_USB_MODE
    // USB-CDC console (T-2CAN): with no host reading, a write waits out the
    // timeout. In the car nothing reads it; the LogBus task must not stall on it.
    Serial.setTxTimeoutMs(0);
#endif
    delay(200);

    // What net_svc's hooks read (the settings, the web): addresses only.
    App::NetHooks::bind(g_cfg, g_web);
    // Logging first: every line from here on goes through the LogBus.
    App::LogSetup::sinks();
    // Below the loop task (raised in setup()'s tail), on core 0.
    LogBus::startTask(App::Plan::LOGBUS_PRIO, App::core(App::Plan::LOGBUS_CORE), App::Plan::LOGBUS_STACK);
    App::Loop::registerTask();
    g_logbusTaskId = App::Tasks::add("logbus", false);
    App::Tasks::setHandle(g_logbusTaskId, LogBus::task());
    // The supervisor runs on this tick, not on net_svc, which it watches.
    LogBus::onWake([](uint32_t busyUs) {
        App::Tasks::beat(g_logbusTaskId, busyUs);
        App::Supervisor::tick(millis());
        App::WdtTrace::tick(millis());
    });
    App::Boot::logReason();
    App::Rings::bootKnown();
    // The blackbox's slot headers (one read each) and its task (src/app/Blackbox.h).
    App::Blackbox::begin();
    App::LogSetup::report(ringGrown);
#if FEATURE_RECOVERY
    Boot::CrashGuard::report();
#endif

    memMark("boot");
    // Tap the system log first, so boot output reaches the browser too.
    App::LogSetup::tapIdf();
    Log::setLevel(LogLevel::INF);

#if MO_CANPROBE
    // Bench test image only (env:t2can_canprobe, src/canprobe/CanProbe.h): ~35 s
    // on both CAN ports before the app owns them. Transmits; never in a car.
    {
        static SPIClass probeSpi(HSPI);
        probeSpi.begin(Board::PIN_CAN2_SCK, Board::PIN_CAN2_MISO, Board::PIN_CAN2_MOSI);
        CanProbe::setSay([](const char* l) { LOGW("can2", "[probe] %s", l); });
        CanProbe::dutSequence(probeSpi);
        probeSpi.end();
    }
#endif
    g_cfg.begin();
#if defined(MO_TEST_CRASH)
    App::TestCrash::arm();   // bench test image only (src/app/TestCrash.h)
#endif
    // The head-unit protocol, before anything reads Canbox::activeProtocol()
    // (the settings registry, the hu task, the web).
    {
        const int hp = Canbox::Protocols::find(g_cfg.s().huProtocol.c_str());
        Canbox::Protocols::select(hp < 0 ? 0 : (uint8_t)hp);
        if (hp < 0)
            LOGW("hu", "protocol \"%s\" is not in this image: %s", g_cfg.s().huProtocol.c_str(),
                 Canbox::activeProtocol().id());
    }
#if FEATURE_DISPLAY_CAN
    // The built-in screen profiles (app/ScreenStore.h).
    App::Screens::begin();
#endif
    // The log's own settings, saved (docs/design/logging.md).
    App::LogSetup::apply(g_cfg.s());
    App::KeyPath::loadMap(g_cfg);
#if FEATURE_DISPLAY_CAN
    // The render policy's settings from NVS, what it draws from, and its UiQ
    // (before the panel can post a verdict to it). The task starts below,
    // when there is a panel.
    {
        App::Ui::Deps d;
        d.ops    = &App::Panel::ops();
        d.router = &App::Media::router();
        d.hu     = &App::Media::hu();
        d.app    = &App::Media::app();
        d.engine = &App::KeyPath::engine();
        d.car    = &g_state;
        App::Ui::begin(g_cfg, d);
    }
    // The panel menu: reads the settings and the car, hands its changes to
    // net_svc (App::NetHooks), which stores them like any other setting.
    {
        App::PanelMenu::Deps m;
        m.ops = &App::Panel::ops();
        m.cfg = &g_cfg;
        m.car = &g_state;
#if FEATURE_KNOBS
        // Get and set together under the settings lock (applyPending holds it),
        // like every knob read-modify-write (Knobs::Service's comment).
        m.knobsGet = [](Knobs::Config& out) { out = g_knobs.config(); return true; };
        m.knobsSet = [](const Knobs::Config& c) { g_knobs.setConfig(c); g_cfg.saveKnobs(c); };
#endif
        m.stageUi = [](const Cfg::Settings& s) {
            if (!App::Ui::stageFrom(s)) LOGI("menu", "ui settings busy: shown after the next change");
        };
        m.stageMedia = [](const Cfg::Settings& s) {
            App::Media::router().setMode(MediaRouter::modeFromStr(s.mediaSource.c_str()));
        };
        m.wakeUi = App::Ui::wake;
        m.restart = [] {
            LOGI("sys", "reboot requested from the panel menu");
            delay(300);                 // the glass gets its clear, the log its line
            ESP.restart();
        };
#if FEATURE_RECOVERY
        m.recovery = [] {
            LOGI("sys", "recovery mode requested from the panel menu");
            delay(300);                 // the glass gets its clear
            Boot::CrashGuard::restartRecovery();
        };
#endif
#if FEATURE_BLACKBOX
        if (App::Blackbox::on())
            m.saveCan = [] {
                uint32_t seq = 0;
                const App::Blackbox::Save r = App::Blackbox::save(::Rings::Bb::Event::Menu, seq);
                if (r == App::Blackbox::Save::Ok) LOGI("menu", "save CAN: blackbox event seq %lu", (unsigned long)seq);
            };
#endif
        App::PanelMenu::begin(m);
    }
#endif
#if FEATURE_DISPLAY_CAN
    App::KeyPath::loadPanelMap(g_cfg);
#endif
    App::KeyPath::stage(g_cfg);

    App::HuLink::beginUart(g_cfg);

    App::KeyPath::beginSinks(g_cfg);

    App::HuLink::begin(g_cfg, g_state);

    App::KeyPath::beginEngine(g_cfg);

#if FEATURE_KNOBS
    // After the macro filter: the knob task starts sampling inside begin().
    {
        Knobs::Config kc;
        g_cfg.loadKnobs(kc);
        // The dash's dimmer for «Follow dash»: the instrument illumination off
        // the car's CAN (0x645 b1), 0xFF = the lights are off; stale after 3 s.
        g_knobs.setDashSource([]() -> int16_t {
            if (!g_state.fresh(Vehicle::SIG_BACKLIGHT, millis(), 3000)) return -1;
            const int32_t v = g_state.get(Vehicle::SIG_BACKLIGHT);
            return v < 0 || v >= 0xFF ? -1 : (int16_t)v;
        });
        // «Radio asleep»: dark at once when the head unit says it is off
        // (81 00), or once it has been silent that long. 0 = never dark.
        // A plain read of one uint16 the settings' owners write.
        g_knobs.setSleepSource([]() -> bool {
            const uint16_t s = g_cfg.s().ledHuSleepS;
            return s && (App::HuLink::saidOff() || App::HuLink::quietMs(millis()) >= (int32_t)s * 1000);
        });
        // Each event straight onto the KeyBus: a click as one Tap item, so a
        // full lane drops the press and its release together or not at all.
        g_knobs.begin(kc, [](const Keys::Event& e, bool pair, void*) {
            return pair ? App::KeyBus::postTap(e) : App::KeyBus::postEvent(e);
        }, nullptr);
        memMark("knobs");
        // Printed every boot: pins and enable state.
        LOGI("knobs", "S1=GPIO%d S2=GPIO%d KEY=GPIO%d pot=GPIO%d led=GPIO%d  enc=%s pot=%s led=%s x%u+%u feet cap=%umA",
             (int)Board::PIN_KNOB_S1, (int)Board::PIN_KNOB_S2, (int)Board::PIN_KNOB_KEY,
             (int)Board::PIN_KNOB_POT, (int)Board::PIN_KNOB_LED,
             kc.enc[Knobs::ENC_RIGHT].enabled ? "on" : "OFF", Knobs::potModeName(kc.potMode),
             kc.ledEnabled ? "on" : "OFF",
             (unsigned)(kc.zone[0].count + kc.zone[1].count),
             (unsigned)kc.feetCount, (unsigned)kc.maxMilliamps);
    }
#endif

#if FEATURE_DISPLAY_CAN
    App::Media::begin(g_cfg.s());
#endif

    App::Loop::begin(g_cfg);


    // The two core-1 tasks that write the head-unit UART. Here, with every
    // key sink registered and the parser's callbacks set: the panel cannot
    // deliver a key before loop() polls it, and the knobs' early posts wait
    // on the KeyBus for the keys task's first pass.
    App::KeyPath::start();
    App::Hu::start();
    memMark("keys+hu");
#if FEATURE_DISPLAY_CAN
    // The render policy on its own task (priority 2, core 1): the panel task
    // only pumps now.
    if (App::Panel::present()) {
        App::Ui::start();
        memMark("ui");
    }
#endif

    // lwIP and its loopback interface, with no WiFi: httpd listens there and
    // the app's link connects to it (docs/design/megaopen-2.0.md §14, F2).
    ESP_ERROR_CHECK(esp_netif_init());
    memMark("netif");
    // What the web's routes read, gathered here and handed over before begin().
    WebUi::Deps web;
    web.ghosts = App::KeyPath::ghosts();
    web.encSteps = App::KeyPath::encSteps();
    {
        // What the web edits and another task applies (Staged<T>, app/KeyPath.h).
        WebUi::Staging& st = web.st;
        st.routing = &App::KeyPath::routingCfg();
        st.keymap  = &App::KeyPath::keymapCfg();
#if FEATURE_RESISTIVE_KEYS
        st.resAllOff = []() { App::KeyPath::resAllOffReq().post(1); App::KeyBus::kick(); };
#endif
    }
#if FEATURE_RESISTIVE_KEYS
    web.res = &App::KeyPath::resSink();
#endif
#if FEATURE_KNOBS
    web.knobs = &g_knobs;
#endif
#if FEATURE_CAN2
    // CAN A: the car's bus on the board itself, 500k, listen-only in the
    // controller until a diagnostic read; started on the car task, which owns
    // the SPI from its first instruction.
    web.can2 = &Mcp2518Source::instance().status();
#endif
    // ---- the car task: its sources are chosen here, at boot -----------------
    // CAN A on the T-2CAN, the TWAI on env:direct.
    {
        App::Car::Setup cs;
#if FEATURE_CAN2
        cs.src[cs.n++] = &Mcp2518Source::instance();
#endif
#if FEATURE_VEHICLE_CAN
#if !FEATURE_DISPLAY_CAN
        cs.src[cs.n++] = &TwaiVehicleSource::instance();
#endif
        cs.sniffer = &g_sniffer;
#endif
        cs.state = &g_state;
#if FEATURE_DISPLAY_CAN || FEATURE_VEHICLE_CAN
        cs.tap = App::Loop::carTap;
#endif
        // The decode map built into the image (cfg/CarDefaults.h), for
        // begin() only: the car task copies it (its rows are in PSRAM).
        Vehicle::DecodeTable decode;
        CarDefaults::decode(decode);
        cs.decode = &decode;
        // The formulas (none in the file: the factory's, fuel_pct and range_calc).
        Vehicle::FormulaSet formulas;
        CarDefaults::formulas(formulas);
        cs.formulas = &formulas;
        // Once the user signals have their names: the car screen's rows,
        // saved by name, find them.
        cs.signalsRenamed = onSignalsRenamed;
        // The rules (none in the file: the factory's three), and the hand that
        // performs their actions (popups the car task queues itself).
        Vehicle::RuleSet rules;
        CarDefaults::rules(rules);
        cs.rules = &rules;
        cs.perform = App::RuleActions::perform;
#if FEATURE_DISPLAY_CAN
        // As a phone notification is drawn, but only while nothing holds the
        // glass: an alert never covers a menu (CarTask waits, newest wins).
        cs.alert = App::Ui::queueNotification;
        cs.glassFree = []() {
            // The ui task's own glassHeld(), which knows "held until released"
            // (glassHoldMs 0). The menu is asked live too: the published copy
            // can be one pass behind a menu that just opened.
            if (App::PanelMenu::isOpen() || App::PanelMenu::panelOff()) return false;
            return !App::Ui::status().read().glassHeld;
        };
#endif
#if FEATURE_DIAG
        App::CarDiag::begin(&g_state);   // the switches, before the car task runs
        App::ObdElm::begin();            // the ELM327 of the link's ELM channel
#endif
        App::Car::begin(cs);
        App::Car::setGears(g_cfg.s().gearRatio);
        LOGI("cfg", "NVS: %d entries of 32 B free", g_cfg.nvsFreeEntries());
        App::Car::start();
#if FEATURE_CAN2
        // INT notifies the car task from here on; until now it only set a flag,
        // which the task's first wake (20 ms at most) finds.
        Mcp2518Source::instance().setNotifyTask(App::Car::task());
#endif
        memMark("car");
    }
#if FEATURE_DISPLAY_CAN
    // The render policy's side through copies, staged settings and asks: the
    // live screen and pane are the ui task's, and httpd never touches them.
    {
        WebUi::UiView& v = web.ui;
        v.settings     = &App::Ui::settings();
        v.status       = &App::Ui::status();
        v.media        = &App::Ui::mediaMirror();
    }
    // Who else is on the bus, for health `panel` and the [panel] lines
    // (panelWatchStep). The link transmits from its first poll() in either
    // role: no listen window, no gate of ours (the library keeps its own TX
    // gate for a bus where nobody ACKs).
    web.panelWatch = &App::Loop::panelWatch();
    // The panel through its snapshot only: httpd never calls the library.
    web.panel = &App::Panel::statusSnapshot();
    web.canRx = App::Loop::canRx();
    web.router = &App::Media::router();
    web.hu = &App::Media::hu();
    web.appMedia = &App::Media::app();
#endif
#if FEATURE_VEHICLE_CAN
    web.sniffer = &g_sniffer;
#endif
    web.state = &g_state;
    web.emitter = App::HuLink::emitter();
    web.huRx = App::HuLink::decoder();
    web.huDump = App::HuLink::lastFramesJson;
    g_web.attach(web);
    g_web.begin(g_cfg, App::KeyPath::engine(), App::KeyPath::map(), App::KeyPath::keySink());
    memMark("web");
#if FEATURE_APP_LINK
    // The head unit's screen after the dash dimmer (src/app/HuBright.h):
    // the level each session sends the app. Plain reads of the settings,
    // as «Radio asleep» does; the dimmer stale after 3 s says nothing.
    Link::setBrightSource([](uint32_t now) -> int16_t {
        const Cfg::Settings& s = g_cfg.s();
        HuBright::Cfg c;
        c.on = s.huBright; c.gain = s.huBrightGain; c.min = s.huBrightMin; c.max = s.huBrightMax;
        const int16_t raw = g_state.fresh(Vehicle::SIG_BACKLIGHT, now, 3000)
                                ? (int16_t)g_state.get(Vehicle::SIG_BACKLIGHT) : -1;
        return HuBright::level(raw, c);
    });
    // The app's «Factory reset» (mo-protocol-2.0.md §4b): every stored
    // setting, then the link restarts the board.
    Link::setFactoryReset([] {
        LOGW("cfg", "FACTORY RESET from the app: the settings wiped, restarting");
        g_cfg.factoryReset();
    });
#if FEATURE_KNOBS
    // The knobs for the app (mo-protocol-2.0.md §14): their events out, the
    // rings' colours in. Before the applink task starts.
    Link::setKnobHooks([](Knobs::KnobRec* out) -> uint8_t { return g_knobs.takeEvents(out); },
                       [](const Knobs::LedCmd& c) { g_knobs.leds(c); });
#endif
#endif
    // The app's link pipes to the web server: after it listens. HELLO names
    // the board as the recovery image's AP does (apName + the MAC's tail).
    {
        char name[40];
        snprintf(name, sizeof(name), "%s-%04X", g_cfg.s().apName.c_str(), (uint16_t)(ESP.getEfuseMac() & 0xFFFF));
        // The page a PC offers (link/UsbPage.h): set before the link's start
        // detaches once, so the host reads it as it enumerates again.
        UsbPage::set(g_cfg.s().usbPage.c_str());
        AppLink::begin(name);
    }
    memMark("applink");

    LOGI("boot", "MegaOpen " MEGAOPEN_VERSION " up, no WiFi (the app over USB), uart=%u baud",
         (unsigned)g_cfg.s().uartBaud);

    App::NetHooks::start();
    memMark("setup end");

#if FEATURE_MATRIX
    App::KeyPath::startScan();
#endif

    App::Loop::start();
}

void loop()
{
    App::Loop::pass();
}
