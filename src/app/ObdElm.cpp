#include "ObdElm.h"
#if FEATURE_DIAG
#include <Arduino.h>
#include <string.h>
#include <atomic>
#include "esp_heap_caps.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/stream_buffer.h"
#include "CarDiag.h"
#include "TaskPlan.h"
#include "../diag/ElmEngine.h"
#include "../diag/ObdGate.h"
#include "../link/MoData.h"
#include "../utils/LogBus.h"

namespace App
{
    namespace ObdElm
    {
        namespace
        {
            using Diag::Elm::St;

            // What the link task hands the ELM task.
            enum class Kind : uint8_t { Line, TooLong, Open, Close };
            struct Item { Kind kind; char line[Link::ELM_LINE_MAX + 1]; };
            constexpr UBaseType_t QUEUE_ITEMS = 4;
            constexpr size_t      OUT_BYTES = 4096;     // the engine's text on its way to ELM_OUT
            constexpr uint32_t    OUT_WAIT_MS = 1000;   // the link drains it; gone, the text is dropped

            Diag::Elm::Engine*   s_eng = nullptr;
            uint8_t*             s_reply = nullptr;     // PSRAM, MSG_MAX each
            uint8_t*             s_pend = nullptr;
            QueueHandle_t        s_q = nullptr;
            StreamBufferHandle_t s_out = nullptr;
            StaticStreamBuffer_t s_outCtl;
            TaskHandle_t         s_task = nullptr;
            std::atomic<bool>    s_open{false};
            Link::ElmLines       s_lines;               // the link task's
            portMUX_TYPE         s_mux = portMUX_INITIALIZER_UNLOCKED;
            Stats                s_st;                  // under s_mux

            void bump(uint32_t Stats::*f)
            {
                portENTER_CRITICAL(&s_mux);
                ++(s_st.*f);
                portEXIT_CRITICAL(&s_mux);
            }

            // The ELM task alone writes; while the session is closed the text goes nowhere.
            void write(const char* p, size_t n, void*)
            {
                if (!s_open.load(std::memory_order_relaxed) || !s_out) return;
                size_t at = 0;
                while (at < n) {
                    const size_t k = xStreamBufferSend(s_out, p + at, n - at, pdMS_TO_TICKS(OUT_WAIT_MS));
                    if (!k) { bump(&Stats::dropped); return; }
                    at += k;
                }
            }

            St fromRefusal(Diag::Refusal r)
            {
                using R = Diag::Refusal;
                switch (r) {
                    case R::Addr:   return St::NoEcu;
                    case R::Arm: case R::Moving: case R::Never: return St::Refused;
                    case R::Param:  return St::Param;
                    case R::Busy:   return St::Busy;
                    default:        return St::BusError;          // off, quiet, fault, trial, tx, mem
                }
            }

            // Blocking (the ELM task): the one app request, waited out.
            St exchange(uint32_t tx, const uint8_t* req, uint16_t n, uint32_t timeoutMs, uint8_t* reply, uint16_t cap,
                        uint16_t& len, uint32_t& rid, void*)
            {
                using W = CarDiag::Who;
                len = 0;
                rid = 0;
                // ATST's range is wider than the slot's: clamped, as an ELM would wait.
                if (timeoutMs < Diag::Obd::TIMEOUT_MIN_MS) timeoutMs = Diag::Obd::TIMEOUT_MIN_MS;
                if (timeoutMs > Diag::Obd::TIMEOUT_MAX_MS) timeoutMs = Diag::Obd::TIMEOUT_MAX_MS;
                const uint32_t t0 = millis();
                for (;;) {
                    const Diag::Refusal r = CarDiag::submit(W::Elm, tx, 0, req, n, timeoutMs);
                    if (r == Diag::Refusal::None) break;
                    if (r != Diag::Refusal::Busy || (uint32_t)(millis() - t0) >= SLOT_WAIT_MS) {
                        if (r == Diag::Refusal::Busy) bump(&Stats::busy);
                        return fromRefusal(r);
                    }
                    vTaskDelay(pdMS_TO_TICKS(10));
                }
                const uint32_t waitMs = timeoutMs + Diag::Obd::PENDING_MS + 3000, t1 = millis();
                for (;;) {
                    Diag::DiagResult res;
                    const uint8_t* rp = nullptr;
                    if (CarDiag::poll(W::Elm, res, rp)) {
                        len = res.len < cap ? res.len : cap;
                        if (len && rp) memcpy(reply, rp, len);
                        rid = res.respId;
                        CarDiag::release(W::Elm);
                        switch (res.st) {
                            case Diag::DiagSt::Ok:       return St::Ok;
                            case Diag::DiagSt::Negative: return St::Negative;
                            case Diag::DiagSt::Timeout:  return St::Timeout;
                            case Diag::DiagSt::Bad:      return St::Bad;
                            case Diag::DiagSt::Refused:  return fromRefusal((Diag::Refusal)res.code);
                        }
                        return St::Bad;
                    }
                    if ((uint32_t)(millis() - t1) >= waitMs) { CarDiag::release(W::Elm); return St::Timeout; }
                    vTaskDelay(pdMS_TO_TICKS(5));
                }
            }

