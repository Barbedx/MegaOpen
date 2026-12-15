#include "media/AppBeat.h"

#include <atomic>

namespace AppBeat
{
    namespace
    {
        // The bands bytewise-max since the last take, packed; the level likewise.
        std::atomic<uint64_t> s_bands{0};
        std::atomic<uint32_t> s_level{0};
        std::atomic<uint32_t> s_lastMs{0};
        std::atomic<uint32_t> s_count{0};
        std::atomic<bool>     s_any{false};

        uint64_t maxBytes(uint64_t a, uint64_t b)
        {
            uint64_t out = 0;
            for (uint8_t i = 0; i < BANDS; ++i) {
                const uint64_t x = (a >> (8 * i)) & 0xFF, y = (b >> (8 * i)) & 0xFF;
                out |= (x > y ? x : y) << (8 * i);
            }
            return out;
        }
    }

    bool feed(const uint8_t* p, size_t n, uint32_t nowMs)
    {
        if (!p || n < PAYLOAD) return false;
        uint64_t in = 0;
        for (uint8_t i = 0; i < BANDS; ++i) in |= (uint64_t)p[1 + i] << (8 * i);
        uint64_t old = s_bands.load(std::memory_order_relaxed);
        while (!s_bands.compare_exchange_weak(old, maxBytes(old, in), std::memory_order_relaxed)) {}
        uint32_t lv = s_level.load(std::memory_order_relaxed);
        while (p[0] > lv && !s_level.compare_exchange_weak(lv, p[0], std::memory_order_relaxed)) {}
        s_lastMs.store(nowMs, std::memory_order_relaxed);
        s_any.store(true, std::memory_order_release);
        s_count.fetch_add(1, std::memory_order_relaxed);
        return true;
    }

    bool take(uint8_t* bands, uint8_t& level, uint32_t nowMs)
    {
        if (!s_any.load(std::memory_order_acquire) ||
            (uint32_t)(nowMs - s_lastMs.load(std::memory_order_relaxed)) > FRESH_MS)
            return false;
        // No feed since the last take (a picture came quicker): that one again.
        static uint64_t s_was = 0;
        static uint8_t  s_wasLevel = 0;
        static uint32_t s_wasCount = 0;
        const uint32_t c = s_count.load(std::memory_order_relaxed);
        if (c != s_wasCount) {
            s_wasCount = c;
            s_was = s_bands.exchange(0, std::memory_order_relaxed);
            s_wasLevel = (uint8_t)s_level.exchange(0, std::memory_order_relaxed);
        }
        for (uint8_t i = 0; i < BANDS; ++i) bands[i] = (uint8_t)(s_was >> (8 * i));
        level = s_wasLevel;
        return true;
    }

    uint32_t count() { return s_count.load(std::memory_order_relaxed); }
}
