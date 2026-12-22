#include "ScreenProfile.h"
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <new>
#include <carminat/OemPictures.h>
#include "TilePane.h"
#include "../ui/SignalText.h"
#include "../utils/Fixed.h"
#include "../utils/PsHeap.h"

namespace MegaOpen
{
    namespace Screen
    {
        namespace
        {
            const char kSchema[] =
#include "ScreenSchema.inc"
                ;
            const char kSchema2[] =
#include "ScreenSchema2.inc"
                ;

            // ---- UTF-8 <-> UTF-16 units: a JS string's length ----------------
            // One code point from `s`, advancing it; a bad byte is U+FFFD.
            uint32_t nextCp(const char*& s)
            {
                const uint8_t b = (uint8_t)*s++;
                if (b < 0x80) return b;
                int more = b >= 0xF0 ? 3 : b >= 0xE0 ? 2 : b >= 0xC0 ? 1 : -1;
                if (more < 0) return 0xFFFD;
                uint32_t cp = b & (0x3F >> more);
                for (; more; --more) {
                    const uint8_t c = (uint8_t)*s;
                    if ((c & 0xC0) != 0x80) return 0xFFFD;
                    cp = (cp << 6) | (c & 0x3F);
                    ++s;
                }
                return cp;
            }

            size_t unitsOf(const char* s)
            {
                size_t n = 0;
                while (s && *s) n += nextCp(s) > 0xFFFF ? 2 : 1;
                return n;
            }

            void putUtf8(char* out, size_t cap, size_t& at, uint32_t cp)
            {
                char b[4];
                size_t n;
                if (cp < 0x80) { b[0] = (char)cp; n = 1; }
                else if (cp < 0x800) { b[0] = (char)(0xC0 | cp >> 6); b[1] = (char)(0x80 | (cp & 0x3F)); n = 2; }
                else if (cp < 0x10000) {
                    b[0] = (char)(0xE0 | cp >> 12); b[1] = (char)(0x80 | ((cp >> 6) & 0x3F));
                    b[2] = (char)(0x80 | (cp & 0x3F)); n = 3;
                } else {
                    b[0] = (char)(0xF0 | cp >> 18); b[1] = (char)(0x80 | ((cp >> 12) & 0x3F));
                    b[2] = (char)(0x80 | ((cp >> 6) & 0x3F)); b[3] = (char)(0x80 | (cp & 0x3F)); n = 4;
                }
                if (at + n >= cap) return;
                memcpy(out + at, b, n);
                at += n;
                out[at] = 0;
            }

            void copyText(char* dst, size_t cap, const char* src)
            {
                snprintf(dst, cap, "%s", src ? src : "");
            }

            int hexVal(uint16_t c)
            {
                if (c >= '0' && c <= '9') return c - '0';
                if (c >= 'a' && c <= 'f') return c - 'a' + 10;
                if (c >= 'A' && c <= 'F') return c - 'A' + 10;
                return -1;
            }
            // `{XX}` at u[i]: the byte, or -1.
            int rawAt(const uint16_t* u, uint16_t n, uint16_t i)
            {
                if (i + 3 >= n || u[i] != '{' || u[i + 3] != '}') return -1;
                const int h = hexVal(u[i + 1]), l = hexVal(u[i + 2]);
                return h < 0 || l < 0 ? -1 : h * 16 + l;
            }

            // ---- the schema: schema-check.js, the part of JSON Schema it knows --
            const char* const kKnown[] = {"$schema", "$id", "$defs", "$ref", "title", "description", "default", "type",
                                          "required", "properties", "additionalProperties", "items", "maxItems",
                                          "uniqueItems", "const", "enum", "pattern", "maxLength", "minimum", "maximum"};

            const char* typeOf(JsonVariantConst v)
            {
                if (v.isNull()) return "null";
                if (v.is<JsonArrayConst>()) return "array";
                if (v.is<JsonObjectConst>()) return "object";
                if (v.is<bool>()) return "boolean";
                if (v.is<const char*>()) return "string";
                if (v.is<long long>() || v.is<unsigned long long>()) return "integer";
                if (v.is<double>()) {
                    const double d = v.as<double>();
                    return d == (double)(long long)d ? "integer" : "number";
                }
                return "object";
            }

            // v === c for the primitives the schema compares (strings, numbers).
            bool same(JsonVariantConst v, JsonVariantConst c)
            {
                if (c.is<const char*>()) return v.is<const char*>() && !strcmp(v.as<const char*>(), c.as<const char*>());
                if (c.is<double>() && !c.is<bool>()) return v.is<double>() && !v.is<bool>() && v.as<double>() == c.as<double>();
                if (c.is<bool>()) return v.is<bool>() && v.as<bool>() == c.as<bool>();
                return false;
            }

            void stringify(JsonVariantConst v, char* out, size_t cap)
            {
                const size_t n = serializeJson(v, out, cap);
                out[n < cap ? n : cap - 1] = 0;
            }

            bool lower(char c) { return c >= 'a' && c <= 'z'; }
            bool digit(char c) { return c >= '0' && c <= '9'; }

