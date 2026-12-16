#include "SettingsJson.h"
#include "Migrations.h"
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <string>
#include "../utils/Fixed.h"

namespace Cfg
{
    namespace SettingsJson
    {
        void Errors::add(const char* fmt, ...)
        {
            if (n >= MAX) { ++more; return; }
            va_list ap;
            va_start(ap, fmt);
            vsnprintf(line[n], LEN, fmt, ap);
            va_end(ap);
            ++n;
        }

        void Errors::join(char* out, size_t cap) const
        {
            if (!cap) return;
            size_t k = 0;
            out[0] = '\0';
            for (uint8_t i = 0; i < n && k + 1 < cap; ++i) {
                const int w = snprintf(out + k, cap - k, "%s%s", i ? "\n" : "", line[i]);
                if (w < 0) break;
                k += (size_t)w < cap - k ? (size_t)w : cap - k - 1;
            }
            if (more && k + 1 < cap) snprintf(out + k, cap - k, "\n... and %u more", (unsigned)more);
        }

        void write(const Model& m, JsonObject out, bool forFile)
        {
            for (size_t i = 0; i < Registry::count(); ++i) {
                const SEntry& e = Registry::at(i);
                if (e.type == SType::Group || !(e.flags & F_WEB) || !Registry::available(m, e)) continue;
                if (forFile && (e.flags & (F_RO | F_VOLATILE))) continue;
                if (e.type == SType::Table) {
                    JsonArray rows = out[e.id].to<JsonArray>();
                    char b[16];
                    for (uint8_t ri = 0; ri < e.tab->rows(); ++ri) {
                        JsonArray row = rows.add<JsonArray>();
                        for (uint8_t c = 0; c < e.tab->cols; ++c) {
                            const SColumn& col = e.tab->col[c];
                            const int32_t v = Registry::cell(m, e, ri, c);
                            const uint8_t dp = Registry::cellDecimals(m, e, ri, c);
                            if (col.type == SType::Bool)      row.add(v != 0);
                            else if (col.type == SType::Enum) row.add(col.en->id((uint8_t)v));
                            else if (dp) row.add(serialized(std::string(Fixed::text(b, sizeof(b), v, dp))));
                            else         row.add(v);
                        }
                    }
                    continue;
                }
                if (e.type == SType::Str) {
                    char b[Registry::TEXT_BUF];
                    Registry::getText(m, e, b, sizeof(b));
                    out[e.id] = std::string(b);
                    continue;
                }
                const int32_t v = Registry::get(m, e);
                switch (e.type) {
                    case SType::Bool: out[e.id] = v != 0; break;
                    // A stored value outside the rows (uartBaud) has no id:
                    // null, not "", so a file round-trips without a refusal.
                    case SType::Enum:
                        if (Registry::valid(e, v)) out[e.id] = Registry::enumId(e, v);
                        else                       out[e.id] = nullptr;
                        break;
                    default:          out[e.id] = v; break;
                }
            }
        }

