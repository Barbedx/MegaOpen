#pragma once
#include <stdint.h>
#include <string.h>
#include <stddef.h>

// The 48x48 graphic half of the now-playing screen, drawn on the device.
//
// AffaDisplay's showNavPicture() sends it as the OEM 0x1F1 transfer: 288 bytes,
// row-major, 6 bytes per row, MSB-first, bit 7 of byte 0 the top-left pixel.
//
// What shares the glass with it (measured on the panel):
//   setText (the single line)     -> shares. Text on its half, picture on ours.
//   showInfoMenu (the 3 rows)     -> shares. Same split.
//   showPopupText                 -> draws over the top of both.
//   showMenu / showFullscreenText -> full screen, covers the pane.
// The layer persists under a full-screen text and reappears after it, but is not
// visible meanwhile. Use a compatible layout: MediaScreen::Layout, sharesWithPane().
//
// Pure (no Arduino include, no allocation, no clock) so it runs on the host tests.
//
// The library borrows the bytes, it does not copy them: showNavPicture() hands
// the pointer to enqueueSplit(), so the buffer must stay valid and unchanged
// until the ticket completes. See the double buffer in main.cpp.
namespace MegaOpen
{
    class MediaPane {
    public:
        static constexpr uint16_t W      = 48;
        static constexpr uint16_t H      = 48;
        static constexpr uint16_t STRIDE = 6;
        static constexpr uint16_t BYTES  = STRIDE * H;   // 288, and the library agrees

        // Procedural scenes, not baked frames. One pane is 44 ACKed CAN frames,
        // so 3-5 fps at best: scenes lean on trails, peak-holds and sweeps.
        // Only Media shows real data.
        enum class Scene : uint8_t {
            Off = 0,   // an empty pane. The only "remove the layer" this panel has.
            Media,     // elapsed/remaining, spectrum, progress, transport — REAL DATA
            Vu,        // an arc, a swinging needle, a lagging peak pip
            Wave,      // a waveform scrolling one column per frame
            Clock,     // an analogue face with a second hand, on the panel's own time
            Stars,     // integer-perspective starfield
            Bounce,    // a box with a decaying trail
            Rings,     // three expanding circles
            // Names are what is stored, so a new carousel scene may go anywhere
            // before GMeter; GMeter and Custom stay last (the carousel wraps at
            // GMeter).
            Spiral,    // three arms turning, pure function of the frame counter
            Scope,     // a Lissajous figure, its ratio changing every 96 frames
            Rain,      // twelve columns of falling dashes, Matrix-style
            Radar,     // a sweep with a fading trail, and blips it lights as it passes
            Life,      // Conway's Life on a torus, reseeded when it dies down
            Tape,      // a cassette: reels turn while playing, tape wound by the position — REAL DATA
            Tunnel,    // nested squares rushing outward from a drifting centre
            GMeter,    // the car's lateral/longitudinal g (0x2A0): a dot, its trail, the peak — REAL DATA
            // Pictures, picked on purpose like Custom, not carousel stops (a
            // stop must move): from AffaDisplay's bench console (PaneImages.h).
            Tryzub,    // the Ukrainian tryzub, still
            TryzubClock, // a smaller tryzub with the board voltage ("13.4V") under it; with a track, its position, play/pause and progress — REAL DATA
            Renault,   // the Renault losange, still
            Cover,     // the track's cover from the head unit's app (AppMediaSource); Media until there is one — REAL DATA
            Custom,    // the owner's own 48x48 picture (POST /api/media bits=), still
            _Count
        };
        static constexpr uint8_t SCENE_COUNT = (uint8_t)Scene::_Count;

        // Carousel: every scene before GMeter but Off, in enum order,
        // wrapping. Custom stays out: a still picture the owner picks on
        // purpose, not a decoration to rotate through; GMeter likewise (most
        // boards have no car data, and it would show a dotted ring). The ui
        // task owns the timing (Cfg::Settings::paneCycleS).
        static Scene carouselNext(Scene s);

        // Moves on its own? Media stops when paused and settled, Custom never
        // moves; the caller skips identical frames.
        static bool animates(Scene s);
        // Shows real phone/head-unit data? Media, Tape's position, the Cover.
        static bool usesMedia(Scene s);
        // Moves on its own and draws no times or clock: what the street screen
        // keeps when there is no beat (the rest gives way to the VU there).
        static bool movesWithoutText(Scene s);

        // Stored by name, never by index.
        static const char* sceneName(Scene s);
        static const char* sceneTitle(Scene s);     // nullptr unless a non-word (VU); words: k.scene.*
        static Scene sceneFromName(const char* s);

        void setScene(Scene s) { _scene = (uint8_t)s < SCENE_COUNT ? s : Scene::Off; }
        Scene scene() const { return _scene; }
        bool on() const { return _scene != Scene::Off; }

        void setProgress(uint16_t elapsedSec, uint16_t durationSec) {
            _elapsed = elapsedSec; _duration = durationSec;
        }
        void setPlaying(bool p) { _playing = p; }

