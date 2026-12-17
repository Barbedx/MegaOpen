#include "Rings.h"
#if FEATURE_RINGS
#include <Arduino.h>
#include <esp_attr.h>
#include <esp_heap_caps.h>
#include <esp_system.h>
#include <esp_timer.h>
#include <string.h>
#include <time.h>
#include "../Version.h"
#include "../rings/CanLog.h"
#include "../rings/LastWords.h"
#include "../utils/Log.h"
#include "../utils/WallClock.h"

// The linker's start of RTC no-init RAM (the IDF's sections.ld).
extern "C" uint32_t _rtc_noinit_start;

namespace App
{
    namespace Rings
    {
        namespace
        {
            using ::Rings::Res;
            using ::Rings::SegRing;

            // The run before this one's last lines live here across a crash,
            // a watchdog or esp_restart(); garbage after a power-up.
            RTC_NOINIT_ATTR ::Rings::LastWords s_rtc;
            char*  s_lw = nullptr;      // the previous run's, copied out at begin()
            size_t s_lwN = 0;

            struct Ring {
                SegRing ring;
                portMUX_TYPE mux = portMUX_INITIALIZER_UNLOCKED;
                uint32_t bytes = 0;
            };
            Ring s_can, s_log;
            ::Rings::CanLog  s_canLog;
            ::Rings::TextLog s_text;
            ::Rings::CanLog::Mem* s_mem = nullptr;
            bool s_small = false;

            portMUX_TYPE s_liveMux = portMUX_INITIALIZER_UNLOCKED;
            Link::LiveQueue s_live;
            Link::LiveCfg   s_liveCfg;
            volatile bool   s_liveOn = false;
            uint64_t        s_liveSent = 0;

            void* psram(size_t n) { return heap_caps_malloc(n, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT); }

            bool alloc(Ring& r, uint32_t bytes, uint32_t seg)
            {
                const uint32_t slots = bytes / seg;
                auto* meta = (SegRing::Slot*)psram(sizeof(SegRing::Slot) * slots);
                auto* buf = (uint8_t*)psram(bytes);
                if (!meta || !buf) {
                    heap_caps_free(meta);
                    heap_caps_free(buf);
                    return false;
                }
                r.ring.begin(buf, meta, slots, seg);
                r.bytes = bytes;
                return true;
            }

            Ring* ringOf(uint8_t id) { return id == CAN ? &s_can : id == LOG ? &s_log : nullptr; }
        }

        void begin()
        {
            // The last words first: nothing has logged into s_rtc yet this run.
            if (esp_reset_reason() != ESP_RST_POWERON && s_rtc.valid()) {
                s_lw = (char*)psram(::Rings::LastWords::CAP);
                if (s_lw) s_lwN = s_rtc.copy(s_lw, ::Rings::LastWords::CAP);
            }
            s_rtc.clear();

            // Fixed sizes, once; a board that cannot give 4 MB records 1 MB
            // and says so (HELLO `small`).
            if (!alloc(s_can, CAN_BYTES, CAN_SEG)) s_small = alloc(s_can, CAN_SMALL, CAN_SEG);
            s_mem = (::Rings::CanLog::Mem*)psram(sizeof(::Rings::CanLog::Mem));
            alloc(s_log, LOG_BYTES, LOG_SEG);
            s_text.begin(s_log.ring, 0);
            auto* live = (Link::LiveRec*)psram(sizeof(Link::LiveRec) * LIVE_RECS);
            if (live) s_live.begin(live, LIVE_RECS);
        }

