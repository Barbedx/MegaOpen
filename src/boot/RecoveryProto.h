#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../link/LinkFrame.h"
#include "OtaSession.h"

// The recovery image's side of the MO link (docs/design/mo-protocol-2.0.md
// §4-§6): HELLO, PING, REBOOT, OTA_*; every other protocol-3 request is
// RESULT no_cap, HTTP_REQ is HTTP_FAIL "no_cap". Pure: the transport, the
// HELLO_ACK text and the restart are the Env's (src/recovery/RecoveryLink.cpp
// on the chip, a fake in test/test_boot).
namespace Boot
{
    class RecoveryProto {
    public:
        // What happens after the RESULT ok of a REBOOT or an OTA_END.
        enum class Restart : uint8_t { None, Same, Main };

        class Env {
        public:
            virtual ~Env() = default;
            // Queue one frame to the app.
            virtual void send(uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* p, size_t n) = 0;
            // HELLO_ACK's JSON into out; its length.
            virtual size_t helloAck(char* out, size_t cap) = 0;
            // ota_0 holds an image the bootloader would run.
            virtual bool mainValid() = 0;
        };

        // The reset after the reply has gone out (RESTART_AFTER_MS).
        static constexpr uint32_t RESTART_AFTER_MS = 200;

        RecoveryProto(Env& env, OtaSession& ota) : _env(env), _ota(ota) {}

        void onFrame(const Link::Frame& f, uint32_t now);
        // The link went down: an open transfer is closed (§2).
        void onLinkDown();
        // Every pass: the OTA timeout. True when it closed a transfer.
        bool tick(uint32_t now) { return _ota.tick(now); }

        // Set once a restart was answered; the edge restarts RESTART_AFTER_MS later.
        Restart restart() const { return _restart; }
        uint32_t restartAt() const { return _restartAt; }

    private:
        void result(uint8_t type, uint16_t chan, Link::Result code, uint32_t arg = 0);
        void reply(uint8_t type, uint16_t chan, const OtaReply& r) { result(type, chan, r.code, r.arg); }
        void reboot(const Link::Frame& f, uint32_t now);
        void restartIn(Restart r, uint32_t now) { _restart = r; _restartAt = now + RESTART_AFTER_MS; }

        Env&        _env;
        OtaSession& _ota;
        Restart     _restart = Restart::None;
        uint32_t    _restartAt = 0;
    };
}