            // ^[a-z][a-z0-9_]{0,23}$
            bool idOk(const char* s)
            {
                const size_t n = strlen(s);
                if (n < 1 || n > 24 || !lower(s[0])) return false;
                for (size_t i = 1; i < n; ++i)
                    if (!lower(s[i]) && !digit(s[i]) && s[i] != '_') return false;
                return true;
            }
            bool oneOf(const char* s, const char* const* words, size_t n)
            {
                for (size_t i = 0; i < n; ++i) if (!strcmp(s, words[i])) return true;
                return false;
            }
            // The layer's src pattern (docs/screen-profile.schema.json $defs.layer).
            bool srcOk(const char* s)
            {
                static const char* const kIcons[] = {"thermometer", "battery", "fuel", "gauge", "play", "pause", "clock"};
                static const char* const kScenes[] = {"beat", "spectrum", "vu", "wave", "stars"};
                static const char* const kBmps[] = {"arrow", "arrow_offroad", "tryzub", "tryzub_clock", "renault"};
                if (!strncmp(s, "oem:box:", 8)) return s[8] >= '0' && s[8] <= '7' && !s[9];
                if (!strncmp(s, "oem:block:", 10)) {
                    // 1[0-5][0-9] | 160 | [1-9]?[0-9]
                    const char* d = s + 10;
                    const size_t n = strlen(d);
                    for (size_t i = 0; i < n; ++i) if (!digit(d[i])) return false;
                    if (n == 1) return true;
                    if (n == 2) return d[0] != '0';
                    if (n == 3) return d[0] == '1' && (d[1] <= '5' || (d[1] == '6' && d[2] == '0'));
                    return false;
                }
                if (!strncmp(s, "icon:", 5)) return oneOf(s + 5, kIcons, 7);
                if (!strncmp(s, "scene:", 6)) return oneOf(s + 6, kScenes, 5);
                if (!strncmp(s, "bmp:", 4)) return oneOf(s + 4, kBmps, 5);
                if (!strncmp(s, "raw:", 4)) {
                    if (strlen(s + 4) != 2 * BITMAP) return false;
                    for (const char* p = s + 4; *p; ++p) if (hexVal((uint8_t)*p) < 0) return false;
                    return true;
                }
                return false;
            }
            const char kIdPattern[] = "^[a-z][a-z0-9_]{0,23}$";
            const char kSrc1Pattern[] = "^(oem:box:[0-7]|oem:block:(1[0-5][0-9]|160|[1-9]?[0-9])|icon:(thermometer|battery|fuel|gauge|play|pause|clock)|scene:(beat|spectrum|vu|wave|stars)|bmp:(arrow|arrow_offroad|tryzub|tryzub_clock|renault)|raw:[0-9A-Fa-f]{576})$";
            const char kSrc2Pattern[] = "^(oem:box:[0-7]|oem:block:(1[0-5][0-9]|160|[1-9]?[0-9])|icon:(thermometer|battery|fuel|gauge|play|pause|clock)|scene:[a-z0-9_]{1,16}|bmp:[a-z0-9_]{1,16}|gen:tiles|raw:[0-9A-Fa-f]{576})$";
            // [a-z0-9_]{1,16}
            bool nameOk(const char* s)
            {
                const size_t n = strlen(s);
                if (n < 1 || n > 16) return false;
                for (size_t i = 0; i < n; ++i) if (!lower(s[i]) && !digit(s[i]) && s[i] != '_') return false;
                return true;
            }
            // Schema 2's layer src: schema 1's, scene and bmp names open, gen:tiles.
            bool src2Ok(const char* s)
            {
                if (!strncmp(s, "scene:", 6)) return nameOk(s + 6);
                if (!strncmp(s, "bmp:", 4)) return nameOk(s + 4);
                if (!strcmp(s, "gen:tiles")) return true;
                return srcOk(s);
            }
            // A pattern of the schemas, by its text; another one is refused.
            bool patternOk(const char* pat, const char* s, bool& known)
            {
                known = true;
                if (!strcmp(pat, kIdPattern)) return idOk(s);
                if (!strcmp(pat, kSrc1Pattern)) return srcOk(s);
                if (!strcmp(pat, kSrc2Pattern)) return src2Ok(s);
                known = false;
                return false;
            }

            struct Walker {
                JsonVariantConst root;
                Errors& e;

                void walk(JsonVariantConst s, JsonVariantConst v, const char* at)
                {
                    if (const char* ref = s["$ref"]) {
                        const char* name = !strncmp(ref, "#/$defs/", 8) ? ref + 8 : ref;
                        JsonVariantConst d = root["$defs"][name];
                        if (d.isNull()) e.add(at, "unknown $ref %s", ref);
                        else walk(d, v, at);
                        return;
                    }
                    for (JsonPairConst kv : s.as<JsonObjectConst>()) {
                        bool known = false;
                        for (const char* k : kKnown) known = known || !strcmp(k, kv.key().c_str());
                        if (!known) e.add(at, "schema keyword %s is not checked", kv.key().c_str());
                    }
                    const char* t = typeOf(v);
                    if (const char* want = s["type"]) {
                        if (!(!strcmp(want, t) || (!strcmp(want, "number") && !strcmp(t, "integer")))) {
                            e.add(at, "%s, want %s", t, want);
                            return;
                        }
                    }
                    char b[96];
                    if (!s["const"].isNull() && !same(v, s["const"])) {
                        stringify(s["const"], b, sizeof(b));
                        e.add(at, "want %s", b);
                    }
                    if (JsonArrayConst en = s["enum"]) {
                        bool in = false;
                        for (JsonVariantConst x : en) in = in || same(v, x);
                        if (!in) {
                            char list[160] = "";
                            size_t at2 = 0;
                            for (JsonVariantConst x : en)
                                at2 += snprintf(list + at2, at2 < sizeof(list) ? sizeof(list) - at2 : 0, "%s%s",
                                                at2 ? ", " : "", x.as<const char*>() ? x.as<const char*>() : "");
                            stringify(v, b, sizeof(b));
                            e.add(at, "%s is not one of %s", b, list);
                        }
                    }
                    if (!strcmp(t, "string")) {
                        const char* str = v.as<const char*>();
                        if (!s["maxLength"].isNull() && unitsOf(str) > s["maxLength"].as<size_t>())
                            e.add(at, "longer than %u", (unsigned)s["maxLength"].as<unsigned>());
                        if (const char* pat = s["pattern"]) {
                            bool known;
                            const bool ok = patternOk(pat, str, known);
                            if (!known) e.add(at, "schema pattern %s is not checked", pat);
                            else if (!ok) e.add(at, "does not match %s", pat);
                        }
                    }
                    if (!strcmp(t, "integer") || !strcmp(t, "number")) {
                        const double d = v.as<double>();
                        if (!s["minimum"].isNull() && d < s["minimum"].as<double>())
                            e.add(at, "under %ld", (long)s["minimum"].as<long>());
                        if (!s["maximum"].isNull() && d > s["maximum"].as<double>())
                            e.add(at, "over %ld", (long)s["maximum"].as<long>());
                    }
                    char sub[128];
                    if (!strcmp(t, "array")) {
                        JsonArrayConst a = v.as<JsonArrayConst>();
                        if (!s["maxItems"].isNull() && a.size() > s["maxItems"].as<size_t>())
                            e.add(at, "more than %u items", (unsigned)s["maxItems"].as<unsigned>());
                        if (s["uniqueItems"] | false) {
                            bool rep = false;
                            for (size_t i = 0; i < a.size() && !rep; ++i)
                                for (size_t j = 0; j < i && !rep; ++j) {
                                    char x[96], y[96];
                                    stringify(a[i], x, sizeof(x));
                                    stringify(a[j], y, sizeof(y));
                                    rep = !strcmp(x, y);
                                }
                            if (rep) e.add(at, "repeated items");
                        }
                        if (!s["items"].isNull()) {
                            size_t i = 0;
                            for (JsonVariantConst x : a) {
                                snprintf(sub, sizeof(sub), "%s/%u", at, (unsigned)i++);
                                walk(s["items"], x, sub);
                            }
                        }
                    }
                    if (!strcmp(t, "object")) {
                        JsonObjectConst o = v.as<JsonObjectConst>();
                        for (JsonVariantConst k : s["required"].as<JsonArrayConst>())
                            if (o[k.as<const char*>()].isUnbound())
                                e.add(at, "%s is missing", k.as<const char*>());
                        JsonObjectConst props = s["properties"];
                        const bool closed = s["additionalProperties"].is<bool>() && !s["additionalProperties"].as<bool>();
                        for (JsonPairConst kv : o) {
                            JsonVariantConst ps = props[kv.key().c_str()];
                            if (props && !ps.isNull()) {
                                snprintf(sub, sizeof(sub), "%s/%s", at, kv.key().c_str());
                                walk(ps, kv.value(), sub);
                            } else if (closed) {
                                e.add(at, "unknown field %s", kv.key().c_str());
                            }
                        }
                    }
                }
            };

