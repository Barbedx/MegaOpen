#pragma once
#include <stddef.h>
#include <stdint.h>

// What the AFFA3 glass shows, rebuilt from the payloads the radio (the DUT)
// sends on 0x151 / 0x1F1, as a screen description the preview renderer reads
// (web/benchsim/affa3.js, from the screen editor's web/preview/affa3.js:
// layouts text77, menu, full, box, info, street, speller, popup74).
//
// The byte layouts are AffaDisplay's builders (src/carminat/CarminatDisplay.cpp,
// read only) and docs/DISPLAY-INIT-SPEC.md:
//   77            setText: 4 header bytes, 01, 8 cells (B0..B9 = the radio code cursor)
//   74 / 54       the popup over the screen / its close
//   21 01         the list: header 26, N cells of 27 (tag + 26), selection by tag
//   29            highlight (07 29 01 tag), select (05 29 01 idx icon thumb),
//                 a row rewritten (10 .. 29 01 tag 80 00 tag+80 text), box button (03 29 05 i),
//                 speller cursor (03 29 03 c)
//   21 05         fullscreen / message box (buttons of 6 at 32, rows 0D-separated) /
//                 text beside the picture ([3] = 50) or the guidance ([3] = 01)
//   21 03         the speller
//   76            info rows at 41 / 44 / 48
//   B3            the nav street
//   56 / 52       the clock / the power
//   1F1 21 0B     the 48x48 picture (288 bytes after a 14-byte header)
// Pure: test/test_benchsim feeds it a real CarminatDisplay's frames.
namespace Bsim
{
    class Glass {
    public:
        // One whole transfer as the panel received it: a long one from its
        // `10 len` head, a single frame from its length byte.
        void     apply(uint16_t id, const uint8_t* p, uint16_t n);
        uint32_t seq() const { return _seq; }     // +1 per change
        // The screen description (JSON) into out; its length.
        size_t   json(char* out, size_t cap) const;
        void     reset();

    private:
        enum class Base : uint8_t { None, Text, Menu, Full, Box, Info, Street, Speller };
        void textScreen(const uint8_t* c, uint16_t n);
        void menuScreen(const uint8_t* c, uint16_t n);
        void boxScreen(const uint8_t* c, uint16_t n);
        void spellerScreen(const uint8_t* c, uint16_t n);
        void highlight(const uint8_t* c, uint16_t n, bool isLong);

        Base     _base = Base::None;
        bool     _power = true, _popup = false, _hasClock = false, _hasPic = false;
        char     _text[9] = "";
        int8_t   _blink = -1;
        bool     _radio = false;
        char     _header[27] = "";
        char     _items[8][27] = {};
        uint8_t  _tags[8] = {};
        uint8_t  _count = 0, _sel = 0, _glyph = 0x80, _thumb = 0, _scroll = 0;
        char     _rows[3][27] = {};
        char     _btn[2][7] = {};
        uint8_t  _nbtn = 0;
        int8_t   _btnSel = -1;
        bool     _boxPic = false;
        char     _info[3][17] = {};
        char     _street[48] = "";
        char     _spTitle[16] = "", _spText[33] = "", _spRow1[30] = "", _spRow2[30] = "";
        char     _spKeys[8][7] = {};
        uint8_t  _spKeyN = 0, _spCursor = 0;
        char     _popText[24] = "";
        char     _clock[6] = "";
        uint8_t  _pic[288] = {};
        char     _picText[6] = "";
        uint32_t _seq = 0;
    };
}
