#include "RequestReply.h"
#include <new>
#include <stdlib.h>
#ifndef NATIVE
#include "esp_heap_caps.h"
#endif
#include "../utils/PsHeap.h"

// The Table is portable and host-tested (test/test_runtime); the Channel
// below it is the FreeRTOS half and is compiled only for the target.
namespace RR
{
    Payload* Payload::make(size_t cap)
    {
#ifdef NATIVE
        void* m = malloc(sizeof(Payload) + cap);
#else
        void* m = heap_caps_malloc(sizeof(Payload) + cap, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
#endif
        if (!m) return nullptr;
        Payload* p = new (m) Payload();
        p->_cap = cap;
        p->_d = (uint8_t*)m + sizeof(Payload);
        return p;
    }

    void Payload::unref()
    {
        if (_refs.fetch_sub(1, std::memory_order_acq_rel) != 1) return;
        this->~Payload();
#ifdef NATIVE
        ::free(this);
#else
        heap_caps_free(this);
#endif
    }

    bool Table::acquire(const Args& a, Ticket& t, uint32_t nowMs)
    {
        int pick = -1;
        for (uint8_t i = 0; i < SLOTS && pick < 0; ++i)
            if (_s[i].state == State::Free) pick = i;
        // An abandoned slot is fair game: its generation moves on below, so the
        // owner's late message for it is recognised as stale.
        for (uint8_t i = 0; i < SLOTS && pick < 0; ++i)
            if (_s[i].state == State::Abandoned) pick = i;
        if (pick < 0) return false;

        Slot& s = _s[pick];
        if (s.state == State::Abandoned) free(s);   // its buffer: the owner keeps its own reference
        if (++s.gen == 0) s.gen = 1;          // 0 means "no ticket"
        s.at     = nowMs;
        s.state  = State::Pending;
        s.args   = a;
        s.result = Result{};
        t.idx = (uint8_t)pick;
        t.gen = s.gen;
        return true;
    }

    void Table::release(const Ticket& t)
    {
        if (matches(t) && _s[t.idx].state == State::Pending) free(_s[t.idx]);
    }

    bool Table::take(const Ticket& t, Args& out)
    {
        if (!matches(t)) { ++_stale; return false; }
        Slot& s = _s[t.idx];
        if (s.state == State::Abandoned) {
            // Nobody is waiting: skip the work, and the slot is ours to free.
            free(s);
            ++_stale;
            return false;
        }
        if (s.state != State::Pending) { ++_stale; return false; }
        out = s.args;
        if (out.buf) out.buf->ref();          // the owner's own reference
        return true;
    }

    bool Table::complete(const Ticket& t, const Result& r, uint32_t nowMs)
    {
        if (!matches(t)) { ++_stale; return false; }
        Slot& s = _s[t.idx];
        if (s.state == State::Abandoned) {
            // Gave up while the owner was working on it.
            free(s);
            ++_stale;
            return false;
        }
        if (s.state != State::Pending) { ++_stale; return false; }
        s.result = r;
        s.state  = State::Done;
        s.at     = nowMs;
        return true;
    }

    bool Table::collect(const Ticket& t, Result& out, Payload** keep)
    {
        if (!matches(t) || _s[t.idx].state != State::Done) return false;
        Slot& s = _s[t.idx];
        out = s.result;
        if (keep) { *keep = s.args.buf; s.args.buf = nullptr; }
        free(s);
        return true;
    }

    Table::Poll Table::poll(const Ticket& t, Result& out, Payload** keep)
    {
        if (!matches(t)) return Poll::Gone;
        switch (_s[t.idx].state) {
            case State::Done:    collect(t, out, keep); return Poll::Answer;
            case State::Pending: return Poll::Pending;
            default:             return Poll::Gone;
        }
    }

    void Table::reclaim(uint32_t nowMs, uint32_t maxAgeMs)
    {
        for (Slot& s : _s)
            if (s.state != State::Free && (uint32_t)(nowMs - s.at) >= maxAgeMs) free(s);
    }

    bool Table::abandon(const Ticket& t)
    {
        if (!matches(t)) return true;
        Slot& s = _s[t.idx];
        if (s.state == State::Done) return false;     // finished meanwhile: collect it
        if (s.state == State::Pending) s.state = State::Abandoned;
        return true;
    }

    Table::Settle Table::settle(const Ticket& t, bool woke, Result& out)
    {
        // An answer counts whether or not we were woken for it: the owner may
        // have finished just as the wait ran out.
        if (collect(t, out)) return Settle::Answer;
        if (woke) return Settle::KeepWaiting;
        abandon(t);                                   // cannot be Done: collect just failed
        return Settle::GaveUp;
    }
}

#ifndef NATIVE
namespace RR
{
    void Channel::begin()
    {
        if (!_t) _t = new (PsHeap::calloc(1, sizeof(Table))) Table();
        for (uint8_t i = 0; i < SLOTS; ++i)
            if (!_sem[i]) _sem[i] = xSemaphoreCreateBinaryStatic(&_semBuf[i]);
    }

