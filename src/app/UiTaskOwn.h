#pragma once
#include "../Features.h"
#if FEATURE_DISPLAY_CAN
#include "UiTask.h"
#include "PanelOwner.h"
#include "PanelMenu.h"
#include "OneShot.h"
#include "Rt.h"
#include "../cfg/Config.h"
#include "../diag/CanBench.h"
#include "../display/BoxPages.h"
#include "../display/PaneText.h"
#include "../display/PanelOps.h"
#include "../display/PopupGate.h"
#include "../display/TextFold.h"
#include "../keys/KeyEngine.h"
#include "../media/MediaRouter.h"
#include "../media/HuMediaSource.h"
#include "../media/AppMediaSource.h"
#include "../utils/LogBus.h"
#include "../ui/SignalText.h"
#include "../vehicle/VehicleState.h"
#include "freertos/queue.h"
#include <time.h>
#include <atomic>
#include <string.h>

// The ui task's own state and steps, shared by its files: UiTask.cpp (the
// pass, the verdicts, the policy), UiMedia.cpp (the now-playing rows and their
// composition), UiPanelWatch.cpp (what the panel task did since the last
// pass). One task owns all of it (defined once, in UiTask.cpp); other tasks use UiTask.h.
namespace App
{
    namespace Ui
    {
        namespace Own
        {
            using MegaOpen::PanelOps;
            using UiWaits::Ticket;
            using UiWaits::NO_TICKET;

            constexpr uint32_t WAIT_MS   = 50;      // the pass rate with nothing to answer
            constexpr uint8_t  UIQ_DEPTH = 16;
            constexpr uint32_t LOG_MS    = 10000;   // the [ui] line

            extern Deps s_d;
            extern int s_id;

            // The board voltage for the media picture ("13.4V", MediaPane's
            // TryzubClock): the last value the car gave, kept when the signal
            // drops (a bus pause, the key out); -1 never seen. The ui task only.
            inline int16_t battLastX10()
            {
                static int16_t last = -1;
                if (s_d.car && s_d.car->has(Vehicle::SIG_BATT_V))
                    last = (int16_t)((s_d.car->get(Vehicle::SIG_BATT_V) + 5) / 10);   // V x100 -> x10
                return last;
            }

            // ---- the UiQ: verdicts from the panel task --------------------------
            extern StaticQueue_t s_qBuf;
            extern uint8_t s_qStore[UIQ_DEPTH * sizeof(UiWaits::Completion)];
            extern QueueHandle_t s_q;
            // wake(): an empty item (NO_TICKET) is in s_q. One at a time, so a
            // fast turn of a knob cannot fill the queue the panel's answers use.
            extern std::atomic<bool> s_wakeQueued;
            extern std::atomic<uint32_t> s_qDrops;

            // What each render was for, and the ones still owed.
            enum Tag : uint8_t { T_CLOCK = 1, T_PANE, T_ROWS, T_SPLASH, T_NOTIFY, T_PROBE, T_HIDE };
            extern UiWaits::Waits s_waits;
            extern uint32_t s_completions, s_stray;

            // ---- the now-playing screen. Off until asked ----------------------
            extern MegaOpen::MediaScreen g_media3;
            extern bool g_mediaAuto;

            // ---- the car screen: three signals, instead of now-playing --------
            extern bool g_carScreen;
            extern uint8_t g_screenMode;  // Cfg::ScreenMode: the screen chosen (the flags below follow it)
            extern bool g_carIcon;        // the rows beside the pane, the pane a picture (CarIcon)
            extern bool g_screenAuto;     // ScreenMode::Auto: the car screen while nothing plays
            extern bool g_carShown;       // a car screen is on the glass now (Car, Car+icon, Auto stopped)
            extern uint8_t g_splashMode;  // Cfg::SplashMode
            extern uint32_t g_trackMs;    // when the last new title came (Auto shows it AUTO_TRACK_MS)
            extern uint8_t g_carSig[3];
            extern uint8_t g_carPreset;   // Cfg::CarPreset
            extern char s_carSent[3][MegaOpen::PanelOps::STR_MAX];
            extern uint32_t s_carPaintMs, s_carFullMs;

