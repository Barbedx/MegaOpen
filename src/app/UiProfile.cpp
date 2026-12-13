#include "UiTaskOwn.h"
#if FEATURE_DISPLAY_CAN
#include <new>
#include "ScreenStore.h"
#include "../display/BeatPane.h"
#include "../display/MediaPane.h"
#include "../display/MusicViz.h"
#include "../display/ScreenPictures.h"
#include "../media/AppBeat.h"
#include "../utils/PsHeap.h"

// A screen profile on the glass (docs/screen-profile.md, schema 1): the
// screen editor's screen, chosen on the page (ScreenStore), in place of the
// firmware's own. ScreenProfile builds the calls the editor builds; this
// file decides when they go:
//   * the text calls (the screen, then its popup) when what they say changed,
//     at most every timing.textMs, and every timing.refreshMs regardless;
//   * the picture when its bitmap changed (a moving layer: every
//     timing.pictureMs), a caption that changed alone as updateNavPicture;
//   * the gates every automatic screen has: a synced panel, no held glass,
//     no splash, no live popup over the text, the breaker.
// One send a pass; the popup comes down as the firmware's do (g_popupUntilMs).
namespace App
{
    namespace Ui
    {
        namespace Own
        {
            namespace
            {
                using MegaOpen::Screen::Call;
                using MegaOpen::Screen::Fn;
                namespace Screen = MegaOpen::Screen;

                uint32_t s_seq = 0;            // the ScreenStore choice drawn
                bool     s_on = false;
                uint32_t s_startMs = 0;        // t = 0 of the animation
                // What went, and when.
                uint32_t s_textSig = 0, s_textMs = 0;
                bool     s_textKnown = false;
                uint32_t s_picSig = 0, s_capSig = 0, s_picMs = 0, s_capMs = 0;
                bool     s_picKnown = false;
                // The bitmap, made again when a moving layer is due.
                uint8_t  s_bmp[Screen::BITMAP];
                uint32_t s_bmpMs = 0;
                bool     s_bmpKnown = false;
                // The popup: shown with the screen; one with `ms` comes down after it.
                bool     s_popupArmed = false;
                uint32_t s_popupEndMs = 0;

                // The picture of the set on the glass (the right knob, #371); 0 on a new profile.
                uint8_t s_picIdx = 0;
                // The played screen and its calls (10 kB): PSRAM, at the first profile.
                struct Work { Screen::Played played; Screen::Calls calls; };
                Work* s_work = nullptr;
                char s_dur[8] = "";
                char s_clock[6] = "", s_pos[8] = "", s_title[MegaOpen::MediaScreen::ROW_MAX * 2] = "";

                uint32_t fnv(uint32_t h, const void* p, size_t n)
                {
                    const uint8_t* b = static_cast<const uint8_t*>(p);
                    for (size_t i = 0; i < n; ++i) h = (h ^ b[i]) * 16777619u;
                    return h;
                }
                uint32_t sigOf(const Call& c, uint32_t h)
                {
                    h = fnv(h, &c.fn, 1);
                    for (uint8_t i = 0; i < c.ns; ++i) h = c.s[i] ? fnv(h, c.s[i], strlen(c.s[i]) + 1) : fnv(h, "\x01", 1);
                    h = fnv(h, c.n, sizeof(c.n));
                    if (c.bitmap) h = fnv(h, c.bitmap, Screen::BITMAP);
                    return h;
                }

                // ---- the values --------------------------------------------------------
                bool signal(void*, const char* name, Vehicle::Meta& m, int32_t& v, bool& fresh)
                {
                    const uint8_t sg = Vehicle::sigByName(name);
                    if (sg >= Vehicle::SIG_COUNT || !Vehicle::exists(sg) || !s_d.car) return false;
                    m = Vehicle::meta(sg);
                    const uint32_t now = millis();
                    fresh = s_d.car->has(sg) && s_d.car->ageMs(sg, now) <= MenuUi::STALE_MS;
                    v = fresh ? s_d.car->get(sg) : 0;
                    return true;
                }

