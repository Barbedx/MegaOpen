#pragma once
#include <stddef.h>
#include <stdint.h>

// How the board's settings are drawn: the settings registry in table order
// (labels, types, ranges, enum rows), as GET /api/settings/meta sends it to
// Companion's Settings › Board; plus the panels the image builds (displayType).
// Pure (no Arduino): host-tested in test_catalog.
namespace Catalog
{
    // Where the JSON goes: the httpd chunk sender on the board, a std::string
    // in the native test. Called with short pieces, many times.
    struct Out {
        virtual void put(const char* s, size_t n) = 0;
    };

    // `{"settings":[...]}`: every F_WEB entry of the registry.
    void writeSettings(Out& out);

    // The panels AffaPort can build (the displayType setting's rows).
    uint8_t     panelCount();
    const char* panelId(uint8_t i);
    const char* panelName(uint8_t i);
}