            uint16_t volts(void*) { return CarDiag::battX100(); }

            void taskBody(void*)
            {
                static Item it;                          // the task's own: its stack stays small
                for (;;) {
                    if (xQueueReceive(s_q, &it, portMAX_DELAY) != pdTRUE) continue;
                    switch (it.kind) {
                        case Kind::Open:    s_eng->reset(); break;
                        case Kind::Close:   s_eng->reset(); break;
                        case Kind::TooLong: write("?\r\r>", 4, nullptr); break;
                        case Kind::Line:
                            bump(&Stats::commands);
                            s_eng->command(it.line);
                            break;
                    }
                }
            }

            bool post(Kind k, const char* line)
            {
                static Item it;                          // the link task's
                it.kind = k;
                strncpy(it.line, line ? line : "", sizeof(it.line) - 1);
                it.line[sizeof(it.line) - 1] = 0;
                return s_q && xQueueSend(s_q, &it, 0) == pdTRUE;
            }

            void onLine(const char* line, bool tooLong, void*)
            {
                if (!post(tooLong ? Kind::TooLong : Kind::Line, line)) {
                    bump(&Stats::dropped);
                    LOGW("obd", "ELM: a command dropped (the engine is still on the last one)");
                }
            }
        }

        void begin()
        {
            s_reply = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            s_pend = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            uint8_t* out = (uint8_t*)heap_caps_malloc(OUT_BYTES + 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            s_q = xQueueCreate(QUEUE_ITEMS, sizeof(Item));
            if (out) s_out = xStreamBufferCreateStatic(OUT_BYTES, 1, out, &s_outCtl);
            if (s_reply && s_pend && s_q && s_out)
                s_eng = new Diag::Elm::Engine(exchange, write, volts, nullptr, s_reply, s_pend, Diag::Obd::MSG_MAX);
            else LOGW("obd", "ELM: no memory, the channel is off");
        }

        bool open()
        {
            if (!s_eng) return false;
            if (!s_task && xTaskCreatePinnedToCore(taskBody, "elm", Plan::ELM_STACK, nullptr, Plan::ELM_PRIO, &s_task,
                                                   Plan::ELM_CORE) != pdPASS) {
                s_task = nullptr;
                LOGW("obd", "ELM task not created (heap %u)", (unsigned)ESP.getFreeHeap());
                return false;
            }
            s_lines.reset();
            xStreamBufferReset(s_out);           // the last session's text, if the writer is not in it
            s_open.store(true);
            post(Kind::Open, nullptr);
            bump(&Stats::sessions);
            LOGI("obd", "ELM session open (the app's TCP 35000)");
            return true;
        }

        void close()
        {
            if (!s_open.exchange(false)) return;
            s_lines.reset();
            post(Kind::Close, nullptr);
            LOGI("obd", "ELM session closed");
        }

        bool isOpen() { return s_open.load(std::memory_order_relaxed); }

        void input(const uint8_t* d, size_t n)
        {
            if (!s_open.load(std::memory_order_relaxed) || !d) return;
            s_lines.feed(d, n, onLine, nullptr);
        }

        size_t output(uint8_t* out, size_t cap)
        {
            if (!s_out || !out || !cap) return 0;
            const size_t n = xStreamBufferReceive(s_out, out, cap, 0);
            return s_open.load(std::memory_order_relaxed) ? n : 0;   // a closed session's text is dropped
        }

        void stats(Stats& out)
        {
            portENTER_CRITICAL(&s_mux);
            out = s_st;
            portEXIT_CRITICAL(&s_mux);
            out.open = s_open.load();
        }
    }
}
#endif
