// The MO link in the recovery image (mo-protocol-2.0.md §3-§6): the main
// image's USB transport (src/link/UsbPipe.*) and framing (LinkFrame.*), and
// Boot::RecoveryProto for what to answer. On the loop task.
#include <Arduino.h>
#include <string.h>
#include "Recovery.h"
#include "../Version.h"
#include "../boot/RecoveryGuard.h"
#include "../boot/RecoveryProto.h"
#include "../link/LinkFrame.h"
#include "../link/UsbPipe.h"
#include "../utils/Log.h"

namespace Rec
{
    namespace
    {
        constexpr uint8_t PROTO = 3;

        // Frames to the app, encoded with their USB filler, sent in order.
        // RESULTs are 18 bytes, HELLO_ACK under 512: SLOT is enough for both.
        constexpr size_t SLOT = Link::HEAD + 512 + 2 + 1;
        constexpr size_t SLOTS = 12;   // the OTA window is 8
        struct Tx {
            uint8_t  b[SLOT];
            uint16_t n = 0;
        };

        class Env final : public Boot::RecoveryProto::Env {
        public:
            explicit Env(Link::Pipe& p) : _pipe(p) {}

            void send(uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* p, size_t n) override
            {
                if (_count == SLOTS || n > 512) { ++_dropped; return; }
                Tx& t = _q[(_head + _count) % SLOTS];
                size_t len = Link::encode(type, flags, chan, p, n, t.b);
                const size_t pad = _pipe.pad(len);
                for (size_t i = 0; i < pad; ++i) t.b[len++] = 0;
                t.n = (uint16_t)len;
                ++_count;
            }

            size_t helloAck(char* out, size_t cap) override
            {
                const Facts& f = facts();
                const int n = snprintf(out, cap,
                    "{\"proto\":%u,\"fw\":\"" MEGAOPEN_VERSION "\",\"build\":\"%s\",\"name\":\"%s\",\"chans\":0,"
                    "\"upMs\":%lu,\"via\":\"usb\",\"boot\":%lu,\"reset\":\"%s\",\"image\":\"recovery\","
                    "\"why\":\"%s\",\"crashes\":%u,\"main\":%s,\"wdt\":\"%s\",\"caps\":[\"ota\"],\"lw\":0}",
                    (unsigned)PROTO, MegaOpen::buildId(), f.ssid, (unsigned long)millis(), (unsigned long)f.boot,
                    Boot::resetName(f.reset), Boot::whyName(f.why),
                    (unsigned)(f.why == Boot::Why::Crashes ? Boot::CRASH_LIMIT : 0), mainValid() ? "true" : "false",
                    lastRestart());
                return n < 0 ? 0 : ((size_t)n < cap ? (size_t)n : cap - 1);
            }

            bool mainValid() override { return Rec::mainValid(); }

            // As much of the queue as the pipe takes now.
            void pump()
            {
                while (_count) {
                    Tx& t = _q[_head];
                    if (_at == 0 && !_pipe.ready()) return;
                    const size_t w = _pipe.write(t.b + _at, t.n - _at);
                    if (!w) return;
                    _at += w;
                    _txBytes += (uint32_t)w;
                    if (_at < t.n) return;
                    _at = 0;
                    _head = (_head + 1) % SLOTS;
                    --_count;
                }
            }

            void clear() { _head = _count = 0; _at = 0; }
            uint32_t dropped() const { return _dropped; }
            // An answer not yet out: queued, or still in the pipe's buffer.
            bool pending() { return _count || !_pipe.drained(); }
            uint32_t txBytes() const { return _txBytes; }

        private:
            Link::Pipe& _pipe;
            Tx       _q[SLOTS];
            size_t   _head = 0, _count = 0, _at = 0;
            uint32_t _dropped = 0;
            uint32_t _txBytes = 0;
        };

        TaskHandle_t s_task = nullptr;
        Link::Pipe*  s_pipe = nullptr;
        Env*         s_env = nullptr;
        Boot::RecoveryProto* s_proto = nullptr;
        Link::Parser s_parser;
        bool         s_up = false;
        bool         s_again = false;
        bool         s_restartAsked = false;   // the proto ignores frames once it answered one
        uint8_t      s_rx[512];
        uint32_t     s_rxBytes = 0;
        Boot::RecoveryGuard::LinkWatch s_deaf;
        Boot::RecoveryGuard::WedgeWatch s_wedge;

        void wake()
        {
            if (s_task) xTaskNotifyGive(s_task);
        }

