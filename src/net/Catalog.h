#pragma once
#include <stddef.h>
#include <stdint.h>

// The catalog: every list the board's settings are drawn from — layouts,
// styles, scenes, actions, key codes, panel keys, enums, the settings registry.
// Each list is read from the table that owns it (MediaScreen, MediaPane,
// KeyAction, AffaMap, the HU protocol, ...), never copied here; the few with no
// other owner are declared in Catalog.cpp. Served since 2.0 only as its
// settings list (writeSettings, GET /api/settings/meta, for Companion); the
// whole document (write) was the web page's /api/catalog and is host-tested
// only (test_catalog). Pure (no Arduino).
namespace Catalog
{
    // Where the JSON goes: the httpd chunk sender on the board, a std::string
    // in the native test. Called with short pieces, many times.
    struct Out {
        virtual void put(const char* s, size_t n) = 0;
    };

    // The whole document. Depends on the build's FEATURE_* flags only.
    void write(Out& out);
    // The settings list alone (`{"settings":[...]}`, as in [write]): GET /api/settings/meta,
    // what Companion draws its board settings from.
    void writeSettings(Out& out);

    // `features`: which optional subsystems this image has, one bool each;
    // `macro` names the FEATURE_* switch it is.
    struct Feature { const char* id; const char* macro; bool on; };
    extern const Feature FEATURES[];
    extern const size_t FEATURE_COUNT;

    // POST /api/display validates the panel type likewise (display builds).
    bool panelKnown(const char* id);
    // By index; no rows in a build without the panel.
    uint8_t     panelCount();
    const char* panelId(uint8_t i);
    const char* panelName(uint8_t i);
    // POST /api/media and /api/display/menu validate the scroll byte against
    // the `arrows` enum it serves (display builds).
    bool arrowsKnown(int v);
}
