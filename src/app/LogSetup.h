#pragma once
#include <Arduino.h>
#include "../cfg/Settings.h"

// The log's wiring at boot (docs/design/logging.md): the LogBus sink (USB
// serial; the app reads the ring over the link), the IDF's esp_log tap and the
// saved levels. setup() calls these in this order. No flash log since 2.0.
namespace App
{
    namespace LogSetup
    {
        // First thing: the serial sink.
        void sinks();
        // The [log] line after the boot line: where the ring is.
        void report(bool ringGrown);
        // IDF/library lines into the LogBus as "[idf] ...".
        void tapIdf();
        // The saved levels, tags, sinks and status interval.
        void apply(const Cfg::Settings& s);
    }
}
