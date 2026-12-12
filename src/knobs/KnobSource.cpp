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
        // Turned with its button held (a knob with a hold): the box screens'
        // page keys, and the press is spent (no click, no hold on release).
        Button& s = _btn[k];
        if (s.seeded && s.stable && !s.holdFired && _c.enc[k].hold.action != Keys::Action::None) {
            s.turned = true;
            fire(Binding{d > 0 ? Keys::Action::PageNext : Keys::Action::PagePrev, 0}, nowMs);
            return d;
        }
        if (d > 0) fire(_c.enc[k].cw, nowMs);
        else       fire(_c.enc[k].ccw, nowMs);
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
            if (s.stable) {
                pressed = true;
                s.downMs = nowMs;
                s.holdFired = false;
                s.turned = false;
                // No hold bound: click on the way down. Otherwise wait for release.
                if (e.hold.action == Keys::Action::None) {
                    s.holdFired = true;
                    ++s.clicks;
                    fire(e.click, nowMs);
                }
            } else if (!s.holdFired && !s.turned) {
                // On the release, so a turn while held can still make it a
                // page key: held past holdMs = the hold (the menu), else a click.
                if ((uint32_t)(nowMs - s.downMs) >= e.holdMs) { ++s.holds; fire(e.hold, nowMs); }
                else                                          { ++s.clicks; fire(e.click, nowMs); }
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
