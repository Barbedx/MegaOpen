#pragma once
#include <stdint.h>

// The recovery image's own watchdogs (docs/design/megaopen-2.0.md §14, 1b).
// Pure: the numbers and the liveness rule; src/recovery/RecoveryWatch.cpp
// sends the probes, feeds the task watchdog and restarts.
//
// A hang in the recovery image becomes a restart into the recovery image:
// a stuck task under the task WDT panics (reset `task_wdt`, sorted Crash),
// a task that stops answering its probe is restarted with esp_restart()
// (`sw`, Soft). Neither leaves recovery: onRecoveryStart (BootLogic.h)
// returns to main only for a Manual entry at a power-on or brown-out, and the
// NVS mark (`why`) is not touched. Main's crash counter never sees them: it
// lives in main's RTC record, which the recovery image does not read or
// write, and the way back to main is esp_restart() (Soft, which clears it).
namespace Boot
{
    namespace RecoveryGuard
    {
        // The task WDT (the loop task, IDLE0, IDLE1): panic after this.
        static constexpr uint32_t TWDT_S = 5;
        // The loop gives IDLE1 a tick this often: a transfer can keep it
        // notified for the whole image, and IDLE1 is under the WDT.
        static constexpr uint32_t YIELD_MS = 500;

        // A probe goes to a task this often (one outstanding at a time).
        static constexpr uint32_t PROBE_MS = 1000;
        // TinyUSB's task (`usbd`) runs a deferred call within milliseconds;
        // the longest it may wait is a flash erase on the other core.
        static constexpr uint32_t USB_STALE_MS = 5000;
        // The httpd task: one request at a time, a send may wait 5 s for a
        // slow client; a page upload excuses it while its transfer is open
        // (the session's own TIMEOUT_MS bounds that), then the handler's
        // recv timeout (10 s) ends it.
        static constexpr uint32_t WEB_STALE_MS = 30000;
        // A lost probe (a loopback datagram) is sent again after this.
        static constexpr uint32_t WEB_RESEND_MS = 5000;
        // The AP is checked this often; lost twice in a row: restart.
        static constexpr uint32_t AP_CHECK_MS = 5000;
        static constexpr uint8_t  AP_LOST_LIMIT = 2;

        // One task's liveness by probe and answer. The task counts its
        // answers (a word it alone writes); the loop passes the count in.
        class Liveness {
        public:
            enum class Do : uint8_t { Nothing, Probe, Stale };

            Liveness(uint32_t staleMs, uint32_t resendMs) : _stale(staleMs), _resend(resendMs) {}

            void begin(uint32_t now, uint32_t answers)
            {
                _answers = answers;
                _aliveAt = now;
                _sentAt = now;
                _out = false;
            }

            // `busy`: the task is away on a job that has its own timeout (an
            // open page upload); it counts as alive meanwhile.
            Do pass(uint32_t now, uint32_t answers, bool busy)
            {
                if (answers != _answers) {
                    _answers = answers;
                    _aliveAt = now;
                    _out = false;
                }
                if (busy) _aliveAt = now;
                // Signed: `now` may be a few ms older than the last answer.
                if ((int32_t)(now - _aliveAt) >= (int32_t)_stale) return Do::Stale;
                const int32_t since = (int32_t)(now - _sentAt);
                if (!_out ? since >= (int32_t)PROBE_MS : (_resend && since >= (int32_t)_resend)) {
                    _sentAt = now;
                    _out = true;
                    return Do::Probe;
                }
                return Do::Nothing;
            }

            uint32_t silentMs(uint32_t now) const { return now - _aliveAt; }

        private:
            uint32_t _stale, _resend;
            uint32_t _answers = 0;
            uint32_t _aliveAt = 0, _sentAt = 0;
            bool     _out = false;
        };

        // The link to the host. 2026-12-15 (mo-8428, boot 301) the recovery
        // took the host's frames (its bulk OUT ACKed them) and sent nothing
        // back for 8 minutes; usbd answered its probes and no transfer was
        // open, so nothing restarted it. Deaf, while the link is up: an
        // answer waits to leave (queued, or in the IN FIFO) and no byte has
        // gone into the pipe for LINK_DEAF_MS; or the host's packets come in
        // (TinyUSB's rx callback) and none reaches the reader for that long.
        static constexpr uint32_t LINK_DEAF_MS = 10000;

