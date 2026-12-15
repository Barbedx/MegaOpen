#pragma once
#include <stdint.h>
#include <string.h>
#include "display/PaneArt.h"

// Pictures in time with the music for the 48x48 pane (the street screen's
// BEAT picture): the level and eight bands Companion hears (media/AppBeat.h,
// AppBeat::take) go in once a picture, a 288-byte picture in the pane's own
// format comes out (row-major, 6 bytes a row, MSB-first).
//
// The wire sets the pace, not this class: one picture is 44 frames on 0x1F1,
// each answered by the panel's flow control (block size 1) and a final 74,
// ~89 frames, ~11 kbit; the car's logs deliver 7.9-8.6 a second, i.e. ~95
// kbit/s, a fifth of the panel's 500 kbit/s. So: one feed() per picture the
// wire took, never on a timer of its own, and nothing here needs more than
// ~8 pictures a second to look right (trails, decays, one step a picture).
// The caller may skip a picture identical to the last (silence settles).
//
// Pure: no Arduino, no allocation, no clock, no float; integer maths only, so
// the host test, the firmware and a WebAssembly build draw the same bits.
// One instance is ~2.5 kB (Fire's heat map), keep it static.
namespace MegaOpen
{
    class MusicViz {
    public:
        static constexpr uint8_t  W = 48, H = 48, STRIDE = 6;
        static constexpr uint16_t BYTES = 288;
        static constexpr uint8_t  BANDS = 8;

        // Stored by name (name()/fromName()), never by index.
        enum class Kind : uint8_t {
            Scope,      // an oscilloscope: the bands as a wave, its last trace dotted behind it
            Ring,       // a closed ring, its radius the bands round the circle, turning; a core that kicks
            Fire,       // flames fed by the bands from below, a flare on the beat
            Warp,       // a starfield flying at you, faster with the level, streaks on the beat
            Waterfall,  // a spectrogram: the bands as a dithered row, scrolling down
            Pulse,      // a core that swells with the level, a ring sent out on each beat
            Fireworks,  // a burst on each beat, sparks falling under gravity
            Abduction,  // the saucer and the cow: the beam with the level, the cow up a step a beat
            _Count
        };
        static constexpr uint8_t KIND_COUNT = (uint8_t)Kind::_Count;

        static const char* name(Kind k)
        {
            static const char* const n[KIND_COUNT] = {"scope", "ring", "fire", "warp", "waterfall", "pulse", "fireworks", "abduction"};
            return (uint8_t)k < KIND_COUNT ? n[(uint8_t)k] : "scope";
        }
        // Unknown or null: Scope.
        static Kind fromName(const char* s)
        {
            for (uint8_t i = 0; s && i < KIND_COUNT; ++i) if (!strcmp(s, name((Kind)i))) return (Kind)i;
            return Kind::Scope;
        }

        MusicViz() { setKind(Kind::Scope); }

        // A new kind starts from nothing (and the same seed, so a test is repeatable).
        void setKind(Kind k)
        {
            const Kind kk = (uint8_t)k < KIND_COUNT ? k : Kind::Scope;
            memset((void*)this, 0, sizeof(*this));
            _kind = kk;
            _rng = 0x2545F491u;
            _sinceBeat = 255;
            for (uint8_t i = 0; i < W; ++i) _prevY[i] = H / 2;
            if (_kind == Kind::Warp) for (uint8_t i = 0; i < STARS; ++i) newStar(_star[i], true);
            if (_kind == Kind::Abduction) _cowLift = 0;
        }
        Kind kind() const { return _kind; }

