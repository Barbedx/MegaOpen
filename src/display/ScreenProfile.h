#pragma once
#include <stddef.h>
#include <stdint.h>
#include <ArduinoJson.h>
#include <AffaDisplay.h>
#include "../vehicle/Signals.h"

// A screen profile of docs/screen-profile.md (schema 1): one AFFA3 panel
// screen as data, made in the screen editor (web/preview, feat/screen-editor)
// and drawn here with AffaDisplay. The editor's rules, ported line for line
// so the same profile on the same values gives the same frames:
//
//   check()    web/preview/schema-check.js against the embedded schema
//              (docs/screen-profile.schema.json, byte for byte: test_screens)
//   play()     web/preview/modes.js play(): placeholders (signals.js
//              resolve), the animation window, blink
//   calls()    web/preview/modes.js MODES[].calls: which library calls, with
//              which arguments (affa-bytes.js field(): {XX} -> a raw byte)
//   picture()  affa-bytes.js picCalls(): the layers blended into 288 bytes
//   apply()    tools/affa_wasm/affa_bytes.cpp: one call on the library
//
// Text is counted as the editor counts it, in UTF-16 units (a JS string's
// length), and a raw byte {XX} is one cell of the animation. test_screens
// holds the editor's own frames (tools/screen_vectors.mjs) against apply().
//
// Pure (no Arduino): native-tested.
namespace MegaOpen
{
    namespace Screen
    {
        // Schema 2 (docs/screen-profile-2.md) is schema 1 plus a set of
        // pictures, gen:tiles, open scene and bitmap names, {media.dur}: a
        // file of either is read, by its `schema`.
        constexpr int SCHEMA = 2;
        constexpr uint8_t MAX_LINES  = 10;
        constexpr uint8_t MAX_LAYERS = 8;
        constexpr uint8_t MAX_PICTURES = 8;
        constexpr uint8_t MAX_TILES = 6;
        constexpr uint16_t BITMAP    = 288;
        // A field of the file in UTF-8: its maxLength in UTF-16 units, three
        // bytes a unit at most, and the NUL.
        constexpr size_t utf8Cap(size_t units) { return units * 3 + 1; }

        enum class Mode : uint8_t { Text, Street, Info, Box, Full, MsgBox, Menu, List, Speller, Code, Clock, _Count };
        enum class Anim : uint8_t { Static, Left, Right, Ping };
        enum class Blend : uint8_t { Copy, Or, Xor, And };

        const char* modeId(Mode m);

        struct Line {
            char     text[utf8Cap(96)] = {0};
            Anim     anim = Anim::Static;
            uint16_t stepMs = 700, leadMs = 1200, blinkMs = 500;
            bool     blink = false;
        };

        struct Layer {
            char  src[24] = {0};      // as written; "raw:" alone for a raw one (its bits below)
            Blend blend = Blend::Or;
            bool  raw = false;
            uint8_t bits[BITMAP] = {0};
            // gen:tiles (schema 2): the pairs, TilePane::Icon and the text
            // with its placeholders.
            struct TileSpec { uint8_t icon = 0; char text[utf8Cap(24)] = {0}; };
            uint8_t  nTiles = 0;
            TileSpec tiles[MAX_TILES];
        };

        // The mode's fields with the editor's defaults under them (modes.js
        // defaults(m), then Object.assign with the profile's options).
        struct Options {
            uint8_t iconMask = 0x55;           // text: modes.js iconMask()
            uint8_t source = 0xFF;             // text
            uint8_t format = 0x60;             // text
            char    prefix[utf8Cap(14)] = {0}; // street
            int8_t  selected = 0;              // info, menu, list, msgbox
            bool    guidance = false;          // box: header "guidance"
            char    title[utf8Cap(26)] = {0};  // menu, list, speller
            uint8_t glyph = 0x80;              // menu, list
            uint8_t thumb = 0;                 // menu
            uint8_t arrows = 0x0B;             // menu, list (the byte)
            char    buttons[2][utf8Cap(6)] = {};
            uint8_t nButtons = 0;
            char    charset[2][utf8Cap(29)] = {};
            uint8_t nCharset = 0;
            char    keys[8][utf8Cap(5)] = {};
            uint8_t nKeys = 0;
            uint8_t cursor = 0;                // speller, code
        };

        // The 48 x 48 picture and its header. Its own struct so a screen can
        // hold several (#368: switched on the panel) once a schema says how;
        // schema 1 has one. A layer the library does not draw comes from the
        // caller's Bits (picture()), so a generated picture (live values,
        // the music's beat) is one more `src` there.
        struct Picture {
            char    name[utf8Cap(16)] = {0};   // in a set (schema 2), for the page
            uint8_t nLayers = 0;
            Layer   layers[MAX_LAYERS];
            char    caption[utf8Cap(32)] = {0};
            uint8_t number = 0;                // 0 = none
            int16_t layout = -1;               // the header byte; -1 = the mode's
        };

        struct Profile {
            char    id[25] = {0};
            char    name[utf8Cap(40)] = {0};
            Mode    mode = Mode::Text;
            uint8_t nLines = 0;
            Line    lines[MAX_LINES];
            // Schema 1's `picture` is pics[0]; schema 2's `pictures` are the set.
            // Which one is up is the board's (pictureOf()).
            uint8_t nPics = 0;
            Picture pics[MAX_PICTURES];
            bool    popup = false;
            char    popupText[utf8Cap(48)] = {0};
            uint16_t popupMs = 0;
            uint16_t textMs = 500, pictureMs = 125;
            uint32_t refreshMs = 10000;
            Options opt;
        };

