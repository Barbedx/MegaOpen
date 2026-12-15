#pragma once
#include <stdint.h>
#include "../../vehicle/VehicleState.h"
#include "../../vehicle/Signals.h"
#include "FieldMap.h"

// What a head-unit protocol's emitter reads (docs/design/hu-mapping.md): its
// fields, by field id, each taken from the car's State through the owner's
// field map (FieldMap.h). A field with no rule is the signal of its own id, so
// with an empty map the bytes on the wire are exactly what they were when the
// emitter read State itself.
//
// A State converts to a FieldView on its own (no map, no clock), so every
// caller and test that hands the emitter a State keeps working; the emitter
// puts its own map and its clock on at its entry points.
//
// With a clock (nowMs != 0) a value the car stopped sending is not had: the
// head unit keeps showing the last value it got, so an old one sent on and
// on reads as live. A decoded value lives STALE_MS after its last frame, a
// climate-read one three of the read's intervals; a pinned value, the
// board's own and the odometers (from NVS until the car sends its own,
// CarKeep) never go stale. A bus gone silent clears the rest anyway
// (State::busSilent); this is one frame stopping while the bus goes on.
namespace Canbox
{
    constexpr uint32_t STALE_MS = 10000;

    class FieldView
    {
    public:
        FieldView(const Vehicle::State& s, const FieldMap* m = nullptr, uint32_t nowMs = 0)   // NOLINT: implicit on purpose
            : _s(s), _m(m), _now(nowMs) {}

        // The signal [sig] has a value the car still sends.
        bool live(uint8_t sig) const
        {
            if (!_s.has(sig)) return false;
            if (!_now || _s.pinned(sig) || Vehicle::fromBoard(sig) ||
                sig == Vehicle::SIG_ODOMETER || sig == Vehicle::SIG_ODO_CLUSTER) return true;
            uint32_t limit = STALE_MS;
            if (_s.origin(sig).kind == Vehicle::Origin::Diag) {   // a diagnostic read: its own pace
                const uint32_t p = Vehicle::diagPeriodMs();
                if (p && 3 * p + 2000 > limit) limit = 3 * p + 2000;
            }
            return _s.ageMs(sig, _now) <= limit;
        }

        bool has(uint8_t field) const
        {
            const FieldRule* r = rule(field);
            if (!r) return live(field);
            if (r->kind == FK_OFF) return false;
            if (r->kind == FK_CONST) return true;
            return live(r->src);
        }
        int32_t get(uint8_t field, int32_t fallback = 0) const
        {
            const FieldRule* r = rule(field);
            if (!r) return live(field) ? _s.get(field, fallback) : fallback;
            if (r->kind == FK_OFF) return fallback;
            if (r->kind == FK_CONST) return Vehicle::State::clamp(field, r->add);
            if (!live(r->src)) return fallback;
            return Vehicle::State::clamp(field, FieldMap::scale(*r, _s.get(r->src)));
        }
        // Always fresh: a value typed on the page, or a constant.
        bool pinned(uint8_t field) const
        {
            const FieldRule* r = rule(field);
            if (!r) return _s.pinned(field);
            if (r->kind == FK_CONST) return true;
            return r->kind == FK_SIGNAL && _s.pinned(r->src);
        }

        const Vehicle::State& state() const { return _s; }
        const FieldMap*       map() const   { return _m; }
        uint32_t              now() const   { return _now; }

    private:
        const FieldRule* rule(uint8_t field) const { return _m ? _m->find(field) : nullptr; }

        const Vehicle::State& _s;
        const FieldMap*       _m;
        uint32_t              _now;
    };
}