        // One picture's worth: the bands (0..255, low to high) and the level
        // (0..255), the loudest since the last picture. Advances the state.
        void feed(const uint8_t* bands, uint8_t level)
        {
            // Auto-gain: the bands over their slowly falling peak (floor 64), so a
            // quiet track fills the picture as a loud one does.
            uint8_t m = 0;
            for (uint8_t i = 0; i < BANDS; ++i) if (bands && bands[i] > m) m = bands[i];
            _peak = _peak - (_peak >> 5);
            if (((uint16_t)m << 4) > _peak) _peak = (uint16_t)m << 4;
            const uint16_t ref = (_peak >> 4) < 64 ? 64 : (_peak >> 4);
            for (uint8_t i = 0; i < BANDS; ++i) {
                const uint16_t v = bands ? (uint16_t)((uint32_t)bands[i] * 255 / ref) : 0;
                _b[i] = (uint8_t)(v > 255 ? 255 : v);
            }
            _level = level;
            detectBeat();
            ++_t;
            switch (_kind) {
                case Kind::Scope:     break;
                case Kind::Ring:      _rot = (uint8_t)(_rot + 2 + (_level >> 6)); break;
                case Kind::Fire:      stepFire(); stepFire(); break;
                case Kind::Warp:      stepWarp(); break;
                case Kind::Waterfall: stepWaterfall(); break;
                case Kind::Pulse:     stepPulse(); break;
                case Kind::Fireworks: stepFireworks(); break;
                case Kind::Abduction: stepAbduction(); break;
                default: break;
            }
        }

        // The picture, BYTES. Scope keeps its last trace, so compose once a feed.
        void compose(uint8_t* out)
        {
            memset(out, 0, BYTES);
            switch (_kind) {
                case Kind::Scope:     drawScope(out); break;
                case Kind::Ring:      drawRing(out); break;
                case Kind::Fire:      drawFire(out); break;
                case Kind::Warp:      drawWarp(out); break;
                case Kind::Waterfall: memcpy(out, _fall, BYTES); break;
                case Kind::Pulse:     drawPulse(out); break;
                case Kind::Fireworks: drawFireworks(out); break;
                case Kind::Abduction: drawAbduction(out); break;
                default: break;
            }
        }

        bool beat() const { return _beat; }       // the last feed was a beat
        uint8_t punch() const { return _punch; }  // 255 on a beat, decaying
        uint32_t beats() const { return _beats; }

        // ---- helpers, public for the tests ----
        // sin of a (256 = a full turn), -127..127.
        static int8_t isin(uint8_t a)
        {
            static const uint8_t q[65] = {0, 3, 6, 9, 12, 16, 19, 22, 25, 28, 31, 34, 37, 40, 43, 46, 49, 51, 54, 57, 60, 63,
                65, 68, 71, 73, 76, 78, 81, 83, 85, 88, 90, 92, 94, 96, 98, 100, 102, 104, 106, 107, 109, 111, 112, 113, 115,
                116, 117, 118, 120, 121, 122, 122, 123, 124, 125, 125, 126, 126, 126, 127, 127, 127, 127};
            const uint8_t i = a & 63;
            const uint8_t v = (a & 64) ? q[64 - i] : q[i];
            return (a & 128) ? (int8_t)-(int)v : (int8_t)v;
        }
        static int8_t icos(uint8_t a) { return isin((uint8_t)(a + 64)); }
        // 4x4 ordered dither threshold, 0..15
        static uint8_t bayer(int x, int y)
        {
            static const uint8_t m[16] = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};
            return m[((y & 3) << 2) | (x & 3)];
        }
        static void px(uint8_t* b, int x, int y, bool on = true)
        {
            if (x < 0 || y < 0 || x >= W || y >= H) return;
            const uint8_t m = (uint8_t)(0x80 >> (x & 7));
            if (on) b[y * STRIDE + (x >> 3)] |= m; else b[y * STRIDE + (x >> 3)] &= (uint8_t)~m;
        }
        static bool get(const uint8_t* b, int x, int y)
        {
            return x >= 0 && y >= 0 && x < W && y < H && (b[y * STRIDE + (x >> 3)] >> (7 - (x & 7))) & 1;
        }
        // Bresenham; `dot` lights every other pixel (a fainter line).
        static void line(uint8_t* b, int x0, int y0, int x1, int y1, bool dot = false)
        {
            const int dx = x1 > x0 ? x1 - x0 : x0 - x1, sx = x0 < x1 ? 1 : -1;
            const int dy = y1 > y0 ? y0 - y1 : y1 - y0, sy = y0 < y1 ? 1 : -1;
            int err = dx + dy, n = 0;
            for (int guard = 0; guard < 256; ++guard) {
                if (!dot || !(n++ & 1)) px(b, x0, y0);
                if (x0 == x1 && y0 == y1) break;
                const int e2 = 2 * err;
                if (e2 >= dy) { err += dy; x0 += sx; }
                if (e2 <= dx) { err += dx; y0 += sy; }
            }
        }
        // Midpoint circle outline; `dot` every other step.
        static void circle(uint8_t* b, int cx, int cy, int r, bool dot = false)
        {
            if (r < 0) return;
            if (r == 0) { px(b, cx, cy); return; }
            int x = r, y = 0, e = 1 - r, n = 0;
            while (x >= y) {
                if (!dot || !(n++ & 1)) {
                    px(b, cx + x, cy + y); px(b, cx + y, cy + x); px(b, cx - y, cy + x); px(b, cx - x, cy + y);
                    px(b, cx - x, cy - y); px(b, cx - y, cy - x); px(b, cx + y, cy - x); px(b, cx + x, cy - y);
                }
                ++y;
                if (e < 0) e += 2 * y + 1; else { --x; e += 2 * (y - x) + 1; }
            }
        }
        static void disc(uint8_t* b, int cx, int cy, int r, bool on = true)
        {
            for (int y = -r; y <= r; ++y) for (int x = -r; x <= r; ++x)
                if (x * x + y * y <= r * r + r) px(b, cx + x, cy + y, on);
        }
        // A sprite at (x, y): its mask's pixels take its bits, the rest untouched.
        static void sprite(uint8_t* b, const PaneArt::Sprite& s, int x, int y)
        {
            for (int j = 0; j < s.h; ++j) for (int i = 0; i < s.w; ++i) {
                const uint8_t m = (uint8_t)(0x80 >> (i & 7));
                const int k = j * s.stride + (i >> 3);
                if (s.mask[k] & m) px(b, x + i, y + j, (s.bits[k] & m) != 0);
            }
        }
        // The band under column x of a 48-wide row, interpolated, 0..255.
        uint8_t bandAt(int x) const
        {
            const int p = x * (BANDS - 1) * 16 / (W - 1);        // 0..112, 16 a band
            const int i = p >> 4, f = p & 15;
            const int a = _b[i], c = _b[i + 1 < BANDS ? i + 1 : i];
            return (uint8_t)(a + (c - a) * f / 16);
        }

