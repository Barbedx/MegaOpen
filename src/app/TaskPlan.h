#pragma once
#include <Arduino.h>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include <string.h>

// Every task's priority, core and stack in one table (docs/design/event-tasks.md
// §2.1). Read this before adding a task or moving one: who preempts whom is
// what decides key latency, and it used to be scattered over six files.
//
// The table says what runs TODAY. Where the plan moves a task in a later step,
// the comment says which step and to what, so the two cannot be confused.
//
// Stacks are per chip. The DevKit (classic ESP32, env:direct) values are the
// tight ones: its idle free heap is ~80 kB. The S3 has room to spare.
namespace App
{
    // Core n, or core 0 on a single-core chip; both boards built today are
    // dual-core. A negative n means "either core" (tskNO_AFFINITY).
    constexpr BaseType_t core(int n)
    {
        return n < 0 ? (BaseType_t)tskNO_AFFINITY
                     : (portNUM_PROCESSORS == 1 ? 0 : (BaseType_t)n);
    }

#if CONFIG_IDF_TARGET_ESP32S3
    constexpr bool BIG_STACKS = true;
#else
    constexpr bool BIG_STACKS = false;
#endif
    constexpr uint32_t stack(uint32_t s3, uint32_t tight) { return BIG_STACKS ? s3 : tight; }

    namespace Plan
    {
        // ---- running now --------------------------------------------------------
        // The knobs sample at 1 kHz and must not starve: a late sample drops a
        // detent (KnobService.cpp). 6 puts them above the loop, which owns the
        // panel and spends whole milliseconds in a render. Their work is ~0.2 ms
        // of I2C per 1 ms tick, which the loop can afford to lose.
        constexpr UBaseType_t KNOBS_PRIO = 6;
        constexpr int         KNOBS_CORE = 1;
        // 2048 measured 0.8 kB used with both rings lit and turning; the I2C
        // driver call of the PCF8574 boards adds ~1 kB on this stack, and the
        // LogBus::printf lines on expander lost/found/stuck add a 320 B buffer
        // plus vsnprintf (unmeasured with the cable out).
        constexpr uint32_t    KNOBS_STACK_GPIO = 2048;
        constexpr uint32_t    KNOBS_STACK_I2C  = stack(4096, 3072);

        // Matrix builds only (env:direct). A 1 kHz sweep that only posts its
        // edges to the KeyBus: beside the knobs, for the same reason.
        constexpr UBaseType_t SCAN_PRIO  = 6;
        constexpr int         SCAN_CORE  = 1;
        constexpr uint32_t    SCAN_STACK = 4096;

        // The one key dispatcher (src/app/KeysTask.h): above everything that
        // renders, so a key never waits for a repaint. It wakes on a post or
        // on the exact next sink deadline; its passes are microseconds.
        constexpr UBaseType_t KEYS_PRIO = 7;  constexpr int KEYS_CORE = 1;
        constexpr uint32_t    KEYS_STACK = stack(4096, 3072);

        // The head-unit link (src/app/HuTask.h): Serial1 RX and the ack, and
        // every non-key frame. Below the keys, above the panel: an ack late
        // by more than 10 ms is resent by the head unit. Core 1 with the keys
        // task, because only core-1 tasks take the UART mutex (§2.1).
        // 3072 left only ~840-1060 bytes free on the S3 at idle ([task] hu
        // stk=), with the 17-argument log lines and the frame callbacks still
        // to come under load: 4096 on the S3 and the DevKit (+1 kB of heap; the
        // DevKit idles near 80 kB).
        constexpr uint32_t    HU_STACK   = 4096;
        constexpr UBaseType_t HU_PRIO   = 6;  constexpr int HU_CORE   = 1;

        // The Arduino loop task is the panel task (src/app/PanelOwner.h): the
        // owner of AffaDisplay's poll() and of the TWAI driver. Since Step 4 it
        // only pumps; the render policy is `ui`'s. 5: below the keys, the hu
        // task and the 1 kHz samplers, above everything that only renders or
        // talks to the network. It sleeps in twai_receive(), so a panel frame
        // wakes it; its stack is Arduino's own 8 kB.
        constexpr UBaseType_t LOOP_PRIO = 5;

        // The render policy (src/app/UiTask.h): what goes on the glass and
        // when. It only renders through PanelOps (the library hands each
        // render to the panel task's poll()), so it can sit at 2 on the key
        // core, below everything that a key or the panel's timing waits for;
        // a slow compose or the 5 ms media-lock wait costs a late repaint and
        // nothing else. Wakes on a completion, or every 50 ms.
        // 6 kB on the S3. The 4 kB for a classic ESP32 (no build runs the ui
        // task there today: env:direct has no panel) is why the compose and
        // fold buffers are static, not on this stack. Read its [task] low-water.
        constexpr UBaseType_t UI_PRIO   = 2;  constexpr int UI_CORE   = 1;
        constexpr uint32_t    UI_STACK   = stack(6144, 4096);

