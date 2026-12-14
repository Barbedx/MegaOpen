#include "UiTask.h"
#include "UiTaskOwn.h"
#if FEATURE_DISPLAY_CAN
#include "PanelOwner.h"
#include "PanelMenu.h"
#include "OtaMode.h"
#include "OneShot.h"
#include "Rt.h"
#include "../cfg/Config.h"
#include "../diag/CanBench.h"
#include "ScreenStore.h"
#include "../display/BeatPane.h"
#include "../display/CarIcon.h"
#include "../display/PanelOps.h"
#include "../display/PopupGate.h"
#include "../display/TextFold.h"
#include "../keys/KeyEngine.h"
#include "../media/MediaRouter.h"
#include "../media/HuMediaSource.h"
#include "../media/AppMediaSource.h"
#include "../media/AppBeat.h"
#include "../utils/LogBus.h"
#include "../ui/SignalText.h"
#include "../vehicle/VehicleState.h"
#include "freertos/queue.h"
#include <time.h>

// The ui's wait must outlive the library's longest legitimate ticket: a held
// job, then every ACKed attempt with its backoff and
// dirty-quiet gap. UiWaits.h cannot see AffaConfig, so it is checked here.
static_assert(UiWaits::Waits::LIB_WORST_MS >=
                  (uint32_t)AFFA_TX_HOLD_MS +
                  (uint32_t)AFFA_ACK_TIMEOUT_MS * (AFFA_TX_MAX_RETRIES + 1) +
                  (uint32_t)AFFA_TX_RETRY_MS * ((1u << AFFA_TX_MAX_RETRIES) - 1) +
                  (uint32_t)AFFA_TX_DIRTY_QUIET_MS * AFFA_TX_MAX_RETRIES,
              "Waits::TIMEOUT_MS is shorter than the library's ticket lifetime");
static_assert(UiWaits::Waits::TIMEOUT_MS > UiWaits::Waits::LIB_WORST_MS,
              "Waits::TIMEOUT_MS needs a margin over the library's worst case");

// The render policy, moved off the panel task (it was loop() until Step 3, then
// UiPolicy inline on the panel task). The rules are the same; what changed is
// that the library call now runs here and the panel task admits it, so the
// call says only whether it was taken (and its ticket), and the panel's answer
// arrives later, as a Completion or as a count in PanelStatus.
// The state keeps its old names, so the history of each rule still reads
// across the moves.
namespace App
{
    namespace Ui
    {
        namespace Own
        {
            // The state UiTaskOwn.h declares: defined here, once.
            uint8_t  g_carPreset = 0;   // Cfg::CarPreset
            uint8_t g_mediaScroll = 0x00;   // carminat::kScrollNone
            uint16_t g_splashMs      = 4000;     // 0 = off; from NVS, editable
            uint32_t g_splashDueMs   = 0;        // non-zero: owed at this time
            uint32_t g_splashUntilMs = 0;        // non-zero: on the glass until then
            bool     g_notifyPolite = false;   // the owed one waits out glassHeld()
            OneShot<uint32_t> g_armPopupReq;      // take the popup down this many ms from now
            OneShot<uint8_t>  g_releaseGlassReq;  // hand the glass back to the repaints
            OneShot<uint8_t>  g_sceneReq;         // a macro's pane scene (MediaPane::Scene)
            OneShot<uint16_t> g_clockReqSlot;     // the head unit's 0x9D: hours << 8 | minutes
            OneShot<uint16_t> g_manualClockSlot;  // /api/display/clock, already posted
            OneShot<uint8_t>  g_splashNowReq;     // the media page's "splash now"
            uint32_t g_resyncs = 0;         // times registration was lost since boot
            bool                  g_mediaAuto = false;
            bool     g_carScreen = false;
            uint8_t  g_screenMode = (uint8_t)Cfg::ScreenMode::BoxMedia;
            bool     g_carIcon = false;
            bool     g_screenAuto = false;
            bool     g_carShown = false;
            uint8_t  g_splashMode = (uint8_t)Cfg::SplashMode::Music;
            uint32_t g_trackMs = 0;
            bool g_paneResend = false;
            bool     g_paneAuto     = false;
            bool     g_notifyDue = false;
            bool g_autoTime = true;
            bool     g_clockPending = false;
            bool     g_keyPopup   = true;
            bool     g_wasRegistered = false;
            bool     s_ok = false;
            bool     s_wasListenOnly = true;
            bool     s_wasSynced = false;
            bool s_postedThisPass = false;
            Deps s_d;
            int  s_id = -1;
            StaticQueue_t          s_qBuf;
            uint8_t                s_qStore[UIQ_DEPTH * sizeof(UiWaits::Completion)];
            QueueHandle_t          s_q = nullptr;
            std::atomic<bool>      s_wakeQueued{false};
            std::atomic<uint32_t>  s_qDrops{0};
            UiWaits::Waits    s_waits;
            uint32_t          s_completions = 0, s_stray = 0;
            MegaOpen::MediaScreen g_media3;
            uint8_t  g_carSig[3] = {Vehicle::SIG_COUNT, Vehicle::SIG_COUNT, Vehicle::SIG_COUNT};
            char     s_carSent[3][MegaOpen::PanelOps::STR_MAX] = {};
            uint32_t s_carPaintMs = 0, s_carFullMs = 0;
            volatile bool g_mediaPending = false;
            uint32_t      s_mediaLockMisses = 0;
            Ticket   g_rowsReq = NO_TICKET;
            uint32_t s_lastPaintMs = 0;
            MegaOpen::MediaPane g_pane;
            uint8_t  s_paneNext[MegaOpen::MediaPane::BYTES];
            uint8_t  s_paneSent[MegaOpen::MediaPane::BYTES];
            Ticket   g_paneReq = NO_TICKET;
            uint32_t g_panesSent = 0, g_panesFailed = 0;
            uint8_t g_paneSpeed = 1;
            uint8_t  g_paneLine = (uint8_t)Cfg::PaneLine::Track, g_paneValue = (uint8_t)Cfg::PaneValue::Clock;
            bool     g_boxPicOnly = true;
            std::atomic<int8_t> s_pageSteps{0};
            std::atomic<int8_t> s_picSteps{0};
            MegaOpen::BoxPages::Page s_boxPage = MegaOpen::BoxPages::Page::Media;
            uint32_t s_boxMs = 0;
            char     s_picRows[3][MegaOpen::PanelOps::STR_MAX] = {};
            bool     s_picDirty = false;
            char     s_paneTextSent[MegaOpen::PaneText::VALUE + 1] = {0};
            bool     s_paneTextKnown = false;
            uint32_t s_paneTextMs = 0;
            char     s_streetSent[MegaOpen::PaneText::LINE_LONG + 1] = {0};
            bool     s_streetKnown = false;
            bool     s_streetIdle = false;     // the street screen shows car data: nothing plays (autoShowsCar)
            uint32_t s_streetMs = 0;
            char     s_lineSrc[MegaOpen::MediaScreen::ROW_MAX * 3] = {0};
            uint32_t s_lineSinceMs = 0;
            uint16_t g_paneCycleS   = 30;
            uint32_t g_paneCycleAtMs = 0;
            Ticket   s_splashReq     = NO_TICKET;
            portMUX_TYPE g_notifyMux = portMUX_INITIALIZER_UNLOCKED;
            uint32_t g_notifySeq = 0;
            char     g_notifyRows[3][MegaOpen::MediaScreen::ROW_MAX] = {};
            Ticket   s_notifyReq = NO_TICKET;
            uint32_t g_glassHeldUntilMs = 0;
            uint32_t g_glassHoldMs = 10000;
            uint16_t s_holdSeq = 0;
            char     g_clockHhmm[5] = {0};
            Ticket   g_clockReq     = NO_TICKET;
            ClockSrc g_clockSrc = ClockSrc::None;
            uint16_t g_clockAt  = 0;
            uint32_t g_clockSetMs = 0;
            uint32_t g_clockNextMs  = 0;
            uint32_t g_popupUntilMs = 0;
            Ticket   s_hideReq = NO_TICKET;
            uint16_t g_keyPopupMs = 2000;
            std::atomic<uint32_t> g_keyPopups{0};
            uint32_t g_lastResyncMs = 0;
            uint32_t s_lastAutoMs = 0;
            uint32_t s_ownResyncs = 0;
            uint32_t s_syncSeen = 0, s_clearsSeen = 0, s_resyncsSeen = 0;
            uint32_t s_nextTryMs = 8000;
            uint8_t  s_tries = 0;
            Ticket   s_probeReq = NO_TICKET;
            Staged<MediaSettings>          s_settings;
            Staged<PaneBits>               s_paneBits;
            uint16_t                       s_sceneSeqSeen = 0, s_pokeSeqSeen = 0;
            Snapshot<UiStatus>             s_status;
            Mirror<MegaOpen::MediaScreen>  s_mediaMirror;
            Mirror<MegaOpen::MediaPane>    s_paneMirror;
            uint32_t s_busyWinUs = 0;

            // ---- the box screens' view of the car (BoxPages::Car) ---------------------
            uint32_t s_boxNowMs = 0;
            MegaOpen::BoxPages::Car boxCar(uint32_t now)
            {
                s_boxNowMs = now;
                MegaOpen::BoxPages::Car c;
                c.ctx = const_cast<Vehicle::State*>(s_d.car);
                c.has = [](void* x, uint8_t sg) {
                    const auto* v = static_cast<const Vehicle::State*>(x);
                    return v && v->has(sg);
                };
                c.get = [](void* x, uint8_t sg) { return static_cast<const Vehicle::State*>(x)->get(sg); };
                c.fresh = [](void* x, uint8_t sg) {
                    const auto* v = static_cast<const Vehicle::State*>(x);
                    return v->has(sg) && v->ageMs(sg, s_boxNowMs) <= MenuUi::STALE_MS;
                };
                return c;
            }

            // ---- the screen (Cfg::ScreenMode, the one list) ----------------------------
            // A new screen on the glass: every layer draws again.
            bool s_hideOnChange = false;   // the old screen's full-width box still to take down
            void screenChanged()
            {
                s_hideOnChange = true;
                g_paneResend = true;
                s_picDirty = true;
                s_carSent[0][0] = 0;
                s_streetKnown = false;
                g_media3.invalidate();
            }

