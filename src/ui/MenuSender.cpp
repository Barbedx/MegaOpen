#include "MenuSender.h"
#include <string.h>

namespace MenuUi
{
    bool Sender::sameScreen(const Engine::Screen& a, const Engine::Screen& b)
    {
        return !strcmp(a.header, b.header) && !strcmp(a.row[0], b.row[0]) &&
               !strcmp(a.row[1], b.row[1]) && a.more_up == b.more_up && a.more_down == b.more_down;
    }

    bool Sender::onlyCursorRow(const Engine::Screen& want, const Engine::Screen& have)
    {
        const uint8_t c = want.sel ? 1 : 0;
        return !strcmp(want.header, have.header) && want.more_up == have.more_up &&
               want.more_down == have.more_down && !strcmp(want.row[1 - c], have.row[1 - c]) &&
               strcmp(want.row[c], have.row[c]) != 0;
    }

    bool Sender::busy(uint32_t nowMs) const
    {
        return _ticket && (uint32_t)(nowMs - _at) < TIMEOUT_MS;
    }

    Sender::Op Sender::next(const Engine::Screen& want, uint32_t nowMs) const
    {
        if (busy(nowMs)) return Op::None;
        // A verdict that never came: the glass may or may not have it.
        const bool trusted = _glassOk && !_ticket;
        if (!trusted) return Op::Screen;
        if (!sameScreen(want, _glass))
            return _rowEdit && onlyCursorRow(want, _glass) ? Op::Row : Op::Screen;
        if (_hl != (int8_t)want.sel) return Op::Highlight;
        return Op::None;
    }

    void Sender::sent(Op op, const Engine::Screen& want, uint16_t ticket, uint32_t nowMs)
    {
        if (op == Op::Screen) {
            _glass = want;
            _glassOk = true;
            _hl = -1;                   // a new screen drops the highlight
        } else if (op == Op::Highlight) {
            _hl = (int8_t)want.sel;
        } else if (op == Op::Row) {
            // The row's new text, highlighted: the rest of the glass is as it was.
            const uint8_t c = want.sel ? 1 : 0;
            memcpy(_glass.row[c], want.row[c], sizeof(_glass.row[c]));
            _glass.sel = want.sel;
            _hl = (int8_t)want.sel;
        }
        _ticket = ticket;
        _at = nowMs;
    }

    bool Sender::done(uint16_t ticket, bool ok)
    {
        if (!_ticket || ticket != _ticket) return false;
        _ticket = 0;
        if (!ok) invalidate();
        return true;
    }

    void Sender::invalidate()
    {
        _glassOk = false;
        _hl = -1;
    }
}