            // ---- the modes (modes.js MODES: n lines x w seen cells) -------------
            struct ModeRow {
                const char* id;
                uint8_t n, w;
                bool picture, caption;
            };
            const ModeRow kModes[] = {
                {"text", 1, 8, true, true},     {"street", 2, 15, true, true}, {"info", 3, 8, true, true},
                {"box", 3, 15, true, false},    {"full", 3, 22, false, false}, {"msgbox", 2, 22, false, false},
                {"menu", 2, 20, false, false},  {"list", 10, 26, false, false}, {"speller", 1, 31, false, false},
                {"code", 1, 4, true, false},    {"clock", 1, 5, false, false},
            };
            static_assert(sizeof(kModes) / sizeof(kModes[0]) == (size_t)Mode::_Count, "one row a mode");
            const ModeRow& row(Mode m) { return kModes[(uint8_t)m]; }

            uint8_t arrowsByte(const char* a)
            {
                if (!strcmp(a, "none")) return 0x0F;
                if (!strcmp(a, "up")) return 0x07;
                if (!strcmp(a, "both")) return 0x03;
                return 0x0B;   // down
            }
            Blend blendOf(const char* b)
            {
                if (!strcmp(b, "copy")) return Blend::Copy;
                if (!strcmp(b, "xor")) return Blend::Xor;
                if (!strcmp(b, "and")) return Blend::And;
                return Blend::Or;
            }
            Anim animOf(const char* a)
            {
                if (!strcmp(a, "left")) return Anim::Left;
                if (!strcmp(a, "right")) return Anim::Right;
                if (!strcmp(a, "ping")) return Anim::Ping;
                return Anim::Static;
            }

            // modes.js defaults(m): each mode's own options.
            void defaults(Mode m, Options& o)
            {
                o = Options();
                switch (m) {
                    case Mode::MsgBox:
                        copyText(o.buttons[0], sizeof(o.buttons[0]), "Yes");
                        copyText(o.buttons[1], sizeof(o.buttons[1]), "No");
                        o.nButtons = 2;
                        break;
                    case Mode::Menu:
                        copyText(o.title, sizeof(o.title), "SETTINGS");
                        o.arrows = 0x0B;
                        break;
                    case Mode::List:
                        copyText(o.title, sizeof(o.title), "Navigation");
                        o.selected = 1;
                        o.arrows = 0x03;
                        break;
                    case Mode::Speller:
                        copyText(o.title, sizeof(o.title), "CITY");
                        copyText(o.charset[0], sizeof(o.charset[0]), "ABCDEFGHIJKLMNOPQRSTUVWXYZ");
                        copyText(o.charset[1], sizeof(o.charset[1]), "0123456789 -.");
                        o.nCharset = 2;
                        copyText(o.keys[0], sizeof(o.keys[0]), "OK");
                        copyText(o.keys[1], sizeof(o.keys[1]), "DEL");
                        copyText(o.keys[2], sizeof(o.keys[2]), "LIST");
                        o.nKeys = 3;
                        o.cursor = 21;
                        break;
                    case Mode::Code: o.cursor = 1; break;
                    default: break;
                }
            }

            // modes.js iconMask(): from kIconsNone, a lit icon clears its "no" bit
            // or sets its arrow bit.
            uint8_t iconMask(JsonArrayConst list)
            {
                struct I { const char* k; uint8_t b; };
                static const I kBits[] = {{"news", 0x01}, {"news_arrow", 0x02}, {"ta", 0x04}, {"ta_arrow", 0x08},
                                          {"af", 0x10},   {"af_arrow", 0x20},   {"mode", 0x40}};
                uint8_t m = 0x55;
                for (JsonVariantConst x : list) {
                    const char* k = x.as<const char*>();
                    for (const I& i : kBits)
                        if (k && !strcmp(k, i.k)) m = (i.b & 0x55) ? (uint8_t)(m & ~i.b) : (uint8_t)(m | i.b);
                }
                return m;
            }

            void options(JsonObjectConst j, Options& o)
            {
                if (j["icons"].is<JsonArrayConst>()) o.iconMask = iconMask(j["icons"]);
                if (const char* s = j["source"]) o.source = !strcmp(s, "manu") ? 0xDF : !strcmp(s, "preset") ? 0xFD : 0xFF;
                if (!j["format"].isNull()) o.format = j["format"].as<uint8_t>();
                if (const char* s = j["prefix"]) copyText(o.prefix, sizeof(o.prefix), s);
                if (!j["selected"].isNull()) o.selected = j["selected"].as<int8_t>();
                if (const char* s = j["header"]) o.guidance = !strcmp(s, "guidance");
                if (const char* s = j["title"]) copyText(o.title, sizeof(o.title), s);
                if (!j["glyph"].isNull()) o.glyph = j["glyph"].as<uint8_t>();
                if (!j["thumb"].isNull()) o.thumb = j["thumb"].as<uint8_t>();
                if (const char* s = j["arrows"]) o.arrows = arrowsByte(s);
                if (JsonArrayConst a = j["buttons"]) {
                    o.nButtons = 0;
                    for (JsonVariantConst x : a)
                        if (o.nButtons < 2) copyText(o.buttons[o.nButtons++], sizeof(o.buttons[0]), x.as<const char*>());
                }
                if (JsonArrayConst a = j["charset"]) {
                    o.nCharset = 0;
                    for (JsonVariantConst x : a)
                        if (o.nCharset < 2) copyText(o.charset[o.nCharset++], sizeof(o.charset[0]), x.as<const char*>());
                }
                if (JsonArrayConst a = j["keys"]) {
                    o.nKeys = 0;
                    for (JsonVariantConst x : a)
                        if (o.nKeys < 8) copyText(o.keys[o.nKeys++], sizeof(o.keys[0]), x.as<const char*>());
                }
                if (!j["cursor"].isNull()) o.cursor = j["cursor"].as<uint8_t>();
            }