            // The knob's step (held and turned): the next screen of the same list
            // the page and the panel menu choose from (Cfg::nextScreen), at once on
            // the glass, and stored as the setting itself (PanelMenu::requestSet),
            // so the page and the menu show it too.
            void stepScreen(int8_t dir, uint32_t now)
            {
                struct Ctx { MegaOpen::BoxPages::Car car; } ctx{boxCar(now)};
                auto offered = [](uint8_t s, void* p) {
                    if (!Cfg::isBox(s)) return true;
                    const auto& car = static_cast<Ctx*>(p)->car;
                    return MegaOpen::BoxPages::shown((MegaOpen::BoxPages::Page)Cfg::boxPage(s), &car);
                };
                // The displays (#371): the firmware's screens, then the editor's
                // profiles (ScreenStore), round. A profile is asked for here and
                // made on net_svc; the ui task draws it once it is staged.
                static App::Screens::Id ids[App::Screens::LIST_MAX];
                App::Screens::Id wanted = "";
                uint8_t n = 0;
                if (!App::Screens::list(ids, n, wanted)) return;   // the file is being written: dropped
                // The menu's test screen is not on the list: a step leaves it.
                if (!strcmp(wanted, App::Screens::TEST_ID)) {
                    App::Screens::requestSelect("");
                    LOGI("ui", "screen: the test screen off (knob)");
                    return;
                }
                int8_t at = -1;
                for (uint8_t i = 0; i < n && wanted[0]; ++i) if (!strcmp(ids[i], wanted)) at = (int8_t)i;
                uint8_t m;
                if (at >= 0) {
                    const int8_t next = (int8_t)(at + dir);
                    if (next >= 0 && next < n) {
                        App::Screens::requestSelect(ids[next]);
                        LOGI("ui", "screen: profile %s (knob)", ids[next]);
                        return;
                    }
                    // Past the profiles: the firmware's first (or last) screen.
                    App::Screens::requestSelect("");
                    m = Cfg::nextScreen(dir > 0 ? (uint8_t)((uint8_t)Cfg::ScreenMode::_Count - 1) : 0, dir, offered, &ctx);
                    if (m == g_screenMode) { LOGI("ui", "screen: %s (knob)", Cfg::screenModeId(m)); return; }
                } else {
                    m = Cfg::nextScreen(g_screenMode, dir, offered, &ctx);
                    // Round past the end of the firmware's screens: the profiles.
                    if (n && (dir > 0 ? m <= g_screenMode : m >= g_screenMode)) {
                        App::Screens::requestSelect(ids[dir > 0 ? 0 : n - 1]);
                        LOGI("ui", "screen: profile %s (knob)", ids[dir > 0 ? 0 : n - 1]);
                        return;
                    }
                }
                if (m == g_screenMode) return;
                g_screenMode = m;
                g_mediaAuto  = Cfg::showsMedia(m);
                g_carScreen  = Cfg::showsCar(m);
                g_carIcon    = m == (uint8_t)Cfg::ScreenMode::CarIcon;
                g_screenAuto = m == (uint8_t)Cfg::ScreenMode::Auto;
                screenChanged();
                PanelMenu::requestSet("screenMode", m);
                LOGI("ui", "screen: %s (knob)", Cfg::screenModeId(m));
            }

            // The right knob held and turned (#371): the display's next picture. A
            // profile steps its set (schema 2 `pictures`); the firmware's
            // screens step the pane's scene, as the carousel does.
            void stepPicture(int8_t dir)
            {
                if (profilePicture(dir)) return;
                using MegaOpen::MediaPane;
                MediaPane::Scene s = g_pane.scene();
                if (dir > 0) s = MediaPane::carouselNext(s);
                else {
                    // the stop whose next is this one
                    MediaPane::Scene p = MediaPane::carouselNext(s);
                    for (uint8_t i = 0; i < MediaPane::SCENE_COUNT && MediaPane::carouselNext(p) != s; ++i)
                        p = MediaPane::carouselNext(p);
                    s = p;
                }
                g_pane.setScene(s);
                g_pane.ensureSeeded();
                g_paneResend = true;
                LOGI("ui", "picture: %s (knob)", MediaPane::sceneName(s));
            }

            // ---- the web's settings and pokes, applied here --------------------------
            void applySettings()
            {
                // The picture before the settings: a POST that sets both stages
                // the picture first, so the Custom scene never shows the old one
                // for longer than a pass. The pane borrows the live buffer; the
                // swap made the old one the staging buffer, so re-point it now.
                if (s_paneBits.applyIfDirty()) g_pane.setCustom(s_paneBits.live().bits);
                if (!s_settings.applyIfDirty()) return;
                const MediaSettings& m = s_settings.live();
                g_mediaAuto   = m.mediaAuto;
                g_mediaScroll = m.scroll;
                g_media3.setLayout(m.layout);
                g_media3.setStyle(m.style);
                g_media3.setCols(m.cols);
                g_media3.setBarWidth(m.bar);
                g_media3.setScrollMsTitle(m.scrollMsTitle);
                g_media3.setScrollMsArtist(m.scrollMsArtist);
                g_paneAuto   = m.paneAuto;
                g_paneCycleS = m.paneCycleS ? m.paneCycleS : 30;
                g_paneSpeed  = m.paneSpeed ? m.paneSpeed : 1;
                // Another choice of text: sent again (the picture's with the next check).
                if (m.paneLine != g_paneLine) s_streetKnown = false;
                // On or off changes the picture's layout byte: the picture again.
                if ((m.paneLine != (uint8_t)Cfg::PaneLine::Off) != (g_paneLine != (uint8_t)Cfg::PaneLine::Off))
                    g_paneResend = true;
                if (m.paneValue != g_paneValue) s_paneTextKnown = false;
                // Another screen (Cfg::ScreenMode): everything draws again.
                if (m.screenMode != g_screenMode) screenChanged();
                g_screenMode = m.screenMode;
                if (m.boxPicOnly != g_boxPicOnly) s_picDirty = true;   // the box at once, the new way
                g_boxPicOnly = m.boxPicOnly;
                g_paneLine   = m.paneLine;
                g_paneValue  = m.paneValue;
                g_splashMs   = m.splashMs;
                g_splashMode = m.splashMode;
                g_autoTime   = m.autoTime;
                // Another primitive for the rows, another picture in the pane.
                if (m.carIcon != g_carIcon) { s_carSent[0][0] = 0; g_paneResend = true; }
                // Whether a car screen is shown follows in the pass («which screen»).
                g_carScreen  = m.carScreen;
                g_carIcon    = m.carIcon;
                g_screenAuto = m.screenAuto;
                memcpy(g_carSig, m.carSig, sizeof(g_carSig));
                g_carPreset  = m.carPreset;

                // A pane choice, once: "auto" starts the carousel without moving
                // the live scene (from Media if the pane was off); a scene stops it.
                if (m.sceneSeq != s_sceneSeqSeen) {
                    s_sceneSeqSeen = m.sceneSeq;
                    if (m.paneAuto) {
                        if (!g_pane.on()) g_pane.setScene(MegaOpen::MediaPane::Scene::Media);
                    } else {
                        g_pane.setScene(m.paneScene);
                    }
                    g_pane.ensureSeeded();
                }

                // The media page's test fields: they hold until the source's next update.
                if (m.pokeSeq != s_pokeSeqSeen) {
                    s_pokeSeqSeen = m.pokeSeq;
                    const MediaPoke& p = m.poke;
                    if (p.has & MediaPoke::TITLE)  g_media3.setTitle(p.title);
                    if (p.has & MediaPoke::ARTIST) g_media3.setArtist(p.artist);
                    // The phone overwrites it on the next minute.
                    if (p.has & MediaPoke::CLOCK)  g_media3.setClock(p.clock);
                    if (p.has & MediaPoke::STATE)
                        g_media3.setState((MegaOpen::MediaScreen::State)p.state);
                    if (p.has & (MediaPoke::ELAPSED | MediaPoke::DURATION))
                        g_media3.setProgress((p.has & MediaPoke::ELAPSED) ? p.elapsed : g_media3.elapsed(),
                                             (p.has & MediaPoke::DURATION) ? p.duration : g_media3.duration());
                }
            }

            // ---- requests from other tasks for the render state this task owns ------
            void takeRequests(uint32_t now)
            {
                uint32_t popupMs;
                if (g_armPopupReq.take(popupMs)) {
                    g_popupUntilMs = now + popupMs;
                    if (!g_popupUntilMs) g_popupUntilMs = 1;            // 0 means "none"
                }
                uint8_t one;
                if (g_releaseGlassReq.take(one)) g_glassHeldUntilMs = 0;
                uint8_t scene;
                if (g_sceneReq.take(scene)) {
                    g_pane.setScene((MegaOpen::MediaPane::Scene)scene);
                    g_pane.ensureSeeded();
                }
                if (g_splashNowReq.take(one)) g_splashDueMs = now | 1;
                uint16_t hm;
                if (g_clockReqSlot.take(hm)) {
                    char hhmm[5];
                    snprintf(hhmm, sizeof(hhmm), "%02u%02u", (unsigned)(hm >> 8), (unsigned)(hm & 0xFF));
                    if (strcmp(hhmm, g_clockHhmm) != 0) {           // a new minute
                        memcpy(g_clockHhmm, hhmm, sizeof(hhmm));
                        // The policy draws it and retries until delivered.
                        if (g_autoTime) g_clockPending = true;
                        g_media3.setClock(g_clockHhmm);
                    }
                    if (g_autoTime) clockFrom(ClockSrc::Hu, hm);
                }
                // Drawn by the web already: only the record and the header.
                if (g_manualClockSlot.take(hm)) {
                    snprintf(g_clockHhmm, sizeof(g_clockHhmm), "%02u%02u",
                             (unsigned)(hm >> 8), (unsigned)(hm & 0xFF));
                    g_media3.setClock(g_clockHhmm);
                    clockFrom(ClockSrc::Manual, hm);
                }
            }