        // Seconds since midnight for the Clock scene: the header's HH:MM plus a
        // local second counter, not uptime.
        void setClockSecs(uint32_t s) { _clockSecs = s % 86400u; }
        // The board voltage for TryzubClock with no track, V x10 ("13.4V");
        // -1: never known ("--.-V"). The caller keeps the last known.
        void setVoltsX10(int16_t v) { _voltsX10 = v; }

        // False when the source has no play state or position (the Raise UART
        // head unit has neither): the pane then drops times, bar and glyph and
        // keeps only the spectrum.
        void setHasTransport(bool on) { _hasTransport = on; }

        // The Custom scene's picture, BYTES in the pane's own format, copied:
        // a copy of the pane (the web's Mirror, composing previews on httpd)
        // is then whole, with no pointer into the ui task's staging buffer
        // that the next apply swaps under it. Null draws dark.
        void setCustom(const uint8_t* bits)
        {
            if (bits) memcpy(_customBits, bits, BYTES);
            _custom = bits ? _customBits : nullptr;
        }
        // The Cover scene's picture, BYTES, copied as setCustom's. Null: no cover
        // for this track, and the scene draws the Media scene instead.
        void setCover(const uint8_t* bits)
        {
            if (bits) memcpy(_coverBits, bits, BYTES);
            _cover = bits ? _coverBits : nullptr;
        }
        bool hasCover() const { return _cover != nullptr; }
        // The cover's BYTES, null without one: a screen profile's `scene:cover` layer.
        const uint8_t* cover() const { return _cover; }

        // The G-meter's input, in milli-g, drawn as the force a driver feels:
        // a left turn pushes the dot right, braking up, speeding up down. Not
        // `fresh`: a still dotted ring, the trail
        // and the peak dropped. Fresh: the dot moves; the ring is solid when
        // `verified` and dotted when not (the "?" of the text rows: real bus
        // data whose decode no car has confirmed yet). Each fresh call is one
        // trail point (the ui task calls once per image, ~2/s); the peak is
        // held PEAK_MS of nowMs.
        void setAccel(int16_t latMg, int16_t longMg, bool fresh, bool verified, uint32_t nowMs);
        // accel_long is m/s² x100; the meter works in milli-g.
        static int32_t mgFromMs2x100(int32_t v) { return v * 1000 / 981; }
        // 0x2A0's signs are not in the matrix; assumed ISO 8855 (Bosch ESP):
        // + lateral = accelerating to the LEFT (a left turn), + longitudinal =
        // speeding up. The felt force is the opposite of the acceleration, so
        // + lateral draws right and + longitudinal draws down (screen y grows
        // down). A car check that disagrees flips one of these
        // (docs/car-test-can-signals.md: a steady left turn, then hard braking).
        static constexpr int8_t   G_LAT_SIGN  = 1;    // +1: + lateral draws right
        static constexpr int8_t   G_LONG_SIGN = 1;    // +1: + longitudinal draws down
        static constexpr int16_t  G_FULL_MG = 1000;   // the dot's reach, G_R px
        static constexpr int8_t   G_R       = 22;
        static constexpr uint32_t PEAK_MS   = 3000;

        // BYTES as 2*BYTES lowercase hex characters plus NUL, and back. fromHex
        // takes exactly 2*BYTES hex digits (either case) and nothing more; it
        // writes `out` only when the whole string is valid, and `out` may be
        // null to validate alone.
        static void toHex(const uint8_t* bits, char* out);
        static bool fromHex(const char* hex, uint8_t* out);
        bool hasTransport() const { return _hasTransport; }

        // Advance by one frame. Not wall-clock driven (unlike MediaScreen): the
        // random walks have no "correct position now", so one transfer = one frame.
        void step();

        // Draw into `out` (at least BYTES). Pure: same state, same bytes.
        void compose(uint8_t* out) const;

        // ---- primitives, public so a new scene is a function and not a fork ---
        static void clear(uint8_t* b);
        static void px(uint8_t* b, int x, int y);
        static void hline(uint8_t* b, int x0, int x1, int y);
        static void vline(uint8_t* b, int x, int y0, int y1);
        static void rect(uint8_t* b, int x0, int y0, int x1, int y1, bool fill);
        static void line(uint8_t* b, int x0, int y0, int x1, int y1);
        static void circle(uint8_t* b, int cx, int cy, int r);
        // sin/cos * 1024, integer, one-degree resolution: a 91-entry quadrant
        // table, no libm.
        static int isin(int deg);
        static int icos(int deg) { return isin(deg + 90); }

        // "M:SS" / "MM:SS" left-aligned at x; saturates at 99:59.
        static void timeAt(uint8_t* b, int x, int y, uint32_t secs);
        // Columns timeAt() will occupy, for right-aligning or dropping a field.
        static uint8_t timeWidth(uint32_t secs);