            // Scroll indicator beside the rows. Default none: now-playing is not a list.
            extern uint8_t g_mediaScroll;   // carminat::kScrollNone

            // "Newer data exists"; set by either source, cleared on this task
            // before it reads under the source's own lock, so a racing set is
            // seen on the next pass.
            extern volatile bool g_mediaPending;
            extern uint32_t s_mediaLockMisses;

            // The rows render still owed an answer, and the paint floor's clock.
            extern Ticket g_rowsReq;
            extern uint32_t s_lastPaintMs;

            // ---- the 48x48 pane, the graphic half of the same screen ----------
            // A layer on 0x1F1 owning half the glass. Only setText and
            // showInfoMenu leave it visible (Layout::Info, Layout::Text); menu
            // and fullscreen cover it. See MediaPane.h.
            extern MegaOpen::MediaPane g_pane;

            // The next image is composed into s_paneNext; s_paneSent holds the
            // last one taken by the library (which copies it): the sameness
            // reference.
            extern uint8_t s_paneNext[MegaOpen::MediaPane::BYTES];
            extern uint8_t s_paneSent[MegaOpen::MediaPane::BYTES];
            // In flight, or NO_TICKET. One pane at a time: rate-limits to the wire.
            extern Ticket g_paneReq;
            extern uint32_t g_panesSent, g_panesFailed;
            // Send the next composition even if byte-identical to the last posted one.
            extern bool g_paneResend;
            // Animation steps per delivered image — see Cfg::Settings::paneSpeed.
            extern uint8_t g_paneSpeed;
            // The picture's text (Cfg::PaneLine / PaneValue) and what the panel
            // was last given: the field on the picture (in each picture's header,
            // or `29 0B` alone) and the line beside it (`B3 52`). Known = taken
            // by the library; a picture makes the line unknown (it is sent
            // again after each one: whether a picture clears it is not known).
            extern uint8_t  g_paneLine, g_paneValue;
            // The box screens (Cfg::ScreenMode Box*, BoxPages): the rows go with the picture in
            // one showTextBesidePicture (the picture block sends them), not apart.
            // s_picRows are the rows owed to the next one; s_picDirty: they changed.
            extern bool     g_boxPicOnly;    // B: the moving picture alone under the box
            // The box screens: page knob steps from the keys task (stepPage), the
            // page on the glass, when the last box went (the 1 s floor).
            extern std::atomic<int8_t> s_pageSteps, s_picSteps;
            extern MegaOpen::BoxPages::Page s_boxPage;
            extern uint32_t s_boxMs;
            extern char     s_picRows[3][MegaOpen::PanelOps::STR_MAX];
            extern bool     s_picDirty;
            extern char     s_paneTextSent[MegaOpen::PaneText::VALUE + 1];
            extern bool     s_paneTextKnown;
            extern uint32_t s_paneTextMs;
            extern char     s_streetSent[MegaOpen::PaneText::LINE_LONG + 1];
            extern bool     s_streetKnown;
            extern uint32_t s_streetMs;
            // The line's whole text and when it came: its pages count from then.
            extern char     s_lineSrc[MegaOpen::MediaScreen::ROW_MAX * 3];
            extern uint32_t s_lineSinceMs;
            // Carousel. g_paneAuto comes from the settings; the deadline is this
            // task's alone. 0 = not armed.
            extern bool g_paneAuto;
            extern uint16_t g_paneCycleS;
            extern uint32_t g_paneCycleAtMs;

            // ---- the track splash ---------------------------------------------
            // On a title change in the pane layouts (8 columns), a fullscreen
            // title/artist/album takes the glass for g_splashMs. AMS sends
            // attributes tens of ms apart, so the splash is owed for
            // SPLASH_SETTLE_MS before it is composed.
            extern uint16_t g_splashMs;     // 0 = off; from NVS, editable
            extern uint32_t g_splashDueMs;        // non-zero: owed at this time
            extern uint32_t g_splashUntilMs;        // non-zero: on the glass until then
            extern Ticket s_splashReq;
            constexpr uint32_t SPLASH_SETTLE_MS = 300;   // AMS sends title, artist, album ~10-70 ms apart
            inline bool splashUp(uint32_t now)
            {
                return g_splashUntilMs && (int32_t)(now - g_splashUntilMs) < 0;
            }

