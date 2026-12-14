#include "Sources.h"
#include <string.h>
#include "../vehicle/Signals.h"

namespace Diag
{
    namespace Sources
    {
        namespace
        {
            using namespace Vehicle;
            const uint8_t CLIM[] = {SIG_CABIN_TEMP, SIG_CLIM_SUN, SIG_CLIM_SET, SIG_CLIM_BLOWER, SIG_CLIM_DIST,
                                    SIG_CLIM_RECIRC, SIG_CLIM_AC_REQ, SIG_CLIM_CLEAR};
            const uint8_t IND[]  = {SIG_IND_FAULT_L, SIG_IND_FAULT_R, SIG_IND_CUR_L, SIG_IND_CUR_R};
            const uint8_t ENG[]  = {SIG_ENG_DTC_N, SIG_ENG_BATT};
            const Row ROWS[] = {
                {Id::Broadcast,   "broadcast",    0,     false, false, nullptr, 0},
                {Id::Climate,     "climate",      0x744, true,  true,  CLIM, sizeof(CLIM)},
                {Id::Indicators,  "indicators",   0x745, true,  false, IND,  sizeof(IND)},
                {Id::EngineStop,  "engine_stop",  0x7E0, true,  false, ENG,  sizeof(ENG)},
                {Id::EngineWatch, "engine_watch", 0x7E0, true,  false, ENG,  sizeof(ENG)},
                {Id::DdtWatch,    "ddt_watch",    0,     true,  false, nullptr, 0},
            };
            static_assert(sizeof(ROWS) / sizeof(ROWS[0]) == (size_t)Id::Count, "a row a source");
        }

        size_t     count() { return sizeof(ROWS) / sizeof(ROWS[0]); }
        const Row& row(size_t i) { return ROWS[i < count() ? i : 0]; }

        bool find(const char* key, Id& out)
        {
            for (const Row& r : ROWS) if (key && !strcmp(r.key, key)) { out = r.id; return true; }
            return false;
        }
    }
}
