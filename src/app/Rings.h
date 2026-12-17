#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../Features.h"
#include "../rings/SegRing.h"
#include "../link/MoData.h"

// The two PSRAM rings and the live CAN stream (megaopen-2.0.md §13,
// mo-protocol-2.0.md §7, §8): the board's thin edge over the pure parts in
// src/rings/ and src/link/MoData.*. Allocated once, first thing in setup(),
// fixed sizes, never depending on data; nothing written to flash, nothing
// scanned at start. Each ring has its own spinlock; the producers never wait
// beyond it and never allocate.
namespace App
{
    namespace Rings
    {
        enum Id : uint8_t { CAN = 0, LOG = 1 };
        enum Bus : uint8_t { BUS_CAR = 0, BUS_PANEL = 1 };

        constexpr uint32_t CAN_BYTES = 4u * 1024 * 1024;
        constexpr uint32_t CAN_SMALL = 1u * 1024 * 1024;   // PSRAM could not give 4 MB
        constexpr uint32_t CAN_SEG = 64u * 1024;
        constexpr uint32_t LOG_BYTES = 512u * 1024;
        constexpr uint32_t LOG_SEG = 16u * 1024;
        constexpr uint32_t LIVE_RECS = 1024;                // ~1.3 s at 800 fps

#if FEATURE_RINGS
        // setup(), right after LogBus::grow(): the memory, the previous run's
        // last words out of RTC RAM. bootKnown() once App::Boot::logReason()
        // has the boot number (the headers carry it).
        void begin();
        void bootKnown();
        // The LogBus sink (App::LogSetup::sinks): every line into the log
        // ring and the RTC tail.
        void logSink(const char* line, int len, uint32_t ms);

        // A CAN frame: the car's (the car task), the panel's (the loop
        // task's tap, both ways), the board's own on CAN A (tx, CarDiag).
        void frame(uint8_t bus, uint32_t id, bool ext, const uint8_t* data, uint8_t len, bool tx, bool rtr = false);
        // The car task's pass: STATS records when due, the wall clock.
        void tick(uint32_t nowMs);
        // A MARKER record (CapFormat) into the CAN ring: the body's and the
        // power's moments (Rings::BodyMarks, #470). The car task only.
        void marker(const char* text);
        // CapFormat::Mode of the CAN ring (0 change-only, 1 full); not saved.
        void setMode(uint8_t mode);
        uint8_t mode();

        // ---- the link (applink task) ---------------------------------------------
        bool info(uint8_t ring, Link::RingInfo& out);
        ::Rings::Res read(uint8_t ring, uint32_t seg, uint32_t off, uint8_t* out, uint32_t max,
                          uint32_t& n, bool& closed);
        ::Rings::Res ack(uint8_t ring, uint32_t seg);
        // The blackbox's copy (App::Blackbox, the bb task): a segment's
        // first max bytes (its header) and its length, taken together under
        // the lock, so the copied header says where the copy ends even while
        // the newest segment grows.
        ::Rings::Res head(uint8_t ring, uint32_t seg, uint8_t* out, uint32_t max, uint32_t& n, uint32_t& len);
        bool small();          // the CAN ring is CAN_SMALL
        uint32_t ringBytes(uint8_t ring);
        uint32_t segBytes(uint8_t ring);

        void liveStart(const Link::LiveCfg& c);
        void liveStop();
        bool liveOn();
        // A CAN_FRAMES payload into out when one is due; its length, 0 none.
        size_t liveTake(uint64_t nowUs, uint8_t* out);

        // The run before this boot's last log lines (LAST_WORDS); 0 none.
        size_t lastWords(const char*& text);

        // "[rings] can=.. log=.. live=.." for the heartbeat.
        void statusLine(char* buf, size_t n);
#else
        inline void begin() {}
        inline void bootKnown() {}
        inline void frame(uint8_t, uint32_t, bool, const uint8_t*, uint8_t, bool, bool = false) {}
        inline void tick(uint32_t) {}
        inline void marker(const char*) {}
        inline size_t lastWords(const char*& text) { text = nullptr; return 0; }
#endif
    }
}