            // ---- placeholders (signals.js) ---------------------------------------
            bool nameStart(uint16_t c) { return (c >= 'a' && c <= 'z') || c == '_'; }
            bool nameChar(uint16_t c) { return nameStart(c) || (c >= '0' && c <= '9') || c == '.'; }
            bool formChar(uint16_t c) { return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'); }
            bool isHex2(const char* s)
            {
                return strlen(s) == 2 && hexVal((uint8_t)s[0]) >= 0 && hexVal((uint8_t)s[1]) >= 0 &&
                       !(s[0] >= 'A' && s[0] <= 'F') && !(s[1] >= 'A' && s[1] <= 'F');
            }

            // `{name}` / `{name:form}` -> its text into `out`; false = stays as typed.
            bool placeholder(const char* name, const char* form, uint8_t width, const Ctx& ctx, Units& out)
            {
                if (isHex2(name) && !*form) return false;
                if (!strcmp(name, "clock")) { out.utf8(ctx.clock && *ctx.clock ? ctx.clock : "--"); return true; }
                if (!strncmp(name, "media.", 6)) {
                    const char* f = name + 6;
                    // The row beside the title: "artist - album", or the one there is.
                    if (!strcmp(f, "sub")) {
                        const bool a = ctx.artist && *ctx.artist, al = ctx.album && *ctx.album;
                        if (a) out.utf8(ctx.artist);
                        if (a && al) out.ascii(" - ");
                        if (al) out.utf8(ctx.album);
                        return true;
                    }
                    const char* v = !strcmp(f, "title") ? ctx.title : !strcmp(f, "artist") ? ctx.artist
                                  : !strcmp(f, "album") ? ctx.album : !strcmp(f, "pos") ? ctx.pos
                                  : !strcmp(f, "dur") ? ctx.dur : nullptr;
                    if (!strcmp(f, "title") || !strcmp(f, "artist") || !strcmp(f, "album") || !strcmp(f, "pos") ||
                        !strcmp(f, "dur")) {
                        out.utf8(v ? v : "");
                        return true;
                    }
                }
                Vehicle::Meta m{};
                int32_t v = 0;
                bool fresh = false;
                if (!ctx.signal || !ctx.signal(ctx.user, name, m, v, fresh)) return false;
                char b[64];
                if (!*form) {
                    MenuUi::signalValue(b, 24, m, v, fresh, true);
                } else if (!strcmp(form, "num")) {
                    if (!fresh) snprintf(b, sizeof(b), "--");
                    else if (m.boolean) snprintf(b, sizeof(b), "%s", v ? "1" : "0");
                    else Fixed::text(b, sizeof(b), v, m.decimals);
                } else if (!strcmp(form, "label")) {
                    snprintf(b, sizeof(b), "%s", MenuUi::label(m));
                } else if (!strcmp(form, "row")) {
                    MenuUi::signalRow(b, (size_t)width + 1, width, m, v, fresh, true);
                } else if (form[0] >= '1' && form[0] <= '9' && !form[1]) {
                    MenuUi::signalValue(b, (size_t)(form[0] - '0') + 1, m, v, fresh, true);
                } else {
                    return false;
                }
                out.ascii(b);
                return true;
            }

            void units(const char* s, Units& out) { out.n = 0; out.utf8(s); }

            // modes.js units(): a cell is a character or a raw byte {XX}.
            struct Cells {
                uint16_t at[Units::CAP], len[Units::CAP];
                uint16_t n = 0;
                void of(const Units& u)
                {
                    n = 0;
                    for (uint16_t i = 0; i < u.n;) {
                        const uint16_t l = rawAt(u.c, u.n, i) >= 0 ? 4 : 1;
                        at[n] = i;
                        len[n++] = l;
                        i += l;
                    }
                }
            };
            // The working texts (a line is 640 bytes as units): one block, in
            // PSRAM on the board, made at the first use. One task uses them.
            struct Work {
                Units in, s, cap, pt, u, pre, t;
                Cells cells;
                char  tileText[MAX_TILES][64];   // a tile draws its first 6 cells
            };
            Work* work()
            {
                static Work* w = nullptr;
                if (!w) {
                    void* m = PsHeap::malloc(sizeof(Work));
                    if (m) w = new (m) Work();
                }
                return w;
            }
        }  // namespace

        // ---- names ------------------------------------------------------------------
        const char* modeId(Mode m) { return (uint8_t)m < (uint8_t)Mode::_Count ? row(m).id : "?"; }

        const char* fnName(Fn f)
        {
            switch (f) {
                case Fn::SetText: return "setText";
                case Fn::SetTextStyled: return "setTextStyled";
                case Fn::SetTime: return "setTime";
                case Fn::ShowNavPicture: return "showNavPicture";
                case Fn::ShowNavStreet: return "showNavStreet";
                case Fn::ShowInfoMenu: return "showInfoMenu";
                case Fn::ShowTextBesidePicture: return "showTextBesidePicture";
                case Fn::ShowTextBesideGuidance: return "showTextBesideGuidance";
                case Fn::ShowFullscreenText: return "showFullscreenText";
                case Fn::ShowMessageBox: return "showMessageBox";
                case Fn::SelectBoxButton: return "selectBoxButton";
                case Fn::ShowMenuIcon: return "showMenuIcon";
                case Fn::HighlightItem: return "highlightItem";
                case Fn::ShowMenuN: return "showMenuN";
                case Fn::SelectMenuItem: return "selectMenuItem";
                case Fn::ShowSpeller: return "showSpeller";
                case Fn::MoveSpellerCursor: return "moveSpellerCursor";
                case Fn::ShowPopupText: return "showPopupText";
                case Fn::UpdateNavPicture: return "updateNavPicture";
            }
            return "?";
        }

        void Errors::add(const char* at, const char* fmt, ...)
        {
            if (count++ >= MAX) return;
            char* o = text[count - 1];
            // schema-check.js: at + ': ' + what, the leading '/' dropped.
            int n = snprintf(o, sizeof(text[0]), "%s: ", *at == '/' ? at + 1 : at);
            if (n < 0 || n >= (int)sizeof(text[0])) return;
            va_list ap;
            va_start(ap, fmt);
            vsnprintf(o + n, sizeof(text[0]) - n, fmt, ap);
            va_end(ap);
        }

        const char* schemaText(int schema) { return schema == 2 ? kSchema2 : kSchema; }

        bool check(JsonVariantConst file, Errors& e, ArduinoJson::Allocator* alloc)
        {
            JsonDocument schema(alloc ? alloc : ArduinoJson::detail::DefaultAllocator::instance());
            // By the file's `schema`: 2 is read against schema 2, anything else
            // against schema 1 (whose `const` then names what it wants).
            const bool two = file["schema"].is<int>() && file["schema"].as<int>() == 2 && !file["schema"].is<bool>();
            if (deserializeJson(schema, two ? kSchema2 : kSchema)) { e.add("", "the schema does not parse"); return false; }
            Walker w{schema.as<JsonVariantConst>(), e};
            w.walk(schema.as<JsonVariantConst>(), file, "");
            return e.count == 0;
        }