        void bootKnown()
        {
            const uint32_t boot = MegaOpen::bootNo();
            portENTER_CRITICAL(&s_log.mux);
            s_text.setBoot(boot);
            portEXIT_CRITICAL(&s_log.mux);
            if (!s_mem || !s_can.ring.ready()) {
                LOGW("rings", "CAN ring: no PSRAM for it (%u kB asked)", (unsigned)(CAN_BYTES / 1024));
                return;
            }
            CapFormat::Header h;
            h.boot = boot;
            h.session = boot;
            h.bitrate[0] = 500000;
            strncpy(h.build, MegaOpen::buildId(), sizeof(h.build) - 1);
            portENTER_CRITICAL(&s_can.mux);
            s_canLog.begin(s_can.ring, *s_mem, h, millis());
            portEXIT_CRITICAL(&s_can.mux);
            LOGI("rings", "CAN %u kB%s, log %u kB, live %u, last words %u B", (unsigned)(s_can.bytes / 1024),
                 s_small ? " (small)" : "", (unsigned)(s_log.bytes / 1024), (unsigned)LIVE_RECS, (unsigned)s_lwN);
            // The recovery image keeps them across its boot only at the start of
            // RTC no-init RAM (src/recovery/RecoveryMain.cpp s_mainWords).
            // Through a volatile: two distinct objects compare unequal to the
            // compiler, whatever the linker made of them.
            const volatile uintptr_t start = (uintptr_t)&::_rtc_noinit_start;
            if ((uintptr_t)&s_rtc != start)
                LOGW("rings", "last words at %p, not at the start of RTC no-init (0x%08x): a recovery boot overwrites them",
                     (const void*)&s_rtc, (unsigned)start);
        }

        void logSink(const char* line, int len, uint32_t ms)
        {
            if (len <= 0) return;
            // The LogBus task is the only writer of both.
            s_rtc.line(line, (size_t)len);
            portENTER_CRITICAL(&s_log.mux);
            s_text.line(line, (size_t)len, ms);
            portEXIT_CRITICAL(&s_log.mux);
        }

        void frame(uint8_t bus, uint32_t id, bool ext, const uint8_t* data, uint8_t len, bool tx, bool rtr)
        {
            if (len > 8) len = 8;
            const uint32_t w = CapFormat::idWord(id, ext, bus);
            if (s_liveOn && (s_liveCfg.buses & (1u << bus)) && (!tx || (s_liveCfg.flags & 1))) {
                Link::LiveRec r;
                r.us = (uint64_t)esp_timer_get_time();
                r.w = w;
                r.len = len;
                r.flags = (uint8_t)((tx ? Link::LIVE_TX : 0) | (rtr ? Link::LIVE_RTR : 0));
                memset(r.data, 0, 8);
                memcpy(r.data, data, len);
                portENTER_CRITICAL(&s_liveMux);
                s_live.push(r);
                portEXIT_CRITICAL(&s_liveMux);
            }
            if (!s_canLog.ready()) return;
            CapFormat::Rec r;
            r.t = millis();
            r.w = w;
            r.len = len;
            r.kind = CapFormat::FRAME;
            memcpy(r.data, data, len);
            portENTER_CRITICAL(&s_can.mux);
            s_canLog.frame(r);
            portEXIT_CRITICAL(&s_can.mux);
        }

        void tick(uint32_t nowMs)
        {
            if (!s_canLog.ready()) return;
            const bool wall = WallClock::known();
            const time_t sec = wall ? time(nullptr) : 0;
            portENTER_CRITICAL(&s_can.mux);
            if (wall) s_canLog.setWall((uint32_t)sec, nowMs);
            s_canLog.tick(nowMs);
            portEXIT_CRITICAL(&s_can.mux);
        }

        void marker(const char* text)
        {
            if (!s_canLog.ready()) return;
            static uint16_t no = 0;
            CapFormat::Rec r[(CapFormat::MARK_TEXT_MAX + 7) / 8 + 1];
            const size_t n = CapFormat::markerRecs(no++, text, millis(), r, sizeof(r) / sizeof(r[0]));
            portENTER_CRITICAL(&s_can.mux);
            for (size_t i = 0; i < n; ++i) s_canLog.record(r[i]);
            portEXIT_CRITICAL(&s_can.mux);
        }

        void setMode(uint8_t mode)
        {
            portENTER_CRITICAL(&s_can.mux);
            s_canLog.setMode(mode, millis());
            portEXIT_CRITICAL(&s_can.mux);
        }

        uint8_t mode() { return s_canLog.mode(); }

