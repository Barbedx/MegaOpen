#include "PanelMenu.h"
#if FEATURE_DISPLAY_CAN
#include <atomic>
#include <stdio.h>
#include <string.h>
#include "../cfg/Config.h"
#include "../cfg/SettingsRegistry.h"
#include "../display/PanelOps.h"
#include "../ui/MenuEngine.h"
#include "../ui/MenuInput.h"
#include "../ui/SignalText.h"
#include "../utils/LogBus.h"
#include "../vehicle/VehicleState.h"

namespace App
{
    namespace PanelMenu
    {
        namespace
        {
            using MenuUi::Mode;
            using MenuUi::Verdict;

            Deps s_d;

            // Written by the keys task (open, close, power on: at once, so the
            // next key in the same burst is judged right) and by the ui task
            // (the menu closing itself, power off).
            std::atomic<uint8_t> s_mode{(uint8_t)Mode::Closed};
            Mode mode() { return (Mode)s_mode.load(std::memory_order_acquire); }
            // Every move is from one known mode: two tasks race on it, and a
            // blind store could undo the other's. "Power off" (ui) against a
            // closing hold (keys) once left Closed with the panel off, where
            // no knob press wakes it.
            bool moveMode(Mode from, Mode to)
            {
                uint8_t f = (uint8_t)from;
                return s_mode.compare_exchange_strong(f, (uint8_t)to, std::memory_order_acq_rel);
            }

            // ---- a byte ring, one writer and one reader ---------------------------
            template <uint8_t N>
            struct Ring {
                static_assert((N & (N - 1)) == 0, "a power of two");
                uint8_t              buf[N];
                std::atomic<uint8_t> head{0}, tail{0};
                uint32_t             drops = 0;     // the writer's count

                bool push(uint8_t v)
                {
                    const uint8_t h = head.load(std::memory_order_relaxed);
                    if ((uint8_t)(h - tail.load(std::memory_order_acquire)) >= N) { ++drops; return false; }
                    buf[h & (N - 1)] = v;
                    head.store((uint8_t)(h + 1), std::memory_order_release);
                    return true;
                }
                bool pop(uint8_t& v)
                {
                    const uint8_t t = tail.load(std::memory_order_relaxed);
                    if (t == head.load(std::memory_order_acquire)) return false;
                    v = buf[t & (N - 1)];
                    tail.store((uint8_t)(t + 1), std::memory_order_release);
                    return true;
                }
            };

            // keys task -> ui task: what the keys asked for.
            enum : uint8_t { K_OPEN = 1, K_NEXT, K_PREV, K_SELECT, K_CLOSE, K_POWER_ON };
            Ring<16> s_keys;

            // ui task -> net_svc: committed values, as (registry index, value).
            struct Commit { uint8_t index; int32_t value; };
            constexpr uint8_t COMMITS = 8;
            Commit               s_commit[COMMITS];
            std::atomic<uint8_t> s_cHead{0}, s_cTail{0};
            // net_svc -> ui task: a commit was applied (or refused): once the
            // queue is through, re-read the knobs and the settings.
            std::atomic<bool>    s_applied{false};
            // The menu's copies carry its own commits ahead of net_svc
            // (MenuEngine::begin); while any is still queued they are newer
            // than what is stored and are not re-read.
            bool commitsPending()
            {
                return s_cHead.load(std::memory_order_relaxed) != s_cTail.load(std::memory_order_acquire);
            }

            // ---- keys task only ------------------------------------------------------
            MenuUi::InputFilter s_in;