            // ---- a verdict: what each kind of render does with its answer ----------
            // `synth` = it never reached the wire (refused at the call, or for a
            // deliberate screen); otherwise the panel's own answer, under ticket
            // `id`. A timeout arrives here as Result::Timeout, not synthesised.
            void answer(Tag tag, Ticket id, affa::Result res, bool synth, uint32_t now)
            {
                const bool ok = res == affa::Result::Ok;
                switch (tag) {
                    case T_CLOCK:
                        // The clock retries on the verdict, not on the post.
                        if (id == g_clockReq) g_clockReq = NO_TICKET;
                        if (!ok) g_clockPending = true;
                        break;

                    case T_PANE:
                        // Cleared on every verdict, or the pane wedges.
                        if (id == g_paneReq) g_paneReq = NO_TICKET;
                        if (ok) ++g_panesSent;
                        else {
                            // Resend: the undelivered image is still the sameness
                            // reference. A refusal was never a failed delivery.
                            if (!synth) ++g_panesFailed;
                            g_paneResend = true;
                        }
                        break;

                    case T_ROWS: {
                        const bool current = synth || id == g_rowsReq;
                        if (id == g_rowsReq) g_rowsReq = NO_TICKET;
                        // The rows were credited when taken; any repaint that did
                        // not land (refused, wire Timeout/SendFailed/LinkDown,
                        // Cancelled by a resync, Aborted, or our own Waits expiry)
                        // makes the screen dirty again so it repaints. Only the
                        // current render: a superseded one (its wait is forgotten
                        // when the next is made, and the library completes it
                        // Aborted) never gets here, and must not re-dirty over
                        // the newer rows.
                        if (current && !ok) {
                            g_media3.invalidate();
                            static uint32_t s_lastComplaintMs = 0;
                            if (res != affa::Result::Aborted &&
                                (uint32_t)(now - s_lastComplaintMs) >= 5000) {
                                s_lastComplaintMs = now;
                                LOGI("media", "repaint %s: %s",
                                               synth ? "refused" : "failed",
                                               affa::resultName(res));
                            }
                        }
                        break;
                    }

                    case T_SPLASH:
                        if (id == s_splashReq) s_splashReq = NO_TICKET;
                        // Owed until accepted: a refused splash is owed again.
                        if (synth && !ok) {
                            g_splashUntilMs = 0;
                            if (!g_splashDueMs) g_splashDueMs = now | 1;
                        }
                        break;

                    case T_NOTIFY:
                        if (id == s_notifyReq) s_notifyReq = NO_TICKET;
                        // Owed until accepted; the rows are still there (or newer ones).
                        if (synth && !ok) {
                            g_splashUntilMs = 0;
                            portENTER_CRITICAL(&g_notifyMux);
                            g_notifyDue = true;
                            portEXIT_CRITICAL(&g_notifyMux);
                        }
                        break;

                    case T_PROBE: {
                        if (id == s_probeReq) s_probeReq = NO_TICKET;
                        // Acceptance is what the probe asks about.
                        const bool accepted = !synth || ok;
                        LOGI("disp", "try %u setText(\"SUCCESS\") -> %s%s", s_tries,
                                       affa::resultName(res), synth ? " (refused)" : "");
                        if (accepted && res != affa::Result::Timeout && !s_ok) {
                            s_ok = true;
                            LOGI("disp", "REGISTERED AND TEXT ACCEPTED");
                        }
                        break;
                    }

                    case T_HIDE:
                        if (id == s_hideReq) s_hideReq = NO_TICKET;
                        // A refusal retries in 500 ms, unless a newer popup has
                        // armed its own take-down meanwhile.
                        if ((synth && !ok) || res == affa::Result::Timeout) {
                            if (!g_popupUntilMs) g_popupUntilMs = now + 500;
                            if (!g_popupUntilMs) g_popupUntilMs = 1;
                        }
                        break;
                }
            }

            void onCompletion(const UiWaits::Completion& c, uint32_t now)
            {
                // wake()'s: no answer, only a pass now.
                if (c.ticket == UiWaits::NO_TICKET) { s_wakeQueued.store(false, std::memory_order_release); return; }
                ++s_completions;
                // The panel menu's own op (one in flight, MenuSender.h).
                if (PanelMenu::onCompletion(c.ticket, c.result == 0)) return;
                uint8_t tag;
                // Given up, replaced, or not this task's (the web, a key popup).
                if (!s_waits.take(c.ticket, tag)) { ++s_stray; return; }
                answer((Tag)tag, c.ticket, (affa::Result)c.result, false, now);
            }

            // ---- take the popup back down ---------------------------------------
            // The panel never removes a popup itself. Not gated on busy(): hidePopup
            // is one frame on its own RenderSlot.
            void takeDownPopup(const MegaOpen::PanelStatus& ps, uint32_t now, bool listenOnly)
            {
                if (g_popupUntilMs && (int32_t)(now - g_popupUntilMs) >= 0 &&
                    !s_hideReq && ps.registered && !listenOnly) {
                    // Off the deadline first; a refusal re-arms it 500 ms out (answer()).
                    g_popupUntilMs = 0;
                    PanelOps::Req r;
                    r.op = PanelOps::Op::HidePopup;
                    r.deliberate = false;
                    // A refusal re-arms the take-down (answer()).
                    s_hideReq = submitTracked(r, T_HIDE, now);
                }
            }

