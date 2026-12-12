#pragma once
#include <stdint.h>
#include "MenuEngine.h"

// What the panel menu sends next, ONE OP AT A TIME (#292). Pure, host-tested
// (test_menu).
//
// Why: a step inside the window is a Highlight, queued plain FIFO
// (PanelOps); a step past an edge is a new screen, which the library keeps in
// its Menu slot and coalesces at the OLD job's place. With several in the
// queue a newer screen overtook the highlights waiting behind it, and the
// glass showed the new window with the old window's highlight (the row
// "jumped"), then drained the rest late ("nothing, then suddenly again").
// Since f079b6f (2026-11-24, the panel's highlight).
//
// So: nothing new goes out while the last op waits for its verdict (the
// ticket's completion, or TIMEOUT_MS without one). Then the next op is chosen
// from the cursor as it is NOW: the screen when the text differs from what the
// glass has, else the highlight when the row differs. Steps taken meanwhile
// are folded into that one op; a screen and its highlight go out in that order
// because the highlight waits for the screen's verdict.
// A change to the cursor's row alone (a toggle, an edit step) is a Row: the
// row rewritten in place with its highlight, no screen.
namespace MenuUi
{
    class Sender {
    public:
        // Row: only the cursor's row changed (a toggle, an edit step): `29 01`
        // with the row's new text (AffaDisplay setMenuRow), which also highlights
        // it; two frames instead of the screen's thirteen and its highlight.
        enum class Op : uint8_t { None, Screen, Highlight, Row };
        // Longer than a frame and its ACK on a healthy panel (~30 ms), short
        // enough that a lost verdict costs one blink, not a frozen menu.
        static constexpr uint32_t TIMEOUT_MS = 1500;

        // What to send for `want` now. None: one is in flight, or the glass
        // already shows `want`.
        Op next(const Engine::Screen& want, uint32_t nowMs) const;
        // The op next() gave was accepted under `ticket`.
        void sent(Op op, const Engine::Screen& want, uint16_t ticket, uint32_t nowMs);
        // A verdict from the panel. true: it was the op in flight (then `ok`
        // false = not shown, the glass is not trusted and is drawn again).
        bool done(uint16_t ticket, bool ok);
        // The glass shows something else now (the menu opened, a popup went).
        void invalidate();
        // An op waits for its verdict.
        bool busy(uint32_t nowMs) const;

        // Off: a changed row is drawn as a new screen, as before setMenuRow
        // (the menuRowEdit setting; the row rewrite is not yet seen on glass).
        void setRowEdit(bool on) { _rowEdit = on; }

        static bool sameScreen(const Engine::Screen& a, const Engine::Screen& b);
        // `want` differs from `have` in the text of the cursor's row alone.
        static bool onlyCursorRow(const Engine::Screen& want, const Engine::Screen& have);

    private:
        Engine::Screen _glass{};        // the screen last sent
        bool     _glassOk = false;      // _glass is what the panel shows
        int8_t   _hl = -1;              // the row highlighted; -1 none (a screen drops it)
        uint16_t _ticket = 0;           // the op in flight; 0 none
        uint32_t _at = 0;
        bool     _rowEdit = true;
    };
}
