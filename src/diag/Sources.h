#pragma once
#include <stddef.h>
#include <stdint.h>

// What CAN A is read for, one row a source (docs/design/can-architecture.md
// §2.5, step 8): the broadcast frames (passive, always on), each of CarDiag's
// reads, the DDT watch. GET /api/sources lists them with their live state,
// POST /api/sources {id, on, intervalS} goes to the setters they always had
// (CarDiag::set, setUch, setEng, setWatch), so the NVS keys do not change.
// The table is pure; the live words come from CarDiag's view.
namespace Diag
{
    namespace Sources
    {
        // BlockFirst..: the other blocks (src/diag/Blocks.h), in Blocks' order,
        // `blk_<key>`.
        enum class Id : uint8_t { Broadcast, Climate, Indicators, EngineStop, EngineWatch, DdtWatch, BlockFirst,
                                  Count = BlockFirst + 11 };
        constexpr uint8_t block(Id id) { return (uint8_t)id - (uint8_t)Id::BlockFirst; }   // >= 11: not a block

        struct Row {
            Id             id;
            const char*    key;          // "climate": the API's id and the i18n key's tail
            uint32_t       ecu;          // the ECU's request id; 0: none (listen-only)
            bool           switchable;   // has an on/off
            bool           interval;     // has an interval (s)
            const uint8_t* sigs;         // the signals it writes (Vehicle::SIG_*)
            uint8_t        nSigs;
            uint16_t       ivMin = 0, ivMax = 0;   // its interval's range, seconds (interval rows)
            const char*    warn = nullptr;         // a warning the menu shows beside the switch (i18n key tail)
        };

        size_t     count();
        const Row& row(size_t i);
        // false: no such id.
        bool       find(const char* key, Id& out);
    }
}
