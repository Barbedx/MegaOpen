#pragma once
#include <stdint.h>
#include "BootLogic.h"

// The recovery mark in NVS ("boot"/"why", one byte, BootLogic.h's Why), the
// one thing the two images tell each other besides otadata. Chip only.
namespace Boot
{
    namespace Mark
    {
        static constexpr const char* NS  = "boot";
        static constexpr const char* KEY = "why";
        Why  read();
        bool write(Why w);   // Why::None removes the key

        // The quick power-on count (BootLogic.h onPowerUp), "boot"/"quick".
        static constexpr const char* QUICK = "quick";
        uint8_t readQuick();
        bool    writeQuick(uint8_t n);   // 0 removes the key
    }
}
