#pragma once
#include <atomic>
#include <stdint.h>

// When the main image may write its flash (#456). A flash write or erase stops
// the cache on both cores, and one under USB traffic made the host halt the
// link's pipes about once in three transfers (#428, docs/BACKLOG.md). So every
// writer that runs beside the link (the settings, the odometer, the blackbox,
// the quick power-on count) keeps its data in RAM and calls wait() first: it
// returns once no byte moved on the link for QUIET_MS, or after the writer's
// own limit, so a power cut never costs more than that limit.
//
// Not gated: setup() (no host talks yet) and a write right before a restart.
namespace FlashGate
{
    // Pure (test_link). One task calls moved() (applink), any task the rest.
    class Quiet {
    public:
        // An answer and the next request of a pull or an update are closer than
        // this; between the engine poll's cycles (250 ms) there is more.
        static constexpr uint32_t QUIET_MS = 30;
        // A limit ran out: the writer's next writes follow without waiting again.
        static constexpr uint32_t GRACE_MS = 200;

        void moved(uint32_t now)  { _movedAt.store(now ? now : 1, std::memory_order_relaxed); }
        void forced(uint32_t now) { _forcedAt.store(now ? now : 1, std::memory_order_relaxed); }
        bool open(uint32_t now) const
        {
            // Signed: applink may have stamped after the caller read its clock.
            const uint32_t m = _movedAt.load(std::memory_order_relaxed), f = _forcedAt.load(std::memory_order_relaxed);
            if (!m || (int32_t)(now - m) >= (int32_t)QUIET_MS) return true;
            return f && (int32_t)(now - f) < (int32_t)GRACE_MS;
        }

    private:
        std::atomic<uint32_t> _movedAt{0}, _forcedAt{0};   // 0: never
    };

    struct Stats { uint32_t waited = 0, forced = 0, maxMs = 0; };

    // Quiet, waited for: the board's one is in FlashGate.cpp (millis(),
    // vTaskDelay()), test_link gives its own clock.
    class Gate {
    public:
        using Clock = uint32_t (*)();
        using Nap = void (*)(uint32_t ms);
        static constexpr uint32_t STEP_MS = 5;

        constexpr Gate(Clock clock, Nap nap) : _clock(clock), _nap(nap) {}

        void moved() { _q.moved(_clock()); }
        // True: the link is quiet. False: maxMs ran out. took: how long it was.
        bool wait(uint32_t maxMs, uint32_t* took = nullptr);
        Stats stats() const;

    private:
        Clock _clock;
        Nap   _nap;
        Quiet _q;
        std::atomic<uint32_t> _waited{0}, _forced{0}, _maxMs{0};
    };

    // A run of writes that waits totalMs in all, then goes on beside the
    // traffic (a blackbox dump: the car may cut the power soon after its
    // event). One task's.
    class Hold {
    public:
        void begin() { _heldMs = 0; }
        void wait(Gate& g, uint32_t stepMs, uint32_t totalMs)
        {
            if (_heldMs >= totalMs) return;
            uint32_t took = 0;
            g.wait(stepMs < totalMs - _heldMs ? stepMs : totalMs - _heldMs, &took);
            _heldMs += took;
        }
        uint32_t heldMs() const { return _heldMs; }

    private:
        uint32_t _heldMs = 0;
    };

    // A step that can come later (an erase): put off while the link is busy,
    // the times-th try in a row goes on whatever the link does. One task's.
    class PutOff {
    public:
        bool go(Gate& g, uint32_t stepMs, uint8_t times)
        {
            if (!g.wait(stepMs) && ++_inRow < times) return false;
            _inRow = 0;
            return true;
        }

    private:
        uint8_t _inRow = 0;
    };

    // The limits. net_svc's is under half its own late limit (TaskPlan.h).
    constexpr uint32_t SAVE_MS = 1000;   // a setting, the odometer: at most this much later
    constexpr uint32_t PAGE_MS = 500;    // a blackbox page or erase, once (its totals: src/app/Blackbox.h)

    Gate& gate();                        // the board's
    void moved();                        // applink: bytes went over the link
    // Any task but applink. False: the limit ran out with the link still busy
    // (write now, or put it off when nothing would be lost).
    bool wait(uint32_t maxMs);
    Stats stats();
}
