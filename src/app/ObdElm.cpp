#include "ObdElm.h"
#if FEATURE_DIAG
#include <Arduino.h>
#include <string.h>
#include "lwip/sockets.h"
#include "esp_heap_caps.h"
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "CarDiag.h"
#include "TaskPlan.h"
#include "../diag/ElmEngine.h"
#include "../diag/ObdGate.h"
#include "../utils/LogBus.h"

namespace App
{
    namespace ObdElm
    {
        namespace
        {
            using Diag::Elm::St;

            Diag::Elm::Engine* s_eng = nullptr;
            uint8_t*           s_reply = nullptr;      // PSRAM, MSG_MAX each
            uint8_t*           s_pend = nullptr;
            SemaphoreHandle_t  s_engLock = nullptr;    // one command at a time (it waits on the gate)
            portMUX_TYPE       s_mux = portMUX_INITIALIZER_UNLOCKED;
            char               s_owner[24] = {};       // under s_mux
            uint32_t           s_lastMs = 0;
            Stats              s_st;                   // under s_mux (but owner)
            TaskHandle_t       s_task = nullptr;

            // Where the engine's text goes for the command running (under s_engLock).
            struct Sink { int fd = -1; char* buf = nullptr; size_t cap = 0, len = 0; };
            Sink s_sink;
            char s_tcpBuf[512];                        // the TCP client's: flushed when full and at '>'

            void sendAll(int fd, const char* p, size_t n)
            {
                while (n) {
                    const int k = ::send(fd, p, n, 0);
                    if (k <= 0) return;
                    p += k;
                    n -= (size_t)k;
                }
            }
            void flush()
            {
                if (s_sink.fd >= 0 && s_sink.len) { sendAll(s_sink.fd, s_sink.buf, s_sink.len); s_sink.len = 0; }
            }
            void write(const char* p, size_t n, void*)
            {
                while (n) {
                    const size_t room = s_sink.cap - s_sink.len;
                    if (!room) {
                        if (s_sink.fd < 0) return;              // HTTP: cut at the buffer's end
                        flush();
                        continue;
                    }
                    const size_t k = n < room ? n : room;
                    memcpy(s_sink.buf + s_sink.len, p, k);
                    s_sink.len += k;
                    p += k;
                    n -= k;
                }
            }

            St exchange(uint32_t tx, const uint8_t* req, uint16_t n, uint32_t timeoutMs, uint8_t* reply, uint16_t cap,
                        uint16_t& len, uint32_t& rid, void*)
            {
                CarDiag::ObdReq q;
                q.tx = tx;
                q.req = req;
                q.n = n;
                q.timeoutMs = timeoutMs;
                CarDiag::ObdRes r;
                CarDiag::obdCall(q, r, reply, cap);
                len = r.len;
                rid = r.respId;
                const char* c = r.code;
                if (!c[0]) {
                    if (!strcmp(r.st, "ok")) return St::Ok;
                    if (!strcmp(r.st, "negative")) return St::Negative;
                    if (!strcmp(r.st, "timeout")) return St::Timeout;
                    if (!strcmp(r.st, "bad")) return St::Bad;
                    return St::BusError;                       // send_failed
                }
                if (!strcmp(c, "obd_addr")) return St::NoEcu;
                if (!strcmp(c, "obd_arm") || !strcmp(c, "obd_moving") || !strcmp(c, "obd_never")) return St::Refused;
                if (!strcmp(c, "obd_param")) return St::Param;
                if (!strcmp(c, "obd_busy")) return St::Busy;
                return St::BusError;                           // off, quiet, fault, trial, tx, mem
            }

            uint16_t volts(void*)
            {
                CarDiag::View v;
                CarDiag::view(v);
                if (v.engBattMv) return (uint16_t)(v.engBattMv / 10);
                return v.vbatX100;
            }