        bool load(JsonVariantConst file, const char* id, Profile& p)
        {
            JsonObjectConst j;
            for (JsonObjectConst x : file["profiles"].as<JsonArrayConst>())
                if (id && x["id"].as<const char*>() && !strcmp(x["id"].as<const char*>(), id)) { j = x; break; }
            if (j.isNull()) return false;
            // In place: `p = Profile()` builds a 53 kB temporary on the
            // caller's stack, and net_svc's is 6 kB (mo-4580's boot loop,
            // test_loading_a_profile_fits_net_svcs_stack).
            p.~Profile();
            new (&p) Profile();
            copyText(p.id, sizeof(p.id), j["id"].as<const char*>());
            copyText(p.name, sizeof(p.name), j["name"] | "");
            const char* mode = j["mode"] | "text";
            for (uint8_t m = 0; m < (uint8_t)Mode::_Count; ++m)
                if (!strcmp(mode, kModes[m].id)) p.mode = (Mode)m;
            for (JsonObjectConst l : j["lines"].as<JsonArrayConst>()) {
                if (p.nLines >= MAX_LINES) break;
                Line& o = p.lines[p.nLines++];
                copyText(o.text, sizeof(o.text), l["text"] | "");
                o.anim = animOf(l["anim"] | "static");
                o.stepMs = l["stepMs"] | 700;
                o.leadMs = l["leadMs"] | 1200;
                o.blink = l["blink"] | false;
                o.blinkMs = l["blinkMs"] | 500;
            }
            // `pictures` (schema 2), else the one `picture`.
            auto picFrom = [&](JsonObjectConst pic, Picture& pp) {
            copyText(pp.name, sizeof(pp.name), pic["name"] | "");
            for (JsonObjectConst l : pic["layers"].as<JsonArrayConst>()) {
                if (pp.nLayers >= MAX_LAYERS) break;
                Layer& o = pp.layers[pp.nLayers++];
                const char* src = l["src"] | "";
                for (JsonObjectConst tl : l["tiles"].as<JsonArrayConst>()) {
                    if (o.nTiles >= MAX_TILES) break;
                    Layer::TileSpec& ts = o.tiles[o.nTiles++];
                    ts.icon = (uint8_t)TilePane::iconFromName(tl["icon"] | "none");
                    copyText(ts.text, sizeof(ts.text), tl["text"] | "");
                }
                o.blend = blendOf(l["blend"] | "or");
                if (!strncmp(src, "raw:", 4)) {
                    o.raw = true;
                    copyText(o.src, sizeof(o.src), "raw:");
                    for (uint16_t i = 0; i < BITMAP && src[4 + 2 * i] && src[5 + 2 * i]; ++i)
                        o.bits[i] = (uint8_t)(hexVal((uint8_t)src[4 + 2 * i]) * 16 + hexVal((uint8_t)src[5 + 2 * i]));
                } else {
                    copyText(o.src, sizeof(o.src), src);
                }
            }
            copyText(pp.caption, sizeof(pp.caption), pic["caption"] | "");
            pp.number = pic["number"] | 0;
            if (const char* lay = pic["layout"])
                pp.layout = !strcmp(lay, "guidance") ? 0x12 : !strcmp(lay, "plain") ? 0x10 : 0x01;
            };
            if (JsonArrayConst set = j["pictures"]) {
                for (JsonObjectConst x : set) if (p.nPics < MAX_PICTURES) picFrom(x, p.pics[p.nPics++]);
            } else if (JsonObjectConst one = j["picture"]) {
                picFrom(one, p.pics[0]);
                p.nPics = 1;
            }
            defaults(p.mode, p.opt);
            options(j["options"], p.opt);
            if (JsonObjectConst pop = j["popup"]) {
                p.popup = true;
                copyText(p.popupText, sizeof(p.popupText), pop["text"] | "");
                p.popupMs = pop["ms"] | 0;
            }
            JsonObjectConst tm = j["timing"];
            p.textMs = tm["textMs"] | 500;
            p.pictureMs = tm["pictureMs"] | 125;
            p.refreshMs = tm["refreshMs"] | 10000;
            return true;
        }

        // ---- Units ---------------------------------------------------------------------
        void Units::utf8(const char* s)
        {
            while (s && *s) {
                const uint32_t cp = nextCp(s);
                if (cp > 0xFFFF) {
                    push((uint16_t)(0xD800 + ((cp - 0x10000) >> 10)));
                    push((uint16_t)(0xDC00 + ((cp - 0x10000) & 0x3FF)));
                } else {
                    push((uint16_t)cp);
                }
            }
        }
        void Units::append(const Units& o, uint16_t from, uint16_t to)
        {
            for (uint16_t i = from; i < o.n && i < to; ++i) push(o.c[i]);
        }

        // ---- signals.js resolve() --------------------------------------------------------
        void resolve(const char* text, uint8_t width, const Ctx& ctx, Units& out)
        {
            out.n = 0;
            Work* w = work();
            if (!w) return;
            Units& in = w->in;
            units(text, in);
            out.n = 0;
            bool emptyMedia = false;   // a {media.*} that came out empty
            for (uint16_t i = 0; i < in.n;) {
                // /\{([a-z_][a-z0-9_.]*)(?::([a-z0-9]+))?\}/
                if (in.c[i] == '{' && i + 1 < in.n && nameStart(in.c[i + 1])) {
                    uint16_t j = i + 1;
                    char name[48], form[16];
                    uint8_t nn = 0, nf = 0;
                    bool fits = true;
                    while (j < in.n && nameChar(in.c[j])) { if (nn < sizeof(name) - 1) name[nn++] = (char)in.c[j]; else fits = false; ++j; }
                    name[nn] = 0;
                    if (j < in.n && in.c[j] == ':' && j + 1 < in.n && formChar(in.c[j + 1])) {
                        uint16_t k = j + 1;
                        while (k < in.n && formChar(in.c[k])) { if (nf < sizeof(form) - 1) form[nf++] = (char)in.c[k]; else fits = false; ++k; }
                        if (k < in.n && in.c[k] == '}') j = k;   // the form, then the brace
                    }
                    form[nf] = 0;
                    if (j < in.n && in.c[j] == '}') {
                        // the whole placeholder is in.c[i..j]
                        const uint16_t was = out.n;
                        if (!fits || !placeholder(name, form, width, ctx, out))
                            out.append(in, i, j + 1);
                        else if (out.n == was && !strncmp(name, "media.", 6))
                            emptyMedia = true;
                        i = j + 1;
                        continue;
                    }
                }
                out.push(in.c[i++]);
            }
            // "{media.artist} - {media.album}" with one of them empty: no " - " left at
            // an end of the line (the board's own; the editor keeps it: screen-profile-2.md §5).
            if (emptyMedia) {
                uint16_t a = 0, b = out.n;
                while (a < b && out.c[a] == ' ') ++a;
                if (a + 1 < b && out.c[a] == '-' && out.c[a + 1] == ' ') {
                    a += 2;
                    while (a < b && out.c[a] == ' ') ++a;
                    for (uint16_t k = a; k < b; ++k) out.c[k - a] = out.c[k];
                    out.n = b = (uint16_t)(b - a);
                } else if (a == b - 1 && out.c[a] == '-') {
                    out.n = b = 0;                              // the separator alone
                }
                while (b && out.c[b - 1] == ' ') --b;
                if (b >= 2 && out.c[b - 1] == '-' && out.c[b - 2] == ' ') {
                    b -= 2;
                    while (b && out.c[b - 1] == ' ') --b;
                    out.n = b;
                }
            }
        }