            // A phone notification, drawn as a fullscreen (the popup's frame gets
            // overwritten by the Text marquee). Rides g_splashUntilMs. Written on
            // the NimBLE task, drawn on this one: rows cross under g_notifyMux;
            // g_notifySeq detects newer rows.
            constexpr uint32_t NOTIFY_MS = 6000;
            extern portMUX_TYPE g_notifyMux;
            extern bool g_notifyDue;
            extern uint32_t g_notifySeq;
            extern bool g_notifyPolite;   // the owed one waits out glassHeld()
            extern char g_notifyRows[3][MegaOpen::MediaScreen::ROW_MAX];
            extern Ticket s_notifyReq;

            // ---- who owns the glass right now ----------------------------------
            // Held when the library accepts a deliberate screen (the count in
            // PanelOps moves); the automatic repaints (media rows, pane,
            // splash) stand down until it expires. A deadline, not a flag, so
            // the media screen comes back on its own. g_glassHoldMs 0 = hold
            // indefinitely. Repaints carry s_holdSeq, the count acted on:
            // PanelOps refuses one decided before a newer deliberate screen.
            extern uint32_t g_glassHeldUntilMs;
            extern uint32_t g_glassHoldMs;
            extern uint16_t s_holdSeq;
            // True while a posted screen owns the glass. False on a fresh boot.
            // The panel menu holds it while open, and nothing repaints a panel
            // switched off from the menu.
            inline bool glassHeld(uint32_t now)
            {
                if (PanelMenu::isOpen() || PanelMenu::panelOff()) return true;
                if (!g_glassHeldUntilMs) return false;
                if (!g_glassHoldMs) return true;            // held until explicitly released
                return (int32_t)(now - g_glassHeldUntilMs) < 0;
            }

            // Push the clock to the panel (NVS, runtime-editable). Sources: the
            // phone, and the head unit's 0x9D (see postHuClock).
            extern bool g_autoTime;

            // ---- the clock, as a tracked one-shot -------------------------------
            // Latest HH:MM from the phone; pending until confirmed drawn.
            extern char g_clockHhmm[5];
            extern bool g_clockPending;
            extern Ticket g_clockReq;
            // Who set it last, and to what (GET /api/media clockSrc, clockAt).
            extern ClockSrc g_clockSrc;
            extern uint16_t g_clockAt;
            extern uint32_t g_clockSetMs;
            inline void clockFrom(ClockSrc src, uint16_t hm)
            {
                g_clockSrc = src;
                g_clockAt = hm;
                g_clockSetMs = millis();
            }
            // Earliest retry time; with the single request, stops a failing
            // render owning the bus.
            extern uint32_t g_clockNextMs;

            // ---- the popup, as a deadline ---------------------------------------
            // millis() to take the popup down, or 0. This task's alone: the keys
            // task, macros and the web ask for it through g_armPopupReq.
            extern uint32_t g_popupUntilMs;
            extern Ticket s_hideReq;

            // ---- requests from other tasks --------------------------------------
            // One-shot slots, latest wins (app/OneShot.h). Taken at the top of
            // every pass; nothing else writes the state behind them.
            extern OneShot<uint32_t> g_armPopupReq;      // take the popup down this many ms from now
            extern OneShot<uint8_t> g_releaseGlassReq;  // hand the glass back to the repaints
            extern OneShot<uint8_t> g_sceneReq;         // a macro's pane scene (MediaPane::Scene)
            extern OneShot<uint16_t> g_clockReqSlot;     // the head unit's 0x9D: hours << 8 | minutes
            extern OneShot<uint16_t> g_manualClockSlot;  // /api/display/clock, already posted
            extern OneShot<uint8_t> g_splashNowReq;     // the media page's "splash now"

