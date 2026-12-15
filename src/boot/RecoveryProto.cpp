#include "RecoveryProto.h"
#include <string.h>

namespace Boot
{
    using namespace Link;

    namespace
    {
        constexpr OtaSession::Who LINK = OtaSession::Who::Link;

        // The protocol-3 requests the main image serves and recovery does not.
        bool mainOnly(uint8_t t)
        {
            return (t >= 0x60 && t <= 0x68) || (t >= 0x70 && t <= 0x74) || t == 0x76;
        }
    }

    void RecoveryProto::result(uint8_t type, uint16_t chan, Result code, uint32_t arg)
    {
        uint8_t p[RESULT_LEN];
        resultPayload(type, code, arg, p);
        _env.send(RESULT, FIN, chan, p, sizeof(p));
    }

    void RecoveryProto::onLinkDown() { _ota.abort(LINK); }

    void RecoveryProto::reboot(const Frame& f, uint32_t now)
    {
        if (f.len < 1) return result(f.type, f.chan, Result::Bad);
        switch (f.payload[0]) {
            case (uint8_t)RebootTo::Normal:
                if (_ota.openBy(OtaSession::Who::Page)) return result(f.type, f.chan, Result::Busy);
                _ota.abort(LINK);
                result(f.type, f.chan, Result::Ok);
                return restartIn(Restart::Same, now);
            case (uint8_t)RebootTo::Recovery:
                return result(f.type, f.chan, Result::State);   // here already
            case (uint8_t)RebootTo::StartMain:
                if (_ota.openBy(OtaSession::Who::Page)) return result(f.type, f.chan, Result::Busy);
                if (!_env.mainValid()) return result(f.type, f.chan, Result::NoMain);
                _ota.abort(LINK);
                result(f.type, f.chan, Result::Ok);
                return restartIn(Restart::Main, now);
            default:
                return result(f.type, f.chan, Result::Bad);
        }
    }

    void RecoveryProto::onFrame(const Frame& f, uint32_t now)
    {
        if (_restart != Restart::None) return;   // on its way out
        switch (f.type) {
            case HELLO: {
                _ota.abort(LINK);   // a new HELLO is a new session (§2); the page's upload is not the link's
                char j[512];
                const size_t n = _env.helloAck(j, sizeof(j));
                _env.send(HELLO_ACK, FIN, f.chan, (const uint8_t*)j, n);
                return;
            }
            case PING:
                return _env.send(PONG, FIN, f.chan, f.payload, f.len);
            case REBOOT:
                return reboot(f, now);
            case OTA_BEGIN:
                if (f.len < 36) return result(f.type, f.chan, Result::Bad);
                return reply(f.type, f.chan, _ota.begin(LINK, u32le(f.payload), f.payload + 4, now));
            case OTA_CHUNK:
                if (f.len < 5) return result(f.type, f.chan, Result::Bad);
                return reply(f.type, f.chan, _ota.chunk(LINK, u32le(f.payload), f.payload + 4, f.len - 4u, now));
            case OTA_END: {
                const OtaReply r = _ota.end(LINK, now);
                reply(f.type, f.chan, r);
                if (r.ok()) restartIn(Restart::Main, now);
                return;
            }
            case OTA_ABORT:
                _ota.abort(LINK);
                return result(f.type, f.chan, Result::Ok);
            case HTTP_REQ: {
                static constexpr char NO[] = "no_cap";
                return _env.send(HTTP_FAIL, FIN, f.chan, (const uint8_t*)NO, sizeof(NO) - 1);
            }
            default:
                if (mainOnly(f.type)) return result(f.type, f.chan, Result::NoCap);
                return;   // BEAT, HTTP_CLOSE, NET_*: nothing to do here
        }
    }
}
