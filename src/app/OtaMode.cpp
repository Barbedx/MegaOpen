#include "OtaMode.h"
#include <atomic>
#include <stdio.h>
#include <string.h>

namespace App
{
    namespace OtaMode
    {
        namespace
        {
            std::atomic<uint8_t>  s_state{(uint8_t)State::Idle};
            std::atomic<uint8_t>  s_pct{0};
            std::atomic<uint32_t> s_seq{0};
            std::atomic<uint32_t> s_endMs{0};
            std::atomic<uint32_t> s_lastMs{0};      // the last progress
            char s_why[24] = "";
        }

        void progress(uint32_t done, uint32_t total, uint32_t nowMs)
        {
            s_lastMs.store(nowMs);
            const uint8_t pct = total ? (uint8_t)((uint64_t)(done > total ? total : done) * 100u / total) : 0;
            const uint8_t was = s_state.exchange((uint8_t)State::Running);
            if (was != (uint8_t)State::Running) s_why[0] = 0;
            const bool moved = s_pct.exchange(pct) != pct;
            if (was != (uint8_t)State::Running || moved) s_seq.fetch_add(1);
        }

        void end(bool ok, const char* why, uint32_t nowMs)
        {
            snprintf(s_why, sizeof(s_why), "%s", ok || !why ? "" : why);
            if (ok) s_pct.store(100);
            s_endMs.store(nowMs);
            s_state.store((uint8_t)(ok ? State::Ok : State::Failed));
            s_seq.fetch_add(1);
        }

        void tick(uint32_t nowMs)
        {
            // An upload that broke off without an end (the link went): a failure.
            if (s_state.load() == (uint8_t)State::Running && (uint32_t)(nowMs - s_lastMs.load()) >= STALL_MS) {
                end(false, "stalled", nowMs);
                return;
            }
            if (s_state.load() == (uint8_t)State::Failed && (uint32_t)(nowMs - s_endMs.load()) >= FAIL_SHOW_MS) {
                s_state.store((uint8_t)State::Idle);
                s_seq.fetch_add(1);
            }
        }

        State state() { return (State)s_state.load(); }
        bool active() { return state() != State::Idle; }
        uint8_t percent() { return s_pct.load(); }
        const char* why() { return s_why; }
        uint32_t seq() { return s_seq.load(); }

        const char* stateName(State s)
        {
            switch (s) {
                case State::Running: return "running";
                case State::Ok:      return "ok";
                case State::Failed:  return "failed";
                default:             return "idle";
            }
        }

        void reset()
        {
            s_state.store((uint8_t)State::Idle);
            s_pct.store(0);
            s_why[0] = 0;
            s_seq.fetch_add(1);
        }
    }
}