        void onFrame(const Link::Frame& f, void*)
        {
            const uint32_t now = millis();
            if (f.type == Link::HELLO) LOGI("link", "usb: the app said HELLO");
            Locked l;
            s_proto->onFrame(f, now);
        }
    }

    void linkBegin()
    {
        s_task = xTaskGetCurrentTaskHandle();
        Link::Pipe& p = UsbPipe::begin(wake);
        s_pipe = &p;
        static Env env(p);
        s_env = &env;
        Locked l;
        static Boot::RecoveryProto proto(env, l.ota());
        s_proto = &proto;
        s_deaf.begin(millis());
    }

    void linkPass(uint32_t now)
    {
        // A packet in, a packet out, or 2 ms; 1 ms while the pipe asks again.
        ulTaskNotifyTake(pdTRUE, s_again ? 1 : 2);
        UsbPipe::watch(now);
        const bool up = s_pipe->up();
        if (up != s_up) {
            s_up = up;
            if (!up) {
                Locked l;
                // The transfer waits for the app (OtaSession's 30 s timeout).
                if (l.ota().open()) LOGW("ota", "usb link down at %lu of %lu B: the transfer waits for the app",
                                         (unsigned long)l.ota().written(), (unsigned long)l.ota().size());
                s_env->clear();
                s_parser.reset();
            }
        }
        if (up) {
            size_t r;
            while ((r = s_pipe->read(s_rx, sizeof(s_rx))) > 0) {
                s_rxBytes += (uint32_t)r;
                s_parser.feed(s_rx, r, onFrame, nullptr);
            }
            s_env->pump();
            s_again = s_pipe->kick();
        }
        // A transfer open and the host's packets stopped: off the bus a
        // moment, so the host lets go of a wedged pipe (RecoveryGuard.h).
        bool open;
        {
            Locked l;
            open = l.ota().openBy(Boot::OtaSession::Who::Link);
        }
        if (up && s_wedge.pass(now, open, UsbPipe::rxPackets())) {
            LOGW("usb", "no packet from the app for %lu ms with a transfer open: off the bus and back",
                 (unsigned long)Boot::RecoveryGuard::WEDGE_MS);
            UsbPipe::reattach();
        }
        // A link that takes the host's frames and answers none (or whose
        // frames never reach us) restarts the image (RecoveryGuard.h).
        if (s_deaf.pass(now, up, UsbPipe::rxPackets(), s_rxBytes, up && s_env->pending(), s_env->txBytes()) &&
            !restartPending()) {
            Locked l;
            if (Boot::RecoveryGuard::restartNow(true, l.ota().open())) {
                const char* side = s_deaf.side(now);
                LOGW("wdt", "usb link deaf (nothing %s for %lu s): restarting the recovery image", side,
                     (unsigned long)(Boot::RecoveryGuard::LINK_DEAF_MS / 1000));
                noteRestart("usb: link deaf, nothing %s for %lu s at up %lu s", side,
                            (unsigned long)(Boot::RecoveryGuard::LINK_DEAF_MS / 1000), (unsigned long)(now / 1000));
                restartSoon(Restart::Same);
            }
        }
        {
            Locked l;
            // A transfer that died (its writer went quiet) leaves a fresh
            // recovery: whatever stopped it, a wedged USB controller or a lost
            // WiFi client, starts again (docs/design/megaopen-2.0.md §14, 1b).
            // Nothing reached the flash yet (OtaFlash keeps the image in PSRAM
            // until OTA_END): the main image there stays.
            if (s_proto->tick(now)) {
                LOGW("ota", "no OTA data for %lu s: the transfer is closed; restarting the recovery image",
                     (unsigned long)(Boot::OtaSession::TIMEOUT_MS / 1000));
                if (!restartPending()) {
                    noteRestart("ota: no data for %lu s at up %lu s, %lu of %lu B written",
                                (unsigned long)(Boot::OtaSession::TIMEOUT_MS / 1000), (unsigned long)(now / 1000),
                                (unsigned long)l.ota().written(), (unsigned long)l.ota().size());
                    restartSoon(Restart::Same);
                }
            }
            const auto rs = s_proto->restart();
            if (rs != Boot::RecoveryProto::Restart::None && (int32_t)(now - s_proto->restartAt()) >= 0) {
                if (!s_restartAsked) {
                    s_restartAsked = true;
                    restartSoon(rs == Boot::RecoveryProto::Restart::Main ? Restart::Main : Restart::Same);
                }
            }
        }
    }
}