        // ---- the file ------------------------------------------------------
        // schema-check.js's words, the place first:
        // "profiles/0/lines/0/stepMs: under 500". The first MAX kept, all counted.
        struct Errors {
            static constexpr uint8_t MAX = 12;
            char     text[MAX][320] = {};
            uint16_t count = 0;
            void add(const char* at, const char* fmt, ...);
        };
        // modes.js pictureOf(): picture `i` of the set, round; none = no layers.
        const Picture& pictureOf(const Profile& p, uint8_t i);

        // The whole file against its schema (1 or 2). True when it is inside. The
        // schema's document goes to `alloc` (PSRAM on the board), the
        // default allocator when null.
        bool check(JsonVariantConst file, Errors& e, ArduinoJson::Allocator* alloc = nullptr);
        // The embedded schemas (docs/screen-profile.schema.json, -2.json, verbatim).
        const char* schemaText(int schema = 1);
        // Profile `id` of a checked file into `out`. False: no such id.
        bool load(JsonVariantConst file, const char* id, Profile& out);

        // ---- a profile in time -------------------------------------------------
        // play(), resolve(), animLine() and calls() work in static scratch
        // (a line is 640 bytes as units): one task only, the ui task.
        // The editor counts a JS string: UTF-16 units. A line can grow past its
        // 96 units with the values (a title), so the cap is generous; the
        // library cuts what it sends anyway.
        struct Units {
            static constexpr uint16_t CAP = 320;
            uint16_t c[CAP];
            uint16_t n = 0;
            void push(uint16_t u) { if (n < CAP) c[n++] = u; }
            void ascii(const char* s) { while (s && *s) push((uint8_t)*s++); }
            void utf8(const char* s);
            void append(const Units& o, uint16_t from = 0, uint16_t to = 0xFFFF);
        };

        // The live values: a signal by its Vehicle::Meta name; the clock
        // "HH:MM" ("" none: "--"); now-playing ("" none).
        struct Ctx {
            // False: no such signal (the placeholder stays as typed). `fresh`
            // false prints "--".
            bool (*signal)(void* user, const char* name, Vehicle::Meta& m, int32_t& v, bool& fresh) = nullptr;
            void* user = nullptr;
            const char* clock = "";
            const char* title = "";
            const char* artist = "";
            const char* album = "";
            const char* pos = "";
            const char* dur = "";   // {media.dur}, schema 2
        };

        // The profile at `t` ms since it appeared (modes.js play()).
        struct Played {
            Mode    mode = Mode::Text;
            uint8_t pic = 0;             // the picture of the set played
            Units   lines[MAX_LINES];
            uint8_t nLines = 0;
            Units   caption;
            bool    hasPic = false;
            bool    popup = false;
            Units   popupText;
        };
        void play(const Profile& p, uint32_t t, const Ctx& ctx, Played& out, uint8_t pic = 0);

        // signals.js resolve(): the placeholders of `text`, `width` the line's seen cells.
        void resolve(const char* text, uint8_t width, const Ctx& ctx, Units& out);
        // modes.js animLine(): one line's window at `t`.
        void animLine(const Units& s, uint8_t w, const Line& l, uint32_t t, Units& out);

        // ---- library calls -------------------------------------------------------
        enum class Fn : uint8_t {
            SetText, SetTextStyled, SetTime, ShowNavPicture, ShowNavStreet, ShowInfoMenu,
            ShowTextBesidePicture, ShowTextBesideGuidance, ShowFullscreenText, ShowMessageBox,
            SelectBoxButton, ShowMenuIcon, HighlightItem, ShowMenuN, SelectMenuItem, ShowSpeller,
            MoveSpellerCursor, ShowPopupText,
            // Not a mode's: the board's own, a caption that changed alone
            // (docs/screen-profile.md "The picture"): s[0] caption, n[0] number.
            UpdateNavPicture,
        };
        const char* fnName(Fn f);
        // One call: up to 12 texts (nullptr = the null pointer), 6 numbers.
        struct Call {
            Fn          fn = Fn::SetText;
            const char* s[12] = {};
            uint8_t     ns = 0;
            int32_t     n[6] = {};
            const uint8_t* bitmap = nullptr;   // the picture calls
        };
        // A screen's calls; their texts live in `pool`.
        struct Calls {
            Call    call[4];
            uint8_t n = 0;
            char    pool[2048];
            uint16_t used = 0;
            // affa-bytes.js field(): {XX} -> the raw byte (80..FF as U+F780..,
            // 00 dropped), tab/CR/LF/01 -> space; UTF-8 into the pool.
            const char* text(const Units& u);
            const char* text(const char* utf8);
        };
        // modes.js calls(P): `bitmap` is picture()'s (the picture calls carry it).
        void calls(const Profile& p, const Played& pl, const uint8_t* bitmap, Calls& out);

        // The layers of `p` at `t` into `out` (288 bytes), the library's
        // blends; the first layer is copied. `bits` gives a layer that is not
        // the library's (icon:, scene:, bmp:) at `t`: false = all dark.
        using Bits = bool (*)(void* user, const char* src, uint32_t t, uint8_t* out);
        // A gen:tiles layer is drawn here (TilePane), its texts resolved with `ctx`.
        void picture(const Picture& p, uint32_t t, const Ctx& ctx, Bits bits, void* user, uint8_t* out);
        // Has a layer that moves or follows the values (scene:*, gen:*,
        // icon:clock): made again every pictureMs, sent when it changed.
        bool moving(const Picture& p);

        // One call on the library.
        affa::Submitted apply(affa::CarminatDisplay& d, const Call& c);
    }
}
