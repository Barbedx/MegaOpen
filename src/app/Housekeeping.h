#pragma once
#include <Arduino.h>

// net_svc: everything that is neither a key nor the panel (docs/design/event-
// tasks.md, Step 3). Priority 1 on core 0, with lwIP and httpd, woken every
// Plan::NET_PASS_MS. The heap is sampled every 20 ms all the same, by an
// esp_timer that only samples (S7).
//
// It runs apart from the loop, so a slow call here costs a late heartbeat
// line, not a late panel frame.
//
// What is generic lives here: the pacing, the heap low-water sampling and its
// [win] line and the [task] line. What each line says about the rest of the
// firmware comes from app/NetHooks through the hooks.
namespace App
{
    namespace Housekeeping
    {
        struct Hooks {
            // Every pass (Plan::NET_PASS_MS): the panel menu's and screens' commits.
            void (*web)(uint32_t nowMs) = nullptr;
            // Every pass: the failed-alloc report.
            void (*wifi)(uint32_t nowMs) = nullptr;
            // Every 10 s, after [win] and [task]: the heartbeat lines that have
            // no other owner.
            void (*beat)(uint32_t nowMs) = nullptr;
            // Once a minute, and on the first pass.
            void (*beatSlow)(uint32_t nowMs) = nullptr;
            // At each new [win] minimum: what was going on (the CTX_* bits),
            // for `[win] ... at=<ms> ctx=http`. Plain reads of flags and counters only:
            // it runs on the esp_timer task, in the heap sampler.
            uint32_t (*ctx)() = nullptr;
        };
        enum : uint32_t {
            CTX_HTTP = 1u << 1,   // httpd is serving a request
        };

        // Creates net_svc. Critical.
        void start(const Hooks& h);

        TaskHandle_t task();
        // net_svc's next pass now, not after its NET_PASS_MS sleep: a screen
        // the knob asked for is made there (ScreenStore applyPending). The
        // car, boot 2151: 0.1-0.7 s from the knob to the glass. Any task.
        void wake();

        // The stack guard, any task's number: `W [stk] low task=<n> free=<b>
        // limit=<b>` once per episode (free under Plan::STACK_LOW), quiet
        // again once it is back above. [task] runs it for every registered
        // task; guardCoreStacks and NetHooks' httpd check for the rest.
        void stackGuard(const char* task, uint32_t freeBytes);

        // The stack guard on the core's tasks, not ours (nimble_host,
        // arduino_usb_eve, arduino_events, usbd, wifi, tiT), each looked up by
        // name; one missing from this build is skipped.
        void guardCoreStacks();
    }
}