    private:
        static constexpr uint8_t STARS = 40, SPARKS = 64, RINGS = 6;
        struct Star  { int16_t x, y; uint8_t z; int8_t sx, sy; };   // sx/sy: last screen point, -1 none
        struct Spark { int16_t x, y, vx, vy; uint8_t life; };        // 1/16 px
        struct Wave  { uint8_t r, on; };

        uint32_t rnd()
        {
            _rng ^= _rng << 13; _rng ^= _rng >> 17; _rng ^= _rng << 5;
            return _rng;
        }

        // A beat: the bass (with a share of the level) rising, well above its
        // running mean, and not within two pictures (~250 ms) of the last. The
        // rise keeps a steady tone (or the mean still catching up) quiet.
        void detectBeat()
        {
            const uint16_t bass = (uint16_t)(((_b[0] > _b[1] ? _b[0] : _b[1]) * 3 + _level) / 4);
            const uint16_t mean = (uint16_t)(_mean >> 4);
            _beat = bass > 40 && bass > _lastBass + 16 && bass * 4 > mean * 5 + 48 && _sinceBeat >= 2;
            _lastBass = bass;
            _mean = _mean - (_mean >> 3) + ((uint32_t)bass << 1);    // EMA, 1/8, x16
            _punch = _beat ? 255 : (uint8_t)(_punch * 5 / 8);
            if (_beat) { _sinceBeat = 0; ++_beats; } else if (_sinceBeat < 255) ++_sinceBeat;
        }

        // ---- Scope ----
        void drawScope(uint8_t* b)
        {
            for (int x = 1; x < W; ++x) line(b, x - 1, _prevY[x - 1], x, _prevY[x], true);
            const uint8_t ph = (uint8_t)(_t * 23);
            uint8_t y[W];
            for (int x = 0; x < W; ++x) {
                int s = 0;
                for (int k = 0; k < 4; ++k) {
                    const int amp = (_b[k * 2] + _b[k * 2 + 1]) / 2;   // 0..255
                    s += amp * isin((uint8_t)(ph * (k + 1) + x * (5 + 7 * k))) / (k + 2);
                }
                int v = H / 2 - s * (10 + (_punch >> 5)) / (127 * 160);
                v = v < 1 ? 1 : v > H - 2 ? H - 2 : v;
                y[x] = (uint8_t)v;
            }
            for (int x = 1; x < W; ++x) {
                line(b, x - 1, y[x - 1], x, y[x]);
                if (_punch > 120) line(b, x - 1, y[x - 1] + 1, x, y[x] + 1);
            }
            memcpy(_prevY, y, W);
        }