            // ---- the policy: what to say, and when ---------------------------------
            void policy(const MegaOpen::PanelStatus& ps, uint32_t now)
            {
                const bool listenOnly = Diag::CanBench::listenOnly();
                // The published busy() is up to a pass old, and cannot see what
                // this pass rendered.
                auto busy = [&]() {
                    return ps.busy || s_postedThisPass;
                };

                // ---- an image coming in (App::OtaMode) ------------------------------
                // Nothing else on the glass: no screens, no pane, no media, no
                // popups. One full-width box with the progress, at most every
                // 700 ms (a state change at once): "Updating 37%", then "Update
                // OK / Rebooting" or "Update FAILED / <why>". The panel's own
                // `21 05` box (known bytes, showFullscreenText).
                App::OtaMode::tick(now);
                static bool s_otaWas = false;
                if (App::OtaMode::active()) {
                    s_otaWas = true;
                    static uint32_t s_otaSeq = 0, s_otaMs = 0;
                    static App::OtaMode::State s_otaState = App::OtaMode::State::Idle;
                    const App::OtaMode::State st = App::OtaMode::state();
                    const uint32_t seq = App::OtaMode::seq();
                    if (ps.synced && !listenOnly && !busy() && seq != s_otaSeq &&
                        (st != s_otaState || (uint32_t)(now - s_otaMs) >= 700)) {
                        char l2[MegaOpen::MediaScreen::ROW_MAX], l3[MegaOpen::MediaScreen::ROW_MAX];
                        switch (st) {
                            case App::OtaMode::State::Ok:
                                snprintf(l2, sizeof(l2), "Update OK");
                                snprintf(l3, sizeof(l3), "Rebooting...");
                                break;
                            case App::OtaMode::State::Failed:
                                snprintf(l2, sizeof(l2), "Update FAILED");
                                snprintf(l3, sizeof(l3), "%s", App::OtaMode::why());
                                break;
                            default:
                                snprintf(l2, sizeof(l2), "Updating %u%%", (unsigned)App::OtaMode::percent());
                                snprintf(l3, sizeof(l3), "do not switch off");
                                break;
                        }
                        PanelOps::Req r;
                        fullscreenReq(r, "MegaOpen", l2, l3);
                        r.deliberate = false;
                        r.quiet = true;
                        if (s_d.ops->submit(r)) {
                            s_otaSeq = seq;
                            s_otaMs = now;
                            s_otaState = st;
                            s_postedThisPass = true;
                        }
                    }
                    return;
                }
                // Another screen: the old one's full-width box (the `21 05` box of a
                // box screen, a fullscreen) comes down first, or it swallows the new
                // screen's text (WIRE-SPEC 8.6): hidePopup() is the same three bytes
                // as hideFullscreenText(). Then the new screen draws (screenChanged).
                if (s_hideOnChange && ps.registered && !listenOnly) {
                    if (s_d.ops->postHidePopup()) s_hideOnChange = false;
                }
                // Back from a failed update: everything draws again.
                if (s_otaWas) {
                    s_otaWas = false;
                    g_media3.invalidate();
                    g_paneResend = true;
                    s_carSent[0][0] = 0;
                    s_picDirty = true;
                }

                // ---- the clock ------------------------------------------------------
                // As the first render after a resync it carries the lazy 0x70 probes,
                // so FUNCSREG latches on a 4-byte payload. One in flight, at most one
                // try a second: retrying at loop rate starved every other render.
                if (g_clockPending && !g_clockReq && g_autoTime && g_clockHhmm[0] &&
                    ps.synced && !listenOnly &&
                    (int32_t)(now - g_clockNextMs) >= 0) {
                    // Advanced unconditionally, so a refused post also backs off.
                    g_clockNextMs = now + 1000;
                    PanelOps::Req r;
                    r.op = PanelOps::Op::Time;
                    snprintf(r.a, sizeof(r.a), "%s", g_clockHhmm);
                    r.deliberate = false;
                    const Ticket id = submitTracked(r, T_CLOCK, now);
                    if (id) { g_clockReq = id; g_clockPending = false; }
                    // Refused: answer() left the flag set; try again after the backoff.
                }

                // What to say; the blocks below decide when.
                serviceMediaScreen(now);

                // ---- a notification, ahead of everything automatic --------------------
                // Not gated on glassHeld(), except by the panel menu and a panel
                // switched off: owed until accepted, so it shows after them. A
                // polite one (the board's address) waits out the hold as well.
                bool polite;
                portENTER_CRITICAL(&g_notifyMux);
                polite = g_notifyPolite;
                portEXIT_CRITICAL(&g_notifyMux);
                if (g_notifyDue && !s_notifyReq && ps.synced && !listenOnly && !busy() &&
                    !PanelMenu::isOpen() && !PanelMenu::panelOff() && !(polite && glassHeld(now))) {
                    char rows[3][MegaOpen::MediaScreen::ROW_MAX];
                    portENTER_CRITICAL(&g_notifyMux);
                    memcpy(rows, g_notifyRows, sizeof(rows));
                    const uint32_t seq = g_notifySeq;
                    portEXIT_CRITICAL(&g_notifyMux);
                    PanelOps::Req r;
                    fullscreenReq(r, rows[0], rows[1], rows[2]);
                    const Ticket id = submitTracked(r, T_NOTIFY, now);
                    if (id) {
                        s_notifyReq = id;
                        portENTER_CRITICAL(&g_notifyMux);
                        if (g_notifySeq == seq) g_notifyDue = false;   // a newer one stays owed
                        portEXIT_CRITICAL(&g_notifyMux);
                        g_splashUntilMs = now + NOTIFY_MS;
                        if (!g_splashUntilMs) g_splashUntilMs = 1;
                    }
                }

                // ---- the knobs held and turned (#371) --------------------------------
                // The left one: the display (the firmware's screens, then the
                // editor's profiles: stepScreen); the right one: the display's
                // picture (stepPicture). Before the profile, which ends the pass.
                {
                    const int8_t steps = s_pageSteps.exchange(0, std::memory_order_relaxed);
                    for (int8_t i = 0; i != steps; i += steps > 0 ? 1 : -1) stepScreen(steps > 0 ? 1 : -1, now);
                    const int8_t pics = s_picSteps.exchange(0, std::memory_order_relaxed);
                    for (int8_t i = 0; i != pics; i += pics > 0 ? 1 : -1) stepPicture(pics > 0 ? 1 : -1);
                }

                // ---- a screen profile (docs/screen-profile.md, UiProfile.cpp) -------
                // The screen editor's screen, chosen on the page, in place of the
                // firmware's own: nothing below draws while one is on (the splash,
                // now-playing, the car screen, the pane), only the popup comes down.
                if (profileScreen(ps, now, listenOnly, busy())) {
                    takeDownPopup(ps, now, listenOnly);
                    return;
                }

                // ---- which screen: the car's or now-playing -------------------------
                // Car and Car+icon always; Auto (#330) while nothing plays (a title
                // with no transport, the head unit's, counts as playing), never
                // within AUTO_TRACK_MS of a new track. A change repaints both.
                {
                    static uint32_t s_playingMs = 0;
                    const char* t = g_media3.title();
                    const bool playing = g_media3.hasTransport()
                                             ? g_media3.state() == MegaOpen::MediaScreen::State::Playing
                                             : (t[0] && strcmp(t, "---") != 0);
                    if (playing) s_playingMs = now;
                    // The street screen's car data (rows and picture) by the same rule.
                    const bool idle = Cfg::autoShowsCar(now - s_playingMs, now - g_trackMs);
                    if (idle != s_streetIdle) {
                        s_streetIdle = idle;
                        if (g_screenMode == (uint8_t)Cfg::ScreenMode::Street) {
                            g_paneResend = true;
                            LOGI("ui", "street: %s", idle ? "car data" : "music");
                        }
                    }
                    const bool car = g_carScreen ||
                                     (g_screenAuto && Cfg::autoShowsCar(now - s_playingMs, now - g_trackMs));
                    if (car != g_carShown) {
                        g_carShown = car;
                        s_carSent[0][0] = 0;
                        g_media3.invalidate();
                        g_paneResend = true;
                        LOGI("ui", "screen: %s%s", car ? "car" : "music", g_screenAuto ? " (auto)" : "");
                    }
                }

                // ---- the picture's own text (Cfg::PaneValue) ------------------------
                // Where a picture is on the glass: Car+icon's, or a scene in the
                // pane beside now-playing's narrow rows. The 5-character field on
                // it: the time, unless a clock is drawn already (a clock face, the
                // panel's own beside the Text layout), or the track's position.
                using MegaOpen::MediaPane;
                const MediaPane::Scene paneScene = g_pane.scene();
                const MegaOpen::CarIcon::Icon carIcon = MegaOpen::CarIcon::forUnit(
                    g_carPreset != (uint8_t)Cfg::CarPreset::Trip && g_carSig[0] < Vehicle::SIG_COUNT
                        ? Vehicle::meta(g_carSig[0]).unit : nullptr);
                // A box screen (Box*): the OEM's `21 05` box with the picture (rc2
                // P1/P2), now-playing or a car page (display/BoxPages.h). The picture
                // block sends it; the rows, the car screen, the street line and the
                // text on the picture stay off.
                const bool picMode = Cfg::isBox(g_screenMode) && ps.carminat && g_mediaAuto;
                s_boxPage = (MegaOpen::BoxPages::Page)Cfg::boxPage(g_screenMode);
                // The street screen (Street): two rows of now-playing beside the
                // picture in the OEM's guidance street line, which the panel wraps 15
                // a row, its clock and temperature cells under them (rc2 S6/S7); our
                // text in the right cell (Cfg::PaneValue). The info rows are not sent.
                const bool streetMode = g_screenMode == (uint8_t)Cfg::ScreenMode::Street && ps.carminat;
                static bool s_streetModeWas = false;
                if (streetMode != s_streetModeWas) { g_paneResend = true; s_streetKnown = false; }
                s_streetModeWas = streetMode;
                const bool paneShown =
                    streetMode ||
                    (ps.carminat && (g_carShown ? g_carIcon
                                                : g_mediaAuto && g_pane.on() &&
                                                      MegaOpen::MediaScreen::sharesWithPane(g_media3.layout())));
                // TryzubClock draws the track's position while there is one, the clock otherwise.
                const bool trackTime = g_media3.hasTransport() && g_media3.duration();
                const bool faceClock = g_carShown ? carIcon == MegaOpen::CarIcon::Icon::Clock
                                                  : (paneScene == MediaPane::Scene::Clock ||
                                                     (paneScene == MediaPane::Scene::TryzubClock && !trackTime));
                // Shown again (a layout beside it, a car screen with it): the
                // picture once more, which carries its text; the line follows it.
                static bool s_paneShownWas = false;
                if (paneShown && !s_paneShownWas) g_paneResend = true;
                s_paneShownWas = paneShown;
                // The header's layout byte: the OEM's guidance (0x12) when a line
                // goes beside the picture, as on its route screen; plain (0x10, the
                // OEM's picture beside a list) otherwise.
                const uint8_t navLayout = streetMode || g_paneLine != (uint8_t)Cfg::PaneLine::Off
                                              ? affa::carminat::kNavLayoutGuidance
                                              : affa::carminat::kNavLayoutPlain;
                static bool s_picModeWas = false;
                if (picMode != s_picModeWas) { g_paneResend = true; s_picDirty = true; }
                s_picModeWas = picMode;
                // The street screen's car rows: the outside temperature left out, the
                // panel shows it in its own cell under them (MenuUi::withoutPanelCells).
                uint8_t streetSig[3];
                MenuUi::withoutPanelCells(g_carSig, 3, streetSig);
                char paneValue[MegaOpen::PaneText::VALUE + 1] = {0};
                if (picMode) {
                    // no text on the picture
                } else if (streetMode && s_streetIdle) {
                    // The street screen's car data: the third row's value (the
                    // rows hold the first two).
                    const uint8_t sg = streetSig[2];
                    if (s_d.car && g_carPreset != (uint8_t)Cfg::CarPreset::Trip && sg < Vehicle::SIG_COUNT &&
                        s_d.car->has(sg))
                        MenuUi::signalValue(paneValue, sizeof(paneValue), Vehicle::meta(sg), s_d.car->get(sg),
                                            s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS, true);
                } else if (paneShown && g_paneValue == (uint8_t)Cfg::PaneValue::Clock && !faceClock &&
                    !streetMode && !(!g_carShown && MegaOpen::MediaScreen::panelClock(g_media3.layout())))
                    snprintf(paneValue, sizeof(paneValue), "%s", g_media3.clock());
                // A car value (the car screen's first row), five cells: "92C", "12.43".
                else if (paneShown && g_paneValue == (uint8_t)Cfg::PaneValue::Car && s_d.car &&
                         g_carSig[0] < Vehicle::SIG_COUNT && s_d.car->has(g_carSig[0])) {
                    const uint8_t sg = g_carSig[0];
                    MenuUi::signalValue(paneValue, sizeof(paneValue), Vehicle::meta(sg), s_d.car->get(sg),
                                        s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS, true);
                }
                // The position: asked for, or the clock asked for where the panel
                // draws its own (Text) or a face shows it: then the track's time.
                else if (paneShown && g_paneValue != (uint8_t)Cfg::PaneValue::Off && !g_carShown &&
                         g_media3.hasTransport() && g_media3.title()[0])
                    MegaOpen::PaneText::position(g_media3.elapsed(), paneValue);

                // One clock per view (#330): while the pane beside now-playing's
                // rows shows a clock face, or the time on the picture, the rows
                // drop theirs.
                {
                    const bool paneClock =
                        !g_carShown && ps.carminat &&
                        MegaOpen::MediaScreen::sharesWithPane(g_media3.layout()) &&
                        (paneScene == MediaPane::Scene::Clock ||
                         (paneScene == MediaPane::Scene::TryzubClock && !trackTime) ||
                         (paneValue[0] && !strcmp(paneValue, g_media3.clock())));
                    if (paneClock != g_media3.clockHidden()) {
                        g_media3.setClockHidden(paneClock);
                        g_media3.invalidate();
                    }
                }

                // ---- the track splash: same gates as the screen; owed until accepted --
                // Where it shows is Display › Popups › Track splash (Cfg::splashShows).
                if (g_splashDueMs && (int32_t)(now - g_splashDueMs) >= 0) {
                    if (!g_splashMs ||
                        // Not over the box screens: their rows hold the whole title already.
                        !Cfg::splashShows(g_splashMode, g_mediaAuto, g_carShown && !picMode,
                                          MegaOpen::MediaScreen::sharesWithPane(g_media3.layout()) && !picMode)) {
                        g_splashDueMs = 0;                      // nothing to interrupt
                    } else if (!s_splashReq && ps.synced && !listenOnly && !busy() &&
                               !glassHeld(now) && !splashUp(now) &&   // not over a notification
                               !MegaOpen::popupHolds(g_popupUntilMs, now)) {
                        char s1[MegaOpen::MediaScreen::ROW_MAX];
                        char s2[MegaOpen::MediaScreen::ROW_MAX];
                        char s3[MegaOpen::MediaScreen::ROW_MAX];
                        g_media3.composeSplash(s1, s2, s3, MegaOpen::FS_COLS);
                        PanelOps::Req r;
                        fullscreenReq(r, s1, s2, s3);
                        r.yields = true;
                        r.epoch  = s_holdSeq;
                        const Ticket id = submitTracked(r, T_SPLASH, now);
                        if (id) {
                            s_splashReq     = id;
                            LOGI("ui", "splash: %s", g_media3.title());
                            g_splashDueMs   = 0;
                            g_splashUntilMs = now + g_splashMs;
                            if (!g_splashUntilMs) g_splashUntilMs = 1;      // 0 means "none"
                        }
                    }
                }
                // Splash over: force a repaint of the rows and the pane.
                if (g_splashUntilMs && !splashUp(now)) {
                    g_splashUntilMs = 0;
                    g_media3.invalidate();
                    g_paneResend = true;
                    s_carSent[0][0] = 0;        // the car screen too: it repaints only on a change
                    // Media screen off: nothing repaints over the fullscreen, so hide it.
                    if (!g_mediaAuto) g_popupUntilMs = now ? now : 1;
                }

                const uint16_t failStreak = ps.failStreak;

                // ---- the now-playing screen ------------------------------------------
                // Gates: busy() (a menu is 13 ACKed frames; enqueueing over it only gets
                // Aborted), dirty(), a paint floor (wider when the breaker has tripped),
                // glassHeld(), and a live popup (PopupGate.h: every layout covers it,
                // so the rows wait and go at its deadline). synced(), not registered():
                // registration is lazy and rides on a render, so gating on it deadlocks.
                // The marquee position derives from the clock, so skipped ticks cost nothing.
                // The car screen, when on, takes its place (below).
                if (g_mediaAuto && !g_carShown && ps.synced && !listenOnly && !busy() &&
                    !glassHeld(now) && !splashUp(now) && !MegaOpen::popupHolds(g_popupUntilMs, now)) {
                    static constexpr uint32_t MIN_PAINT_MS = 200;
                    static constexpr uint32_t TRIPPED_PAINT_MS = 4000;
                    const uint32_t minPaint = (failStreak >= kFailStreakTrip) ? TRIPPED_PAINT_MS
                                                                              : MIN_PAINT_MS;
                    if ((uint32_t)(now - s_lastPaintMs) >= minPaint && g_media3.dirty(now)) {
                        // No hide between frames: each screen replaces the last (~190 ms,
                        // 14 frames). Info and Text leave room for the pane; Info is three
                        // messages, one per row. Text is one 8-char row (compose() did that).
                        PanelOps::Req r;
                        g_media3.compose(now, r.a, r.b, r.c);
                        if (picMode || streetMode) {
                            // The box screens and the street mode draw now-playing
                            // themselves (below): nothing from here.
                            s_lastPaintMs = now;
                            g_media3.markRendered(now);
                        } else {
                        switch (g_media3.layout()) {
                            case MegaOpen::MediaScreen::Layout::Fullscreen:
                                r.op = PanelOps::Op::Fullscreen; break;
                            case MegaOpen::MediaScreen::Layout::Info:
                                r.op = PanelOps::Op::InfoPopup; break;
                            case MegaOpen::MediaScreen::Layout::Text:
                                r.op = PanelOps::Op::Text; break;
                            default:
                                r.op = PanelOps::Op::Menu;
                                r.u16 = g_mediaScroll;
                                break;
                        }
                        r.deliberate = false;
                        r.yields = true;
                        r.epoch  = s_holdSeq;
                        // The library coalesces per RenderSlot: a newer repaint
                        // replaces one not yet started, which completes Aborted.
                        // Its wait is dropped here, so that verdict is a stray.
                        if (g_rowsReq) { s_waits.forget(g_rowsReq); g_rowsReq = NO_TICKET; }
                        s_lastPaintMs = now;
                        bool taken = false;
                        g_rowsReq = submitTracked(r, T_ROWS, now, &taken);
                        // Credited when taken; a refusal (answered at the call)
                        // left it dirty, a failed delivery makes it dirty again.
                        if (taken) g_media3.markRendered(now);
                        }
                    }
                }

                // ---- the car screen -------------------------------------------------
                // Three signals as a fullscreen (src/ui/SignalText.h), or beside the
                // pane's picture (Car+icon: the info screen, 8 columns), in place of
                // now-playing. Same gates; a 1 s floor (the values do not move faster
                // on this glass), sent when a row changed, and every 10 s regardless,
                // which also covers a session the panel lost. Not over a live popup
                // (a volume key's): its fullscreen would cover it.
                if (g_carShown && !picMode && s_d.car && ps.synced && !listenOnly && !busy() &&
                    !glassHeld(now) && !splashUp(now) && failStreak < kFailStreakTrip &&
                    !MegaOpen::popupHolds(g_popupUntilMs, now) &&
                    (uint32_t)(now - s_carPaintMs) >= 1000) {
                    s_carPaintMs = now;
                    PanelOps::Req r;
                    // Car+icon: the three rows beside the pane (the info screen,
                    // 8 columns), the pane a picture (below). Else a fullscreen.
                    r.op = g_carIcon ? PanelOps::Op::InfoPopup : PanelOps::Op::Fullscreen;
                    const uint8_t cols = g_carIcon ? MegaOpen::MediaScreen::COLS_INFO : MegaOpen::FS_COLS;
                    char* rows[3] = {r.a, r.b, r.c};
                    // No "?" for an unverified decode on this screen (#330: the driver
                    // cannot act on it; Live data and the page keep it).
                    auto val = [&](uint8_t sg) {
                        return MenuUi::TripVal{s_d.car->get(sg),
                                               s_d.car->has(sg) && s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS,
                                               true, s_d.car->has(sg)};
                    };
                    if (g_carPreset == (uint8_t)Cfg::CarPreset::Trip)
                        MenuUi::tripRows(rows, PanelOps::STR_MAX, cols,
                                         val(Vehicle::SIG_CONS_INST), val(Vehicle::SIG_CONS_AVG),
                                         val(Vehicle::SIG_RANGE_CALC), val(Vehicle::SIG_TRIP_KM));
                    else for (uint8_t i = 0; i < 3; ++i) {
                        const uint8_t sg = g_carSig[i];
                        // An empty row is one space: the library skips an empty
                        // string, which would move the rows below it up.
                        if (sg >= Vehicle::SIG_COUNT) { rows[i][0] = ' '; rows[i][1] = 0; continue; }
                        const bool fresh = s_d.car->has(sg) &&
                                           s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS;
                        const Vehicle::Meta& mt = Vehicle::meta(sg);
                        // Car+icon: the row beside a battery or a thermometer is the value
                        // alone, the picture says what it is (not beside the clock). In 8
                        // columns only: 17 hold the name too.
                        if (g_carIcon && i == 0 &&
                            MegaOpen::CarIcon::forUnit(mt.unit) != MegaOpen::CarIcon::Icon::Clock)
                            MenuUi::signalValue(rows[i], PanelOps::STR_MAX, mt, s_d.car->get(sg), fresh, true);
                        else
                            MenuUi::signalRow(rows[i], PanelOps::STR_MAX, cols, mt, s_d.car->get(sg), fresh, true);
                    }
                    const bool changed = strcmp(r.a, s_carSent[0]) || strcmp(r.b, s_carSent[1]) ||
                                         strcmp(r.c, s_carSent[2]);
                    if (changed || (uint32_t)(now - s_carFullMs) >= 10000) {
                        r.deliberate = false;
                        r.yields = true;
                        r.epoch  = s_holdSeq;
                        r.quiet  = true;
                        // A refusal leaves s_carSent as it was: the next pass tries again.
                        if (s_d.ops->submit(r)) {
                            for (uint8_t i = 0; i < 3; ++i)
                                snprintf(s_carSent[i], sizeof(s_carSent[i]), "%s", rows[i]);
                            s_carFullMs = now;
                        }
                    }
                }

                // ---- the line beside the picture (Cfg::PaneLine) --------------------
                // The track in pages, or the car screen's first row; long street:
                // the whole line in one frame (the panel wraps it), else the Becker
                // cut, 15 a page. Worked out here: a picture takes it ahead of itself.
                // The street mode: two rows (the title and the artist; two car values),
                // each in pages of 15 at words, row 1 padded to 15 so the panel's own
                // wrap (by characters, 15 a row: rc2 S6/S7) starts row 2.
                const bool lineOn = !picMode && (streetMode ||
                                                 (paneShown && g_paneLine != (uint8_t)Cfg::PaneLine::Off));
                const uint8_t lineW = streetMode ? MegaOpen::PaneText::LINE_LONG : MegaOpen::PaneText::LINE;
                char line[MegaOpen::PaneText::LINE_LONG + 1] = {0};
                if (lineOn && streetMode && s_streetIdle) {
                    // Nothing plays: the car screen's first two rows (Display › Car), 15 each.
                    constexpr uint8_t R = MegaOpen::PaneText::ROW;
                    char r1[R + 1] = "", r2[R + 1] = "";
                    if (s_d.car) {
                        auto val = [&](uint8_t sg) {
                            return MenuUi::TripVal{s_d.car->get(sg),
                                                   s_d.car->has(sg) && s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS,
                                                   true, s_d.car->has(sg)};
                        };
                        if (g_carPreset == (uint8_t)Cfg::CarPreset::Trip) {
                            char r3[R + 1];
                            char* rows[3] = {r1, r2, r3};
                            MenuUi::tripRows(rows, R + 1, R, val(Vehicle::SIG_CONS_INST), val(Vehicle::SIG_CONS_AVG),
                                             val(Vehicle::SIG_RANGE_CALC), val(Vehicle::SIG_TRIP_KM));
                        } else {
                            char* rows[2] = {r1, r2};
                            for (uint8_t i = 0; i < 2; ++i) {
                                const uint8_t sg = streetSig[i];
                                if (sg < Vehicle::SIG_COUNT)
                                    MenuUi::signalRow(rows[i], R + 1, R, Vehicle::meta(sg), s_d.car->get(sg),
                                                      val(sg).fresh, true);
                            }
                        }
                    }
                    MegaOpen::PaneText::twoRows(r1, r2, line);
                } else if (lineOn && streetMode) {
                    const char* t = g_media3.title();
                    const char* a = g_media3.artist();
                    // Row 2 takes turns: the artist, then the album (when there is one).
                    if (g_media3.album()[0] &&
                        ((now - s_lineSinceMs) / (2 * MegaOpen::PaneText::PAGE_MS)) % 2)
                        a = g_media3.album();
                    if (!strcmp(t, "---")) t = "";     // the head unit's placeholder
                    char src[sizeof(s_lineSrc)];
                    snprintf(src, sizeof(src), "%s\n%s", t, a);
                    if (strcmp(src, s_lineSrc) != 0) {
                        memcpy(s_lineSrc, src, sizeof(s_lineSrc));
                        s_lineSinceMs = now;
                    }
                    constexpr uint8_t R = MegaOpen::PaneText::ROW;
                    char r1[R + 1], r2[R + 1];
                    MegaOpen::PaneText::pageAt(t, now - s_lineSinceMs, r1, R);
                    MegaOpen::PaneText::pageAt(a, now - s_lineSinceMs, r2, R);
                    MegaOpen::PaneText::twoRows(r1, r2, line);
                } else if (lineOn) {
                    char src[sizeof(s_lineSrc)] = {0};
                    if (g_paneLine == (uint8_t)Cfg::PaneLine::Track) {
                        MegaOpen::PaneText::track(g_media3.artist(), g_media3.title(), src, sizeof(src));
                    } else if (g_paneLine == (uint8_t)Cfg::PaneLine::Car && s_d.car) {
                        constexpr uint8_t W = MegaOpen::PaneText::LINE;
                        auto val = [&](uint8_t sg) {
                            return MenuUi::TripVal{s_d.car->get(sg),
                                                   s_d.car->has(sg) && s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS,
                                                   true, s_d.car->has(sg)};
                        };
                        if (g_carPreset == (uint8_t)Cfg::CarPreset::Trip) {
                            char t1[W + 1], t2[W + 1];
                            char* rows[3] = {src, t1, t2};
                            MenuUi::tripRows(rows, W + 1, W, val(Vehicle::SIG_CONS_INST), val(Vehicle::SIG_CONS_AVG),
                                             val(Vehicle::SIG_RANGE_CALC), val(Vehicle::SIG_TRIP_KM));
                        } else if (g_carSig[0] < Vehicle::SIG_COUNT) {
                            const uint8_t sg = g_carSig[0];
                            MenuUi::signalRow(src, W + 1, W, Vehicle::meta(sg), s_d.car->get(sg),
                                              val(sg).fresh, true);
                        }
                    }
                    if (strcmp(src, s_lineSrc) != 0) {
                        memcpy(s_lineSrc, src, sizeof(s_lineSrc));
                        s_lineSinceMs = now;
                    }
                    MegaOpen::PaneText::pageAt(s_lineSrc, now - s_lineSinceMs, line, lineW);
                }
                // `B3 52` with the line; the panel's answer is not watched.
                auto sendStreet = [&]() {
                    PanelOps::Req r;
                    r.op = PanelOps::Op::NavStreet;
                    r.p[0] = navLayout;
                    // Longer than r.a: the text by pointer (copied at the call).
                    r.img = reinterpret_cast<const uint8_t*>(line);
                    r.u16 = lineW;
                    r.deliberate = false;
                    r.yields = true;
                    r.epoch  = s_holdSeq;
                    r.quiet  = true;
                    s_streetMs = now;
                    s_streetKnown = false;
                    if (s_d.ops->submit(r)) {
                        memcpy(s_streetSent, line, sizeof(s_streetSent));
                        s_streetKnown = true;
                    }
                };

                // ---- the graphic layer ----------------------------------------------
                // After the text block, so text wins ties for the idle wire (a pane is 44
                // frames). One image in flight at a time is the rate limit. The breaker
                // suspends the pane outright. Not under a held glass or a splash.
                // Not gated on g_pane.on(): Off composes an all-zero image, which is the
                // only way to clear the layer; the sameness check sends it once.
                // Keys first: no new image while a key is fresh. An image is 44 ACKed
                // frames and holds the wire and the panel for a few hundred ms; a skipped
                // animation step costs nothing, a key behind it is felt. Every source
                // (panel, knobs, web) counts: they all pass through the key engine.
                static uint32_t s_keyEvents = 0, s_lastKeyMs = 0;
                static constexpr uint32_t KEY_QUIET_MS = 400;
                const uint32_t keyEvents = s_d.engine ? s_d.engine->events() : 0;
                if (keyEvents != s_keyEvents) {
                    s_keyEvents = keyEvents;
                    s_lastKeyMs = now;
                }
                const bool keyQuiet = !s_lastKeyMs || (uint32_t)(now - s_lastKeyMs) >= KEY_QUIET_MS;
                // Not under the car screen: its fullscreen covers the layer. Car+icon
                // is the exception: its rows sit beside the pane, which shows CarIcon.
                if (ps.carminat && ps.synced && !listenOnly && keyQuiet && (!g_carShown || g_carIcon || picMode) &&
                    failStreak < kFailStreakTrip && !glassHeld(now) && !splashUp(now) &&
                    g_paneReq == NO_TICKET && !busy() &&
                    // The box with the rows would cover a live popup, as the rows do.
                    !(picMode && MegaOpen::popupHolds(g_popupUntilMs, now))) {

                    // Fed from the text screen, not the router, so the layers agree.
                    g_pane.setHasTransport(g_media3.hasTransport());
                    g_pane.setPlaying(g_media3.state() == MegaOpen::MediaScreen::State::Playing);
                    g_pane.setProgress(g_media3.elapsed(), g_media3.duration());

                    // Carousel, advanced inside the gate so a scene is not skipped unseen.
                    if (g_paneAuto) {
                        const uint32_t cycleMs = (uint32_t)(g_paneCycleS ? g_paneCycleS : 30) * 1000u;
                        if (!g_paneCycleAtMs) g_paneCycleAtMs = now + cycleMs;
                        else if ((int32_t)(now - g_paneCycleAtMs) >= 0) {
                            g_pane.setScene(MegaOpen::MediaPane::carouselNext(g_pane.scene()));
                            g_paneCycleAtMs = now + cycleMs;
                        }
                        if (!g_paneCycleAtMs) g_paneCycleAtMs = 1;          // 0 means "unarmed"
                    } else {
                        g_paneCycleAtMs = 0;
                    }

                    // The clock face needs seconds. Timeout 0: the default getLocalTime()
                    // blocks up to 5 s. With no phone time, the head unit's minute
                    // plus the time since it came (the face counts from :00).
                    // False: no time known (the face keeps the last one it was given).
                    auto daySecs = [&](uint32_t& secs) {
                        struct tm tmNow;
                        const uint32_t sinceSet = now - g_clockSetMs;
                        if (getLocalTime(&tmNow, 0)) {
                            secs = (uint32_t)tmNow.tm_hour * 3600u + (uint32_t)tmNow.tm_min * 60u +
                                   (uint32_t)tmNow.tm_sec;
                            return true;
                        }
                        if (g_clockSrc == ClockSrc::Hu && sinceSet <= HU_CLOCK_FRESH_MS) {
                            secs = (uint32_t)(g_clockAt >> 8) * 3600u + (uint32_t)(g_clockAt & 0xFF) * 60u +
                                   sinceSet / 1000u;
                            return true;
                        }
                        return false;
                    };
                    if (g_pane.scene() == MegaOpen::MediaPane::Scene::Clock) {
                        uint32_t secs;
                        if (daySecs(secs)) g_pane.setClockSecs(secs);
                    }

                    // The G-meter: 0x2A0's two accelerations. Moving while both are
                    // fresh; the ring dotted until both decodes are verified (the
                    // "?" of the text rows), a still dotted ring when stale.
                    if (g_pane.scene() == MegaOpen::MediaPane::Scene::GMeter) {
                        bool fresh = false, ver = false;
                        int32_t lat = 0, lon = 0;
                        if (s_d.car) {
                            auto ok = [&](uint8_t sg) {
                                return s_d.car->has(sg) && s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS;
                            };
                            fresh = ok(Vehicle::SIG_ACCEL_LAT) && ok(Vehicle::SIG_ACCEL_LONG);
                            ver   = Vehicle::verified(Vehicle::SIG_ACCEL_LAT) &&
                                    Vehicle::verified(Vehicle::SIG_ACCEL_LONG);
                            lat  = s_d.car->get(Vehicle::SIG_ACCEL_LAT);
                            lon  = MegaOpen::MediaPane::mgFromMs2x100(s_d.car->get(Vehicle::SIG_ACCEL_LONG));
                        }
                        auto mg = [](int32_t v) { return (int16_t)(v > 30000 ? 30000 : v < -30000 ? -30000 : v); };
                        g_pane.setAccel(mg(lat), mg(lon), fresh, ver, now);
                    }

                    // Several steps per image: the wire delivers ~2 images/s.
                    for (uint8_t i = 0; i < (g_paneSpeed ? g_paneSpeed : 1); ++i) g_pane.step();
                    g_pane.compose(s_paneNext);
                    // The street screen: nothing plays, the first car row's picture;
                    // music Companion hears (AppBeat), the bars in time with it;
                    // else the scene chosen when it moves and writes no text, or the VU.
                    if (streetMode) {
                        uint8_t bands[AppBeat::BANDS], level = 0;
                        const bool beat = !s_streetIdle && AppBeat::take(bands, level, now);
                        static bool s_beatWas = false;
                        if (beat != s_beatWas) {
                            s_beatWas = beat;
                            LOGI("ui", "street: beat %s (%lu frames)", beat ? "on" : "off",
                                 (unsigned long)AppBeat::count());
                        }
                        if (s_streetIdle) {
                            const uint8_t sg = streetSig[0];
                            const bool one = g_carPreset != (uint8_t)Cfg::CarPreset::Trip && sg < Vehicle::SIG_COUNT;
                            static uint32_t s_idleSecs = 0;
                            daySecs(s_idleSecs);
                            MegaOpen::CarIcon::draw(MegaOpen::CarIcon::forUnit(one ? Vehicle::meta(sg).unit : nullptr),
                                                    s_idleSecs, s_paneNext);
                        } else if (beat) {
                            static MegaOpen::BeatPane s_beat;
                            s_beat.feed(bands, level);
                            s_beat.compose(s_paneNext);
                        } else if (!MediaPane::movesWithoutText(g_pane.scene())) {
                            // No beat, and the scene chosen is still or writes times
                            // (the car, 1.20.4: a still tryzub, "0:59" twice with
                            // TryzubClock): the VU while playing, so the screen
                            // still looks like music; the pause sign when paused.
                            if (g_media3.state() == MegaOpen::MediaScreen::State::Playing) {
                                static MediaPane s_vu;
                                s_vu.setScene(MediaPane::Scene::Vu);
                                for (uint8_t i = 0; i < (g_paneSpeed ? g_paneSpeed : 1); ++i) s_vu.step();
                                s_vu.compose(s_paneNext);
                            } else {
                                MegaOpen::CarIcon::draw(MegaOpen::CarIcon::Icon::Pause, 0, s_paneNext);
                            }
                        }
                    }

                    // Car+icon: the first row's picture instead of the music's scene
                    // (which keeps running unseen, so it goes on where it was). The
                    // trip preset and a row with no unit have the clock.
                    if (g_carIcon && !picMode) {
                        using MegaOpen::CarIcon::forUnit;
                        const uint8_t sg = g_carSig[0];
                        const bool one = g_carPreset != (uint8_t)Cfg::CarPreset::Trip && sg < Vehicle::SIG_COUNT;
                        static uint32_t s_iconSecs = 0;
                        daySecs(s_iconSecs);
                        MegaOpen::CarIcon::draw(forUnit(one ? Vehicle::meta(sg).unit : nullptr), s_iconSecs,
                                                s_paneNext);
                    }

                    // The box screens: the page's picture and rows. A new page (or a
                    // resend) at once. Then, by Cfg::Settings::boxPicOnly:
                    //   B (on): the box again only when its text changed, a value at
                    //     most every BOX_TEXT_MS (the box is a whole new screen, no
                    //     partial update in `21 05`); the moving picture alone as
                    //     `21 0B` (type 10), as fast as the wire takes it (~8/s on
                    //     the car, 1.12.9's logs). Whether the panel keeps the box
                    //     under a picture alone: probe P3.
                    //   A (off): box and picture together on any change, at most
                    //     every BOX_A_MS.
                    static constexpr uint32_t BOX_TEXT_MS = 500, BOX_A_MS = 150;
                    char boxRows[3][MegaOpen::BoxPages::COLS + 1] = {};
                    bool boxDue = false, picDue = false;
                    if (picMode) {
                        using namespace MegaOpen::BoxPages;
                        using MegaOpen::CarIcon::Icon;
                        if (s_boxPage == Page::Media) {
                            // The scene the owner chose, or what the player does.
                            if (!g_pane.on())
                                MegaOpen::CarIcon::draw(g_media3.state() == MegaOpen::MediaScreen::State::Playing
                                                            ? Icon::Play : Icon::Pause, 0, s_paneNext);
                            char pos[16] = "";
                            if (g_media3.hasTransport() && g_media3.duration()) {
                                char e[MegaOpen::PaneText::VALUE + 1], d[MegaOpen::PaneText::VALUE + 1];
                                MegaOpen::PaneText::position(g_media3.elapsed(), e);
                                MegaOpen::PaneText::position(g_media3.duration(), d);
                                snprintf(pos, sizeof(pos), "%s / %s", e, d);
                            }
                            mediaRows(g_media3.title(), g_media3.artist(), g_media3.album(), pos,
                                      now - g_trackMs, boxRows);
                        } else {
                            MegaOpen::CarIcon::draw(icon(s_boxPage), 0, s_paneNext);
                            carRows(s_boxPage, boxCar(now), boxRows);
                        }
                        const bool picChanged = memcmp(s_paneNext, s_paneSent, sizeof(s_paneSent)) != 0;
                        bool textChanged = false;
                        for (uint8_t i = 0; i < 3; ++i) textChanged = textChanged || strcmp(boxRows[i], s_picRows[i]) != 0;
                        const uint32_t since = now - s_boxMs;
                        if (g_boxPicOnly) {
                            boxDue = g_paneResend || s_picDirty || (textChanged && since >= BOX_TEXT_MS);
                            picDue = !boxDue && picChanged;
                        } else {
                            boxDue = g_paneResend || s_picDirty || ((textChanged || picChanged) && since >= BOX_A_MS);
                        }
                    }

                    // The pane's dirty(): compare with the last image taken. The
                    // reference is last taken, not last delivered, so g_paneResend
                    // (non-Ok verdict, lost session) forces a send.
                    if (picMode ? boxDue || picDue
                                : g_paneResend || memcmp(s_paneNext, s_paneSent, sizeof(s_paneSent)) != 0) {
                        // The OEM's order: the street, then the picture (PaneText::pictureOrder).
                        MegaOpen::PaneText::Frame order[2];
                        const uint8_t nOrder = MegaOpen::PaneText::pictureOrder(lineOn, order);
                        if (nOrder == 2 && order[0] == MegaOpen::PaneText::Frame::Street) sendStreet();
                        PanelOps::Req r;
                        r.op = boxDue ? PanelOps::Op::PictureText : PanelOps::Op::NavPicture;
                        r.img = s_paneNext;       // copied by the library at the call
                        if (picDue) {
                            // B: the picture alone under the box, as the box sends it (type 10, no text).
                        } else if (picMode) {
                            // Centred, as the OEM firmware centres them (FUN_090f764c).
                            snprintf(r.a, sizeof(r.a), "%s", boxRows[0]);
                            snprintf(r.b, sizeof(r.b), "%s", boxRows[1]);
                            snprintf(r.c, sizeof(r.c), "%s", boxRows[2]);
                            r.flag = true;
                        } else {
                            // The picture's own text rides in its header.
                            snprintf(r.a, sizeof(r.a), "%s", paneValue);
                        }
                        r.p[0] = picDue ? affa::carminat::kNavLayoutPlain : navLayout;
                        r.deliberate = false;
                        r.yields = true;
                        r.epoch  = s_holdSeq;
                        bool taken = false;
                        g_paneReq = submitTracked(r, T_PANE, now, &taken);
                        if (taken) {
                            g_paneResend = false;
                            if (boxDue) {
                                s_picDirty = false;
                                s_boxMs = now;
                                for (uint8_t i = 0; i < 3; ++i) snprintf(s_picRows[i], sizeof(s_picRows[i]), "%s", boxRows[i]);
                            }
                            memcpy(s_paneSent, s_paneNext, sizeof(s_paneSent));
                            memcpy(s_paneTextSent, paneValue, sizeof(s_paneTextSent));
                            s_paneTextKnown = true;
                            s_paneTextMs = now;
                            // The street went just ahead of it (or there is none).
                        }
                    }
                }

                // ---- the picture's text alone, and the line beside it ---------------
                // AffaDisplay 2.0 (the OEM nav screen, not yet seen on glass):
                // `29 0B` changes the field on the picture without its 44 frames,
                // `B3 52` puts up to 15 characters beside it (Cfg::PaneLine). Same
                // gates as the picture, after its verdict, never under a popup (what
                // they do to one is not known). One a pass; each when it changed,
                // at most every 500 ms, and every 10 s regardless (the panel's
                // answer is not watched: a lost one is mended by then).
                if (paneShown && !picMode && ps.synced && !listenOnly && keyQuiet && failStreak < kFailStreakTrip &&
                    !glassHeld(now) && !splashUp(now) && !MegaOpen::popupHolds(g_popupUntilMs, now) &&
                    !g_paneResend && s_paneTextKnown && g_paneReq == NO_TICKET && !busy()) {
                    static constexpr uint32_t TEXT_FLOOR_MS = 500, TEXT_REFRESH_MS = 10000;
                    auto owed = [&](bool known, bool same, uint32_t lastMs) {
                        const uint32_t since = now - lastMs;
                        return since >= TEXT_FLOOR_MS && (!known || !same || since >= TEXT_REFRESH_MS);
                    };
                    PanelOps::Req r;
                    r.deliberate = false;
                    r.yields = true;
                    r.epoch  = s_holdSeq;
                    r.quiet  = true;

                    if (owed(s_paneTextKnown, !strcmp(paneValue, s_paneTextSent), s_paneTextMs)) {
                        r.op = PanelOps::Op::NavText;
                        snprintf(r.a, sizeof(r.a), "%s", paneValue);
                        s_paneTextMs = now;
                        if (s_d.ops->submit(r)) memcpy(s_paneTextSent, paneValue, sizeof(s_paneTextSent));
                        s_postedThisPass = true;
                    } else if (owed(s_streetKnown, !strcmp(line, s_streetSent), s_streetMs)) {
                        sendStreet();
                        s_postedThisPass = true;
                    }
                }

                takeDownPopup(ps, now, listenOnly);

                // The bring-up probe runs only with the media screen off, and
                // never over the panel menu.
                if (!s_ok && !s_probeReq && !g_mediaAuto && !listenOnly && ps.synced &&
                    !PanelMenu::isOpen() && !PanelMenu::panelOff() &&
                    now >= s_nextTryMs && s_tries < 12) {
                    s_nextTryMs = now + 5000;
                    ++s_tries;
                    // Acceptance only; the verdict says whether it was taken.
                    PanelOps::Req r;
                    r.op = PanelOps::Op::Text;
                    snprintf(r.a, sizeof(r.a), "SUCCESS");
                    r.deliberate = false;
                    s_probeReq = submitTracked(r, T_PROBE, now);
                }
            }