        // net_svc, the housekeeping task (src/app/Housekeeping.h): the web
        // servicing, WiFi, the heartbeat and the OTA
        // verdict. On the WiFi core and below everything; 6144 because the
        // heartbeat's lines and the WiFi/String calls now run on it.
        constexpr UBaseType_t NET_PRIO  = 1;
        constexpr int         NET_CORE  = 0;
        constexpr uint32_t    NET_STACK = 6144;
        // Its pass when no heartbeat is due sooner (S7, 1.12). The web, WiFi
        // and the verdict work in seconds; the 20 ms it had was for the heap
        // sampling, an esp_timer now. Under the supervisor's 2 s.
        constexpr uint32_t    NET_PASS_MS = 250;

        // BleHub::Service (AMS, ANCS) and the BLE key commands: AMS writes and
        // HID presses posted by the keys task. 2 on core 0, with the radio and
        // NimBLE, and off the key core: an AMS write blocks for up to 130 ms.
        // 4096 measured under 2 kB with AMS and ANCS live.
        constexpr UBaseType_t BLE_PRIO  = 2;
        constexpr int         BLE_CORE  = 0;
        constexpr uint32_t    BLE_STACK = 4096;
        // ble_svc's wait for a key while no peer is connected (S7, 1.12): it
        // polled every 20 ms with nothing to do. A new peer waits this long
        // at most for its next pass (BleHub::Service: AMS setup, advertising).
        // Connected, it is 20 ms as before. Under the supervisor's 3 s.
        constexpr uint32_t    BLE_IDLE_MS = 200;

        // The network worker (src/net/NetJob.h): the GitHub update and the
        // log push, one job after the other, on one task for the whole boot.
        // Each job used to create and delete a task of its own, 10 kB and
        // 8 kB of internal stack churned through the heap every minute; now
        // the stack is taken for a run of jobs and given back after 15 s idle
        // (NetJob::IDLE_FREE_MS; not static: 10 kB of BSS moved the heap under
        // the OTA trial's floor, bench boot 196). IDLE's priority: at 1 a run of TLS handshakes (a backlog sent
        // every few seconds, ECDH in PSRAM, the car's 800 fps on the same
        // core) kept IDLE0 out for 5 s and the task watchdog rebooted the
        // board, and the next boot's backlog did it again (the car, 12 boots,
        // 1.6.0-rc5). The stack holds the TLS handshake and the OTA download,
        // and must be internal: the flash writes run with the cache off.
        // 8192 was GhOta's; the push through the app peaks at ~4.3 kB. The
        // push over the board's own TLS does not fit even with the STEPs
        // (check_rules): 7.1 kB used on one PUT (`stack 1100 of 8192
        // unused`), and the next one ran past the end into the heap block
        // below the stack (bench boot 100, 1.22.0: assert in multi_heap_free
        // under esp_http_client_cleanup; the freed block, 0x3fcd0b80, sits
        // right below the stack's 0x3fcd0e34). 12288: 4 kB more internal
        // RAM while a job runs.
        constexpr UBaseType_t NETJOB_PRIO  = 0;
        constexpr int         NETJOB_CORE  = 0;
        constexpr uint32_t    NETJOB_STACK = 12288;

        // The OBD adapter's ELM327 on TCP 35000 (src/app/ObdElm.h): there only
        // while the adapter is switched on. One client,
        // blocking sockets; each command waits on CarDiag's gate (up to ~10 s
        // with a pending ECU). 4096: the engine's lines and lwIP send.
        constexpr UBaseType_t ELM_PRIO  = 1;
        constexpr int         ELM_CORE  = 0;
        constexpr uint32_t    ELM_STACK = 4096;

        // LogBus (src/utils/LogBus.h): below everything, on the WiFi core.
        // 4096: the sinks format a timestamp and may call into LittleFS.
        constexpr UBaseType_t LOGBUS_PRIO  = 1;
        constexpr int         LOGBUS_CORE  = 0;
        constexpr uint32_t    LOGBUS_STACK = 4096;

        // capwr, the CAN recorder's writer (src/capture/CanRecorder.h):
        // below everything, on the WiFi core. 6144: LittleFS calls and the
        // [cap] printf.
        constexpr UBaseType_t CAPWR_PRIO  = 1;
        constexpr int         CAPWR_CORE  = 0;
        constexpr uint32_t    CAPWR_STACK = 6144;