        // ---- Ring ----
        void drawRing(uint8_t* b) const
        {
            constexpr int N = 32;
            int fx = 0, fy = 0, lx = 0, ly = 0;
            for (int i = 0; i <= N; ++i) {
                const int j = i % N, m = j < N / 2 ? j : N - 1 - j;      // mirrored: low bands top and bottom
                const int band = bandAtIdx(m * (BANDS - 1) * 16 / (N / 2 - 1));
                const int r = 9 + (_punch >> 5) + band * 13 / 255;
                const uint8_t a = (uint8_t)(j * 256 / N + _rot);
                const int x = 24 + r * icos(a) / 127, y = 24 + r * isin(a) / 127;
                if (i) line(b, lx, ly, x, y); else { fx = x; fy = y; }
                lx = x; ly = y;
                if (i < N && (i & 1)) px(b, 24 + (r + 3) * icos(a) / 127, 24 + (r + 3) * isin(a) / 127);
            }
            (void)fx; (void)fy;
            const int core = 2 + (_level >> 6) + (_punch >> 6);
            disc(b, 24, 24, core);
            if (_punch > 150) circle(b, 24, 24, core + 3, true);
        }
        int bandAtIdx(int p) const     // p: 0..112, 16 a band
        {
            const int i = p >> 4, f = p & 15;
            const int a = _b[i], c = _b[i + 1 < BANDS ? i + 1 : i];
            return a + (c - a) * f / 16;
        }

