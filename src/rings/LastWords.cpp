#include "LastWords.h"
#include <string.h>

namespace Rings
{
    void LastWords::put(char c)
    {
        buf[head] = c;
        head = head + 1 == CAP ? 0 : head + 1;
        if (used < CAP) ++used;
    }

    void LastWords::line(const char* s, size_t n)
    {
        if (!valid()) clear();
        if (n > CAP - 1) { s += n - (CAP - 1); n = CAP - 1; }
        // Invalid while it is written: a reset half-way leaves a clean miss,
        // not a tail with indices that do not match its bytes.
        magic = 0;
        for (size_t i = 0; i < n; ++i) put(s[i] == '\n' ? ' ' : s[i]);
        put('\n');
        seal();
    }

    size_t LastWords::copy(char* out, size_t cap) const
    {
        if (!valid() || !used) return 0;
        uint32_t at = head >= used ? head - used : head + CAP - used;
        uint32_t left = used;
        // Wrapped: the first line may be cut, start after its end.
        if (used == CAP) {
            while (left && buf[at] != '\n') { at = at + 1 == CAP ? 0 : at + 1; --left; }
            if (left) { at = at + 1 == CAP ? 0 : at + 1; --left; }
        }
        size_t n = 0;
        while (left && n < cap) {
            out[n++] = buf[at];
            at = at + 1 == CAP ? 0 : at + 1;
            --left;
        }
        return n;
    }
}
