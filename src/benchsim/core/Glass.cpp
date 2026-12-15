#include "Glass.h"
#include <stdio.h>
#include <string.h>

namespace Bsim
{
    namespace
    {
        // Panel bytes to text: ASCII kept, NUL ends (when `stop`), others '?'.
        void take(char* dst, size_t cap, const uint8_t* s, uint16_t n, bool stop = true)
        {
            size_t k = 0;
            for (uint16_t i = 0; i < n && k + 1 < cap; ++i) {
                const uint8_t b = s[i];
                if (!b) { if (stop) break; dst[k++] = ' '; continue; }
                dst[k++] = (b >= 0x20 && b < 0x7F) ? (char)b : '?';
            }
            while (k && dst[k - 1] == ' ' && stop) --k;
            dst[k] = 0;
        }

        struct Out {
            char* o; size_t cap, k = 0;
            void raw(const char* s) { while (*s && k + 1 < cap) o[k++] = *s++; o[k < cap ? k : cap - 1] = 0; }
            void str(const char* s)
            {
                raw("\"");
                for (; *s && k + 8 < cap; ++s) {
                    const char c = *s;
                    if (c == '"' || c == '\\') { o[k++] = '\\'; o[k++] = c; }
                    else if ((unsigned char)c < 0x20) k += (size_t)snprintf(o + k, cap - k, "\\u%04x", (unsigned char)c);
                    else o[k++] = c;
                }
                o[k] = 0;
                raw("\"");
            }
            void key(const char* name) { raw(",\""); raw(name); raw("\":"); }
            void num(long v) { char b[16]; snprintf(b, sizeof(b), "%ld", v); raw(b); }
            void strs(const char (*a)[27], uint8_t n)
            {
                raw("[");
                for (uint8_t i = 0; i < n; ++i) { if (i) raw(","); str(a[i]); }
                raw("]");
            }
        };
    }

    void Glass::reset() { *this = Glass(); }

    void Glass::textScreen(const uint8_t* c, uint16_t n)
    {
        if (n < 6) return;
        _blink = -1;
        size_t k = 0;
        for (uint16_t i = 6; i < n && i < 14; ++i) {
            const uint8_t b = c[i];
            if (b >= 0xB0 && b <= 0xB9) { _blink = (int8_t)(i - 6); _text[k++] = (char)('0' + (b - 0xB0)); }
            else _text[k++] = (b >= 0x20 && b < 0x7F) ? (char)b : ' ';
        }
        _text[k] = 0;
        _radio = c[4] >= 0x19 && c[4] <= 0x3F;
        _base = Base::Text;
    }

    void Glass::menuScreen(const uint8_t* c, uint16_t n)
    {
        if (n < 36) return;
        uint8_t count = c[6] & 0x7F;
        if (count < 1 || count > 8) count = 2;
        take(_header, sizeof(_header), c + 9, 26);
        _count = 0;
        for (uint8_t k = 0; k < count; ++k) {
            const uint16_t at = (uint16_t)(36 + 27 * k);
            if (at >= n) break;
            _tags[k] = c[at];
            const uint16_t len = (uint16_t)(n - at - 1 < 26 ? n - at - 1 : 26);
            take(_items[k], sizeof(_items[k]), c + at + 1, len);
            ++_count;
        }
        _sel = 0;
        for (uint8_t k = 0; k < _count; ++k)
            if (_tags[k] == c[2]) { _sel = k; break; }
        _glyph = c[3];
        _thumb = c[4];
        _scroll = c[8];
        _base = Base::Menu;
    }

    void Glass::boxScreen(const uint8_t* c, uint16_t n)
    {
        if (n < 6) return;
        const uint8_t flags = c[3];
        _boxPic = flags == 0x50 || flags == 0x01;
        _nbtn = (!_boxPic && c[4] <= 2) ? c[4] : 0;
        _btnSel = (c[2] == 0xFF || !_nbtn) ? -1 : (int8_t)c[2];
        for (uint8_t b = 0; b < 2; ++b) _btn[b][0] = 0;
        for (uint8_t b = 0; b < _nbtn; ++b)
            if (32u + 6u * b + 6u <= n) take(_btn[b], sizeof(_btn[b]), c + 32 + 6 * b, 6);
        uint16_t q = (uint16_t)(32 + 6 * _nbtn);
        for (uint8_t r = 0; r < 3; ++r) {
            uint16_t e = q;
            while (e < n && c[e] != 0x0D && c[e] != 0) ++e;
            take(_rows[r], sizeof(_rows[r]), c + (q < n ? q : n), (uint16_t)(e > q ? e - q : 0), false);
            q = (uint16_t)(e < n && c[e] == 0x0D ? e + 1 : e);
        }
        _base = _boxPic ? Base::Box : Base::Full;
    }

