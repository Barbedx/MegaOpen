#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../Features.h"
#include "../rings/Blackbox.h"
#include "../rings/SegRing.h"
#include "../link/MoData.h"

// The blackbox's edge (megaopen-2.0.md §14 decision 6a, mo-protocol-2.0.md
// §9): the `blackbox` partition (partitions_16mb.csv, raw, 2 x 4 MB slots),
// the slot states (src/rings/Blackbox.h, pure) under one spinlock, and the
// "bb" task that does every flash write and erase:
//   * an event (save()) copies the PSRAM CAN ring (App::Rings) into an empty
//     slot with page programs only, one page every PAGE_GAP_MS; never an
//     erase at the event. The engine's stop-frame reply (CarDiag) goes first.
//   * the app's ack programs the slot's ack mark, then the erase-ahead clears
//     the slot one 4 kB sector every ERASE_GAP_MS, the header's last; while
//     the car bus has traffic only when no slot is empty (an erase stalls the
//     flash cache, and the CAN A drain with it: Rings::Bb::Slots::eraseNow).
//   * every page and erase waits for a quiet USB link first (src/utils/
//     FlashGate.h), a dump DUMP_HOLD_MS in all, an erase ERASE_PUT_OFF times.
//   * start reads the slot headers only (one 64-byte read each; a blank
//     one also its 4 kB sector, see Rings::Bb::blankTrust).
// No empty slot: the event is counted and logged, nothing the app has not
// taken is overwritten.
namespace App
{
    namespace Blackbox
    {
        constexpr uint8_t  SLOTS = 2;
        constexpr uint32_t PAGE_GAP_MS = 3;       // ~85 kB/s: 4 MB in ~50 s
        constexpr uint32_t ERASE_GAP_MS = 1000;   // one sector a second: a 200 kB dump ~50 s, 4 MB of garbage ~17 min
        constexpr uint32_t DUMP_HOLD_MS = 10000;  // a dump is at most this much longer for a busy link
        constexpr uint8_t  ERASE_PUT_OFF = 5;     // a sector waits for a quiet link this many times
        constexpr uint16_t STOP_MAX = 128;        // the stop-frame reply kept (Diag::REPLY_MAX)

        enum class Save : uint8_t { Ok, NoSlot, Busy, Off };

#if FEATURE_BLACKBOX
        // setup(), after App::Rings::bootKnown(): the partition, its headers,
        // the task. Logs and stays off when the partition is not there.
        void begin();
        bool on();

        // ---- any task ------------------------------------------------------------
        // An event: the CAN ring into an empty slot; stop = the engine's
        // `17 FF 00` reply for it (nullptr none). seq: the event's number.
        Save save(::Rings::Bb::Event e, uint32_t& seq, const uint8_t* stop = nullptr, uint16_t stopLen = 0);

        // ---- the link (applink task) -----------------------------------------------
        // BB_INFO's entries; how many (SLOTS at most).
        uint8_t list(Link::BbEntry* out, uint8_t cap);
        // Up to max bytes of the slot (header + data) from off. total: the
        // slot's bytes. Gone: not this seq, not dumped/taken, or erased
        // under the read. Range: off past total.
        ::Rings::Res read(uint8_t slot, uint32_t seq, uint32_t off, uint8_t* out, uint32_t max, uint32_t& n,
                          uint32_t& total);
        // BB_ACK. False: gone.
        bool ack(uint8_t slot, uint32_t seq);

        // "[bb] ..." for the heartbeat.
        void statusLine(char* buf, size_t n);
#else
        inline void begin() {}
        inline bool on() { return false; }
        inline Save save(::Rings::Bb::Event, uint32_t& seq, const uint8_t* = nullptr, uint16_t = 0) { seq = 0; return Save::Off; }
#endif
    }
}