            // ---- ui task only --------------------------------------------------------
            MenuUi::Engine  s_menu;
            Cfg::Model      s_model;
            // The menu reads this copy, never the live Settings: those belong
            // to whoever holds Cfg::Config's lock (httpd, net_svc). Taken with
            // trySnapshot() when the menu opens and whenever a save() bumped
            // the generation; a busy lock keeps the old copy for a pass.
            Cfg::Settings   s_snap;
            uint32_t        s_snapGen = 0;
            bool            s_snapOk = false;
            Knobs::Config   s_knobs;          // the menu's copy, for reading
            bool            s_haveKnobs = false;
            bool            s_dirty = false;
            bool            s_popupWas = false;
            uint32_t        s_retryAtMs = 0;  // a refused render, tried again
            uint32_t        s_refreshAtMs = 0;
            uint32_t        s_lastKeyMs = 0;  // the menu closes IDLE_MS after it
            // What the glass shows: the screen (s_sentOk: it is current) and
            // the highlighted row (-1: none; a new screen drops it). A move
            // inside the window changes only the highlight and sends only
            // that, as MeganeCAN did; a scroll sends the screen, then the row.
            MenuUi::Engine::Screen s_sent;
            bool            s_sentOk = false;
            int8_t          s_hlSent = -1;

            constexpr uint32_t REFRESH_MS = 1000;   // live values, at most this often
            constexpr uint32_t RETRY_MS   = 100;
            // A menu left open holds the glass: no media screen, no phone
            // notification, no car alert. It closes itself after this long
            // without a key (an edit in progress is dropped).
            constexpr uint32_t IDLE_MS    = 45000;

            // ---- the car's signals, for "Car data" -----------------------------------
            const char* groupTag(void*, uint8_t g) { return Vehicle::groupTag(g); }

            uint8_t groups(void*) { return Vehicle::GRP_COUNT; }

            uint8_t signals(void*, uint8_t g, uint8_t* out, uint8_t cap)
            {
                uint8_t n = 0;
                for (uint16_t s = 0; s < Vehicle::SIG_COUNT && n < cap; ++s)
                    if (Vehicle::meta((uint8_t)s).group == g && s_d.car->has((uint8_t)s)) out[n++] = (uint8_t)s;
                return n;
            }

            // "eng_temp" ... "92C" (src/ui/SignalText.h); "--" past STALE_MS.
            void sigRow(void*, uint8_t s, char* out, size_t cap)
            {
                MenuUi::signalRow(out, cap, MenuUi::ROW_COLS, Vehicle::meta(s), s_d.car->get(s),
                                  s_d.car->ageMs(s, millis()) <= MenuUi::STALE_MS, Vehicle::verified(s));
            }

            MenuUi::CarView s_carView;

            // "IP 192.168.1.15" / "AP MegaOpen-4580": the notice's first row.
            void addrRow(void*, char* out, size_t cap)
            {
                char body[40];
                s_d.address(out, cap, body, sizeof(body));
            }
            MenuUi::AddressView s_addrView;

            // True: s_snap now matches the stored settings.
            bool refreshSnap()
            {
                const uint32_t g = s_d.cfg->generation();
                if (s_snapOk && g == s_snapGen) return true;
                if (!s_d.cfg->trySnapshot(s_snap)) return false;
                s_snapGen = g;
                s_snapOk = true;
                return true;
            }

            void refreshKnobs()
            {
                s_haveKnobs = s_d.knobsGet && s_d.knobsGet(s_knobs);
                s_model.k = s_haveKnobs ? &s_knobs : nullptr;
            }

            uint8_t scrollByte(bool up, bool down)
            {
                namespace C = affa::carminat;
                return up && down ? C::kScrollBoth : up ? C::kScrollUp : down ? C::kScrollDown : C::kScrollNone;
            }

            bool sameScreen(const MenuUi::Engine::Screen& a, const MenuUi::Engine::Screen& b)
            {
                return !strcmp(a.header, b.header) && !strcmp(a.row[0], b.row[0]) &&
                       !strcmp(a.row[1], b.row[1]) && a.more_up == b.more_up && a.more_down == b.more_down;
            }