            // The session: free, ours already, or idle long enough to take.
            bool acquire(const char* who)
            {
                const uint32_t now = millis();
                bool fresh = false, ok = false;
                portENTER_CRITICAL(&s_mux);
                if (!s_owner[0] || !strcmp(s_owner, who) || (uint32_t)(now - s_lastMs) >= SESSION_IDLE_MS) {
                    fresh = strcmp(s_owner, who) != 0;
                    if (fresh) {
                        strncpy(s_owner, who, sizeof(s_owner) - 1);
                        s_owner[sizeof(s_owner) - 1] = 0;
                        ++s_st.sessions;
                    }
                    s_lastMs = now;
                    ok = true;
                } else {
                    ++s_st.busy;
                }
                portEXIT_CRITICAL(&s_mux);
                if (fresh) LOGI("obd", "ELM session: %s", who);
                return ok;
            }
            void release(const char* who)
            {
                portENTER_CRITICAL(&s_mux);
                if (!strcmp(s_owner, who)) s_owner[0] = 0;
                portEXIT_CRITICAL(&s_mux);
            }
            void touch()
            {
                portENTER_CRITICAL(&s_mux);
                s_lastMs = millis();
                ++s_st.commands;
                portEXIT_CRITICAL(&s_mux);
            }
            // A fresh owner starts from ATZ's defaults.
            void resetIfNew(const char* who, char* last, size_t cap)
            {
                if (!strcmp(last, who)) return;
                s_eng->reset();
                strncpy(last, who, cap - 1);
                last[cap - 1] = 0;
            }
            char s_engOwner[24] = {};                  // whose state the engine holds (under s_engLock)

            void tcpLine(int fd, const char* line)
            {
                if (!acquire("tcp")) { sendAll(fd, "BUS BUSY\r\r>", 11); return; }
                xSemaphoreTake(s_engLock, portMAX_DELAY);
                resetIfNew("tcp", s_engOwner, sizeof(s_engOwner));
                s_sink.fd = fd;
                s_sink.buf = s_tcpBuf;
                s_sink.cap = sizeof(s_tcpBuf);
                s_sink.len = 0;
                s_eng->command(line);
                flush();
                s_sink.fd = -1;
                xSemaphoreGive(s_engLock);
                touch();
            }

            void serveClient(int fd)
            {
                int one = 1;
                setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
                struct timeval tv = {1, 0};
                setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
                portENTER_CRITICAL(&s_mux);
                s_st.tcpClient = true;
                portEXIT_CRITICAL(&s_mux);
                LOGI("obd", "ELM client on TCP %u", (unsigned)PORT);
                char line[128];
                size_t n = 0;
                uint8_t in[64];
                while (CarDiag::obdOn()) {
                    const int k = ::recv(fd, in, sizeof(in), 0);
                    if (k == 0) break;
                    if (k < 0) {
                        if (errno == EAGAIN || errno == EWOULDBLOCK) continue;
                        break;
                    }
                    for (int i = 0; i < k; ++i) {
                        const char c = (char)in[i];
                        if (c == '\r') { line[n] = 0; tcpLine(fd, line); n = 0; }
                        else if (c != '\n' && n < sizeof(line) - 1) line[n++] = c;
                    }
                }
                ::close(fd);
                release("tcp");
                portENTER_CRITICAL(&s_mux);
                s_st.tcpClient = false;
                portEXIT_CRITICAL(&s_mux);
                LOGI("obd", "ELM client gone");
            }

            void setListening(bool on)
            {
                portENTER_CRITICAL(&s_mux);
                s_st.listening = on;
                portEXIT_CRITICAL(&s_mux);
            }