        // bt_begin (ble/BleService.cpp): BleHub::Begin builds the GATT tree and needs
        // more stack than setup() has; the task deletes itself after.
        constexpr uint32_t    BT_BEGIN_STACK = 16384;

        // The app link (src/link/AppLink.h), USB and BLE: the app's frames,
        // the sockets it pipes to httpd, the alert events. httpd's priority on
        // its core, so neither starves the other; woken by TinyUSB's rx callback
        // and BLE's write callback. 4096: one JSON document and lwIP calls, the
        // frame buffers are in the sessions (PSRAM).
        constexpr UBaseType_t APPLINK_PRIO  = 2;
        constexpr int         APPLINK_CORE  = 0;
        constexpr uint32_t    APPLINK_STACK = 4096;

        // esp_http_server, set in WebUi::begin. HTTPD_DEFAULT_CONFIG gives it 5
        // on either core, which put every web request above the loop. It takes
        // no UART mutex and dispatches no key: it posts to the KeyBus and the
        // hu task's out-queue, and stages configs. Keep it that way — a core-0
        // holder of a core-1 lock can be preempted by WiFi, lwIP and NimBLE.
        constexpr UBaseType_t HTTPD_PRIO = 2;
        constexpr int         HTTPD_CORE = 0;
        // Every route runs on it. HTTPD_DEFAULT_CONFIG's 4096 left 256 B after
        // a settings-file import (POST /api/config, the deepest route) on the
        // T-2CAN (1.6.3, [stk] httpd=), less than one interrupt frame; 1.6.2's
        // larger head-unit config on that stack overflowed it.
        constexpr uint32_t    HTTPD_STACK = stack(6144, 4096);

        // The car task (src/app/CarTask.h): the vehicle sources, the MCP2518FD's
        // SPI, the decode into State, the sniffer and the capture hook. 4:
        // below the panel, above everything that only renders or talks to the
        // network. Woken by CAN A's INT or every 2 ms for a polled source.
        // CORE 0 FOR NOW, and to be decided by measurement (plan Step 5): the
        // chip service masks interrupts on its core for the whole FIFO drain
        // ([can2] maskMaxUs). Over 200 us, or BLE links dropping while CAN A
        // is busy, moves it to core 1 at priority 3, below the panel and keys.
        // Not created on a board with no car source.
        constexpr UBaseType_t CAR_PRIO  = 4;  constexpr int CAR_CORE  = 0;
        // 6144 (was 4096): the formulas and the rules compile HERE when a
        // set is applied (Expr's recursion, bounded by Program::MAX_NEST),
        // then LOGW's 320 B line and the NVS writes of odoKeep/svcKeep.
        constexpr uint32_t    CAR_STACK  = 6144;

        // ---- the supervisor (src/app/Supervisor.h) ---------------------------------
        // How long each task may go without a beat before `W [sup] late`. The
        // hot ones wake every few ms (keys 100 ms at most, knobs 1 ms), the
        // render and car ones every 50 ms; applink and ble_svc can be held by
        // a socket or a GATT round trip; net_svc's 2 s is the OTA verdict's
        // own limit for a critical task (Housekeeping.cpp, healthy()). netjob
        // runs one job for as long as it takes: not watched, nor is any task
        // missing here (logbus runs the supervisor; scan, capwr).
        struct LateLimit { const char* task; uint32_t ms; };
        inline constexpr LateLimit LATE_LIMITS[] = {
            {"keys", 500}, {"hu", 500}, {"loop", 500}, {"knobs", 500},
            {"car", 1000}, {"ui", 1000},
            {"applink", 3000}, {"ble_svc", 3000},
            {"net_svc", 2000},
        };
        // 0: not watched.
        inline uint32_t lateLimitMs(const char* task)
        {
            if (!task) return 0;
            for (const LateLimit& l : LATE_LIMITS)
                if (strcmp(l.task, task) == 0) return l.ms;
            return 0;
        }
        // FEATURE_TASK_WDT only: App::spawn subscribes every task watched at
        // this limit or tighter to the task watchdog (5 s, panic), and
        // Supervisor::begin the loop: the tasks of docs/design/event-tasks.md
        // 6b (keys, hu, knobs, car, ui, the loop).
        constexpr uint32_t WDT_LATE_LIMIT_MAX = 1000;

        // Guards, once per episode: `W [mem] low` when a [win] minimum is
        // under HEAP_LOW, `W [stk] low` when a task has less stack than
        // STACK_LOW never touched.
        constexpr uint32_t HEAP_LOW  = 20000;
        constexpr uint32_t STACK_LOW = 1024;
    }
}
