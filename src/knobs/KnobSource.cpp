#include "KnobSource.h"

namespace Knobs
{
    void Source::configure(const Config& c)
    {
        _c = c;
        _c.sanitize();

        for (uint8_t k = 0; k < ENCODERS; ++k) {
            _quad[k].setPulsesPerDetent(_c.enc[k].ppd);
            _quad[k].setInverted(_c.enc[k].inverted);
        }
        // Re-seed from the next sample.
        reseed();

        Input::PotStepper::Params p;
        p.rawMin = _c.potMin; p.rawMax = _c.potMax;
        p.zones = _c.potZones; p.inverted = _c.potInverted;
        // Re-seeds so new zones don't read as a jump in volume.
        _pot.configure(p);
    }

    void Source::reseed()
    {
        for (uint8_t k = 0; k < ENCODERS; ++k) {
            _quad[k].reset();
            _btn[k].seeded = false;
        }
    }

    void Source::fire(const Binding& b, uint32_t nowMs)
    {
        if (!_emit || b.action == Keys::Action::None) return;
        Keys::Event e;
        e.action   = b.action;
        e.state    = Keys::State::Press;
        e.tMs      = nowMs;
        e.srcId    = SRC_ID;
        e.codeHint = b.code;
        _emit(e, !Keys::isEncoder(b.action) && !Keys::isPage(b.action), _ctx);
    }

    int8_t Source::sampleEncoder(uint8_t k, bool a, bool b, uint32_t nowMs)
    {
        if (k >= ENCODERS || !_c.enc[k].enabled) return 0;
        const int8_t d = _quad[k].update(a, b, nowMs);
        if (!d) return 0;
        // Turned with its button held: a page key, and the press is spent (no
        // click, no hold on release); the turn is not the knob's binding, so
        // it never reaches the head unit. The knob rides in codeHint (#371:
        // the left one steps the display, the right one its picture).
        Button& s = _btn[k];
        if (s.seeded && s.stable && !s.holdFired) {
            s.turned = true;
            const Keys::Action pa = d > 0 ? Keys::Action::PageNext : Keys::Action::PagePrev;
            note(k, KnobRec::Turn, d, pa, nowMs);
            fire(Binding{pa, k}, nowMs);
            return d;
        }
        const Binding& tb = d > 0 ? _c.enc[k].cw : _c.enc[k].ccw;
        note(k, KnobRec::Turn, d, tb.action, nowMs);
        fire(tb, nowMs);
        return d;
    }

    bool Source::sampleButton(uint8_t k, bool down, uint32_t nowMs)
    {
        if (k >= ENCODERS || !_c.enc[k].enabled) return false;
        const Enc& e = _c.enc[k];
        Button& s = _btn[k];

        // A button held through a reset is not a press.
        if (!s.seeded) {
            s.seeded = true;
            s.stable = s.cand = down;
            s.sinceMs = nowMs;
            s.holdFired = true;
            return false;
        }

        if (down != s.cand) { s.cand = down; s.sinceMs = nowMs; }

        bool pressed = false;
        if (s.cand != s.stable && (uint32_t)(nowMs - s.sinceMs) >= DEBOUNCE_MS) {
            s.stable = s.cand;
            if (!s.stable) note(k, KnobRec::Release, 0, Keys::Action::None, nowMs);
            if (s.stable) {
                pressed = true;
                note(k, KnobRec::Press, 0, Keys::Action::None, nowMs);
                s.downMs = nowMs;
                s.holdFired = false;
                s.turned = false;
                // Decided on the release: a turn while held makes it a page key.
            } else if (!s.holdFired && !s.turned) {
                // Held past holdMs with a hold bound = the hold (the right
                // knob's menu), else a click. With no hold the click is still
                // on the release (#371, 2026-12-13: it was on the way down,
                // which left nothing for a held turn of the left knob).
                if (e.hold.action != Keys::Action::None && (uint32_t)(nowMs - s.downMs) >= e.holdMs) {
                    ++s.holds;
                    note(k, KnobRec::Hold, 0, e.hold.action, nowMs);
                    fire(e.hold, nowMs);
                } else {
                    ++s.clicks;
                    note(k, KnobRec::Click, 0, e.click.action, nowMs);
                    fire(e.click, nowMs);
                }
            }
        }
        return pressed;
    }

    int8_t Source::samplePot(uint16_t raw, uint32_t nowMs)
    {
        // Fed even when Off: calibration needs a live reading.
        const int8_t steps = _pot.update(raw);
        if (!steps || _c.potMode != PotMode::Steps) return steps;

        int8_t n = steps > 0 ? steps : (int8_t)-steps;
        if (n > MAX_POT_BURST) n = MAX_POT_BURST;
        const Binding& b = steps > 0 ? _c.potUp : _c.potDown;
        for (int8_t i = 0; i < n; ++i) { ++_potSteps; fire(b, nowMs); }
        return steps;
    }
}