    void Glass::spellerScreen(const uint8_t* c, uint16_t n)
    {
        if (n < 118) return;
        _spCursor = c[2];
        take(_spRow1, sizeof(_spRow1), c + 5, 29, false);
        take(_spRow2, sizeof(_spRow2), c + 5 + 29, 29, false);
        _spKeyN = c[69] <= 8 ? c[69] : 0;
        take(_spTitle, sizeof(_spTitle), c + 71, 14);
        take(_spText, sizeof(_spText), c + 86, 31);
        for (uint8_t i = 0; i < _spKeyN; ++i)
            if (118u + 6u * i + 5u <= n) take(_spKeys[i], sizeof(_spKeys[i]), c + 118 + 6 * i, 5);
        _base = Base::Speller;
    }

    void Glass::highlight(const uint8_t* c, uint16_t n, bool isLong)
    {
        if (n < 3) return;
        if (c[1] == 0x05) { _btnSel = (int8_t)c[2]; return; }                // a box button
        if (c[1] == 0x03) { _spCursor = c[2]; return; }                     // the speller's cursor
        if (c[1] == 0x0B) { if (n >= 9 && c[2] == 0x01) take(_picText, sizeof(_picText), c + 4, 5); return; }
        if (c[1] != 0x01) return;
        if (isLong) {                                                        // a row rewritten: 29 01 tag 80 00 tag+80 text
            if (n < 6 || c[3] != 0x80) return;
            for (uint8_t k = 0; k < _count; ++k)
                if (_tags[k] == c[2]) take(_items[k], sizeof(_items[k]), c + 6, (uint16_t)(n - 6));
            return;
        }
        if (n >= 4 && c[3] == 0x80) {                                        // 07 29 01 tag 80 ..: by tag
            for (uint8_t k = 0; k < _count; ++k)
                if (_tags[k] == c[2]) _sel = k;
            return;
        }
        _sel = c[2] < _count ? c[2] : _sel;                                 // 05 29 01 idx icon thumb
        if (n >= 5) { _glyph = c[3]; _thumb = c[4]; }
    }

    void Glass::apply(uint16_t id, const uint8_t* p, uint16_t n)
    {
        if (!p || n < 2) return;
        const uint8_t* c;
        uint16_t cn;
        if ((p[0] & 0xF0) == 0x10) {
            const uint16_t decl = (uint16_t)((p[0] & 0x0F) << 8 | p[1]);
            c = p + 2;
            cn = (uint16_t)(n - 2 < decl ? n - 2 : decl);
            if (p[0] == 0x10 && p[2] == 0x29) {                              // a long highlight: the row rewrite
                if (cn >= 7) highlight(c, cn, true);
                ++_seq;
                return;
            }
        } else {
            if (p[0] < 1 || p[0] > 7) return;
            c = p + 1;
            cn = (uint16_t)(p[0] < n - 1 ? p[0] : n - 1);
        }
        if (!cn) return;
        if (id == 0x1F1) {
            if (cn >= 14 && c[0] == 0x21 && c[1] == 0x0B) {
                if (c[2] == 0x01) take(_picText, sizeof(_picText), c + 4, 5);
                else if (c[2] == 0x02) snprintf(_picText, sizeof(_picText), "%u", c[3]);
                else _picText[0] = 0;
                if (cn >= 14 + 288) { memcpy(_pic, c + 14, 288); _hasPic = true; }
                ++_seq;
            }
            return;
        }
        if (id != 0x151) return;
        switch (c[0]) {
            case 0x77: textScreen(c, cn); break;
            case 0x74:
                if (cn > 6) take(_popText, sizeof(_popText), c + 6, (uint16_t)(cn - 6));
                _popup = true;
                break;
            case 0x54:
                if (_popup) _popup = false;
                else if (_base == Base::Full || _base == Base::Box) _base = _text[0] ? Base::Text : Base::None;
                break;
            case 0x76: {
                if (cn < 3) return;
                const uint8_t r = c[2] == 0x41 ? 0 : c[2] == 0x44 ? 1 : c[2] == 0x48 ? 2 : (uint8_t)(c[2] % 3);
                take(_info[r], sizeof(_info[r]), c + 3, (uint16_t)(cn - 3));
                _base = Base::Info;
                break;
            }
            case 0x21:
                if (cn < 2) return;
                if (c[1] == 0x01) menuScreen(c, cn);
                else if (c[1] == 0x05) boxScreen(c, cn);
                else if (c[1] == 0x03) spellerScreen(c, cn);
                else return;
                break;
            case 0x29: highlight(c, cn, false); break;
            case 0x56:
                if (cn < 5) return;
                snprintf(_clock, sizeof(_clock), "%c%c:%c%c", c[1], c[2], c[3], c[4]);
                _hasClock = true;
                break;
            case 0x52: _power = cn >= 2 && c[1] != 0; break;
            case 0xB3: {
                if (cn < 3) return;
                char pre[16] = "", st[32] = "";
                take(pre, sizeof(pre), c + 2, (uint16_t)(cn - 2 < 15 ? cn - 2 : 15));
                if (cn > 17) take(st, sizeof(st), c + 17, (uint16_t)(cn - 17));
                snprintf(_street, sizeof(_street), "%s%s%s", pre, pre[0] ? " " : "", st);
                _base = Base::Street;
                break;
            }
            default: return;   // 25 (the nav tick) and the unknown: no change
        }
        ++_seq;
    }