                uint32_t daySecs(uint32_t now)
                {
                    struct tm t;
                    if (getLocalTime(&t, 0)) return (uint32_t)t.tm_hour * 3600u + (uint32_t)t.tm_min * 60u + (uint32_t)t.tm_sec;
                    if (!g_clockHhmm[0]) return 0;
                    const uint32_t hm = (uint32_t)((g_clockHhmm[0] - '0') * 10 + (g_clockHhmm[1] - '0')) * 3600u +
                                        (uint32_t)((g_clockHhmm[2] - '0') * 10 + (g_clockHhmm[3] - '0')) * 60u;
                    return (hm + (now - g_clockSetMs) / 1000u) % 86400u;
                }

                Screen::Ctx ctxNow()
                {
                    Screen::Ctx c;
                    c.signal = signal;
                    if (g_clockHhmm[0]) snprintf(s_clock, sizeof(s_clock), "%.2s:%.2s", g_clockHhmm, g_clockHhmm + 2);
                    else s_clock[0] = 0;
                    c.clock = s_clock;
                    const char* t = g_media3.title();
                    snprintf(s_title, sizeof(s_title), "%s", strcmp(t, "---") ? t : "");   // the head unit's placeholder
                    c.title = s_title;
                    c.artist = g_media3.artist();
                    c.album = g_media3.album();
                    s_pos[0] = 0;
                    s_dur[0] = 0;
                    if (g_media3.hasTransport() && s_title[0]) {
                        MegaOpen::PaneText::position(g_media3.elapsed(), s_pos);
                        if (g_media3.duration()) MegaOpen::PaneText::position(g_media3.duration(), s_dur);
                    }
                    c.pos = s_pos;
                    c.dur = s_dur;
                    return c;
                }

                // ---- the layers the firmware draws -----------------------------------
                // The scenes a profile names (schema 2: any MediaPane scene by
                // its name, schema 1's spectrum = media; beat = BeatPane), one
                // pane each, the first SLOTS named.
                struct Scenes {
                    static constexpr uint8_t SLOTS = 4;
                    MegaOpen::MediaPane pane[SLOTS];
                    MegaOpen::MediaPane::Scene of[SLOTS];
                    uint8_t n = 0;
                    MegaOpen::BeatPane beat;
                    // #369's pictures in time with the music, by name (scene:scope ...).
                    MegaOpen::MusicViz viz[SLOTS];
                    uint8_t nViz = 0;
                };
                Scenes* s_scenes = nullptr;   // PSRAM, at the first moving profile

                bool bits(void*, const char* src, uint32_t, uint8_t* out)
                {
                    using MegaOpen::MediaPane;
                    const uint32_t now = millis();
                    if (MegaOpen::ScreenPictures::still(src, daySecs(now), out)) return true;
                    if (strncmp(src, "scene:", 6)) return false;
                    if (!s_scenes) {
                        void* m = PsHeap::malloc(sizeof(Scenes));
                        if (!m) return false;
                        s_scenes = new (m) Scenes();
                    }
                    const char* s = src + 6;
                    if (!strcmp(s, "beat")) {
                        uint8_t bands[AppBeat::BANDS] = {0}, level = 0;
                        (void)AppBeat::take(bands, level, now);   // none: the bars fall
                        s_scenes->beat.feed(bands, level);
                        s_scenes->beat.compose(out);
                        return true;
                    }
                    const MediaPane::Scene sc = MediaPane::sceneFromName(!strcmp(s, "spectrum") ? "media" : s);
                    if (sc == MediaPane::Scene::Off) {
                        const MegaOpen::MusicViz::Kind k = MegaOpen::MusicViz::fromName(s);
                        if (strcmp(MegaOpen::MusicViz::name(k), s)) return false;   // a name the board does not know: nothing
                        MegaOpen::MusicViz* v = nullptr;
                        for (uint8_t i = 0; i < s_scenes->nViz && !v; ++i) if (s_scenes->viz[i].kind() == k) v = &s_scenes->viz[i];
                        if (!v) {
                            if (s_scenes->nViz >= Scenes::SLOTS) return false;
                            v = &s_scenes->viz[s_scenes->nViz++];
                            v->setKind(k);
                        }
                        // One feed a picture (MusicViz.h): pictures are made every pictureMs.
                        uint8_t bands[AppBeat::BANDS] = {0}, level = 0;
                        (void)AppBeat::take(bands, level, now);
                        v->feed(bands, level);
                        v->compose(out);
                        return true;
                    }
                    MediaPane* p = nullptr;
                    for (uint8_t i = 0; i < s_scenes->n && !p; ++i) if (s_scenes->of[i] == sc) p = &s_scenes->pane[i];
                    if (!p) {
                        if (s_scenes->n >= Scenes::SLOTS) return false;
                        s_scenes->of[s_scenes->n] = sc;
                        p = &s_scenes->pane[s_scenes->n++];
                        p->setScene(sc);
                        p->ensureSeeded();
                    }
                    p->setClockSecs(daySecs(now));
                    p->setHasTransport(g_media3.hasTransport());
                    p->setPlaying(g_media3.state() == MegaOpen::MediaScreen::State::Playing);
                    p->setProgress(g_media3.elapsed(), g_media3.duration());
                    p->step();
                    p->compose(out);
                    return true;
                }