            void servicePhoneClock(uint32_t now)
            {
                // Only reads BLE state: BleHub::Service() runs on ble_svc.
                if (!s_d.amsActive || !s_d.amsActive()) return;
                const bool connected = s_d.phoneConnected && s_d.phoneConnected();

                // ---- the clock from the phone (BLE Current Time Service) ------------
                // Re-sent every minute: the panel's own clock drifts (~17 min/hour on
                // the bench). setTime coalesces on its own RenderSlot.
                static uint32_t s_clockMs = 0;
                static int      s_lastMin = -1;
                if (!connected) { s_lastMin = -1; }
                if (g_autoTime && connected && s_d.phoneTimeSet && s_d.phoneTimeSet() &&
                    (s_clockMs == 0 || (uint32_t)(now - s_clockMs) >= 5000)) {
                    s_clockMs = now;
                    struct tm t;
                    // Timeout 0, as for the pane's clock: the default waits up to 5 s.
                    if (getLocalTime(&t, 0) && t.tm_min != s_lastMin) {
                        s_lastMin = t.tm_min;
                        // The policy draws it and retries until delivered.
                        snprintf(g_clockHhmm, sizeof(g_clockHhmm), "%02d%02d",
                                 t.tm_hour, t.tm_min);
                        g_clockPending = true;

                        // Also into the now-playing header (the panel's own clock box
                        // is not drawn inside the media screen). Same string, so they agree.
                        g_media3.setClock(g_clockHhmm);
                        clockFrom(ClockSrc::Cts, (uint16_t)(t.tm_hour << 8 | t.tm_min));
                        LOGI("clock", "from phone %02d:%02d", t.tm_hour, t.tm_min);
                    }
                }
            }

