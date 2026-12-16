#pragma once
#include <stddef.h>
#include <stdint.h>

// The board's one read of its own on CAN A (megaopen-2.0.md §14 decision 9):
// the engine ECU's stop-frame. Every other read is the app's now (DIAG_REQ,
// the ELM channel; mo-protocol-2.0.md §10, §11), checked by Diag::Obd::check.
//
// When the S3000 (0x7E0 -> 0x7E8) raises a fault flag with the engine
// running, 0x181 byte 5 bit 7 or 0x551 byte 3 bit 2 (both seen only in the
// Check Injection drive of 2026-12-13, docs/BACKLOG.md), the board reads
// `17 FF 00` (the fault codes) itself, so the codes of that moment are caught
// with no app; the reply goes with the blackbox event (decision 6a). Reads
// only, in the S3000's `10 C0` session (owner, form #412, 2026-12-16; boot
// 2155: this S3000 answers `7F 17 80` in the default session): `10 C0`, then
// `17 FF 00`, nothing else (no 3E, no 10 81: the session lapses by itself),
// no clear, no write. At most one read every GAP_MS and MAX a boot.
//
// Pure (no Arduino): the host tests drive it.
namespace Diag
{
    constexpr uint32_t ENG_REQ  = 0x7E0;
    constexpr uint32_t ENG_RESP = 0x7E8;
    constexpr uint32_t REPLY_TIMEOUT_MS = 1000;   // the first frame, and between frames
    constexpr uint8_t  REPLY_MAX = 128;           // 17 FF 00: 2 + 3 x 42 codes

    // The board's own allowlist, the one choke point for what it asks by
    // itself: `10 C0` and `17 FF 00` to ENG_REQ. Nothing else, to no other id.
    bool allowed(uint32_t reqId, const uint8_t* req, uint8_t n);

    // `57 N (code hi, code lo, status) x N`: the code is the OBD P-code's
    // number (0x0335 = P0335); status bit 0x40 stored, 0x20 present (DDT's
    // bit 1 / bit 2 counted from the MSB), the low bits the failure type.
    // false: not 57, or shorter than N says (out still gets what came).
    struct EngDtc { uint16_t code = 0; uint8_t status = 0; };
    constexpr uint8_t ENG_DTC_MAX = 20;
    bool decodeEngDtc(const uint8_t* r, uint8_t n, EngDtc* out, uint8_t cap, uint8_t& count);
    // DDT's short name for a code, "" when it is not in the S3000 list.
    const char* engDtcName(uint16_t code);

    namespace Eng
    {
        // The stop-frame's requests in order: step 0 `10 C0` (the session),
        // step 1 `17 FF 00` (the codes, the result). The read goes whatever
        // the session's reply (an ECU that needs none answers it anyway).
        constexpr uint8_t STEPS = 2;
        // Step `step`'s request and its length; nullptr past the last.
        const uint8_t* stepRequest(uint8_t step, uint8_t& n);
        // A stop-frame's result is the codes only when its read step (the
        // last) was sent (`readSent`) and ended `ok` with a `57` reply: the
        // session's reply, a read that never went out, an empty or another
        // reply are no codes (a failed read: Trigger::retry, counted once,
        // by taken() at the first step).
        bool isCodes(uint8_t step, bool readSent, bool ok, const uint8_t* r, uint16_t n);

        // One stop-frame's steps, as CarDiag::engLoop walks them (pure: test_diag).
        // begin() gives `10 C0`; when a step ends, whatever its status (a
        // timeout too: the read goes anyway), next() gives the following
        // request, or nullptr when the stop-frame is over: then result() says
        // whether it read codes, once; no codes is one failed read for the
        // caller's Trigger::retry.
        class Steps {
        public:
            const uint8_t* begin(uint8_t& n) { _step = 0; _readSent = false; _over = false; return stepRequest(0, n); }
            // The step in flight ended: the next request, nullptr when over.
            const uint8_t* next(uint8_t& n);
            // The request next() gave was queued (true) or not (false: over, no codes).
            void queued(bool ok);
            bool over() const { return _over; }
            uint8_t step() const { return _step; }
            bool readSent() const { return _readSent; }
            // Over: the read step's own reply `r` (status `ok`) is codes.
            bool result(bool ok, const uint8_t* r, uint16_t n) const { return _over && isCodes(_step, _readSent, ok, r, n); }
        private:
            uint8_t _step = 0;
            bool _readSent = false, _over = true;
        };
        // The blackbox's event numbers (mo-protocol-2.0.md §9).
        enum class Event : uint8_t { None = 0, Flag181 = 1, Flag551 = 2 };
        const char* eventName(Event e);              // "flag 181", "flag 551", ""