        // One table: row i first, each a list of cells in column order. A row
        // or cell not sent, or null, keeps its value.
        static void readTable(Model& m, const SEntry& e, JsonVariantConst j, Read& r, Errors& err)
        {
            if (!j.is<JsonArrayConst>() || j.size() > e.tab->rows()) {
                err.add("%s: rows_max %u", e.id, (unsigned)e.tab->rows());
                return;
            }
            uint8_t ap = 0;
            uint8_t ri = 0;
            for (JsonVariantConst jr : j.as<JsonArrayConst>()) {
                if (!jr.is<JsonArrayConst>()) {
                    err.add("%s %u: cells", e.id, (unsigned)(ri + 1));
                    ++ri;
                    continue;
                }
                uint8_t c = 0;
                for (JsonVariantConst jc : jr.as<JsonArrayConst>()) {
                    if (c >= e.tab->cols) break;
                    const SColumn& col = e.tab->col[c];
                    const char* cw = nullptr;
                    int32_t cv = 0;
                    if (jc.isNull()) { ++c; continue; }
                    if (col.type == SType::Bool) {
                        if (jc.is<bool>()) cv = jc.as<bool>() ? 1 : 0; else cw = "bool";
                    } else if (col.type == SType::Enum) {
                        const int x = jc.is<const char*>() ? Registry::colEnumIndex(col, jc.as<const char*>()) : -1;
                        if (x < 0) cw = "enum"; else cv = x;
                    } else if (!jc.is<double>() ||
                               !Registry::decParse(jc.as<double>(), Registry::cellDecimals(m, e, ri, c), cv)) {
                        cw = "number";
                    }
                    if (!cw && !Registry::setCell(m, e, ri, c, cv, &ap)) cw = "range";
                    if (cw) err.add("%s %u: %s: %s", e.id, (unsigned)(ri + 1), col.id, cw);
                    ++c;
                }
                ++ri;
            }
            if (ap) {
                r.apT |= ap;
                if (r.nTables < sizeof(r.tables) / sizeof(r.tables[0])) r.tables[r.nTables++] = &e;
            }
        }

        // A settings file written before settings schema v8 carries the two
        // screen switches; they become the one screenMode by v8's rule. A
        // file that has screenMode itself is read as it says. No screen on
        // this build (no entry), or a file with neither key: nothing.
        void oldScreen(Model& m, JsonObjectConst in, Read& r)
        {
            const JsonVariantConst media = in["mediaScreen"], car = in["carScreen"];
            if (!media.is<bool>() && !car.is<bool>()) return;
            if (!in["screenMode"].isNull()) return;
            const SEntry* e = Registry::find("screenMode");
            if (!e || !Registry::available(m, *e) || r.n >= Registry::MAX_CHANGES) return;
            Change c;
            c.e = e;
            c.v = Migrations::screenModeOf(media.is<bool>() ? media.as<bool>() : true,
                                           car.is<bool>() ? car.as<bool>() : false);
            r.ch[r.n++] = c;
        }

        // A file written before settings schema v9 has the splash's length
        // (0 = off) and no splashMode: the mode by v9's rule, from the length
        // and the file's layout. Its 0 is not read as a length (oldSplashOff).
        bool oldSplashOff(JsonObjectConst in)
        {
            return in["splashMode"].isNull() && in["trackSplashMs"].is<long>() &&
                   in["trackSplashMs"].as<long>() == 0;
        }
        void oldSplash(Model& m, JsonObjectConst in, Read& r)
        {
            if (!in["splashMode"].isNull() || !in["trackSplashMs"].is<long>()) return;
            const SEntry* e = Registry::find("splashMode");
            if (!e || !Registry::available(m, *e) || r.n >= Registry::MAX_CHANGES) return;
            const long ms = in["trackSplashMs"].as<long>();
            Change c;
            c.e = e;
            c.v = Migrations::splashModeOf(ms <= 0 ? 0 : ms > 0xFFFF ? 0xFFFF : (uint16_t)ms,
                                           in["mediaLayout"] | "");
            r.ch[r.n++] = c;
        }