            void publish()
            {
                UiStatus u;
                u.panesSent        = g_panesSent;
                u.panesFailed      = g_panesFailed;
                u.glassHeldUntilMs = g_glassHeldUntilMs;
                u.glassHeld        = glassHeld(millis());
                u.resyncs          = g_resyncs;
                u.lastResyncMs     = g_lastResyncMs;
                u.keyPopups        = g_keyPopups.load(std::memory_order_relaxed);
                u.paneScene        = (uint8_t)g_pane.scene();
                u.clockSrc         = g_clockSrc;
                u.clockAt          = g_clockAt;
                u.clockSetMs       = g_clockSetMs;
                s_status.publish(u);
                // The web composes its previews from these copies. A reader
                // holding one only delays its refresh to the next pass.
                s_mediaMirror.publish(g_media3);
                s_paneMirror.publish(g_pane);
            }

            // The [ui] line: this task's own window. mediaBusy = passes that found
            // the media source's mutex held for 5 ms (this is the only task that
            // waits for it now); waits = requests still owed a verdict.
            void logWindow()
            {
                LOGS("ui", "busyMax=%uus mediaBusy=%u completions=%u stray=%u timeouts=%u "
                               "uiqDrops=%u waits=%u panes=%u/%u",
                               (unsigned)s_busyWinUs, (unsigned)s_mediaLockMisses,
                               (unsigned)s_completions, (unsigned)s_stray,
                               (unsigned)s_waits.timeouts(),
                               (unsigned)s_qDrops.load(std::memory_order_relaxed),
                               (unsigned)s_waits.used(),
                               (unsigned)g_panesSent, (unsigned)g_panesFailed);
                s_busyWinUs = 0;
                s_mediaLockMisses = 0;
            }