    size_t Glass::json(char* buf, size_t cap) const
    {
        Out o{buf, cap};
        if (!cap) return 0;
        buf[0] = 0;
        if (!_power) { o.raw("{\"layout\":\"off\"}"); return o.k; }
        if (_popup) { o.raw("{\"layout\":\"popup74\",\"text\":"); o.str(_popText); o.raw(",\"under\":"); }
        const char* pic = nullptr;
        char hexPic[2 * 288 + 1];
        if (_hasPic) {
            for (int i = 0; i < 288; ++i) snprintf(hexPic + 2 * i, 3, "%02X", _pic[i]);
            pic = hexPic;
        }
        auto common = [&]() {
            if (_hasClock) { o.key("clock"); o.str(_clock); }
            if (pic) { o.key("pic"); o.str(pic); }
            if (_picText[0]) { o.key("value"); o.str(_picText); }
        };
        switch (_base) {
            case Base::Text:
                o.raw("{\"layout\":\"text77\",\"text\":"); o.str(_text);
                if (_blink >= 0) { o.key("blink"); o.num(_blink); }
                if (_radio) o.raw(",\"radio\":true");
                common();
                o.raw("}");
                break;
            case Base::Menu: {
                o.raw("{\"layout\":\"menu\",\"header\":"); o.str(_header);
                o.raw(",\"items\":[");
                for (uint8_t i = 0; i < _count; ++i) {
                    if (i) o.raw(",");
                    const char* t = _items[i];
                    // A row opening with the panel's check box glyphs (B8 B9 on / A7 A8 off) came out as "??".
                    o.str(t);
                }
                o.raw("]");
                o.key("sel"); o.num(_sel);
                o.key("glyph"); o.num(_glyph);
                o.key("thumb"); o.num(_thumb);
                if (_count > 2 && (_scroll == 0x07 || _scroll == 0x03)) o.raw(",\"up\":true");
                if (_count > 2 && (_scroll == 0x0B || _scroll == 0x03)) o.raw(",\"down\":true");
                o.raw("}");
                break;
            }
            case Base::Full:
                o.raw("{\"layout\":\"full\",\"rows\":"); o.strs(_rows, 3);
                o.raw(",\"buttons\":[");
                for (uint8_t i = 0; i < _nbtn; ++i) { if (i) o.raw(","); o.str(_btn[i]); }
                o.raw("]");
                if (_btnSel >= 0) { o.key("selected"); o.num(_btnSel); }
                o.raw("}");
                break;
            case Base::Box:
                o.raw("{\"layout\":\"box\",\"rows\":"); o.strs(_rows, 3);
                common();
                o.raw("}");
                break;
            case Base::Info: {
                o.raw("{\"layout\":\"info\",\"sel\":-1,\"rows\":[");
                for (uint8_t i = 0; i < 3; ++i) { if (i) o.raw(","); o.str(_info[i]); }
                o.raw("]");
                common();
                o.raw("}");
                break;
            }
            case Base::Street:
                o.raw("{\"layout\":\"street\",\"text\":"); o.str(_street);
                common();
                o.raw("}");
                break;
            case Base::Speller:
                o.raw("{\"layout\":\"speller\",\"title\":"); o.str(_spTitle);
                o.key("text"); o.str(_spText);
                o.key("row1"); o.str(_spRow1);
                o.key("row2"); o.str(_spRow2);
                o.key("cursor"); o.num(_spCursor);
                o.raw(",\"keys\":[");
                for (uint8_t i = 0; i < _spKeyN; ++i) { if (i) o.raw(","); o.str(_spKeys[i]); }
                o.raw("]}");
                break;
            default:
                o.raw("{\"layout\":\"text77\",\"text\":\"\"");
                common();
                o.raw("}");
                break;
        }
        if (_popup) o.raw("}");
        return o.k;
    }
}