            // The screen if its text changed, then the highlight if its row
            // did (or the screen was just sent: a new screen drops it). The
            // two go through the panel's queue in that order (PanelOps:
            // Highlight is FIFO, never coalesced ahead of a newer screen).
            void render(uint32_t now)
            {
                MenuUi::Engine::Screen s;
                s_menu.screen(s);
                MegaOpen::PanelOps::Req r;
                // The ui task holds the glass while the menu is open (isOpen()
                // is in its glassHeld()); a deliberate render would only start
                // a hold timer that means nothing here.
                r.deliberate = false;
                r.quiet = true;
                if (!s_sentOk || !sameScreen(s, s_sent)) {
                    r.op = MegaOpen::PanelOps::Op::Menu;
                    snprintf(r.a, sizeof(r.a), "%s", s.header);
                    snprintf(r.b, sizeof(r.b), "%s", s.row[0]);
                    snprintf(r.c, sizeof(r.c), "%s", s.row[1]);
                    r.u16 = scrollByte(s.more_up, s.more_down);
                    if (!s_d.ops->submit(r)) { s_retryAtMs = now + RETRY_MS; return; }
                    s_sent = s;
                    s_sentOk = true;
                    s_hlSent = -1;
                }
                if (s_hlSent != (int8_t)s.sel) {
                    r.op = MegaOpen::PanelOps::Op::Highlight;
                    r.a[0] = r.b[0] = r.c[0] = 0;
                    r.u16 = s.sel;
                    if (!s_d.ops->submit(r)) { s_retryAtMs = now + RETRY_MS; return; }
                    s_hlSent = (int8_t)s.sel;
                }
                s_dirty = false;
            }

            void commit(uint8_t index, int32_t value)
            {
                const uint8_t h = s_cHead.load(std::memory_order_relaxed);
                if ((uint8_t)(h - s_cTail.load(std::memory_order_acquire)) >= COMMITS) {
                    LOGI("menu", "commit queue full: change dropped");
                    // The copy already shows it: read the stored values back.
                    s_applied.store(true, std::memory_order_release);
                    return;
                }
                s_commit[h % COMMITS] = Commit{index, value};
                s_cHead.store((uint8_t)(h + 1), std::memory_order_release);
            }

            void closeMenu(const char* why)
            {
                s_menu.close();
                moveMode(Mode::Open, Mode::Closed);
                s_d.ops->postClear();
                LOGI("menu", "closed%s", why);
            }

            void onCommand(uint8_t k, uint32_t now)
            {
                s_lastKeyMs = now;
                if (k == K_POWER_ON) {
                    s_menu.close();
                    s_d.ops->postPower(true);
                    // The media screen, the pane and the clock come back.
                    s_d.ops->postClear();
                    LOGI("menu", "panel on");
                    return;
                }
                if (k == K_OPEN) {
                    if (s_menu.isOpen()) return;
                    refreshSnap();
                    refreshKnobs();
                    s_menu.open();
                    s_sentOk = false;            // the glass shows something else
                    s_dirty = true;
                    s_refreshAtMs = now + REFRESH_MS;
                    LOGI("menu", "open");
                    return;
                }
                if (!s_menu.isOpen()) return;

                MenuUi::Cmd c = MenuUi::Cmd::Close;
                switch (k) {
                    case K_NEXT:   c = MenuUi::Cmd::Next; break;
                    case K_PREV:   c = MenuUi::Cmd::Prev; break;
                    case K_SELECT: c = MenuUi::Cmd::Select; break;
                    default:       break;
                }
                const MenuUi::Out out = s_menu.key(c);
                // Each step in the log: what was pressed and where the cursor
                // is after it (the car, 2026-11-29: "the menu works badly" and
                // nothing in the log to say how).
                {
                    char row[MenuUi::COLS + 1] = "";
                    if (s_menu.isOpen()) s_menu.item(s_menu.cursor(), row, sizeof(row));
                    LOGI("menu", "%s -> %u/%u top %u depth %u%s \"%s\"",
                         k == K_NEXT ? "next" : k == K_PREV ? "prev" : k == K_SELECT ? "select" : "close",
                         (unsigned)s_menu.cursor() + 1, (unsigned)s_menu.count(), (unsigned)s_menu.top(),
                         (unsigned)s_menu.depth(), s_menu.editing() ? " edit" : "", row);
                }
                switch (out) {
                    case MenuUi::Out::None:
                        break;
                    case MenuUi::Out::Redraw:
                        s_dirty = true;
                        break;
                    case MenuUi::Out::Commit: {
                        const int idx = Cfg::Registry::indexOf(s_menu.commitEntry()->id);
                        if (idx >= 0) commit((uint8_t)idx, s_menu.commitValue());
                        // The menu's copy has it already (MenuEngine::begin).
                        s_dirty = true;
                        break;
                    }
                    case MenuUi::Out::Closed:
                        closeMenu("");
                        break;
                    case MenuUi::Out::Address:
                        // The menu hands the glass back; the notice waits for
                        // that (it is polite) and then shows the address full size.
                        closeMenu("");
                        if (s_d.showAddress) s_d.showAddress();
                        break;
                    case MenuUi::Out::WifiJoin:
                        // The menu stays: the address row above shows the join
                        // within a few seconds (it is refreshed every second).
                        if (s_d.wifiJoin) s_d.wifiJoin();
                        LOGI("menu", "wifi: join now");
                        break;
                    case MenuUi::Out::Restart:
                        closeMenu(" (restart)");
                        if (s_d.restart) s_d.restart();
                        break;
                    case MenuUi::Out::PowerOff:
                        // Only from Open: a hold that closed the menu in the
                        // meantime wins, and the panel stays on.
                        if (moveMode(Mode::Open, Mode::PanelOff)) {
                            s_d.ops->postPower(false);
                            LOGI("menu", "panel off: a knob press switches it on");
                        } else {
                            s_d.ops->postClear();
                            LOGI("menu", "closed before power off: the panel stays on");
                        }
                        break;
                }
            }
        }