        // ---- modes.js animLine() -----------------------------------------------------------
        void animLine(const Units& s, uint8_t w, const Line& l, uint32_t t, Units& out)
        {
            out.n = 0;
            Work* wk = work();
            if (!wk) return;
            Cells& u = wk->cells;
            u.of(s);
            const uint32_t step = l.stepMs < 500 ? 500 : l.stepMs;
            const int64_t d = (int64_t)t - (int64_t)l.leadMs;
            const uint32_t k = d <= 0 ? 0 : (uint32_t)(d / step);
            out.n = 0;
            auto cell = [&](uint16_t i) { out.append(s, u.at[i], u.at[i] + u.len[i]); };
            auto space = [&](uint16_t n) { for (uint16_t i = 0; i < n; ++i) out.push(' '); };
            auto cut = [&](uint16_t from, uint16_t n) { for (uint16_t i = from; i < u.n && i < from + n; ++i) cell(i); };
            if (l.anim == Anim::Ping) {
                const uint16_t span = u.n > w ? u.n - w : w - u.n;
                if (!span) cut(0, w);
                else {
                    const uint32_t q = k % (2u * span);
                    const uint16_t o = (uint16_t)(q <= span ? q : 2u * span - q);
                    if (u.n > w) cut(o, w);
                    else { space(o); cut(0, u.n); }
                }
            } else if (l.anim == Anim::Left || l.anim == Anim::Right) {
                // pad(s, w) + 3 spaces, doubled, from offset o
                const uint16_t pad = u.n < w ? w - u.n : 0;
                const uint32_t L = (uint32_t)u.n + pad + 3;
                const uint32_t o = l.anim == Anim::Left ? k % L : (L - k % L) % L;
                for (uint32_t i = 0; i < w; ++i) {
                    const uint32_t x = (o + i) % L;
                    if (x < u.n) cell((uint16_t)x); else out.push(' ');
                }
            } else {
                cut(0, w);
            }
            const uint32_t bm = l.blinkMs < 500 ? 500 : l.blinkMs;
            if (l.blink && (t / bm) % 2) out.n = 0;
        }

        // ---- modes.js play() ------------------------------------------------------------
        const Picture& pictureOf(const Profile& p, uint8_t i)
        {
            static const Picture kNone;
            return p.nPics ? p.pics[i % p.nPics] : kNone;
        }

        void play(const Profile& p, uint32_t t, const Ctx& ctx, Played& out, uint8_t pic)
        {
            const ModeRow& m = row(p.mode);
            out.mode = p.mode;
            out.pic = pic;
            const Picture& pp = pictureOf(p, pic);
            out.nLines = 0;
            out.hasPic = out.popup = false;
            Work* w = work();
            if (!w) return;
            out.nLines = m.n;
            static const Line kEmpty;
            for (uint8_t i = 0; i < m.n; ++i) {
                const Line& l = i < p.nLines ? p.lines[i] : kEmpty;
                Units& s = w->s;
                resolve(l.text, m.w, ctx, s);
                // a street's line 1 alone is the panel's to wrap (up to 63)
                const bool whole = p.mode == Mode::Street && i == 0 && l.anim == Anim::Static &&
                                   !(p.nLines > 1 && p.lines[1].text[0]);
                if (whole && !l.blink) out.lines[i] = s;
                else animLine(s, whole ? 63 : m.w, l, t, out.lines[i]);
            }
            Units& cap = w->cap;
            Units& pt = w->pt;
            out.caption.n = 0;
            if (m.caption) { resolve(pp.caption, 5, ctx, cap); out.caption.append(cap, 0, 5); }
            out.hasPic = m.picture && pp.nLayers > 0;
            out.popup = p.popup;
            out.popupText.n = 0;
            if (p.popup) { resolve(p.popupText, 16, ctx, pt); out.popupText.append(pt, 0, 16); }
        }

        // ---- the library's calls (modes.js MODES[].calls) ---------------------------------
        const char* Calls::text(const char* utf8)
        {
            Work* w = work();
            if (!w) return "";
            Units& u = w->u;
            u.n = 0;
            u.utf8(utf8);
            return text(u);
        }

        const char* Calls::text(const Units& u)
        {
            char* o = pool + used;
            const size_t cap = sizeof(pool) - used;
            size_t at = 0;
            if (!cap) return "";
            o[0] = 0;
            for (uint16_t i = 0; i < u.n;) {
                const int raw = rawAt(u.c, u.n, i);
                uint32_t cp;
                if (raw >= 0) {
                    i += 4;
                    if (!raw) continue;                       // {00}: nothing
                    cp = raw >= 0x80 ? 0xF700u + raw : (uint32_t)raw;
                } else {
                    cp = u.c[i++];
                    if (cp >= 0xD800 && cp < 0xDC00 && i < u.n && u.c[i] >= 0xDC00 && u.c[i] < 0xE000)
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (u.c[i++] - 0xDC00);
                }
                if (cp == '\t' || cp == '\n' || cp == '\r' || cp == 0x01) cp = ' ';
                putUtf8(o, cap, at, cp);
            }
            used += (uint16_t)(at + 1);
            return o;
        }