            void run(void*)
            {
                uint32_t logAt = millis();
                for (;;) {
                    // A verdict wakes it at once (the pane's next image is due);
                    // otherwise a pass every 50 ms is plenty for 200 ms repaint
                    // floors, a 1 s clock retry and a popup's take-down.
                    UiWaits::Completion c;
                    const bool got = xQueueReceive(s_q, &c, pdMS_TO_TICKS(WAIT_MS)) == pdTRUE;
                    const uint32_t t0 = micros();
                    uint32_t now = millis();
                    if (got) {
                        onCompletion(c, now);
                        uint8_t n = 0;
                        while (n++ < UIQ_DEPTH && xQueueReceive(s_q, &c, 0) == pdTRUE)
                            onCompletion(c, now);
                    }
                    // Nothing waits for ever: an answer the UiQ lost, or one the
                    // panel never got, is given up after Waits::TIMEOUT_MS (21 s).
                    Ticket id;
                    uint8_t tag;
                    while (s_waits.expire(now, id, tag))
                        answer((Tag)tag, id, affa::Result::Timeout, false, now);

                    s_postedThisPass = false;
                    applySettings();
                    takeRequests(now);
                    const MegaOpen::PanelStatus ps = Panel::status();
                    watchPanel(ps, now);
                    policy(ps, now);
                    // After the policy, which stood down for it (glassHeld).
                    PanelMenu::service(now, ps.synced && !Diag::CanBench::listenOnly(),
                                       g_popupUntilMs != 0);
                    servicePhoneClock(now);
                    publish();

                    now = millis();
                    if ((uint32_t)(now - logAt) >= LOG_MS) {
                        logAt = now;
                        logWindow();
                    }
                    const uint32_t busyUs = micros() - t0;
                    if (busyUs > s_busyWinUs) s_busyWinUs = busyUs;
                    Tasks::beat(s_id, busyUs);
                }
            }
        }

        using namespace Own;

