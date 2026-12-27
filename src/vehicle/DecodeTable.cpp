#include "DecodeTable.h"
#include <stdio.h>

namespace Vehicle
{
    // ---- the table -------------------------------------------------------------

    void DecodeTable::factory()
    {
        uint16_t n = 0;
        const DecodeRow* d = CanDecode::defaults(n);
        row.assign(d, n < MAX_ROWS ? n : MAX_ROWS);
        k.clear();
    }

    int DecodeTable::rowOf(uint8_t sig) const
    {
        for (uint16_t i = 0; i < row.size(); ++i) if (row[i].sig == sig) return i;
        return -1;
    }

    int DecodeTable::constOf(uint8_t sig) const
    {
        for (uint16_t i = 0; i < k.size(); ++i) if (k[i].sig == sig) return i;
        return -1;
    }

    bool DecodeTable::measured(uint8_t sig) const
    {
        bool any = false;
        for (uint16_t i = 0; i < row.size(); ++i) {
            if (row[i].sig != sig) continue;
            if (row[i].flags & DF_HYPOTHESIS) return false;
            any = true;
        }
        return any;
    }

    bool DecodeTable::factoryMeasured(uint8_t sig)
    {
        uint16_t n = 0;
        const DecodeRow* d = CanDecode::defaults(n);
        bool any = false;
        for (uint16_t i = 0; i < n; ++i) {
            if (d[i].sig != sig) continue;
            if (d[i].flags & DF_HYPOTHESIS) return false;
            any = true;
        }
        return any;
    }

    // ---- the `can` object ---------------------------------------------------------

    namespace DecodeJson
    {
        int canJson(char* b, size_t cap, const DecodeRow& r)
        {
            const bool ext = (r.flags & DF_EXT) != 0;
            const int n = snprintf(b, cap,
                                   "{\"id\":\"0x%0*lX\",\"byte\":%u,\"len\":%u,\"shift\":%u,\"mask\":\"%lX\","
                                   "\"mul\":%d,\"div\":%d,\"add\":%ld,\"le\":%s,\"signed\":%s,\"hyp\":%s,"
                                   "\"latch\":%s,\"key\":%s,\"state2\":%u,\"holdMs\":%u,\"none\":%s}",
                                   ext ? 8 : 3, (unsigned long)r.canId, (unsigned)r.startByte,
                                   (unsigned)r.numBytes, (unsigned)r.shift, (unsigned long)r.mask,
                                   (int)r.mul, (int)(r.div ? r.div : 1), (long)r.add,
                                   (r.flags & DF_LE) ? "true" : "false",
                                   (r.flags & DF_SIGNED) ? "true" : "false",
                                   (r.flags & DF_HYPOTHESIS) ? "true" : "false",
                                   (r.flags & DF_LATCH) ? "true" : "false",
                                   (r.flags & DF_KEY) ? "true" : "false",
                                   !(r.flags & DF_STATE2) ? 0u : (r.flags & DF_STATE2_INV) ? 2u : 1u,
                                   (unsigned)r.holdMs,
                                   (r.flags & DF_NONE) ? "true" : "false");
            return n < 0 ? 0 : (size_t)n < cap ? n : (int)cap - 1;
        }
    }
}