        void begin(const Deps& d)
        {
            s_d = d;
            // setup(), before any task that writes Settings: no lock needed.
            s_snap = d.cfg->s();
            s_snapGen = d.cfg->generation();
            s_snapOk = true;
            s_model.s = &s_snap;
            refreshKnobs();
            if (d.car) {
                s_carView.groups = groups;
                s_carView.groupTag = groupTag;
                s_carView.signals = signals;
                s_carView.row = sigRow;
            }
            if (d.address) s_addrView.row = addrRow;
            if (d.wifiJoin) s_addrView.join = [](void*) { s_d.wifiJoin(); };
            s_menu.begin(&s_model, d.car ? &s_carView : nullptr, d.address ? &s_addrView : nullptr);
        }

        bool filter(const Keys::Event& e)
        {
            const Verdict v = s_in.on(e, mode());
            switch (v.what) {
                case Verdict::Do::Pass:
                    return false;
                case Verdict::Do::Swallow:
                    return true;
                case Verdict::Do::Open:
                    // A full ring undoes the move: Open with no menu behind it
                    // would freeze the glass, Closed with the panel dark
                    // would leave nothing to wake it.
                    if (moveMode(Mode::Closed, Mode::Open) && !s_keys.push(K_OPEN))
                        moveMode(Mode::Open, Mode::Closed);
                    return true;
                case Verdict::Do::PowerOn:
                    if (moveMode(Mode::PanelOff, Mode::Closed) && !s_keys.push(K_POWER_ON))
                        moveMode(Mode::Closed, Mode::PanelOff);
                    return true;
                case Verdict::Do::Command:
                    switch (v.cmd) {
                        case MenuUi::Cmd::Next:   s_keys.push(K_NEXT); break;
                        case MenuUi::Cmd::Prev:   s_keys.push(K_PREV); break;
                        case MenuUi::Cmd::Select: s_keys.push(K_SELECT); break;
                        case MenuUi::Cmd::Close:
                            // A full ring undoes the move, as Open does: Closed
                            // with the engine still open kept the menu on the glass.
                            if (moveMode(Mode::Open, Mode::Closed) && !s_keys.push(K_CLOSE))
                                moveMode(Mode::Closed, Mode::Open);
                            break;
                    }
                    return true;
            }
            return false;
        }

        bool isOpen()   { return mode() == Mode::Open; }
        bool panelOff() { return mode() == Mode::PanelOff; }

