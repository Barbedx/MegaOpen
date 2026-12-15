#include "Catalog.h"
#include <stdio.h>
#include <string.h>
#include "../Features.h"
#include "../utils/JsonEscape.h"
#include "../cfg/SettingsRegistry.h"
#if FEATURE_DISPLAY_CAN
#include <AffaDisplay.h>
#endif

namespace Catalog
{
#if FEATURE_DISPLAY_CAN
    // The ids AffaPort::createDisplay() builds and NVS displayType stores.
    struct Panel { const char* id; const char* name; };
    static const Panel kPanels[] = {
#if AFFA_PANEL_CARMINAT
        {"carminat",        "Carminat"},
#endif
#if AFFA_PANEL_UPDATELIST
        {"updatelist",      "Update List"},
#endif
    };

    uint8_t panelCount() { return sizeof(kPanels) / sizeof(kPanels[0]); }
    const char* panelId(uint8_t i)   { return i < panelCount() ? kPanels[i].id : ""; }
    const char* panelName(uint8_t i) { return i < panelCount() ? kPanels[i].name : ""; }
#else
    uint8_t panelCount() { return 0; }
    const char* panelId(uint8_t)   { return ""; }
    const char* panelName(uint8_t) { return ""; }
#endif

    // ---- the writer -------------------------------------------------------------

    namespace
    {
        // Streams JSON with the commas placed for it: a value or key after
        // another one at the same level gets a separator, the first does not.
        class J {
        public:
            explicit J(Out& o) : _o(o) {}

            J& obj() { sep(); put('{'); _first = true; return *this; }
            J& arr() { sep(); put('['); _first = true; return *this; }
            J& endObj() { put('}'); _first = false; return *this; }
            J& endArr() { put(']'); _first = false; return *this; }

            J& k(const char* key) { sep(); quoted(key); put(':'); _first = true; return *this; }
            J& s(const char* v) { sep(); if (v) quoted(v); else raw("null"); _first = false; return *this; }
            J& n(long v) { char b[16]; snprintf(b, sizeof(b), "%ld", v); sep(); raw(b); _first = false; return *this; }
            J& b(bool v) { sep(); raw(v ? "true" : "false"); _first = false; return *this; }
            J& null() { sep(); raw("null"); _first = false; return *this; }
            // A number already formatted (a decimal: "655.35").
            J& lit(const char* v) { sep(); raw(v); _first = false; return *this; }

            J& ks(const char* key, const char* v) { return k(key).s(v); }
            // A name or a label: left out when there is none (Companion has the words).
            J& kso(const char* key, const char* v) { return v && *v ? ks(key, v) : *this; }
            J& kn(const char* key, long v) { return k(key).n(v); }
            J& kb(const char* key, bool v) { return k(key).b(v); }

        private:
            void put(char c) { _o.put(&c, 1); }
            void raw(const char* s) { _o.put(s, strlen(s)); }
            void sep() { if (!_first) put(','); }
            void quoted(const char* s)
            {
                put('"');
                Json::escape(s, strlen(s), [](const char* p, size_t n, void* c) { ((Out*)c)->put(p, n); }, &_o);
                put('"');
            }

            Out& _o;
            bool _first = true;
        };

        // The settings registry (Cfg::Registry), in table order so a group
        // comes before its children: what GET/POST /api/settings carry and how
        // the page draws each one. `menu`: also in the panel menu. `reboot`:
        // applied at the next boot. Enum rows inline, `v` = what is sent. A
        // table: `rows` and its `cols`, each like a value (id, label, type,
        // min/max or enum).
        void enumRows(J& j, const Cfg::SEnum& en)
        {
            if (en.dom) j.ks("dom", en.dom);
            j.k("enum").arr();
            for (uint8_t r = 0; r < en.count(); ++r)
                j.obj().ks("v", en.id(r)).kso("name", en.name(r)).endObj();
            j.endArr();
        }

        void settings(J& j)
        {
            using namespace Cfg;
            static const char* const kType[] = {"group", "bool", "int", "enum", "table", "str"};
            j.k("settings").arr();
            for (size_t i = 0; i < Registry::count(); ++i) {
                const SEntry& e = Registry::at(i);
                if (!(e.flags & F_WEB)) continue;
                j.obj().ks("id", e.id).ks("tag", e.tag)
                 .ks("type", kType[(uint8_t)e.type]);
                if (e.parent) j.ks("parent", e.parent);
                if (e.flags & F_MENU) j.kb("menu", true);
                if (e.flags & F_RO) j.kb("ro", true);
                if (e.flags & F_VOLATILE) j.kb("volatile", true);
                if (e.apply & AP_REBOOT) j.kb("reboot", true);
                if (e.type == SType::Int) {
                    j.kn("min", e.min).kn("max", e.max);
                    if (e.step > 1) j.kn("step", e.step);
                    if (e.unit) j.ks("unit", e.unit);
                }
                if (e.type == SType::Enum && e.en) enumRows(j, *e.en);
                if (e.type == SType::Str && e.str) {
                    j.kn("max", e.str->maxLen);
                    if (e.str->empty) j.ks("empty", e.str->empty);   // what an empty value means (the placeholder)
                }
                if (e.type == SType::Table && e.tab) {
                    j.kn("rows", e.tab->rows()).k("cols").arr();
                    for (uint8_t c = 0; c < e.tab->cols; ++c) {
                        const SColumn& col = e.tab->col[c];
                        j.obj().ks("id", col.id).ks("type", kType[(uint8_t)col.type]);
                        if (col.type == SType::Int) j.kn("min", col.min).kn("max", col.max);
                        if (col.type == SType::Enum && col.en) enumRows(j, *col.en);
                        j.endObj();
                    }
                    j.endArr();
                }
                j.endObj();
            }
            j.endArr();
        }
    }

    void writeSettings(Out& out)
    {
        J j(out);
        j.obj();
        settings(j);
        j.endObj();
    }
}