            // ---- the key popup ---------------------------------------------------
            // Shows what was pressed and what the head unit was told.
            // Runtime-switchable. Shares g_popupUntilMs: the panel has one popup
            // layer, so one deadline.
            extern bool g_keyPopup;
            extern uint16_t g_keyPopupMs;
            extern std::atomic<uint32_t> g_keyPopups;

            // ---- resyncs ---------------------------------------------------------
            // PEER_ALIVE is not a health flag: set by the panel's ~1 Hz `69` ping
            // and cleared on the next heartbeat (sync 0x0A and 0x08 are both
            // healthy). What counts is losing FUNCSREG, when the peer deadline
            // expires and the queue is cancelled.
            extern uint32_t g_resyncs;         // times registration was lost since boot
            extern uint32_t g_lastResyncMs;
            extern bool g_wasRegistered;
            // The last resync, asked or automatic: 30 s between automatic ones.
            extern uint32_t s_lastAutoMs;
            // Resyncs this task asked for and has not yet seen counted: they
            // are not then logged a second time as "requested".
            extern uint32_t s_ownResyncs;

            // ---- the panel's counts, as last acted on ----------------------------
            extern uint32_t s_syncSeen, s_clearsSeen, s_resyncsSeen;

            // ---- the render circuit breaker --------------------------------------
            // Consecutive delivery failures (PanelStatus::failStreak). A
            // three-row screen is 14 frames; repainting into failures drove the
            // controller to BUS_OFF on the bench. Past the threshold the repaint
            // backs off to one attempt every few seconds until something completes.
            constexpr uint16_t kFailStreakTrip = 5;

            // ---- the bring-up self-test: text only once the panel has answered ---
            extern uint32_t s_nextTryMs;
            extern uint8_t s_tries;
            extern bool s_ok;
            extern bool s_wasListenOnly;
            extern bool s_wasSynced;
            extern Ticket s_probeReq;

            // Something was rendered this pass: the published busy() cannot know yet.
            extern bool s_postedThisPass;

            // ---- what the web reads ------------------------------------------------
            extern Staged<MediaSettings> s_settings;
            extern Staged<PaneBits> s_paneBits;
            extern uint16_t s_sceneSeqSeen, s_pokeSeqSeen;
            extern Snapshot<UiStatus> s_status;
            extern Mirror<MegaOpen::MediaScreen> s_mediaMirror;
            extern Mirror<MegaOpen::MediaPane> s_paneMirror;

            // The [ui] line's window.
            extern uint32_t s_busyWinUs;

            // UiTask.cpp
            void   answer(Tag tag, Ticket t, affa::Result res, bool synth, uint32_t now);
            void   policy(const MegaOpen::PanelStatus& ps, uint32_t now);
            // UiMedia.cpp
            void   wrapTwoEllipsis(const char* s, uint8_t cols, char* a, char* b);
            Ticket submitTracked(PanelOps::Req& r, Tag tag, uint32_t now, bool* taken = nullptr);
            void   fullscreenReq(PanelOps::Req& r, const char* l1, const char* l2, const char* l3);
            void   fillMediaScreen(const MediaInfo& m, uint32_t nowMs, bool linkUp);
            void   serviceMediaScreen(uint32_t now);
            // UiPanelWatch.cpp
            void   watchPanel(const MegaOpen::PanelStatus& ps, uint32_t now);
            // UiTask.cpp: a new screen (every layer draws again); the popup's take-down.
            void   screenChanged();
            void   takeDownPopup(const MegaOpen::PanelStatus& ps, uint32_t now, bool listenOnly);
            // UiProfile.cpp: a screen profile on the glass this pass (true: it
            // owns the glass, the firmware's screens below it stay off).
            bool   profileScreen(const MegaOpen::PanelStatus& ps, uint32_t now, bool listenOnly, bool busy);
            bool   profileOn();   // a profile is on the glass
            // The right knob on a profile: its next (+1) or previous picture. False: no profile.
            bool   profilePicture(int8_t dir);
        }
    }
}
#endif