        void begin(Cfg::Config& cfg, const Deps& d)
        {
            s_d = d;
            if (!s_q) s_q = xQueueCreateStatic(UIQ_DEPTH, sizeof(UiWaits::Completion), s_qStore, &s_qBuf);

            const Cfg::Settings& s = cfg.s();
            g_autoTime  = s.autoTime;
            g_mediaAuto = Cfg::showsMedia(s.screenMode);
            g_carScreen = Cfg::showsCar(s.screenMode);
            g_screenMode = s.screenMode;
            g_carIcon   = s.screenMode == (uint8_t)Cfg::ScreenMode::CarIcon;
            g_screenAuto = s.screenMode == (uint8_t)Cfg::ScreenMode::Auto;
            g_splashMode = s.splashMode;
            memcpy(g_carSig, s.carSig, sizeof(g_carSig));
            g_carPreset = s.carPreset;
            g_media3.setLayout(MegaOpen::MediaScreen::layoutFromName(s.mediaLayout.c_str()));
            // Width follows the layout (8 columns beside the pane).
            g_media3.setCols(MegaOpen::MediaScreen::colsFor(g_media3.layout()));
            g_media3.setStyle(MegaOpen::MediaScreen::styleFromName(s.mediaStyle.c_str()));
            g_paneSpeed = s.paneSpeed ? s.paneSpeed : 1;
            g_boxPicOnly = s.boxPicOnly;
            g_paneLine  = s.paneLine;
            g_paneValue = s.paneValue;
            g_splashMs  = s.trackSplashMs;
            // The pane, seeded here rather than on the first render. "auto" is
            // the carousel, not a scene (sceneFromName would read it as Off); it
            // starts on Media.
            g_paneAuto   = s.mediaPane == "auto";
            g_paneCycleS = s.paneCycleS ? s.paneCycleS : 30;
            g_pane.setScene(g_paneAuto ? MegaOpen::MediaPane::Scene::Media
                                       : MegaOpen::MediaPane::sceneFromName(s.mediaPane.c_str()));
            g_pane.ensureSeeded();
            // The Custom scene's picture, from NVS; all dark until one is drawn.
            {
                PaneBits pb;
                pb.set = cfg.loadPaneBits(pb.bits, sizeof(pb.bits));
                s_paneBits.init(pb);
                g_pane.setCustom(s_paneBits.live().bits);   // copied, see MediaPane.h
            }
            g_keyPopup   = s.keyPopup;
            g_keyPopupMs = s.keyPopupMs;

            // The web's starting point: exactly what is live.
            MediaSettings m;
            m.mediaAuto      = g_mediaAuto;
            m.scroll         = g_mediaScroll;
            m.layout         = g_media3.layout();
            m.style          = g_media3.style();
            m.cols           = g_media3.cols();
            m.bar            = g_media3.barWidth();
            m.scrollMsTitle  = g_media3.scrollMsTitle();
            m.scrollMsArtist = g_media3.scrollMsArtist();
            m.paneAuto       = g_paneAuto;
            m.paneScene      = g_pane.scene();
            m.paneCycleS     = g_paneCycleS;
            m.paneSpeed      = g_paneSpeed;
            m.boxPicOnly    = g_boxPicOnly;
            m.paneLine       = g_paneLine;
            m.paneValue      = g_paneValue;
            m.splashMs       = g_splashMs;
            m.autoTime       = g_autoTime;
            m.carScreen      = g_carScreen;
            m.screenMode     = g_screenMode;
            m.carIcon        = g_carIcon;
            m.screenAuto     = g_screenAuto;
            m.splashMode     = g_splashMode;
            memcpy(m.carSig, g_carSig, sizeof(m.carSig));
            m.carPreset      = g_carPreset;
            s_settings.init(m);
            publish();
        }

        void start()
        {
            // Critical: a dead ui is a dead screen, which the OTA trial should
            // see; it wakes at least every 50 ms, so it is never stale for 2 s
            // unless something is wrong.
            TaskSpec spec;
            spec.name     = "ui";
            spec.fn       = run;
            spec.stack    = Plan::UI_STACK;
            spec.prio     = Plan::UI_PRIO;
            spec.core     = Plan::UI_CORE;
            spec.critical = true;
            spec.idOut    = &s_id;
            spawn(spec);
        }

        void postCompletion(const UiWaits::Completion& c)
        {
            if (!s_q || xQueueSend(s_q, &c, 0) != pdTRUE)
                s_qDrops.fetch_add(1, std::memory_order_relaxed);
        }

        bool watches(const uint32_t (&ch)[8])
        {
            if (!g_carShown) return false;
            auto has = [&](uint8_t s) { return s < Vehicle::SIG_COUNT && ((ch[s >> 5] >> (s & 31)) & 1u); };
            if (g_carPreset == (uint8_t)Cfg::CarPreset::Trip)
                return has(Vehicle::SIG_CONS_INST) || has(Vehicle::SIG_CONS_AVG) || has(Vehicle::SIG_RANGE_CALC) ||
                       has(Vehicle::SIG_TRIP_KM);
            return has(g_carSig[0]) || has(g_carSig[1]) || has(g_carSig[2]);
        }

        void wake()
        {
            if (!s_q || s_wakeQueued.exchange(true, std::memory_order_acq_rel)) return;
            const UiWaits::Completion c{};
            if (xQueueSend(s_q, &c, 0) != pdTRUE) s_wakeQueued.store(false, std::memory_order_release);
        }

        void armPopup(uint32_t ms)        { g_armPopupReq.post(ms); }
        void releaseGlass()               { g_releaseGlassReq.post(1); }
        void requestScene(uint8_t scene)  { g_sceneReq.post(scene); }
        void stepDisplay(int8_t dir)      { s_pageSteps.fetch_add(dir, std::memory_order_relaxed); }
        void stepPicture(int8_t dir)      { s_picSteps.fetch_add(dir, std::memory_order_relaxed); }
        void postHuClock(uint16_t hm)     { g_clockReqSlot.post(hm); }
        void noteManualClock(uint16_t hm) { g_manualClockSlot.post(hm); }

        const char* clockSrcName(ClockSrc s)
        {
            switch (s) {
                case ClockSrc::Hu:     return "hu";
                case ClockSrc::Cts:    return "cts";
                case ClockSrc::Manual: return "manual";
                default:               return "";
            }
        }
        void mediaChanged()               { g_mediaPending = true; }
        void splashNow()                  { g_splashNowReq.post(1); }

        // Sender on row 1, body wrapped over rows 2-3, folded to ASCII; drawn by
        // the ui task as a fullscreen. Any task: the rows cross under
        // g_notifyMux. A newer notification replaces the rows of one still owed,
        // and its politeness with them.
        static void queueRows(const char* sender, const char* text, bool polite)
        {
            using MegaOpen::MediaScreen;
            const uint8_t cols = MegaOpen::FS_COLS;
            char pre[MediaScreen::ROW_MAX * 6];
            char from[MediaScreen::ROW_MAX];
            char body[MediaScreen::ROW_MAX * 3];
            MegaOpen::preFold(sender, pre, sizeof(pre));
            affa::toAscii(pre, from, sizeof(from));
            MegaOpen::preFold(text, pre, sizeof(pre));
            affa::toAscii(pre, body, sizeof(body));
            char rows[3][MediaScreen::ROW_MAX];
            snprintf(rows[0], sizeof(rows[0]), "%.*s", (int)cols, from);
            wrapTwoEllipsis(body, cols, rows[1], rows[2]);
            portENTER_CRITICAL(&g_notifyMux);
            memcpy(g_notifyRows, rows, sizeof(rows));
            ++g_notifySeq;
            g_notifyDue    = true;
            g_notifyPolite = polite;
            portEXIT_CRITICAL(&g_notifyMux);
        }

        void queueNotification(const char* sender, const char* text) { queueRows(sender, text, false); }
        void queueNotice(const char* sender, const char* text)        { queueRows(sender, text, true); }

        bool keyPopupWanted(bool trackKey)
        {
            if (!g_keyPopup) return false;
            // A track key's popup gives way to the splash the new track brings.
            return !(trackKey && g_splashMs &&
                     Cfg::splashShows(g_splashMode, g_mediaAuto, g_carShown,
                                      MegaOpen::MediaScreen::sharesWithPane(g_media3.layout())));
        }

        uint16_t keyPopupMs() { return g_keyPopupMs; }

        void keyPopupShown()
        {
            g_keyPopups.fetch_add(1, std::memory_order_relaxed);
            // Armed only on a successful post: never hide a popup we did not show.
            g_armPopupReq.post(g_keyPopupMs);
        }

        bool mediaAuto() { return g_mediaAuto; }

        Staged<MediaSettings>&               settings()    { return s_settings; }
        Staged<PaneBits>&                    paneBits()    { return s_paneBits; }
        const Snapshot<UiStatus>&            status()      { return s_status; }
        const Mirror<MegaOpen::MediaScreen>& mediaMirror() { return s_mediaMirror; }
        const Mirror<MegaOpen::MediaPane>&   paneMirror()  { return s_paneMirror; }

        Words words()
        {
            Words w;
            w.keyPopup    = &g_keyPopup;
            w.keyPopupMs  = &g_keyPopupMs;
            w.glassHoldMs = &g_glassHoldMs;
            return w;
        }

        bool stageFrom(const Cfg::Settings& s)
        {
            using MegaOpen::MediaScreen;
            using MegaOpen::MediaPane;
            const MediaScreen::Layout layout = MediaScreen::layoutFromName(s.mediaLayout.c_str());
            const bool paneAuto = s.mediaPane == "auto";
            const MediaPane::Scene scene = paneAuto ? MediaPane::Scene::Off
                                                    : MediaPane::sceneFromName(s.mediaPane.c_str());
            const bool ok = s_settings.edit([&](MediaSettings& m) {
                m.mediaAuto = Cfg::showsMedia(s.screenMode);
                // Width follows the layout, as POST /api/media does.
                if (m.layout != layout) { m.layout = layout; m.cols = MediaScreen::colsFor(layout); }
                m.boxPicOnly = s.boxPicOnly;
                m.style = MediaScreen::styleFromName(s.mediaStyle.c_str());
                // A pane choice is applied once (sceneSeq); restaging an
                // unchanged one would restart the carousel.
                if (m.paneAuto != paneAuto || (!paneAuto && m.paneScene != scene)) {
                    m.paneAuto = paneAuto;
                    if (!paneAuto) m.paneScene = scene;
                    ++m.sceneSeq;
                }
                m.paneCycleS = s.paneCycleS;
                m.paneSpeed  = s.paneSpeed;
                m.paneLine   = s.paneLine;
                m.paneValue  = s.paneValue;
                m.splashMs   = s.trackSplashMs;
                m.autoTime   = s.autoTime;
                m.carScreen  = Cfg::showsCar(s.screenMode);
                m.screenMode = s.screenMode;
                m.carIcon    = s.screenMode == (uint8_t)Cfg::ScreenMode::CarIcon;
                m.screenAuto = s.screenMode == (uint8_t)Cfg::ScreenMode::Auto;
                m.splashMode = s.splashMode;
                memcpy(m.carSig, s.carSig, sizeof(m.carSig));
                m.carPreset  = s.carPreset;
            });
            g_keyPopup   = s.keyPopup;
            g_keyPopupMs = s.keyPopupMs;
            return ok;
        }
    }
}
#endif
