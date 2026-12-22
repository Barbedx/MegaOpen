#pragma once
#include <Arduino.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "TaskPlan.h"
#include "TaskRegistry.h"

// Task creation, one way for every task we own: pinned (or deliberately not)
// by the TaskPlan numbers, and entered in the registry so it shows up in the
// [task] heartbeat and is marked `*` there when it is critical.
namespace App
{
    struct TaskSpec {
        const char*    name = nullptr;
        TaskFunction_t fn = nullptr;
        void*          arg = nullptr;
        uint32_t       stack = 4096;
        UBaseType_t    prio = 1;
        int            core = -1;         // through App::core(): -1 = either core
        bool           critical = false;  // `*` in [task]; its age can ask for that line
        // Subscribe to the task watchdog, with FEATURE_TASK_WDT only (off:
        // ignored). With the feature on, the tasks of Plan::LATE_LIMITS up to
        // WDT_LATE_LIMIT_MAX subscribe without asking.
        bool           wdt = false;
        // Where the registry id goes. Written BEFORE the task is created, so
        // the task can read it on its first pass even if it preempts spawn().
        int*           idOut = nullptr;
    };

    // The task handle, or nullptr when creation failed (logged). A critical
    // task that failed to start stays in the registry and never beats:
    // deliberate, see Rt.cpp.
    TaskHandle_t spawn(const TaskSpec& s);
}