                bool submit(const Call& c)
                {
                    PanelOps::Req r;
                    if (c.fn == Fn::HighlightItem) {
                        // PanelOps' own highlight: the same frame, in FIFO order
                        // after the menu screen (the library's coalescing would
                        // let it overtake the screen, which drops the highlight).
                        r.op = PanelOps::Op::Highlight;
                        r.u16 = (uint16_t)c.n[0];
                    } else {
                        r.op = PanelOps::Op::Screen;
                        r.img = reinterpret_cast<const uint8_t*>(&c);
                    }
                    r.deliberate = false;
                    r.yields = true;
                    r.epoch = s_holdSeq;
                    r.quiet = true;
                    const bool ok = s_d.ops->submit(r).result == affa::Result::Ok;
                    s_postedThisPass = true;
                    return ok;
                }

                void reset(uint32_t now)
                {
                    s_startMs = now;
                    s_textKnown = s_picKnown = s_bmpKnown = false;
                    s_textMs = s_picMs = s_capMs = 0;
                    s_popupArmed = false;
                }
            }

            bool profileOn() { return s_on; }

            bool profilePicture(int8_t dir)
            {
                if (!s_on || !Screens::placed()) return false;
                const Screen::Profile& p = Screens::staged().live().p;
                if (p.nPics > 1) {
                    s_picIdx = (uint8_t)((s_picIdx + p.nPics + (dir > 0 ? 1 : -1)) % p.nPics);
                    s_bmpKnown = false;
                    const char* name = p.pics[s_picIdx].name;
                    LOGI("ui", "picture %u/%u %s (knob)", (unsigned)s_picIdx + 1, (unsigned)p.nPics, name);
                } else {
                    LOGI("ui", "picture: %s has one", p.id);
                }
                return true;
            }

