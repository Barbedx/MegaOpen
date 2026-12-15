#include "ClimRef.h"

namespace Diag
{
    bool decode21C1(const uint8_t* r, uint8_t n, ClimValues& v)
    {
        // DDT byte k is r[k - 1].
        if (!r || n < 10 || r[0] != 0x61 || r[1] != 0xC1) return false;
        v.outsideC = (int16_t)(r[3] - 40);
        v.coolantC = (int16_t)(r[5] - 40);
        v.evapX10  = (int16_t)(r[7] * 5 - 400);
        v.cabinX10 = (int16_t)(r[8] * 5 - 400);
        v.sunWm2   = (uint16_t)(r[9] * 3);
        v.battX100 = n >= 12 ? (uint16_t)((r[11] * 78 + 5) / 10) : 0;
        return true;
    }

    bool decode2190(const uint8_t* r, uint8_t n, Clim2190& v)
    {
        if (!r || n < 5 || r[0] != 0x61 || r[1] != 0x90) return false;
        v.recirc = (uint8_t)(r[2] >> 5);
        v.setX10 = (uint16_t)(((r[2] & 0x1F) + 30) * 5);
        v.dist   = (uint8_t)(r[3] >> 4);
        v.blower = (uint8_t)(r[3] & 0x0F);
        v.ac     = (uint8_t)(r[4] & 0x0F);
        v.clear  = (uint8_t)((r[4] >> 4) & 1);
        return true;
    }

    bool decode2114(const uint8_t* r, uint8_t n, Indicators& v)
    {
        if (!r || n < 22 || r[0] != 0x61 || r[1] != 0x14) return false;
        v.b6 = r[5];
        v.b22 = r[21];
        v.rightOpen = v.b6 & 0x40;
        v.rightLamp = v.b6 & 0x80;
        v.leftOpen  = v.b6 & 0x08;
        v.leftLamp  = v.b6 & 0x10;
        v.rightOpenStored = v.b22 & 0x40;
        v.leftOpenStored  = v.b22 & 0x08;
        return true;
    }

    bool decode2115(const uint8_t* r, uint8_t n, uint16_t& left, uint16_t& right)
    {
        if (!r || n < 6 || r[0] != 0x61 || r[1] != 0x15) return false;
        left  = (uint16_t)(r[2] << 8 | r[3]);
        right = (uint16_t)(r[4] << 8 | r[5]);
        return true;
    }
}
