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
            const uint8_t B_ABS[] = {SIG_DTC_ABS};
            const uint8_t B_DAE[] = {SIG_DTC_DAE};
            const uint8_t B_CLUSTER[] = {SIG_DTC_CLUSTER};
            const uint8_t B_UCH[] = {SIG_DTC_UCH};
            const uint8_t B_ROOF[] = {SIG_DTC_ROOF};
            const uint8_t B_UPC[] = {SIG_DTC_UPC};
            const uint8_t B_ESCL[] = {SIG_DTC_ESCL};
            const uint8_t B_AIRBAG[] = {SIG_DTC_AIRBAG};
            const uint8_t B_FPA[] = {SIG_DTC_FPA};
            const uint8_t B_GEARBOX[] = {SIG_DTC_GEARBOX};
            const uint8_t B_LPG[] = {SIG_DTC_LPG};
            const Row ROWS[] = {
                {Id::Broadcast,   "broadcast",    0,     false, false, nullptr, 0},
                {Id::Climate,     "climate",      0x744, true,  true,  CLIM, sizeof(CLIM), 2, 60},
                {Id::Indicators,  "indicators",   0x745, true,  true,  IND,  sizeof(IND),  5, 600},
                {Id::EngineStop,  "engine_stop",  0x7E0, true,  false, ENG,  sizeof(ENG)},
                {Id::EngineWatch, "engine_watch", 0x7E0, true,  true,  ENG,  sizeof(ENG),  1, 60},
                {Id::DdtWatch,    "ddt_watch",    0,     true,  false, nullptr, 0},
                {(Id)((uint8_t)Id::BlockFirst + 0), "blk_abs",     0x740, true,  true,  B_ABS, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 1), "blk_dae",     0x742, true,  true,  B_DAE, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 2), "blk_cluster", 0x743, true,  true,  B_CLUSTER, 1, 10, 3600, "cluster_reboot"},
                {(Id)((uint8_t)Id::BlockFirst + 3), "blk_uch",     0x745, true,  true,  B_UCH, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 4), "blk_roof",    0x74B, true,  true,  B_ROOF, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 5), "blk_upc",     0x74D, true,  true,  B_UPC, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 6), "blk_escl",    0x751, true,  true,  B_ESCL, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 7), "blk_airbag",  0x752, true,  true,  B_AIRBAG, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 8), "blk_fpa",     0x755, true,  true,  B_FPA, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 9), "blk_gearbox", 0x7E1, true,  true,  B_GEARBOX, 1, 10, 3600},
                {(Id)((uint8_t)Id::BlockFirst + 10), "blk_lpg",     0x7E2, true,  true,  B_LPG, 1, 10, 3600},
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
