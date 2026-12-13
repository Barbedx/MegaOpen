#pragma once
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>

// The car file against its copy on GitHub (CfgSync.h): which side is newer.
// Pure: env:native tests it (test_cfgsync).
//
// Three shas of the file's text, each git's blob sha (what the contents API
// reports for a file): `base` the one both sides last agreed on (kept in NVS),
// `local` the board's file now, `remote` GitHub's now ("" = no file there).
// The board has no clock of its own, so nothing here compares dates.
namespace CfgSync
{
    constexpr size_t SHA_LEN = 40;

    enum class Verdict : uint8_t {
        Unknown,    // not checked this boot
        Same,       // both sides hold the same text
        Push,       // only the board changed since `base` (or GitHub has no file)
        Pull,       // only GitHub changed
        Conflict,   // both changed, or they differ and nothing says who moved
    };

    inline const char* verdictId(Verdict v)
    {
        switch (v) {
            case Verdict::Same:     return "same";
            case Verdict::Push:     return "push";
            case Verdict::Pull:     return "pull";
            case Verdict::Conflict: return "conflict";
            default:                return "unknown";
        }
    }

    inline Verdict decide(const char* base, const char* local, const char* remote)
    {
        if (!remote[0]) return Verdict::Push;
        if (!strcmp(local, remote)) return Verdict::Same;
        if (!base[0]) return Verdict::Conflict;
        if (!strcmp(local, base)) return Verdict::Pull;
        if (!strcmp(remote, base)) return Verdict::Push;
        return Verdict::Conflict;
    }

    namespace detail
    {
        struct Sha1 {
            uint32_t h[5] = {0x67452301u, 0xEFCDAB89u, 0x98BADCFEu, 0x10325476u, 0xC3D2E1F0u};
            uint8_t  blk[64];
            uint64_t bytes = 0;

            static uint32_t rol(uint32_t v, uint8_t n) { return (v << n) | (v >> (32 - n)); }
            void block()
            {
                uint32_t w[80];
                for (uint8_t i = 0; i < 16; ++i)
                    w[i] = (uint32_t)blk[4 * i] << 24 | (uint32_t)blk[4 * i + 1] << 16 |
                           (uint32_t)blk[4 * i + 2] << 8 | blk[4 * i + 3];
                for (uint8_t i = 16; i < 80; ++i) w[i] = rol(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
                uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4];
                for (uint8_t i = 0; i < 80; ++i) {
                    uint32_t f, k;
                    if (i < 20)      { f = (b & c) | (~b & d);          k = 0x5A827999u; }
                    else if (i < 40) { f = b ^ c ^ d;                   k = 0x6ED9EBA1u; }
                    else if (i < 60) { f = (b & c) | (b & d) | (c & d); k = 0x8F1BBCDCu; }
                    else             { f = b ^ c ^ d;                   k = 0xCA62C1D6u; }
                    const uint32_t t = rol(a, 5) + f + e + k + w[i];
                    e = d; d = c; c = rol(b, 30); b = a; a = t;
                }
                h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e;
            }
            void add(const uint8_t* p, size_t n)
            {
                for (size_t i = 0; i < n; ++i) {
                    blk[bytes++ % 64] = p[i];
                    if (bytes % 64 == 0) block();
                }
            }
            void finish(uint8_t out[20])
            {
                const uint64_t bits = bytes * 8;
                const uint8_t one = 0x80, zero = 0;
                add(&one, 1);
                while (bytes % 64 != 56) add(&zero, 1);
                uint8_t len[8];
                for (uint8_t i = 0; i < 8; ++i) len[i] = (uint8_t)(bits >> (56 - 8 * i));
                add(len, 8);
                for (uint8_t i = 0; i < 5; ++i) {
                    out[4 * i] = (uint8_t)(h[i] >> 24); out[4 * i + 1] = (uint8_t)(h[i] >> 16);
                    out[4 * i + 2] = (uint8_t)(h[i] >> 8); out[4 * i + 3] = (uint8_t)h[i];
                }
            }
        };
    }

    // Git's blob sha of `n` bytes, as 40 hex characters and a NUL.
    inline void blobSha(const uint8_t* d, size_t n, char out[SHA_LEN + 1])
    {
        detail::Sha1 s;
        char head[24];
        const int hn = snprintf(head, sizeof(head), "blob %u", (unsigned)n);
        s.add((const uint8_t*)head, (size_t)hn + 1);     // with its NUL
        s.add(d, n);
        uint8_t raw[20];
        s.finish(raw);
        for (uint8_t i = 0; i < 20; ++i) snprintf(out + 2 * i, 3, "%02x", raw[i]);
    }

    // 40 lowercase hex characters: what GitHub's "sha" must look like.
    inline bool shaOk(const char* s)
    {
        if (!s || strlen(s) != SHA_LEN) return false;
        for (size_t i = 0; i < SHA_LEN; ++i)
            if (!((s[i] >= '0' && s[i] <= '9') || (s[i] >= 'a' && s[i] <= 'f'))) return false;
        return true;
    }

    // The app's file (CfgSync::APP_PATH, docs/design/cloud-sync.md §2.3): the
    // board does not read it, it only checks it is one JSON object of at most
    // `max` bytes. nullptr: fine; else "cl_app_big" or "cl_app_json".
    // `scratch` is an ArduinoJson JsonDocument that holds the parse (the
    // board's is in PSRAM), cleared after; a template so this header needs
    // no ArduinoJson (Cloud.h includes it, and its NAME_MAX must come before
    // <limits.h>'s).
    template <class Doc>
    inline const char* appCheck(const char* json, size_t n, size_t max, Doc& scratch)
    {
        if (n > max) return "cl_app_big";
        if (!json || !n) return "cl_app_json";
        size_t i = 0;
        while (i < n && (json[i] == ' ' || json[i] == '\t' || json[i] == '\r' || json[i] == '\n')) ++i;
        if (i == n || json[i] != '{') return "cl_app_json";           // one object, nothing else
        const bool ok = !deserializeJson(scratch, json, n);
        scratch.clear();
        return ok ? nullptr : "cl_app_json";
    }

    // The three files' switches in NVS "cfgsync" (one each since cloud S2;
    // the old shared "on" moved into them by cfg/Migrations' v12) and what
    // they are on a board that never stored one: the two config files on, as
    // the shared switch was; the app's file off until the owner turns it on.
    constexpr const char* ON_KEYS[3]    = {"onCar", "onSet", "onApp"};   // File::Car, Settings, App
    constexpr bool        ON_DEFAULT[3] = {true, true, false};
}