        bool info(uint8_t ring, Link::RingInfo& o)
        {
            Ring* r = ringOf(ring);
            if (!r) return false;
            portENTER_CRITICAL(&r->mux);
            o.ring = ring;
            o.flags = ring == CAN && s_small ? 1 : 0;
            o.oldest = r->ring.oldest();
            o.newest = r->ring.newest();
            o.newestLen = r->ring.newestLen();
            o.lost = r->ring.lost();
            o.lostFrames = r->ring.lostFrames();
            o.ackedUpTo = r->ring.ackedUpTo();
            portEXIT_CRITICAL(&r->mux);
            return true;
        }

        Res read(uint8_t ring, uint32_t seg, uint32_t off, uint8_t* out, uint32_t max, uint32_t& n, bool& closed)
        {
            Ring* r = ringOf(ring);
            n = 0;
            closed = false;
            if (!r) return Res::Range;
            // Under the lock: the newest segment's header changes with every
            // record. At most a link frame's bytes (~1 kB) are copied.
            portENTER_CRITICAL(&r->mux);
            const Res res = r->ring.read(seg, off, out, max, n, closed);
            portEXIT_CRITICAL(&r->mux);
            return res;
        }

        Res ack(uint8_t ring, uint32_t seg)
        {
            Ring* r = ringOf(ring);
            if (!r) return Res::Range;
            portENTER_CRITICAL(&r->mux);
            const Res res = r->ring.ack(seg);
            portEXIT_CRITICAL(&r->mux);
            return res;
        }

        Res head(uint8_t ring, uint32_t seg, uint8_t* out, uint32_t max, uint32_t& n, uint32_t& len)
        {
            Ring* r = ringOf(ring);
            n = len = 0;
            if (!r) return Res::Range;
            bool closed = false;
            portENTER_CRITICAL(&r->mux);
            const Res res = r->ring.read(seg, 0, out, max, n, closed);
            if (res == Res::Ok) len = r->ring.lenOf(seg);
            portEXIT_CRITICAL(&r->mux);
            return res;
        }

        bool small() { return s_small; }
        uint32_t ringBytes(uint8_t ring) { const Ring* r = ringOf(ring); return r ? r->bytes : 0; }
        uint32_t segBytes(uint8_t ring) { return ring == CAN ? CAN_SEG : ring == LOG ? LOG_SEG : 0; }

        void liveStart(const Link::LiveCfg& c)
        {
            portENTER_CRITICAL(&s_liveMux);
            s_liveCfg = c;
            s_live.clear();
            s_liveOn = true;
            portEXIT_CRITICAL(&s_liveMux);
            s_liveSent = (uint64_t)esp_timer_get_time();
        }

        void liveStop()
        {
            portENTER_CRITICAL(&s_liveMux);
            s_liveOn = false;
            s_live.clear();
            portEXIT_CRITICAL(&s_liveMux);
        }

        bool liveOn() { return s_liveOn; }

        size_t liveTake(uint64_t nowUs, uint8_t* out)
        {
            if (!s_liveOn) return 0;
            size_t n = 0;
            portENTER_CRITICAL(&s_liveMux);
            const uint32_t count = s_live.size();
            const uint64_t first = count ? s_live.front().us : 0;
            if (Link::liveDue(count, first, s_liveSent, nowUs, s_liveCfg.batchMs))
                n = Link::liveBatch(s_live, nowUs, s_live.dropped(), out);
            portEXIT_CRITICAL(&s_liveMux);
            if (n) s_liveSent = nowUs;
            return n;
        }

        size_t lastWords(const char*& text)
        {
            text = s_lw;
            return s_lwN;
        }

        void statusLine(char* buf, size_t n)
        {
            Link::RingInfo c{}, l{};
            info(CAN, c);
            info(LOG, l);
            snprintf(buf, n, "[rings] can %lu..%lu lost=%lu/%lu acked=%lu mode=%s, log %lu..%lu lost=%lu acked=%lu, live=%s",
                     (unsigned long)c.oldest, (unsigned long)c.newest, (unsigned long)c.lost,
                     (unsigned long)c.lostFrames, (unsigned long)c.ackedUpTo, mode() ? "full" : "change",
                     (unsigned long)l.oldest, (unsigned long)l.newest, (unsigned long)l.lost,
                     (unsigned long)l.ackedUpTo, s_liveOn ? "on" : "off");
        }
    }
}
#endif
