#include "OtaSession.h"
#include <string.h>

namespace Boot
{
    using Link::Result;

    OtaReply OtaSession::fail(Result code, uint32_t arg)
    {
        abort();
        return OtaReply{code, arg};
    }

    OtaReply OtaSession::begin(uint32_t size, const uint8_t sha[32], uint32_t now)
    {
        if (_open) return OtaReply{Result::Busy, 0};
        const uint32_t slot = _sink.slotSize();
        if (size == 0 || size > slot) return OtaReply{Result::OtaSize, slot};
        const int e = _sink.open(size);
        if (e) return OtaReply{Result::Flash, (uint32_t)e};
        _open = true;
        _size = size;
        _written = 0;
        _last = now;
        memcpy(_sha, sha, sizeof(_sha));
        return OtaReply{Result::Ok, slot};
    }

    OtaReply OtaSession::chunk(uint32_t offset, const uint8_t* d, size_t n, uint32_t now)
    {
        if (!_open) return OtaReply{Result::State, 0};
        if (n == 0 || n > CHUNK_MAX) return OtaReply{Result::Bad, 0};
        _last = now;
        if (offset != _written) return OtaReply{Result::OtaOffset, _written};
        if (n > _size - _written) return OtaReply{Result::OtaSize, _size};
        const int e = _sink.write(d, n);
        if (e) return fail(Result::Flash, (uint32_t)e);
        _written += (uint32_t)n;
        return OtaReply{Result::Ok, _written};
    }

    OtaReply OtaSession::end(uint32_t now)
    {
        (void)now;
        if (!_open) return OtaReply{Result::State, 0};
        if (_written != _size) return fail(Result::OtaShort, _written);
        uint8_t got[32];
        _sink.digest(got);
        if (memcmp(got, _sha, sizeof(got)) != 0) return fail(Result::OtaSha, 0);
        // The slot is closed by finish() whatever it says.
        _open = false;
        if (_sink.finish()) return OtaReply{Result::OtaImage, 0};
        const int e = _sink.activate();
        if (e) return OtaReply{Result::Flash, (uint32_t)e};
        return OtaReply{Result::Ok, _written};
    }

    void OtaSession::abort()
    {
        if (_open) _sink.abort();
        _open = false;
    }

    bool OtaSession::tick(uint32_t now)
    {
        // Signed: a `now` sampled before the last frame's stamp (the recovery
        // link takes its pass's time before it waits for a packet) is a few ms
        // "in the past", not 49 days of silence.
        if (!_open || (int32_t)(now - _last) < (int32_t)TIMEOUT_MS) return false;
        abort();
        return true;
    }
}
