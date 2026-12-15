#include "IsoTp.h"
#include <string.h>

namespace Diag
{
    bool IsoTp::wants(uint32_t id) const
    {
        if (_st != Status::Waiting) return false;
        if (_functional) return _rx ? id == _rx : (id >= 0x7E8 && id <= 0x7EF);
        return id == _rx;
    }

    bool IsoTp::sendRaw(uint32_t id, const uint8_t* f, uint8_t n)
    {
        // Every frame out is 8 bytes, the rest 00 (ISO 15765-4; what an ELM327
        // sends by default). mo-4580, 2026-12-15: the S3000 (0x7E0) answered
        // none of the app's 3-byte `21 xx` nor the stop-frame's 4-byte
        // `17 FF 00`, while every read it ever answered came from an ELM.
        uint8_t pad[8] = {0};
        if (n > 8) return false;
        memcpy(pad, f, n);
        if (!_send || !_send(id, pad, 8, _ctx)) return false;
        ++_sentFrames;
        return true;
    }

    void IsoTp::reset()
    {
        _nrc = 0;
        _want = _have = 0;
        _seq = 0;
        _sentFrames = 0;
        _out = Out::Done;
        _req = nullptr;
    }

    void IsoTp::refuse()
    {
        reset();
        _st = Status::Refused;
    }

    bool IsoTp::start(uint32_t tx, uint32_t rx, const uint8_t* req, uint16_t n, uint32_t now, uint32_t timeoutMs)
    {
        if (_st == Status::Waiting) return false;
        reset();
        _tx = tx;
        _functional = rx == 0;
        _rx = rx;
        _sid = req[0];
        _limitMs = timeoutMs;
        _lastMs = now;
        uint8_t f[8];
        if (n <= 7) {
            f[0] = (uint8_t)n;                       // single frame: PCI 0x0N
            memcpy(f + 1, req, n);
            if (!sendRaw(tx, f, (uint8_t)(n + 1))) { _st = Status::SendFailed; return false; }
        } else {
            f[0] = (uint8_t)(0x10 | (n >> 8));        // first frame: PCI 0x1LLL
            f[1] = (uint8_t)(n & 0xFF);
            memcpy(f + 2, req, 6);
            if (!sendRaw(tx, f, 8)) { _st = Status::SendFailed; return false; }
            _req = req;
            _reqN = n;
            _reqOff = 6;
            _reqSeq = 1;
            _out = Out::WaitFc;
        }
        _st = Status::Waiting;
        return true;
    }

    void IsoTp::sendCfs(uint32_t now)
    {
        // At most 8 frames a call: the controller's queue drains between calls.
        for (uint8_t burst = 0; burst < 8 && _out == Out::Sending; ++burst) {
            if ((int32_t)(now - _nextCfAt) < 0) return;
            uint8_t f[8];
            f[0] = (uint8_t)(0x20 | (_reqSeq & 0x0F));
            uint16_t k = (uint16_t)(_reqN - _reqOff);
            if (k > 7) k = 7;
            memcpy(f + 1, _req + _reqOff, k);
            if (!sendRaw(_tx, f, (uint8_t)(k + 1))) return;   // the queue is full: the next tick
            _reqOff = (uint16_t)(_reqOff + k);
            ++_reqSeq;
            _lastMs = now;
            if (_reqOff >= _reqN) { _out = Out::Done; _req = nullptr; return; }
            if (_bs && --_bsLeft == 0) { _out = Out::WaitFc; return; }
            if (_stminMs) { _nextCfAt = now + _stminMs; return; }
        }
    }

    void IsoTp::finish()
    {
        if (_buf[0] == 0x7F) {
            if (_have >= 3 && _buf[1] == _sid) {
                // 78: response pending, the reply still comes; wait on.
                if (_buf[2] == 0x78) { _have = _want = 0; _limitMs = PENDING_MS; return; }
                _nrc = _buf[2];
                _st = Status::Negative;
            } else {
                _st = Status::Bad;
            }
        } else {
            _st = _buf[0] == (uint8_t)(_sid + 0x40) ? Status::Ok : Status::Bad;
        }
    }

    void IsoTp::onFrame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t now)
    {
        if (!d || len < 1 || !wants(id)) return;
        const uint8_t pci = d[0] >> 4;
        if (pci == 0x3) {                                       // the ECU's flow control
            if (_out != Out::WaitFc) return;                    // not ours to read otherwise
            if (len < 3) { _st = Status::Bad; return; }
            const uint8_t fs = d[0] & 0x0F;
            _lastMs = now;
            if (fs == 1) return;                                // wait: the timer starts again
            if (fs != 0) { _st = Status::Bad; return; }         // overflow, or nonsense
            _bs = _bsLeft = d[1];
            const uint8_t st = d[2];
            _stminMs = st <= 0x7F ? st : (st >= 0xF1 && st <= 0xF9) ? 1 : 127;
            _out = Out::Sending;
            _nextCfAt = now;
            sendCfs(now);
            return;
        }
        // A reply before the request is out (a 7F to the first frame): the request ends.
        _out = Out::Done;
        _req = nullptr;
        if (pci == 0x0) {                                       // single frame
            const uint8_t n = d[0] & 0x0F;
            if (_want || n < 1 || n > 7 || n + 1 > len) { _st = Status::Bad; return; }
            memcpy(_buf, d + 1, n);
            _have = _want = n;
        } else if (pci == 0x1) {                                // first frame
            if (_want || len < 8) { _st = Status::Bad; return; }
            const uint16_t total = (uint16_t)(((d[0] & 0x0F) << 8) | d[1]);
            if (total < 8 || total > _cap) { _st = Status::Bad; return; }
            _want = total;
            memcpy(_buf, d + 2, 6);
            _have = 6;
            _seq = 1;
            // Our flow control, to the physical id that answered: all, no gap.
            static const uint8_t fc[3] = {0x30, 0x00, 0x00};
            const uint32_t to = _functional ? id - 8 : _tx;
            if (!sendRaw(to, fc, sizeof(fc))) { _st = Status::SendFailed; return; }
        } else if (pci == 0x2) {                                // consecutive frame
            if (!_want || _have >= _want || (d[0] & 0x0F) != (_seq & 0x0F)) { _st = Status::Bad; return; }
            ++_seq;
            uint16_t k = (uint16_t)(len - 1);
            if (k > _want - _have) k = (uint16_t)(_want - _have);
            memcpy(_buf + _have, d + 1, k);
            _have = (uint16_t)(_have + k);
        } else {
            return;
        }
        if (_functional && !_rx) _rx = id;                      // the first ECU that answered
        _lastMs = now;
        if (_have < _want) return;
        finish();
    }

    void IsoTp::tick(uint32_t now)
    {
        if (_st != Status::Waiting) return;
        if (_out == Out::Sending) sendCfs(now);
        if (_st == Status::Waiting && (uint32_t)(now - _lastMs) >= _limitMs) _st = Status::Timeout;
    }

    const char* IsoTp::statusId(Status s)
    {
        switch (s) {
            case Status::Idle:       return "idle";
            case Status::Waiting:    return "waiting";
            case Status::Ok:         return "ok";
            case Status::Negative:   return "negative";
            case Status::Timeout:    return "timeout";
            case Status::Refused:    return "refused";
            case Status::SendFailed: return "send_failed";
            case Status::Bad:        return "bad";
        }
        return "?";
    }
}