            bool profileScreen(const MegaOpen::PanelStatus& ps, uint32_t now, bool listenOnly, bool busy)
            {
                auto& st = Screens::staged();
                if (!Screens::placed()) return false;
                // The firmware's screen up: a profile of its id redraws it (ScreenStore).
                static uint8_t s_modeSeen = 0xFF;
                if (g_screenMode != s_modeSeen) {
                    s_modeSeen = g_screenMode;
                    Screens::setMode(Cfg::screenModeId(g_screenMode));
                }
                if (st.applyIfDirty()) {
                    const Screens::Active& a = st.live();
                    if (a.seq != s_seq) {
                        s_seq = a.seq;
                        if (a.on || s_on) screenChanged();   // the old screen's box down, everything again
                        s_on = a.on;
                        reset(now);
                        s_picIdx = 0;
                        LOGI("ui", "screen profile: %s", a.on ? a.p.id : "off (the firmware's screens)");
                    }
                }
                if (!s_on) return false;
                if (!s_work) {
                    void* m = PsHeap::malloc(sizeof(Work));
                    if (!m) return false;
                    s_work = new (m) Work();
                }
                Screen::Played& s_played = s_work->played;
                Screen::Calls& s_calls = s_work->calls;
                const Screen::Profile& p = st.live().p;
                if (!ps.carminat || !ps.synced || listenOnly || busy || glassHeld(now) || splashUp(now) ||
                    ps.failStreak >= kFailStreakTrip)
                    return true;

                const uint32_t t = now - s_startMs;
                const Screen::Ctx ctx = ctxNow();
                Screen::play(p, t, ctx, s_played, s_picIdx);
                // The popup after its `ms`: no longer part of the screen.
                if (s_popupArmed && p.popupMs && (int32_t)(now - s_popupEndMs) >= 0) s_played.popup = false;
                const Screen::Picture& pic0 = Screen::pictureOf(p, s_picIdx);
                const bool moving = Screen::moving(pic0);
                if (!s_bmpKnown || (moving && (uint32_t)(now - s_bmpMs) >= p.pictureMs)) {
                    Screen::picture(pic0, t, ctx, bits, nullptr, s_bmp);
                    s_bmpMs = now;
                    s_bmpKnown = true;
                }
                Screen::calls(p, s_played, s_bmp, s_calls);

                // The screen's text calls (the picture's apart), then the popup.
                uint32_t textSig = 2166136261u, picSig = 2166136261u, capSig = 2166136261u;
                const Call* pic = nullptr;
                for (uint8_t i = 0; i < s_calls.n; ++i) {
                    const Call& c = s_calls.call[i];
                    if (c.fn == Fn::ShowNavPicture) {
                        pic = &c;
                        picSig = fnv(fnv(fnv(picSig, c.bitmap, Screen::BITMAP), &c.n[0], 4), &c.n[1], 4);
                        capSig = c.s[0] ? fnv(capSig, c.s[0], strlen(c.s[0])) : capSig;
                    } else {
                        textSig = sigOf(c, textSig);
                    }
                }
                const bool refresh = (uint32_t)(now - s_textMs) >= p.refreshMs;
                if ((!s_textKnown || textSig != s_textSig || refresh) && (uint32_t)(now - s_textMs) >= p.textMs) {
                    if (MegaOpen::popupHolds(g_popupUntilMs, now) && !s_played.popup) return true;   // a key's popup: after it
                    bool all = true;
                    for (uint8_t i = 0; i < s_calls.n; ++i)
                        if (s_calls.call[i].fn != Fn::ShowNavPicture) all = submit(s_calls.call[i]) && all;
                    s_textMs = now;
                    if (all) { s_textSig = textSig; s_textKnown = true; }
                    if (s_played.popup && !s_popupArmed) {
                        s_popupArmed = true;
                        s_popupEndMs = now + p.popupMs;
                        if (p.popupMs) { g_popupUntilMs = now + p.popupMs; if (!g_popupUntilMs) g_popupUntilMs = 1; }
                    }
                    return true;
                }
                if (!pic) return true;
                const bool picRefresh = (uint32_t)(now - s_picMs) >= p.refreshMs;
                if ((!s_picKnown || picSig != s_picSig || picRefresh) && (uint32_t)(now - s_picMs) >= p.pictureMs) {
                    s_picMs = s_capMs = now;
                    if (submit(*pic)) { s_picSig = picSig; s_capSig = capSig; s_picKnown = true; }
                } else if (s_picKnown && capSig != s_capSig && (uint32_t)(now - s_capMs) >= p.textMs) {
                    Call u;
                    u.fn = Fn::UpdateNavPicture;
                    u.s[0] = pic->s[0];
                    u.ns = 1;
                    u.n[0] = pic->n[0];
                    u.n[1] = pic->n[1];
                    s_capMs = now;
                    if (submit(u)) s_capSig = capSig;
                }
                return true;
            }
        }
    }
}
#endif