        class LinkWatch {
        public:
            void begin(uint32_t now) { _txAt = _rxAt = now; _first = true; }

            // `rxPackets`: OUT packets TinyUSB took; `rxBytes`: bytes the
            // reader got; `pending`: an answer not yet out; `txBytes`: bytes
            // written into the pipe. True: deaf.
            bool pass(uint32_t now, bool up, uint32_t rxPackets, uint32_t rxBytes, bool pending, uint32_t txBytes)
            {
                if (!up || _first) {
                    _first = false;
                    _pkts = rxPackets;
                    _rx = rxBytes;
                    _tx = txBytes;
                    _txAt = _rxAt = now;
                    return false;
                }
                if (txBytes != _tx || !pending) { _tx = txBytes; _txAt = now; }
                if (rxBytes != _rx) { _rx = rxBytes; _pkts = rxPackets; _rxAt = now; }
                else if (rxPackets == _pkts) _rxAt = now;
                return (int32_t)(now - _txAt) >= (int32_t)LINK_DEAF_MS ||
                       (int32_t)(now - _rxAt) >= (int32_t)LINK_DEAF_MS;
            }

            // Which side: "out" (nothing leaves) or "in" (nothing arrives).
            const char* side(uint32_t now) const
            {
                return (int32_t)(now - _txAt) >= (int32_t)LINK_DEAF_MS ? "out" : "in";
            }

        private:
            uint32_t _pkts = 0, _rx = 0, _tx = 0;
            uint32_t _txAt = 0, _rxAt = 0;
            bool     _first = true;
        };

        // A link wedged under a transfer. 2026-12-16 (mo-8428, #428, Windows
        // through a hub) the host halted the link's pipes in the middle of an
        // OTA, about once in 26 even with no flash write during the transfer:
        // from then on nothing reached the board, not the host's OUT data,
        // not its ClearFeature on EP0, while SOFs went on, until the board
        // left the bus (its restart, 30 s later). The board leaves the bus
        // for a moment itself instead: a transfer is open and no OUT packet
        // came for WEDGE_MS (the app keeps up to 8 chunks in flight, so a
        // live app is never that quiet). The transfer stays open (OTA_BEGIN
        // of the same image goes on with it), so this costs a reconnect.
        static constexpr uint32_t WEDGE_MS = 2000;

        class WedgeWatch {
        public:
            // True: leave the bus and come back now.
            bool pass(uint32_t now, bool transferOpen, uint32_t rxPackets)
            {
                if (!transferOpen || rxPackets != _pkts || !_armed) {
                    _pkts = rxPackets;
                    _at = now;
                    _armed = transferOpen;
                    return false;
                }
                if ((int32_t)(now - _at) < (int32_t)WEDGE_MS) return false;
                _at = now;   // again only after another WEDGE_MS of quiet
                return true;
            }

        private:
            uint32_t _pkts = 0, _at = 0;
            bool     _armed = false;
        };

        // A liveness restart waits while a transfer is open: it is progressing
        // (or the session's timeout closes it within TIMEOUT_MS), and killing it
        // would leave a half-written slot for nothing.
        inline bool restartNow(bool stale, bool transferOpen) { return stale && !transferOpen; }

        // The AP: lost when the WiFi driver says it is not in AP mode or does
        // not answer. Only an AP that came up at start is watched (a board
        // whose AP never starts would otherwise restart forever and lose its
        // USB path too).
        class ApWatch {
        public:
            void begin(bool upAtStart) { _watch = upAtStart; _lost = 0; }
            // True: restart.
            bool check(bool up)
            {
                if (!_watch) return false;
                _lost = up ? 0 : (uint8_t)(_lost + 1);
                return _lost >= AP_LOST_LIMIT;
            }

        private:
            bool    _watch = false;
            uint8_t _lost = 0;
        };
    }
}