        // ---- Fire ----
        void stepFire()
        {
            uint8_t* bottom = _heat + (H + 1) * W;
            for (int x = 0; x < W; ++x) {
                const int band = bandAt(x);
                int v = band * (int)(128 + (rnd() & 127)) / 255 + (_punch >> 2);
                bottom[x] = (uint8_t)(v > 255 ? 255 : v);
                _heat[H * W + x] = (uint8_t)((bottom[x] + _heat[H * W + x]) / 2);
            }
            for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x) {
                const int xl = x ? x - 1 : x, xr = x < W - 1 ? x + 1 : x;
                const uint8_t* r1 = _heat + (y + 1) * W;
                const uint8_t* r2 = _heat + (y + 2 <= H + 1 ? y + 2 : H + 1) * W;
                int v = (r1[xl] + r1[x] + r1[xr] + r2[x]) / 4 - (int)(rnd() % 5) - 2;
                _heat[y * W + x] = (uint8_t)(v < 0 ? 0 : v);
            }
        }
        void drawFire(uint8_t* b) const
        {
            for (int y = 0; y < H; ++y) for (int x = 0; x < W; ++x)
                if (_heat[y * W + x] > bayer(x, y) * 13 + 12) px(b, x, y);
        }

        // ---- Warp ----
        void newStar(Star& s, bool anyDepth)
        {
            do { s.x = (int16_t)((int)(rnd() % 256) - 128); s.y = (int16_t)((int)(rnd() % 256) - 128); } while (s.x > -6 && s.x < 6 && s.y > -6 && s.y < 6);
            s.z = anyDepth ? (uint8_t)(16 + rnd() % 240) : 255;
            s.sx = s.sy = -1;
        }
        void stepWarp()
        {
            const int speed = 3 + (_level >> 4) + (_punch >> 3);
            for (uint8_t i = 0; i < STARS; ++i) {
                Star& s = _star[i];
                s.sx = s.z ? (int8_t)clampS(24 + s.x * 24 / (int)s.z) : -1;
                s.sy = s.z ? (int8_t)clampS(24 + s.y * 24 / (int)s.z) : -1;
                if ((int)s.z <= speed + 8) { newStar(s, false); continue; }
                s.z = (uint8_t)(s.z - speed);
            }
        }
        static int clampS(int v) { return v < -1 ? -1 : v > 100 ? 100 : v; }
        void drawWarp(uint8_t* b) const
        {
            for (uint8_t i = 0; i < STARS; ++i) {
                const Star& s = _star[i];
                const int x = 24 + s.x * 24 / (int)s.z, y = 24 + s.y * 24 / (int)s.z;
                if (s.sx >= 0 && s.sy >= 0 && (_punch > 100 || s.z < 70)) line(b, s.sx, s.sy, x, y);
                else px(b, x, y);
                if (s.z < 50) px(b, x + 1, y);
            }
        }

        // ---- Waterfall ----
        void stepWaterfall()
        {
            memmove(_fall + STRIDE, _fall, BYTES - STRIDE);
            memset(_fall, 0, STRIDE);
            for (int x = 0; x < W; ++x) {
                const int a = bandAt(x) < 64 ? 0 : (bandAt(x) - 64) * 4 / 3, v = a * a / 255 + (_punch >> 3);   // floor and square: the loud bands stand out
                if (v > bayer(x, _t) * 16 + 8) px(_fall, x, 0);
            }
        }

        // ---- Pulse ----
        void stepPulse()
        {
            for (uint8_t i = 0; i < RINGS; ++i) if (_ring[i].on) {
                _ring[i].r = (uint8_t)(_ring[i].r + 3);
                if (_ring[i].r > 36) _ring[i].on = 0;
            }
            if (_beat) for (uint8_t i = 0; i < RINGS; ++i) if (!_ring[i].on) { _ring[i] = {(uint8_t)(6 + (_level >> 5)), 1}; break; }
        }
        void drawPulse(uint8_t* b) const
        {
            for (uint8_t i = 0; i < RINGS; ++i) if (_ring[i].on) {
                circle(b, 24, 24, _ring[i].r, _ring[i].r > 20);
                if (_ring[i].r < 14) circle(b, 24, 24, _ring[i].r + 1);
            }
            const int core = 3 + _level * 7 / 255 + (_punch >> 6);
            disc(b, 24, 24, core);
            disc(b, 24, 24, core > 4 ? core - 3 : 0, false);   // a ring core, its hole the treble
            if (_b[6] + _b[7] > 200) disc(b, 24, 24, 1);
            // eight beads round it, one a band
            for (uint8_t i = 0; i < BANDS; ++i) {
                const uint8_t a = (uint8_t)(i * 32 + _t);
                const int r = core + 4 + _b[i] * 8 / 255;
                px(b, 24 + r * icos(a) / 127, 24 + r * isin(a) / 127);
                px(b, 25 + r * icos(a) / 127, 24 + r * isin(a) / 127);
            }
        }

        // ---- Fireworks ----
        void stepFireworks()
        {
            for (uint8_t i = 0; i < SPARKS; ++i) {
                Spark& s = _spark[i];
                if (!s.life) continue;
                s.x = (int16_t)(s.x + s.vx); s.y = (int16_t)(s.y + s.vy);
                s.vy = (int16_t)(s.vy + 3);                       // gravity
                s.vx = (int16_t)(s.vx * 7 / 8); s.vy = (int16_t)(s.vy * 15 / 16);
                --s.life;
                if (s.y >= H * 16 || s.x < 0 || s.x >= W * 16) s.life = 0;
            }
            if (!_beat) return;
            const int cx = (int)(8 + rnd() % 32) * 16, cy = (int)(6 + rnd() % 20) * 16;
            const int speed = 36 + (_level >> 2);
            const uint8_t turn = (uint8_t)rnd();
            uint8_t n = 0;
            for (uint8_t i = 0; i < SPARKS && n < 24; ++i) {
                Spark& s = _spark[i];
                if (s.life) continue;
                const uint8_t a = (uint8_t)(turn + n * 32 / 3);
                const int sp = speed * (n & 1 ? 3 : 4) / 4;
                s = {(int16_t)cx, (int16_t)cy, (int16_t)(sp * icos(a) / 127), (int16_t)(sp * isin(a) / 127), (uint8_t)(10 + rnd() % 6)};
                ++n;
            }
        }
        void drawFireworks(uint8_t* b) const
        {
            for (uint8_t i = 0; i < SPARKS; ++i) {
                const Spark& s = _spark[i];
                if (!s.life) continue;
                const int x = s.x >> 4, y = s.y >> 4;
                if (s.life > 4 || (s.life & 1)) px(b, x, y);
                if (s.life > 5) line(b, x, y, (s.x - s.vx) >> 4, (s.y - s.vy) >> 4);
            }
            // the ground, its glow the bass
            for (int x = 0; x < W; ++x) if (bandAt(x) > 30 + bayer(x, 1) * 12) px(b, x, H - 1);
        }

        // ---- Abduction ----
        // The cow climbs a step on each beat while the beam is on and slips
        // back slowly between; at the saucer it is gone, the beam rests, and a
        // new cow comes down to graze.
        static constexpr int GROUND = 45, COW_TOP = 9;
        void stepAbduction()
        {
            const bool beam = _level > 50;
            if (_gone) { if (++_gone > 8) { _gone = 0; _cowLift = 0; } return; }
            if (beam && _beat) _cowLift = (uint8_t)(_cowLift + 2);
            else if (beam && !(_t & 3)) ++_cowLift;                // and floats up between
            else if (!beam && _cowLift && (_t & 1)) --_cowLift;
            if (GROUND - PaneArt::kCow.h - _cowLift <= COW_TOP) { _gone = 1; _cowLift = 0; }
        }
        void drawAbduction(uint8_t* b) const
        {
            static const uint8_t stars[][2] = {{3, 3}, {9, 6}, {5, 12}, {14, 2}, {40, 3}, {44, 9}, {36, 1}, {46, 15}, {2, 19}, {43, 20}};
            for (uint8_t i = 0; i < sizeof(stars) / 2; ++i) if (((_t >> 1) + i) % 5) px(b, stars[i][0], stars[i][1]);
            const int bob = isin((uint8_t)(_t * 16)) / 64;              // -1..1
            const int ux = (W - PaneArt::kUfo.w) / 2, uy = 2 + bob;
            const bool beam = _level > 50 && !_gone;
            if (beam) {
                const int top = uy + PaneArt::kUfo.h, lvl = 2 + (_level >> 5) + (_punch >> 6);   // dither 3..13 of 16
                for (int y = top; y <= GROUND; ++y) {
                    const int half = 6 + (y - top) * 11 / (GROUND - top);
                    for (int x = 24 - half; x <= 24 + half; ++x) if (bayer(x, y + _t) < lvl && bayer(x, y + _t) < 7) px(b, x, y);
                    if (!((y + _t) & 1)) { px(b, 24 - half, y); px(b, 24 + half, y); }
                }
            }
            sprite(b, PaneArt::kUfo, ux, uy);
            if (beam || ((_t >> 2) & 1)) px(b, ux + PaneArt::kUfo.w / 2, uy + PaneArt::kUfo.h);   // the saucer's light
            if (!_gone) {
                // a cow on the ground grazes: its head dips every other second
                const int cy = GROUND - PaneArt::kCow.h - _cowLift;
                sprite(b, PaneArt::kCow, 9, cy);
                if (!_cowLift && ((_t >> 3) & 1)) { px(b, 10, cy + 8); px(b, 9, cy + 9); }
            }
            for (int x = 0; x < W; ++x) px(b, x, GROUND + 1);
            static const uint8_t tufts[4] = {2, 5, 41, 45};
            for (uint8_t x : tufts) { px(b, x, GROUND); px(b, x + 1, GROUND - 1); }
        }

        Kind     _kind;
        uint32_t _rng;
        uint32_t _t;
        uint8_t  _b[BANDS];
        uint8_t  _level;
        uint16_t _peak;
        bool     _beat;
        uint8_t  _punch;
        uint8_t  _sinceBeat;
        uint32_t _mean;
        uint16_t _lastBass;
        uint32_t _beats;
        uint8_t  _rot;
        uint8_t  _prevY[W];
        // One kind runs at a time: its state shares the space (setKind clears it).
        union {
            uint8_t  _heat[(H + 2) * W];    // Fire
            uint8_t  _fall[BYTES];          // Waterfall
            Star     _star[STARS];          // Warp
            Wave     _ring[RINGS];          // Pulse
            Spark    _spark[SPARKS];        // Fireworks
        };
        uint8_t  _cowLift;
        uint8_t  _gone;
    };
}