        void calls(const Profile& p, const Played& P, const uint8_t* bitmap, Calls& out)
        {
            out.n = 0;
            out.used = 0;
            Work* w = work();
            if (!w) return;
            const Options& o = p.opt;
            const Picture& pp = pictureOf(p, P.pic);
            auto add = [&](Fn fn) -> Call& { Call& c = out.call[out.n++]; c = Call(); c.fn = fn; return c; };
            auto s = [&](Call& c, const char* v) { c.s[c.ns++] = v; };
            const Units* L = P.lines;
            // navPic(P, defLayout): caption, number, layout
            auto navPic = [&](uint8_t defLayout) {
                Call& c = add(Fn::ShowNavPicture);
                s(c, P.caption.n ? out.text(P.caption) : nullptr);
                c.n[0] = pp.number ? pp.number : -1;
                c.n[1] = pp.layout > 0 ? pp.layout : defLayout;
                c.bitmap = bitmap;
            };
            switch (p.mode) {
                case Mode::Text: {
                    Call& c = add(Fn::SetTextStyled);
                    s(c, out.text(L[0]));
                    c.n[0] = o.iconMask; c.n[1] = o.source; c.n[2] = o.format;
                    if (P.hasPic) navPic(0x10);
                    break;
                }
                case Mode::Street: {
                    // L[1] ? L[0].padEnd(w).slice(0, w) + L[1] : L[0], w = 15 - prefix
                    Units& pre = w->pre;
                    Units& t = w->t;
                    pre.n = t.n = 0;
                    pre.utf8(o.prefix);
                    const uint16_t w = pre.n < 15 ? 15 - pre.n : 0;
                    if (L[1].n) {
                        t.append(L[0], 0, w);
                        while (t.n < w) t.push(' ');
                        t.append(L[1]);
                    } else {
                        t = L[0];
                    }
                    Call& c = add(Fn::ShowNavStreet);
                    s(c, out.text(t));
                    s(c, o.prefix[0] ? out.text(o.prefix) : nullptr);
                    c.n[0] = pp.layout > 0 ? pp.layout : 0x12;
                    if (P.hasPic) navPic(0x12);
                    break;
                }
                case Mode::Info: {
                    Call& c = add(Fn::ShowInfoMenu);
                    s(c, out.text(L[0])); s(c, out.text(L[1])); s(c, out.text(L[2]));
                    c.n[0] = 0x40 | (o.selected == 0);
                    c.n[1] = 0x44 | (o.selected == 1);
                    c.n[2] = 0x48 | (o.selected == 2);
                    if (P.hasPic) navPic(0x10);
                    break;
                }
                case Mode::Box: {
                    if (o.guidance) {
                        Call& c = add(Fn::ShowTextBesideGuidance);
                        s(c, out.text(L[0])); s(c, out.text(L[1])); s(c, out.text(L[2]));
                        if (P.hasPic) {
                            Call& g = add(Fn::ShowNavPicture);
                            s(g, nullptr);
                            g.n[0] = -1; g.n[1] = 0x12;
                            g.bitmap = bitmap;
                        }
                    } else {
                        Call& c = add(Fn::ShowTextBesidePicture);
                        s(c, out.text(L[0])); s(c, out.text(L[1])); s(c, out.text(L[2]));
                        c.n[0] = 1;
                        c.bitmap = bitmap;
                    }
                    break;
                }
                case Mode::Full: {
                    Call& c = add(Fn::ShowFullscreenText);
                    s(c, out.text(L[0])); s(c, out.text(L[1])); s(c, out.text(L[2]));
                    break;
                }
                case Mode::MsgBox: {
                    const int nb = o.nButtons;
                    int sel = o.selected < nb - 1 ? o.selected : nb - 1;
                    if (sel < 0) sel = 0;
                    Call& c = add(Fn::ShowMessageBox);
                    s(c, out.text(L[0])); s(c, out.text(L[1]));
                    for (int i = 0; i < nb; ++i) s(c, out.text(o.buttons[i]));
                    c.n[0] = sel;
                    if (nb > 1) { Call& b = add(Fn::SelectBoxButton); b.n[0] = sel; }
                    break;
                }
                case Mode::Menu: {
                    Call& c = add(Fn::ShowMenuIcon);
                    s(c, out.text(o.title)); s(c, out.text(L[0])); s(c, out.text(L[1]));
                    c.n[0] = o.arrows; c.n[1] = o.glyph; c.n[2] = o.thumb;
                    if (o.selected >= 0) { Call& h = add(Fn::HighlightItem); h.n[0] = o.selected; }
                    break;
                }
                case Mode::List: {
                    uint8_t it = P.nLines;
                    while (it && !L[it - 1].n) --it;
                    int sel = o.selected < it - 1 ? o.selected : it - 1;
                    if (sel < 0) sel = 0;
                    Call& c = add(Fn::ShowMenuN);
                    s(c, out.text(o.title));
                    for (uint8_t i = 0; i < it; ++i) s(c, out.text(L[i]));
                    c.n[0] = sel; c.n[1] = o.arrows; c.n[2] = o.glyph;
                    c.n[3] = affa::CarminatDisplay::menuThumb((uint8_t)sel, it);
                    Call& m = add(Fn::SelectMenuItem);
                    m.n[0] = sel; m.n[1] = o.glyph; m.n[2] = affa::CarminatDisplay::menuThumb((uint8_t)sel, it);
                    break;
                }
                case Mode::Speller: {
                    Call& c = add(Fn::ShowSpeller);
                    s(c, out.text(o.title));
                    s(c, out.text(L[0]));
                    s(c, out.text(o.nCharset > 0 ? o.charset[0] : ""));
                    s(c, o.nCharset > 1 && o.charset[1][0] ? out.text(o.charset[1]) : nullptr);
                    for (uint8_t i = 0; i < o.nKeys; ++i) s(c, out.text(o.keys[i]));
                    c.n[0] = o.cursor; c.n[1] = 0; c.n[2] = 0xFF;
                    Call& m = add(Fn::MoveSpellerCursor);
                    m.n[0] = o.cursor;
                    break;
                }
                case Mode::Code: {
                    // the digits of line 1, four, the one under the cursor B0 + digit
                    char d[5] = "0000";
                    uint8_t nd = 0;
                    for (uint16_t i = 0; i < L[0].n && nd < 4; ++i)
                        if (L[0].c[i] >= '0' && L[0].c[i] <= '9') d[nd++] = (char)L[0].c[i];
                    const uint8_t pos = o.cursor > 3 ? 3 : o.cursor;
                    Units& t = w->t;
                    t.n = 0;
                    t.push(' ');
                    for (uint8_t i = 0; i < 4; ++i) {
                        if (i == pos) { t.ascii("{B"); t.push((uint16_t)d[i]); t.push('}'); }
                        else t.push((uint16_t)d[i]);
                    }
                    t.ascii("   ");
                    Call& c = add(Fn::SetText);
                    s(c, out.text(t));
                    if (P.hasPic) navPic(0x10);
                    break;
                }
                case Mode::Clock: {
                    char d[16];
                    uint8_t nd = 0;
                    for (uint16_t i = 0; i < L[0].n && nd < sizeof(d) - 1; ++i)
                        if (L[0].c[i] >= '0' && L[0].c[i] <= '9') d[nd++] = (char)L[0].c[i];
                    d[nd] = 0;
                    char hhmm[5];
                    // padStart(4, '0').slice(0, 4)
                    if (nd >= 4) memcpy(hhmm, d, 4);
                    else { memset(hhmm, '0', 4 - nd); memcpy(hhmm + 4 - nd, d, nd); }
                    hhmm[4] = 0;
                    Call& c = add(Fn::SetTime);
                    s(c, out.text(hhmm));
                    break;
                }
                case Mode::_Count: break;
            }
            if (P.popup) {
                Call& c = add(Fn::ShowPopupText);
                s(c, out.text(P.popupText));
            }
        }