        bool popupAllowed(Keys::Action a)
        {
            return mode() != Mode::Open || Keys::isVolume(a) || a == Keys::Action::Mute;
        }

        void service(uint32_t now, bool ready, bool popupUp)
        {
            uint8_t k;
            while (s_keys.pop(k)) onCommand(k, now);
            if (!s_menu.isOpen()) { s_popupWas = popupUp; return; }
            if ((uint32_t)(now - s_lastKeyMs) >= IDLE_MS) { closeMenu(" (idle 45 s)"); return; }

            // Not while the menu's own commits are queued: its copies are newer.
            if (!commitsPending()) {
                if (s_applied.exchange(false, std::memory_order_acq_rel)) {
                    refreshKnobs();
                    s_snapOk = false;            // a refused commit bumps no generation
                    s_dirty = true;
                }
                // A save from the menu or the web: read the new values. While the
                // lock is busy the copy is not marked fresh and is retried.
                if ((!s_snapOk || s_d.cfg->generation() != s_snapGen) && !s_menu.editing() && refreshSnap())
                    s_dirty = true;
            }
            // Live values and signals that came or went: redraw only what changed.
            if ((int32_t)(now - s_refreshAtMs) >= 0) {
                s_refreshAtMs = now + REFRESH_MS;
                if (!s_menu.editing()) s_menu.refresh();
                MenuUi::Engine::Screen s;
                s_menu.screen(s);
                if (!s_sentOk || !sameScreen(s, s_sent) || s_hlSent != (int8_t)s.sel) s_dirty = true;
            }
            // The popup covered the list; draw it again, whole, once it is gone.
            if (s_popupWas && !popupUp) { s_sentOk = false; s_dirty = true; }
            s_popupWas = popupUp;

            if (s_dirty && ready && !popupUp && (int32_t)(now - s_retryAtMs) >= 0) render(now);
        }

        void applyPending()
        {
            for (;;) {
                const uint8_t t = s_cTail.load(std::memory_order_relaxed);
                if (t == s_cHead.load(std::memory_order_acquire)) return;
                // The settings lock, or the commit waits for the next pass: a
                // web request holds it for its whole handler, and net_svc must
                // not stall behind one.
                if (!s_d.cfg->tryLock()) return;
                struct Held { Cfg::Config* c; ~Held() { c->unlock(); } } held{s_d.cfg};
                const Commit c = s_commit[t % COMMITS];

                const Cfg::SEntry& e = Cfg::Registry::at(c.index);
                Knobs::Config kc;
                const bool haveK = s_d.knobsGet && s_d.knobsGet(kc);
                Cfg::Model m{&s_d.cfg->s(), haveK ? &kc : nullptr};
                uint8_t ap = 0;
                if (!Cfg::Registry::set(m, e, c.value, &ap)) {
                    LOGI("menu", "%s = %ld refused", e.id, (long)c.value);
                } else {
                    if ((ap & Cfg::AP_KNOBS) && s_d.knobsSet) s_d.knobsSet(kc);
                    if ((ap & Cfg::AP_UI) && s_d.stageUi) s_d.stageUi(s_d.cfg->s());
                    if ((ap & Cfg::AP_MEDIA) && s_d.stageMedia) s_d.stageMedia(s_d.cfg->s());
                    if (ap & ~Cfg::AP_KNOBS) s_d.cfg->save();
                    else s_d.cfg->touch();          // volatile or knobs only: no save, still news
                    char v[24];
                    Cfg::Registry::formatValue(e, c.value, v, sizeof(v));
                    LOGI("menu", "%s = %s%s", e.id, v, (ap & Cfg::AP_REBOOT) ? " (after a reboot)" : "");
                }
                // Stored (or refused): the ui task re-reads its copies once the
                // queue is through. The slot is freed last, so "queued" covers
                // the apply too and the copies are never re-read half-way.
                s_applied.store(true, std::memory_order_release);
                s_cTail.store((uint8_t)(t + 1), std::memory_order_release);
            }
        }
    }
}
#endif