    Channel::Call Channel::call(const Args& a, Result& out, PostFn post, void* ctx,
                                uint32_t timeoutMs)
    {
        Ticket t;
        _mux.lock();
        const bool got = _t->acquire(a, t);
        _mux.unlock();
        if (!got) return Call::NoSlot;

        // A give left over from a waiter that timed out just as its answer
        // arrived; without this drain it would wake us before the owner ran.
        xSemaphoreTake(_sem[t.idx], 0);

        if (!post || !post(t, ctx)) {
            _mux.lock();
            _t->release(t);
            _mux.unlock();
            return Call::PostFailed;
        }

        // A stray give can still land after the drain above (the owner was
        // between its unlock and its give for the slot's previous holder), so
        // a wake is only a hint: settle() decides, and after a stray one we
        // wait out whatever is left of the timeout.
        const TickType_t start = xTaskGetTickCount();
        const TickType_t total = pdMS_TO_TICKS(timeoutMs);
        for (;;) {
            const TickType_t spent = xTaskGetTickCount() - start;
            const bool woke = spent < total
                && xSemaphoreTake(_sem[t.idx], total - spent) == pdTRUE;
            _mux.lock();
            const Table::Settle s = _t->settle(t, woke, out);
            _mux.unlock();
            if (s == Table::Settle::Answer) return Call::Ok;
            if (s == Table::Settle::GaveUp) { ++_timeouts; return Call::Timeout; }
        }
    }

    bool Channel::take(const Ticket& t, Args& out)
    {
        _mux.lock();
        const bool ok = _t->take(t, out);
        _mux.unlock();
        return ok;
    }

    Channel::Call Channel::submit(const Args& a, Ticket& t, PostFn post, void* ctx, uint32_t nowMs)
    {
        _mux.lock();
        _t->reclaim(nowMs, RECLAIM_MS);
        const bool got = _t->acquire(a, t, nowMs);
        _mux.unlock();
        if (!got) { unref(a.buf); return Call::NoSlot; }
        if (!post || !post(t, ctx)) {
            _mux.lock();
            _t->release(t);
            _mux.unlock();
            return Call::PostFailed;
        }
        return Call::Ok;
    }

    Table::Poll Channel::poll(const Ticket& t, Result& out, Payload** keep)
    {
        _mux.lock();
        const Table::Poll p = _t->poll(t, out, keep);
        _mux.unlock();
        return p;
    }

    void Channel::drop(const Ticket& t)
    {
        Result r;
        _mux.lock();
        if (!_t->collect(t, r)) _t->abandon(t);
        _mux.unlock();
    }

    bool Channel::wanted(const Ticket& t)
    {
        _mux.lock();
        const bool w = _t->state(t.idx) == State::Pending && _t->gen(t.idx) == t.gen;
        _mux.unlock();
        return w;
    }

    void Channel::complete(const Ticket& t, const Result& r, uint32_t nowMs)
    {
        _mux.lock();
        const bool wake = _t->complete(t, r, nowMs);
        _mux.unlock();
        if (wake) xSemaphoreGive(_sem[t.idx]);
    }

    uint32_t Channel::stale()
    {
        _mux.lock();
        const uint32_t n = _t->stale();
        _mux.unlock();
        return n;
    }
}
#endif
