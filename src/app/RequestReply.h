#pragma once
#include <stddef.h>
#include <stdint.h>
#include <atomic>

// A web request that needs an answer from the task that owns the hardware
// (docs/design/event-tasks.md §3.3). httpd claims a slot, posts its index and
// generation to the owner's queue, and waits up to 2 s for the owner to fill in
// the result. Nothing in a slot points into httpd's stack, so a handler that
// gave up and returned cannot be written through afterwards.
//
// The generation is what makes giving up safe. A waiter that times out marks
// its slot Abandoned; the owner, when it finally gets to the message, finds the
// slot abandoned (and frees it) or already reused under a newer generation (and
// leaves it alone). Either way it writes no result that nobody will read.
namespace RR
{
    constexpr uint8_t SLOTS = 4;
    // An async result nobody collected (or a request nobody took) is freed
    // after this long by the next submit (Channel::submit).
    constexpr uint32_t RECLAIM_MS = 30000;

    // A buffer a request owns (an OBD request's bytes and its reply room),
    // counted: the slot holds one reference, the owner takes one while it
    // works (Table::take), a waiter may take the slot's on collect. Whoever
    // drops the last frees it, so a waiter that gave up never frees what the
    // owner is still writing into. In PSRAM on the target.
    class Payload {
    public:
        // refs 1 (the creator's); nullptr: no memory.
        static Payload* make(size_t cap);
        void     ref() { _refs.fetch_add(1, std::memory_order_relaxed); }
        void     unref();
        uint8_t* data() { return _d; }
        size_t   cap() const { return _cap; }
        int      refs() const { return _refs.load(); }
        size_t   len = 0;                      // the user's, e.g. the request's bytes
    private:
        Payload() = default;
        std::atomic<int> _refs{1};
        size_t   _cap = 0;
        uint8_t* _d = nullptr;
    };
    inline void unref(Payload* p) { if (p) p->unref(); }

    // Small and fixed so a slot is plain data. `op` names the operation; what
    // the words mean is the op's business.
    struct Args {
        uint8_t  op = 0;
        uint32_t u[4] = {};
        Payload* buf = nullptr;    // the slot's reference once acquired
    };
    struct Result {
        int32_t  status = 0;
        uint32_t u[8] = {};
    };

    struct Ticket {
        uint8_t  idx = 0xFF;
        uint16_t gen = 0;          // never 0 for a real slot
        bool valid() const { return idx < SLOTS && gen != 0; }
    };

    enum class State : uint8_t { Free, Pending, Done, Abandoned };

    // The bookkeeping, with no locks and no FreeRTOS, so the host tests can
    // drive every interleaving. Not thread-safe on its own: the firmware
    // Channel below calls each method under one portMUX.
    class Table {
    public:
        // Waiter: claim a slot for `a`. A Free slot first, else an Abandoned
        // one, whose owner message then turns stale. False when all are busy.
        // The slot takes over a.buf's reference. nowMs stamps the slot for
        // reclaim() (async users; call() passes nothing).
        bool acquire(const Args& a, Ticket& t, uint32_t nowMs = 0);
        // Waiter: the post to the owner failed; the slot was never seen.
        void release(const Ticket& t);
        // Owner: the work behind a posted ticket. False when the waiter gave up
        // (the slot is freed here) or the slot was reused: do nothing then.
        // With a.buf the owner gets a reference of its own: unref() it after complete().
        bool take(const Ticket& t, Args& out);
        // Owner: the answer. True when a waiter is still there to collect it,
        // which is when the owner signals it.
        bool complete(const Ticket& t, const Result& r, uint32_t nowMs = 0);
        // Waiter, once signalled: copy the answer and free the slot.
        // keep: the slot's buffer reference passes to the waiter (unref() it); else dropped.
        bool collect(const Ticket& t, Result& out, Payload** keep = nullptr);
        // Waiter, on timeout. True: abandoned, no answer will come. False: the
        // owner finished in the meantime, and collect() has the answer.
        bool abandon(const Ticket& t);

        // Waiter, after every wait; `woke` says the semaphore was taken. A wake
        // with no answer behind it is a stray give (the owner's late signal to
        // an earlier holder of this slot), so it means "keep waiting", never
        // "give up": giving up there would leave the slot Pending, the owner
        // would later set it Done, and nothing ever frees a Done slot.
        enum class Settle : uint8_t { Answer, KeepWaiting, GaveUp };
        Settle settle(const Ticket& t, bool woke, Result& out);

        // Async waiters (no semaphore): the answer if there is one.
        enum class Poll : uint8_t { Pending, Answer, Gone };
        Poll poll(const Ticket& t, Result& out, Payload** keep = nullptr);
        // Slots older than maxAgeMs (stamped at acquire / complete) go Free:
        // a result nobody collected, a request whose owner is gone.
        void reclaim(uint32_t nowMs, uint32_t maxAgeMs);

        State    state(uint8_t idx) const { return idx < SLOTS ? _s[idx].state : State::Free; }
        uint16_t gen(uint8_t idx) const   { return idx < SLOTS ? _s[idx].gen : 0; }
        // Owner messages that arrived for a slot already given up or reused.
        uint32_t stale() const { return _stale; }

    private:
        struct Slot {
            uint32_t at = 0;
            uint16_t gen = 0;
            State    state = State::Free;
            Args     args;
            Result   result;
        };
        bool matches(const Ticket& t) const { return t.valid() && _s[t.idx].gen == t.gen; }
        void free(Slot& s) { s.state = State::Free; unref(s.args.buf); s.args.buf = nullptr; }

        Slot     _s[SLOTS];
        uint32_t _stale = 0;
    };
}

#ifndef NATIVE
#include "../utils/Locks.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"

namespace RR
{
    // The firmware half: the Table under a portMUX, and one binary semaphore
    // per slot for the owner to wake the waiter with. One Channel per owner
    // task; created before httpd can call it.
    class Channel {
    public:
        // Zero-wait post of the ticket to the owner's queue.
        using PostFn = bool (*)(const Ticket& t, void* ctx);
        enum class Call : uint8_t { Ok, NoSlot, PostFailed, Timeout };

        // Before any call: the slots (PSRAM) and the semaphores.
        void begin();

        // httpd. Blocks this handler (only) for up to timeoutMs.
        Call call(const Args& a, Result& out, PostFn post, void* ctx,
                  uint32_t timeoutMs = 2000);

        // Async (never waits): queue the args and hand back its ticket. a.buf is
        // consumed whatever the outcome. Do not mix with call() on one Channel
        // (submit reclaims slots older than RECLAIM_MS).
        Call submit(const Args& a, Ticket& t, PostFn post, void* ctx, uint32_t nowMs);
        Table::Poll poll(const Ticket& t, Result& out, Payload** keep = nullptr);
        // The waiter will not ask again.
        void drop(const Ticket& t);
        // The owner: is anyone still waiting for this ticket?
        bool wanted(const Ticket& t);

        // Owner.
        bool take(const Ticket& t, Args& out);
        void complete(const Ticket& t, const Result& r, uint32_t nowMs = 0);

        uint32_t timeouts() const { return _timeouts; }
        uint32_t stale();

    private:
        // The slots in PSRAM (begin()): plain data, read and written only by
        // tasks under _mux. The semaphores stay internal: the tick interrupt
        // walks their waiting lists, also while the flash cache is off.
        Table*            _t = nullptr;
        Locks::Spin       _mux;
        StaticSemaphore_t _semBuf[SLOTS];
        SemaphoreHandle_t _sem[SLOTS] = {};
        volatile uint32_t _timeouts = 0;
    };
}
#endif