        // ---- the picture (affa-bytes.js picCalls) ----------------------------------------
        void picture(const Picture& p, uint32_t t, const Ctx& ctx, Bits bits, void* user, uint8_t* out)
        {
            memset(out, 0, BITMAP);
            uint8_t mine[BITMAP];
            for (uint8_t i = 0; i < p.nLayers; ++i) {
                const Layer& l = p.layers[i];
                const Blend b = i ? l.blend : Blend::Copy;
                const bool box = !strncmp(l.src, "oem:box:", 8), block = !strncmp(l.src, "oem:block:", 10);
                if (box || block) {
                    affa::carminat::oemPicture(box ? affa::carminat::PictureSet::Box : affa::carminat::PictureSet::Block,
                                               (uint8_t)atoi(l.src + (box ? 8 : 10)), out, (affa::carminat::Blend)b);
                    continue;
                }
                const uint8_t* src = l.bits;
                if (!strcmp(l.src, "gen:tiles")) {
                    // genpics.js: each text resolved on 6 cells, TilePane draws it.
                    TilePane::Tile tl[MAX_TILES];
                    Work* w = work();
                    static char none[1] = "";
                    for (uint8_t k = 0; k < l.nTiles; ++k) {
                        char* text = w ? w->tileText[k] : none;
                        text[0] = 0;
                        if (w) {
                            resolve(l.tiles[k].text, TilePane::CELLS, ctx, w->pt);
                            size_t at = 0;
                            for (uint16_t q = 0; q < w->pt.n; ++q) {
                                uint32_t cp = w->pt.c[q];
                                if (cp >= 0xD800 && cp < 0xDC00 && q + 1 < w->pt.n)
                                    cp = 0x10000 + ((cp - 0xD800) << 10) + (w->pt.c[++q] - 0xDC00);
                                putUtf8(text, sizeof(w->tileText[k]), at, cp);
                            }
                        }
                        tl[k] = TilePane::Tile{(TilePane::Icon)l.tiles[k].icon, text};
                    }
                    TilePane::draw(tl, l.nTiles, mine);
                    src = mine;
                } else if (!l.raw) {
                    if (!bits || !bits(user, l.src, t, mine)) {
                        // The cover over a picture: no cover, no layer (the picture stays).
                        if (i && !strcmp(l.src, "scene:cover")) continue;
                        memset(mine, 0, BITMAP);
                    }
                    src = mine;
                }
                for (uint16_t k = 0; k < BITMAP; ++k) {
                    switch (b) {
                        case Blend::Copy: out[k] = src[k]; break;
                        case Blend::Or:   out[k] |= src[k]; break;
                        case Blend::Xor:  out[k] ^= src[k]; break;
                        case Blend::And:  out[k] &= src[k]; break;
                    }
                }
            }
        }

        bool moving(const Picture& p)
        {
            for (uint8_t i = 0; i < p.nLayers; ++i)
                if (!strncmp(p.layers[i].src, "scene:", 6) || !strncmp(p.layers[i].src, "gen:", 4) ||
                    !strcmp(p.layers[i].src, "icon:clock"))
                    return true;
            return false;
        }

        // ---- one call on the library (tools/affa_wasm/affa_bytes.cpp) ----------------------
        affa::Submitted apply(affa::CarminatDisplay& d, const Call& c)
        {
            using namespace affa::carminat;
            const char* const* s = c.s;
            const int32_t* n = c.n;
            switch (c.fn) {
                case Fn::SetText: return d.setText(s[0]);
                case Fn::SetTextStyled: return d.setTextStyled(s[0], (uint8_t)n[0], (uint8_t)n[1], (uint8_t)n[2]);
                case Fn::SetTime: return d.setTime(s[0]);
                case Fn::ShowNavPicture: {
                    NavPicture pic;
                    pic.text = s[0];
                    pic.number = (int16_t)n[0];
                    pic.layout = (uint8_t)n[1];
                    return d.showNavPicture(pic, c.bitmap);
                }
                case Fn::ShowNavStreet: return d.showNavStreet(s[0], (const char*)s[1], (uint8_t)n[0]);
                case Fn::ShowInfoMenu:
                    return d.showInfoMenu(s[0], s[1], s[2], (uint8_t)n[0], (uint8_t)n[1], (uint8_t)n[2]);
                case Fn::ShowTextBesidePicture: return d.showTextBesidePicture(s[0], s[1], s[2], c.bitmap, n[0] != 0);
                case Fn::ShowTextBesideGuidance: return d.showTextBesideGuidance(s[0], s[1], s[2]);
                case Fn::ShowFullscreenText: return d.showFullscreenText(s[0], s[1], s[2]);
                case Fn::ShowMessageBox: {
                    const uint8_t nb = c.ns > 2 ? (uint8_t)(c.ns - 2) : 0;
                    return d.showMessageBox(s[0], s[1], nb ? s + 2 : nullptr, nb, (uint8_t)n[0]);
                }
                case Fn::SelectBoxButton: return d.selectBoxButton((uint8_t)n[0]);
                case Fn::ShowMenuIcon:
                    return d.showMenuIcon(s[0], s[1], s[2], (uint8_t)n[0], (uint8_t)n[1], (uint8_t)n[2]);
                case Fn::HighlightItem: return d.highlightItem((uint8_t)n[0]);
#if AFFA_ENABLE_BIGMENU
                case Fn::ShowMenuN:
                    return d.showMenuN(s[0], s + 1, (uint8_t)(c.ns - 1), (uint8_t)n[0], (uint8_t)n[1], (uint8_t)n[2],
                                       (uint8_t)n[3]);
                case Fn::SelectMenuItem: return d.selectMenuItem((uint8_t)n[0], (uint8_t)n[1], (uint8_t)n[2]);
#else
                case Fn::ShowMenuN:
                case Fn::SelectMenuItem: return affa::Submitted::refused(affa::Result::NotSupported);
#endif
                case Fn::ShowSpeller: {
                    Speller sp;
                    sp.title = s[0]; sp.text = s[1]; sp.row1 = s[2]; sp.row2 = s[3];
                    sp.cursor = (uint8_t)n[0]; sp.completion = n[1] != 0; sp.keyEnabled = (uint8_t)n[2];
                    sp.keys = c.ns > 4 ? s + 4 : nullptr;
                    sp.keyCount = c.ns > 4 ? (uint8_t)(c.ns - 4) : 0;
                    return d.showSpeller(sp);
                }
                case Fn::MoveSpellerCursor: return d.moveSpellerCursor((uint8_t)n[0]);
                case Fn::ShowPopupText: return d.showPopupText(s[0]);
                case Fn::UpdateNavPicture: {
                    NavPicture pic;
                    pic.text = s[0];
                    pic.number = (int16_t)n[0];
                    pic.layout = (uint8_t)n[1];
                    return d.updateNavPicture(pic);
                }
            }
            return affa::Submitted::refused(affa::Result::BadArgument);
        }
    }
}