        constexpr uint32_t GAP_MS = 60000;           // between two reads
        // A failed read's first retry: the car, boot 2151, sent 17 FF 00 0.8 s
        // after the ECU woke (the crank -> run frame) and got nothing; 5 s on
        // the engine runs. Later retries wait GAP_MS.
        constexpr uint32_t RETRY_MS = 5000;
        constexpr uint8_t  MAX = 8;                  // reads a boot
        constexpr uint8_t  RUN_UNKNOWN = 0xFF;
        // The ECU's MIL (X84 matrix v84.05, ECM_GeneralStatus 0x551 byte 4
        // bits 6-5 «Voyant défaut dépollution»): 0 off, 1 on, 2 blinking (a
        // misfire bad enough for the catalyst), 3 the lamp test (2 s after
        // each start on mo-4580, 2026-12-16). Blinking twice that day, 16:25:16
        // and 16:26:29, ~16 s each, at idle (boot 2155).
        constexpr uint8_t  MIL_OFF = 0, MIL_ON = 1, MIL_BLINK = 2, MIL_TEST = 3, MIL_UNKNOWN = 0xFF;
        const char* milName(uint8_t mil);            // "off", "on", "blinking", "lamp test", "?"
        constexpr uint8_t  RUN_RUNNING = 2;          // 0x551 byte 5 & 3 (0 off, 1 stopping, 2 running, 3 cranking)

        // The passive watch of 0x181 and 0x551 and the stop-frame's trigger.
        class Trigger {
        public:
            // What a frame changed, for the log.
            struct Change {
                bool first = false;                  // the first 0x551
                bool run = false;                    // the run state changed: from -> to
                uint8_t from = RUN_UNKNOWN, to = RUN_UNKNOWN;
                bool rose181 = false, fell181 = false, rose551 = false, fell551 = false;
                bool dropped = false;                // a rise with MAX reads done: no read
                bool gone = false;                   // a waiting event's flag went off before its turn: no read
                bool mil = false;                    // the ECU's MIL state changed: milFrom -> milTo (MIL_*)
                uint8_t milFrom = MIL_UNKNOWN, milTo = MIL_UNKNOWN;
            };
            Change frame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t nowMs);

            // A read is due now (an event waits, GAP_MS since the last).
            Event due(uint32_t nowMs) const;
            // The read for `due()`'s event started.
            void taken(uint32_t nowMs);
            // The waiting event is not read (switched off, a quiet bus, a fault).
            void drop() { _pend = Event::None; }
            // The read taken for `e` got no codes (a timeout, a refusal, a
            // negative reply): `e` waits again, read RETRY_MS after that read
            // the first time, GAP_MS after it the next times,
            // while its flag stays up and MAX allows. The car, 2026-12-15 (boot
            // 2151): the only read went at the very crank -> run frame, timed
            // out, and 0x551's lamp stayed on 7 more minutes with no codes read.
            // False: the flag is down, MAX reads are done, or another waits.
            bool retry(Event e);

            uint8_t run() const { return _run; }
            bool    flag181() const { return _f181; }
            bool    flag551() const { return _f551; }
            uint8_t b3() const { return _b3; }
            uint8_t reads() const { return _reads; }
            uint16_t rpm() const { return _rpm; }
            uint8_t  mil() const { return _mil; }
            int16_t  coolant() const { return _coolant; }   // 0x551 byte 1 - 40, C
            // The MIL's blinking this boot: how many times it began, and for how long (to `nowMs`, one going on included).
            uint16_t milBlinks() const { return _blinks; }
            uint32_t milBlinkMs(uint32_t nowMs) const { return _blinkMs + (_mil == MIL_BLINK ? nowMs - _blinkFrom : 0); }

        private:
            void rise(Event e, Change& c);
            void fell(Event e, Change& c);
            uint8_t  _run = RUN_UNKNOWN, _b3 = 0, _reads = 0;
            bool     _f181 = false, _f551 = false;
            uint16_t _rpm = 0;
            Event    _pend = Event::None;
            uint32_t _lastAt = 0;
            uint32_t _gap = GAP_MS;                  // the wait before the next read (RETRY_MS for a first retry)
            uint8_t  _retries = 0;
            bool     _any = false;
            uint8_t  _mil = MIL_UNKNOWN;
            int16_t  _coolant = 0;
            uint16_t _blinks = 0;
            uint32_t _blinkMs = 0, _blinkFrom = 0;
        };
    }
}