    private:
        // 5x7 font: digits and colon only. One byte per row, top five bits.
        struct Glyph { uint8_t r[7]; };
        static const Glyph kDigits[10];
        static const Glyph kColon;
        static const Glyph kDot, kDash, kVolt;   // TryzubClock's "13.4V"

        static void glyph(uint8_t* b, const Glyph& g, int x, int y);

        // One per Scene.
        void drawMedia(uint8_t* b) const;
        void drawVu(uint8_t* b) const;
        void drawWave(uint8_t* b) const;
        void drawClock(uint8_t* b) const;
        void drawTryzubClock(uint8_t* b) const;
        void drawStars(uint8_t* b) const;
        void drawBounce(uint8_t* b) const;
        void drawRings(uint8_t* b) const;
        void drawSpiral(uint8_t* b) const;
        void drawScope(uint8_t* b) const;
        void drawRain(uint8_t* b) const;
        void drawRadar(uint8_t* b) const;
        void drawLife(uint8_t* b) const;
        void drawTape(uint8_t* b) const;
        void drawTunnel(uint8_t* b) const;
        void drawGMeter(uint8_t* b) const;

        // The spectrum is fake: there is no audio (AMS sends metadata, the head
        // unit sends text). A per-bar random walk with decaying peaks.
        // Deterministic (xorshift32, fixed seed) for the host tests.
        static constexpr uint8_t kBars   = 8;
        static constexpr uint8_t kBarMax = 21;
        uint8_t  _h[kBars]    = {4, 9, 14, 11, 7, 12, 6, 3};
        uint8_t  _peak[kBars] = {0};
        uint32_t _rng = 0x1F1A5EED;
        uint32_t next();

        // ---- the decorative scenes' state ------------------------------------
        // All resident (no union) so a scene resumes mid-motion.
        int16_t  _vuAngle = 0, _vuTarget = 0, _vuPeak = 0;

        uint8_t  _wave[W] = {0};        // one height per column, shifted left per frame
        int16_t  _wavePhase = 0;

        // Zero-initialised so an unseeded compose() is safe (the web preview can
        // compose before any step). drawStars() skips _sz == 0 (divide by zero).
        static constexpr uint8_t kStars = 28;
        int16_t  _sx[kStars] = {0}, _sy[kStars] = {0}, _sz[kStars] = {0};
        bool     _seeded = false;
        void seedStar(uint8_t i, bool anywhere);

        int8_t   _bx = 8, _by = 8, _bdx = 3, _bdy = 2;
        uint8_t  _bn = 0;
        int8_t   _btx[8] = {0}, _bty[8] = {0};

        // Rain: head row, tail length and fall speed per column.
        static constexpr uint8_t kDrops = 12;
        int8_t   _ry[kDrops] = {0};
        uint8_t  _rl[kDrops] = {0}, _rv[kDrops] = {0};
        void seedDrop(uint8_t i, bool anywhere);

        // Radar: fixed blips in polar form (half-degrees, radius), lit for a
        // third of a turn after the sweep passes.
        static constexpr uint8_t kBlips = 5;
        uint8_t  _bla[kBlips] = {0}, _blr[kBlips] = {0};

        // Life: cells packed like the pane, so compose() is a memcpy. Reseeded
        // on collapse or after kLifeMaxAge frames (a torus this small settles
        // into blinkers within a minute).
        static constexpr uint16_t kLifeMaxAge = 160;
        static constexpr uint16_t kLifeMinPop = 24;
        uint8_t  _life[BYTES] = {0};
        uint16_t _lifeAge = 0;
        void seedLife();
        static bool lit(const uint8_t* b, int x, int y);

        uint32_t _frame = 0;            // Rings, and anything else counting frames
        uint32_t _tapeTurn = 0;         // Tape's reels: frames spent playing

        const uint8_t* _custom = nullptr;   // Scene::Custom: _customBits, or null
        uint8_t        _customBits[BYTES] = {0};
        const uint8_t* _cover = nullptr;    // Scene::Cover: _coverBits, or null
        uint8_t        _coverBits[BYTES] = {0};

        // GMeter: pixel offsets from the centre, newest first; the peak.
        static constexpr uint8_t kGTrail = 6;
        int8_t   _gx[kGTrail] = {0}, _gy[kGTrail] = {0};
        uint8_t  _gn = 0, _gSeq = 0;
        bool     _gLive = false, _gVerified = false, _gHavePeak = false;
        int8_t   _gpx = 0, _gpy = 0;
        int32_t  _gpMag = 0;
        uint32_t _gpMs = 0;

        Scene    _scene    = Scene::Off;
        bool     _playing  = false;
        bool     _hasTransport = true;
        uint16_t _elapsed  = 0, _duration = 0;
        uint32_t _clockSecs = 0;
        int16_t  _voltsX10 = -1;

    public:
        // Seeds the decorative scenes (wave at mid-height, stars spread in
        // depth). step() calls it on first use; public so setup() can pay at boot.
        void ensureSeeded();
    };
}
