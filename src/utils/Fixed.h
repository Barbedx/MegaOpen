#pragma once
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>

// A scaled integer with its decimal point placed, the one way every reply,
// page row, rule text and glass value writes one: 1368, 2 -> "13.68";
// -5, 1 -> "-0.5"; -40, 0 -> "-40". `dec` up to 9; `trim` cuts trailing
// zeros and a bare point (52.500 -> 52.5, 47.00 -> 47). Returns b.
namespace Fixed
{
    inline const char* text(char* b, size_t cap, int64_t v, uint8_t dec, bool trim = false)
    {
        if (!cap) return b;
        if (!dec) { snprintf(b, cap, "%lld", (long long)v); return b; }
        uint64_t p = 1;
        for (uint8_t i = 0; i < dec; ++i) p *= 10;
        const uint64_t a = v < 0 ? (uint64_t)(-(v + 1)) + 1 : (uint64_t)v;
        int n = snprintf(b, cap, "%s%llu.%0*llu", v < 0 ? "-" : "", (unsigned long long)(a / p), (int)dec,
                         (unsigned long long)(a % p));
        if (trim) {
            if (n >= (int)cap) n = (int)cap - 1;
            while (n > 0 && b[n - 1] == '0') b[--n] = 0;
            if (n > 0 && b[n - 1] == '.') b[--n] = 0;
        }
        return b;
    }
}