        void read(Model& m, JsonObjectConst in, Read& r, Errors& err, bool file)
        {
            for (JsonPairConst kv : in) {
                const char* key = kv.key().c_str();
                if (file) {
                    bool forbidden = false;
                    for (const char* f : FILE_FORBIDDEN) if (!strcmp(key, f)) forbidden = true;
                    if (forbidden) { err.add("%s: file_forbidden", key); continue; }
                }
                // A file from before settings schema v8: its two screen
                // switches are read as one (oldScreen), not as unknown keys.
                if (file && (!strcmp(key, "mediaScreen") || !strcmp(key, "carScreen"))) continue;
                // Before v9: a length of 0 was "off" (oldSplash), not a length.
                if (file && !strcmp(key, "trackSplashMs") && oldSplashOff(in)) continue;
                const SEntry* e = Registry::find(key);
                if (!e || e->type == SType::Group) { ++r.unknown; continue; }
                if (file && (e->flags & F_VOLATILE)) continue;
                const JsonVariantConst j = kv.value();
                // A file carries null for a value with no id (see write());
                // it means "as it is", like a cell.
                if (file && j.isNull()) continue;
                if (file && !(e->flags & F_RO) && !Registry::available(m, *e)) {
                    if (r.nSkipped < sizeof(r.skipped) / sizeof(r.skipped[0])) r.skipped[r.nSkipped++] = e;
                    continue;
                }
                const char* why = nullptr;
                Change c;
                c.e = e;
                if (e->flags & F_RO)                 why = "ro";
                else if (!Registry::available(m, *e))
                    why = (e->when && !e->when(m)) ? "role"
                        : (e->apply & AP_HU)       ? "busy_absent" : "absent";
                else if (e->type == SType::Table)  { readTable(m, *e, j, r, err); continue; }
                else if (e->type == SType::Str) {
                    c.text = j.is<const char*>() ? j.as<const char*>() : nullptr;
                    if (!Registry::validText(*e, c.text)) why = "text";   // printable ASCII, short enough
                }
                else if (e->type == SType::Bool) {
                    if (j.is<bool>()) c.v = j.as<bool>() ? 1 : 0; else why = "bool";
                } else if (e->type == SType::Int) {
                    // Out of range is brought into it, as the handlers before did.
                    if (!j.is<long>()) why = "number";
                    else {
                        const long x = j.as<long>();
                        const int32_t lo = Registry::minOf(*e), hi = Registry::maxOf(*e);
                        c.v = (int32_t)(x < lo ? lo : x > hi ? hi : x);
                    }
                } else {
                    const int i = j.is<const char*>() ? Registry::enumIndex(*e, j.as<const char*>()) : -1;
                    if (i < 0) why = "enum"; else c.v = i;
                }
                if (why) { err.add("%s: %s", e->id, why); continue; }
                if (r.n >= Registry::MAX_CHANGES) {
                    if (!r.tooMany) err.add("too_many %u", (unsigned)Registry::MAX_CHANGES);
                    r.tooMany = true;
                    continue;
                }
                r.ch[r.n++] = c;
            }
            if (file) { oldScreen(m, in, r); oldSplash(m, in, r); }
        }

        void apply(Model& m, const Read& r, uint8_t* ap)
        {
            if (ap) *ap |= r.apT;
            for (uint8_t i = 0; i < r.n; ++i) {
                const Change& c = r.ch[i];
                if (c.e->type == SType::Str) Registry::setText(m, *c.e, c.text, ap);
                else                         Registry::set(m, *c.e, c.v, ap);
            }
        }

        bool differs(const Model& m, const Change& c)
        {
            if (c.e->type == SType::Str) {
                char b[Registry::TEXT_BUF];
                Registry::getText(m, *c.e, b, sizeof(b));
                return !c.text || strcmp(b, c.text) != 0;
            }
            return Registry::get(m, *c.e) != c.v;
        }

        FileCheck checkFile(JsonObjectConst f)
        {
            const char* fmt = f["format"] | "";
            if (strcmp(fmt, FORMAT) != 0 || !f["settings"].is<JsonObjectConst>()) return FileCheck::NotAConfig;
            const int v = f["schema"] | 0;
            if (v > SCHEMA) return FileCheck::Newer;
            if (v < SCHEMA) return FileCheck::Older;
            return FileCheck::Ok;
        }

        const char* fileCheckText(FileCheck c)
        {
            switch (c) {
                case FileCheck::Ok:         return "";
                case FileCheck::NotAConfig: return "file_foreign";   // not a MegaOpen settings file
                case FileCheck::Newer:      return "file_newer";     // schema too new: update the board first
                default:                    return "file_older";     // too old for this firmware to read
            }
        }
    }
}