            void taskBody(void*)
            {
                int lfd = -1;
                for (;;) {
                    if (!CarDiag::obdOn()) {
                        // Off: the task goes, and its stack with it. The switch
                        // is read again under the lock start() takes, so one
                        // flipped back on meanwhile keeps this task.
                        if (lfd >= 0) { ::close(lfd); lfd = -1; setListening(false); LOGI("obd", "ELM TCP closed"); }
                        portENTER_CRITICAL(&s_mux);
                        const bool quit = !CarDiag::obdOn();
                        if (quit) s_task = nullptr;
                        portEXIT_CRITICAL(&s_mux);
                        if (quit) vTaskDelete(nullptr);
                        continue;
                    }
                    if (lfd < 0) {
                        lfd = ::socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
                        int one = 1;
                        if (lfd >= 0) setsockopt(lfd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
                        struct sockaddr_in a;
                        memset(&a, 0, sizeof(a));
                        a.sin_family = AF_INET;
                        a.sin_port = htons(PORT);
                        a.sin_addr.s_addr = htonl(INADDR_ANY);
                        if (lfd < 0 || ::bind(lfd, (struct sockaddr*)&a, sizeof(a)) != 0 || ::listen(lfd, 1) != 0) {
                            if (lfd >= 0) ::close(lfd);
                            lfd = -1;
                            vTaskDelay(pdMS_TO_TICKS(2000));   // lwIP not up yet
                            continue;
                        }
                        setListening(true);
                        LOGI("obd", "ELM327 on TCP %u", (unsigned)PORT);
                    }
                    fd_set rs;
                    FD_ZERO(&rs);
                    FD_SET(lfd, &rs);
                    struct timeval tv = {1, 0};
                    if (::select(lfd + 1, &rs, nullptr, nullptr, &tv) <= 0) continue;
                    const int cfd = ::accept(lfd, nullptr, nullptr);
                    if (cfd >= 0) serveClient(cfd);
                }
            }
        }

        void begin()
        {
            s_reply = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            s_pend = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            s_engLock = xSemaphoreCreateMutex();
            if (s_reply && s_pend && s_engLock)
                s_eng = new Diag::Elm::Engine(exchange, write, volts, nullptr, s_reply, s_pend, Diag::Obd::MSG_MAX);
            if (CarDiag::obdOn()) start();
        }

        void start()
        {
            portENTER_CRITICAL(&s_mux);
            const bool running = s_task != nullptr;
            portEXIT_CRITICAL(&s_mux);
            if (running || !s_eng) return;           // one caller at a time: setup(), then httpd
            if (xTaskCreatePinnedToCore(taskBody, "elm", Plan::ELM_STACK, nullptr, Plan::ELM_PRIO, &s_task,
                                        Plan::ELM_CORE) != pdPASS) {
                s_task = nullptr;
                LOGW("obd", "ELM task not created (heap %u)", (unsigned)ESP.getFreeHeap());
            }
        }

        const char* httpCommand(const char* sid, const char* cmd, char* out, size_t cap, size_t& len)
        {
            len = 0;
            if (!s_eng) return "obd_mem";
            if (!CarDiag::obdOn()) return "obd_off";
            if (!sid || !sid[0] || !strcmp(sid, "tcp")) return "obd_param";
            if (!acquire(sid)) return "obd_busy";
            if (xSemaphoreTake(s_engLock, pdMS_TO_TICKS(15000)) != pdTRUE) return "obd_busy";
            resetIfNew(sid, s_engOwner, sizeof(s_engOwner));
            s_sink.fd = -1;
            s_sink.buf = out;
            s_sink.cap = cap;
            s_sink.len = 0;
            s_eng->command(cmd);
            len = s_sink.len;
            s_sink.buf = nullptr;
            xSemaphoreGive(s_engLock);
            touch();
            return nullptr;
        }

        void httpClose(const char* sid)
        {
            if (sid && sid[0]) release(sid);
        }

        void stats(Stats& out)
        {
            portENTER_CRITICAL(&s_mux);
            out = s_st;
            strncpy(out.owner, s_owner, sizeof(out.owner));
            portEXIT_CRITICAL(&s_mux);
        }
    }
}
#endif
