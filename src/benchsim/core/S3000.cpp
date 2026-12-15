#include "S3000.h"
#include <stdio.h>
#include <string.h>

namespace S3k
{
#include "S3000Table.inc"

    size_t reqCount() { return sizeof(S3K_REQS) / sizeof(S3K_REQS[0]); }
    const Req& req(size_t i) { return S3K_REQS[i]; }
    const Field& field(size_t i) { return S3K_FIELDS[i]; }
    const char* str(uint16_t off) { return S3K_POOL + off; }

    const Req* find(uint8_t pid)
    {
        for (const Req& q : S3K_REQS)
            if (q.pid == pid) return &q;
        return nullptr;
    }

    bool value(const uint8_t* r, uint8_t n, const Field& f, char* out, size_t cap)
    {
        if (!cap) return false;
        const int start = f.byte - 1;
        const int nbytes = (f.bit + f.bits - 1) / 8 + 1;
        if (!r || f.byte < 1 || start + nbytes > n) { snprintf(out, cap, "-"); return false; }
        if (f.flags & F_ASCII) {
            size_t k = 0;
            for (int i = 0; i < f.bits / 8 && k + 1 < cap; ++i) {
                const uint8_t c = r[start + i];
                out[k++] = (c >= 0x20 && c < 0x7F) ? (char)c : '.';
            }
            out[k] = 0;
            return true;
        }
        if ((f.flags & F_HEX) || nbytes > 5) {
            size_t k = 0;
            out[0] = 0;
            for (int i = 0; i < nbytes && k + 3 < cap; ++i) k += snprintf(out + k, cap - k, "%02X", r[start + i]);
            return true;
        }
        uint64_t raw = 0;
        for (int i = 0; i < nbytes; ++i) raw = raw << 8 | r[start + i];
        const int shift = nbytes * 8 - f.bit - f.bits;
        const uint64_t mask = f.bits >= 64 ? ~0ull : ((1ull << f.bits) - 1);
        uint64_t u = (raw >> shift) & mask;
        int64_t v = (int64_t)u;
        if ((f.flags & F_SIGNED) && f.bits < 64 && (u >> (f.bits - 1)) & 1) v = (int64_t)(u | ~mask);
        if (f.flags & F_SCALED) {
            const double x = ((double)v * f.step + f.offset) / (f.div ? f.div : 1.0f);
            snprintf(out, cap, "%.*f", (int)f.dec, x);
        } else {
            snprintf(out, cap, "%lld", (long long)v);
        }
        return true;
    }

    uint16_t describe(const Req& q, const uint8_t* r, uint8_t n, size_t maxLine, LineFn line, void* ctx)
    {
        char buf[360];
        if (maxLine >= sizeof(buf)) maxLine = sizeof(buf) - 1;
        size_t k = 0;
        uint16_t done = 0;
        for (uint16_t i = 0; i < q.count; ++i) {
            const Field& f = S3K_FIELDS[q.first + i];
            char v[48];
            if (!value(r, n, f, v, sizeof(v))) continue;
            const char* u = str(f.unit);
            char item[200];
            const int len = snprintf(item, sizeof(item), "%s=%s%s%s", str(f.name), v, u[0] ? " " : "", u);
            if (len <= 0) continue;
            const size_t need = (size_t)len + (k ? 2 : 0);
            if (k && k + need > maxLine) {
                buf[k] = 0;
                line(buf, ctx);
                k = 0;
            }
            if (k) { buf[k++] = ';'; buf[k++] = ' '; }
            size_t c = (size_t)len < maxLine - k ? (size_t)len : maxLine - k;
            memcpy(buf + k, item, c);
            k += c;
            ++done;
        }
        if (k) { buf[k] = 0; line(buf, ctx); }
        return done;
    }
}
