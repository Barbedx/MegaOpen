#include "CarDiag.h"
#if FEATURE_DIAG
#include <Arduino.h>
#include <Preferences.h>
#include <atomic>
#include "OtaTrial.h"
#include "../bus/Mcp2518Source.h"
#include "../diag/ClimDiag.h"
#include "../diag/ObdGate.h"
#include "../diag/Scheduler.h"
#include "../diag/DdtWatch.h"
#include "../utils/PsHeap.h"
#include <new>
#include "RequestReply.h"
#include "freertos/queue.h"
#include "esp_heap_caps.h"
#include "freertos/semphr.h"
#include "../diag/S3000.h"
#include "../diag/Blocks.h"
#include <stdlib.h>
#include "../utils/LogBus.h"
#include "../vehicle/VehicleState.h"

namespace App
{
    namespace CarDiag
    {
        namespace
        {
            constexpr uint32_t SUMMARY_MS = 60000;   // the [diag] line while polling
            // The pass: 21 C1, then 21 90 right after it (chained), each interval.
            const uint8_t REQ_C1[] = {0x21, 0xC1}, REQ_90[] = {0x21, 0x90};

            bool sendFrame(uint32_t id, const uint8_t* d, uint8_t len, void*)
            {
                return ::Mcp2518Source::instance().send(id, d, len);
            }

            Vehicle::State* s_state = nullptr;
            const Vehicle::Origin CLIM_ORIGIN = Vehicle::Origin::diag(Diag::CLIM_REQ);
            const Vehicle::Origin UCH_ORIGIN = Vehicle::Origin::diag(Diag::UCH_REQ);
            const Vehicle::Origin ENG_ORIGIN = Vehicle::Origin::diag(Diag::ENG_REQ);
            // The climate's port on the scheduler (Exchange's API; step 4).
            Diag::Port s_ex(Diag::CLIM_REQ, Diag::CLIM_RESP, nullptr, 0, Diag::REPLY_TIMEOUT_MS);   // room: begin()

            // The switches: any task writes, the car task reads.
            std::atomic<bool>     s_on{true};
            std::atomic<uint8_t>  s_interval{INTERVAL_DEFAULT_S};
            std::atomic<uint32_t> s_gen{0};          // bumped by set(): clears a stop
            std::atomic<bool>     s_probe{false};
            std::atomic<bool>     s_sweepReq{false};

            // ---- the sweep (the car task's) ----
            struct Step { uint8_t req[2]; const char* what; };
            // Every read DDT lists, without a session, then in 10 C0 with a
            // tester present every two reads (the session would lapse), then
            // back to the default session, always.
            const Step SWEEP[] = {
                {{0x21, 0x80}, "21 80, no session"},
                {{0x21, 0xC0}, "21 C0, no session"},
                {{0x21, 0xC1}, "21 C1, no session"},
                {{0x21, 0xC2}, "21 C2, no session"},
                {{0x21, 0x90}, "21 90 (the panel's state), no session"},
                {{0x21, 0xA0}, "21 A0, no session"},
                {{0x10, 0xC0}, "10 C0, open the extended session"},
                {{0x21, 0x80}, "21 80 in the session"},
                {{0x21, 0xC0}, "21 C0 in the session"},
                {{0x3E, 0x01}, "3E 01, tester present"},
                {{0x21, 0xC1}, "21 C1 in the session"},
                {{0x21, 0xC2}, "21 C2 in the session"},
                {{0x3E, 0x01}, "3E 01, tester present"},
                {{0x21, 0x90}, "21 90 in the session"},
                {{0x21, 0xA0}, "21 A0 in the session"},
                {{0x10, 0x81}, "10 81, back to the default session"},
            };
            constexpr uint8_t  SWEEP_N = sizeof(SWEEP) / sizeof(SWEEP[0]);
            constexpr uint32_t SWEEP_GAP_MS = 1000;   // between steps: the session holds ~5 s

            // ---- the session for the polling read (diag.session) ----
            enum class Pend : uint8_t { Read, Session, Tester, End };
            constexpr uint32_t TESTER_MS = 2000;
            std::atomic<bool> s_session{true};
            Pend     s_pend = Pend::Read;
            bool     s_inSes = false, s_sesRefused = false;
            uint32_t s_tpAt = 0;
            int8_t   s_sweep = -1;           // the step waiting or next; -1 none
            bool     s_sweepSent = false;     // that step's request is out
            uint32_t s_sweepAt = 0;
            uint16_t s_sweepIds0 = 0, s_sweepIdsMin = 0;

            // The bus a second at a time, for the sweep's lines: frames and
            // distinct standard ids. A cluster that reboots drops its ids.
            uint8_t  s_idBits[256] = {};
            uint32_t s_winFrames = 0, s_winStart = 0;
            uint16_t s_busIds = 0, s_busFps = 0;

            // The car task's own.
            uint32_t s_seenGen = 0;
            uint32_t s_lastFrameMs = 0;
            bool     s_anyFrame = false;
            uint32_t s_nextAt = 0, s_summaryAt = 0, s_resultAt = 0;
            bool     s_stopped = false, s_probing = false, s_backoff = false;
            uint8_t  s_timeoutsInRow = 0;
            bool     s_was90 = false;        // the read out is 21 90
            bool     s_chain90 = false;      // 21 C1 answered: 21 90 next, now
            bool     s_no90 = false;         // 21 90 refused this run: dropped from the pass
            uint32_t s_summary90At = 0;

            portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
            View s_v;                                // under s_mux

            // ---- the indicators: UCH 0x745 (the car task's) ----
            constexpr uint32_t UCH_LOG_MS = 300000;  // an unchanged reply: one line in 5 min
            const Step UCH_PASS[] = {
                {{0x10, 0xC0}, "10 C0"},
                {{0x21, 0x14}, "21 14"},
                {{0x21, 0x15}, "21 15"},
                {{0x10, 0x81}, "10 81"},
            };
            enum : int8_t { U_OPEN = 0, U_14 = 1, U_15 = 2, U_CLOSE = 3 };
            Diag::Port s_uex(Diag::UCH_REQ, Diag::UCH_RESP, nullptr, 0, Diag::REPLY_TIMEOUT_MS);
            std::atomic<bool>     s_uchOn{false};
            std::atomic<uint16_t> s_uchIv{UCH_IV_DEFAULT_S};
            std::atomic<bool>     s_uchProbe{false};
            std::atomic<uint32_t> s_uGen{0};
            uint32_t s_uSeenGen = 0;
            int8_t   s_uStep = -1;                   // the step waiting; -1 no pass
            bool     s_uSes = false, s_uStopped = false, s_uProbing = false;
            uint32_t s_uNextAt = 0, s_uLogAt = 0, s_uAt = 0;
            uint8_t  s_uLast6 = 0, s_uLast22 = 0;
            uint16_t s_uLastL = 0xFFFF, s_uLastR = 0xFFFF;

            // The belts, passively: 0x651 byte 2 (d[1]), three 2-bit fields,
            // 00 yes / 01 no / 1x invalid (decode_defaults.inc rows SIG_BELT_*).
            constexpr uint32_t BELT_ID = 0x651;
            uint8_t  s_belt = 0;
            bool     s_haveBelt = false;
            uint32_t s_beltAt = 0;

            // ---- the engine ECU: S3000 0x7E0 (the car task's) ----
            // The stop-frame: 17 FF 00, then every read DDT lists (S3k, in
            // table order). The watch: 21 A0, 21 A2, then one of the rest in
            // turn (identification aside), one request every diag/ewiv / 3 seconds.
            constexpr uint8_t PID_DTC = 0x17;        // stands for 17 FF 00 in the lists
            constexpr uint32_t PASS_GAP_MS = 200;    // between the stop-frame's requests (its log lines too)
            Diag::Port s_eex(Diag::ENG_REQ, Diag::ENG_RESP, nullptr, 0, Diag::REPLY_TIMEOUT_MS);
            std::atomic<bool>     s_engOn{true};
            std::atomic<bool>     s_engProbe{false};
            std::atomic<uint32_t> s_eGen{0};
            uint32_t s_eSeenGen = 0;
            enum class EOwn : uint8_t { None, Pass, Watch };
            EOwn     s_eOwn = EOwn::None;            // whose request is out
            uint8_t  s_ePid = 0;                     // its pid (PID_DTC for 17 FF 00)
            int16_t  s_eStep = -1;                   // the pass: the step next or out; -1 no pass
            uint32_t s_eAt = 0;                      // the pass's next step not before
            uint8_t  s_eTimeoutsInPass = 0;
            const char* s_eWhy = "";                 // the pass running
            const char* s_ePend = nullptr;           // a flag asked for a pass
            bool     s_eBootDone = false, s_eStopped = false;
            uint8_t  s_eNoAnswerRow = 0, s_eFlagPasses = 0;
            uint32_t s_eFlagAt = 0, s_eDoneAt = 0, s_eRetryAt = 0;
            // The watch.
            std::atomic<bool> s_watchOn{true};
            std::atomic<uint8_t> s_watchIv{WATCH_IV_DEFAULT_S};
            bool     s_wStopped = false;
            uint8_t  s_wSilentRow = 0, s_wSlot = 0, s_wTurn = 0;
            uint32_t s_wNextAt = 0, s_wSumAt = 0, s_wOk = 0, s_wTimeouts = 0;
            uint32_t s_wRefused = 0;                 // bit per S3k request index: 7F, left out this run
            // The last reply of each read, for /api/diag?live=1 (under s_mux).
            struct Live { uint8_t len; uint32_t at; uint8_t b[Diag::REPLY_MAX]; };
            Live     s_live[24] = {};
            // The passive watch: 0x181 rpm and byte 5 bit 7; 0x551 byte 3 and
            // byte 5 (& 3: 0 off, 1 stopping/stalled, 2 running, 3 cranking, as
            // seen in the captures, not from a matrix).
            bool     s_seen551 = false;
            uint32_t s_first551At = 0;
            uint8_t  s_run = 0xFF, s_b3 = 0, s_coolRaw = 0;
            uint32_t s_runAt = 0;                    // since s_run took its value
            uint32_t s_runStartAt = 0;               // when the engine last went cranking -> running
            bool     s_f181 = false, s_f551 = false;
            uint16_t s_rpm = 0, s_rpmMin = 0xFFFF, s_rpmMax = 0;
            uint32_t s_startSumAt = 0;               // the +3 s line after a start; 0 none
            bool     s_stallWarned = false;

            // ---- the OBD adapter (docs/design/can-architecture.md, step 3) ----
            // A caller (the ELM task, httpd) submits a ticket (RR::Channel, the
            // request's bytes and reply room in a counted RR::Payload); the car
            // task takes it, sends it through the scheduler's app port and
            // completes the ticket; the caller polls. A caller that gives up
            // never frees what the car task still writes into.
            std::atomic<bool>     s_obdOn{false};
            std::atomic<bool>     s_ddtOn{false};    // the DDT watch's own switch (read tier only)
            std::atomic<uint32_t> s_armUntil{0};     // millis(); 0 not armed
            bool sendTx(bool on, uint32_t now, void*) { return ::Mcp2518Source::instance().setTransmit(on, now); }
            Diag::Scheduler s_sched(sendFrame, sendTx, nullptr);
            Diag::Port      s_app;                   // the app's port: the first client
            // Normal mode is a lease (the scheduler switches the controller):
            // the app after its last request, each of our reads while it runs.
            enum : uint8_t { LEASE_APP = 0, LEASE_CLIM, LEASE_ENG, LEASE_UCH, LEASE_SWEEP, LEASE_DDT, LEASE_BLK };

            // ---- the DDT watch (step 9): rows from the car file, the app's path
            // (read tier only, never armed), its own port at the lowest priority.
            Diag::Port        s_ddtPort;
            int               s_ddtRow = -1;
            bool              s_ddtWasOn = false;
            std::atomic<bool> s_rowsNew{false};
            // What needs no internal RAM, in one PSRAM block (begin()): the
            // reads' reply rooms and the DDT watch's rows and view.
            struct Mem {
                uint8_t            rc[Diag::REPLY_MAX], ru[Diag::REPLY_MAX], re[Diag::REPLY_MAX];
                uint8_t            room[128];         // the DDT watch's reply
                uint8_t            rb[128];           // the other blocks' reply (17 FF 00: up to 42 codes)
                Diag::Ddt::Watch   watch;
                Diag::Ddt::RowSet  staged;           // under s_mux
                CarDiag::WatchView wv;               // under s_mux
                uint32_t           at[Diag::Ddt::ROWS];
            };
            Mem* s_m = nullptr;
            constexpr uint32_t LEASE_MS = 200;      // renewed every loop while it holds
            void schedTick(uint32_t now, ::Mcp2518Source& bus) { s_sched.tick(now, false, bus.txFault(), bus.transmitting()); }
            RR::Channel   s_obdRR;
            QueueHandle_t s_obdQ = nullptr;          // tickets for the car task
            bool          s_obdReady = false;
            // The ticket the car task holds (taken, its payload referenced).
            bool          s_have = false;
            RR::Ticket    s_cur;
            RR::Args      s_curArgs;
            uint32_t s_obdAt = 0, s_obdTxId = 0, s_jobStart = 0;   // the last request started (car task)
            std::atomic<uint32_t> s_obdLastMs{0}, s_obdLastTx{0};  // the same, for the view
            CarDiag::ObdView s_ov;                   // counters, under s_mux

            // A ticket's result: status 0 the exchange ran (u: st, nrc, len, ms,
            // respId), else a refusal, CODES[status].
            const char* const CODES[] = {"", "obd_busy", "obd_quiet", "obd_fault", "obd_tx", "obd_trial", "obd_param",
                                         "obd_addr", "obd_never", "obd_arm", "obd_moving", "obd_off", "obd_mem"};
            constexpr uint8_t CODES_N = sizeof(CODES) / sizeof(CODES[0]);
            int32_t codeIndex(const char* c)
            {
                for (uint8_t i = 1; i < CODES_N; ++i) if (!strcmp(CODES[i], c)) return i;
                return 1;
            }
            // A ticket id for the caller: generation and slot.
            uint32_t ticketId(const RR::Ticket& t) { return (uint32_t)t.gen << 8 | t.idx; }
            RR::Ticket ticketOf(uint32_t id) { RR::Ticket t; t.idx = (uint8_t)(id & 0xFF); t.gen = (uint16_t)(id >> 8); return t; }
            bool postTicket(const RR::Ticket& t, void*) { return s_obdQ && xQueueSend(s_obdQ, &t, 0) == pdTRUE; }

            // The app talks to this ECU: our polls keep off it (the scheduler's hold).
            static_assert(OBD_HOLD_MS == Diag::Scheduler::APP_HOLD_MS, "one hold time");
            bool obdOwns(uint32_t id, uint32_t now) { return s_sched.held(id, now); }
            bool obdBusy() { return s_have || (s_obdQ && uxQueueMessagesWaiting(s_obdQ) > 0); }
            bool obdHoldsTx(uint32_t now)
            {
                return obdBusy() || (s_obdOn.load(std::memory_order_relaxed) && s_obdAt &&
                                     (uint32_t)(now - s_obdAt) < OBD_TX_HOLD_MS);
            }
            // Diag::Obd::standing: a fresh decoded speed under 1 km/h, the bus alive.
            bool standing()
            {
                if (!s_state || !s_anyFrame) return false;
                return Diag::Obd::standing(s_state->pinned(Vehicle::SIG_SPEED), s_state->stamp(Vehicle::SIG_SPEED),
                                           s_state->decoded(Vehicle::SIG_SPEED), s_lastFrameMs, millis());
            }
            bool armedNow()
            {
                const uint32_t u = s_armUntil.load();
                return u && (int32_t)(u - millis()) > 0;
            }

            const char* runName(uint8_t r)
            {
                switch (r) { case 0: return "off"; case 1: return "stopping"; case 2: return "running"; case 3: return "cranking"; }
                return "?";
            }

            const char* field2(uint8_t v) { return v == 0 ? "yes" : v == 1 ? "no" : "invalid"; }
            bool     s_uLogged = false;

            void hex(char* out, size_t cap, const uint8_t* b, uint8_t n)
            {
                size_t k = 0;
                out[0] = 0;
                for (uint8_t i = 0; i < n && k + 4 < cap; ++i) k += snprintf(out + k, cap - k, "%s%02X", i ? " " : "", b[i]);
            }

            // The panel's state, to the view and the clim_* signals.
            void apply2190(const Diag::Clim2190& d, uint32_t now)
            {
                portENTER_CRITICAL(&s_mux);
                s_v.have90 = true;
                s_v.setX10 = d.setX10; s_v.blower = d.blower; s_v.dist = d.dist;
                s_v.recirc = d.recirc; s_v.ac = d.ac; s_v.clear = d.clear;
                portEXIT_CRITICAL(&s_mux);
                if (!s_state) return;
                s_state->set(Vehicle::SIG_CLIM_SET, d.setX10, now, CLIM_ORIGIN);
                s_state->set(Vehicle::SIG_CLIM_BLOWER, d.blower, now, CLIM_ORIGIN);
                s_state->set(Vehicle::SIG_CLIM_DIST, d.dist, now, CLIM_ORIGIN);
                s_state->set(Vehicle::SIG_CLIM_RECIRC, d.recirc, now, CLIM_ORIGIN);
                s_state->set(Vehicle::SIG_CLIM_AC_REQ, d.ac, now, CLIM_ORIGIN);
                s_state->set(Vehicle::SIG_CLIM_CLEAR, d.clear, now, CLIM_ORIGIN);
            }

            void result(uint32_t now)
            {
                using S = Diag::Port::Status;
                const S st = s_ex.status();
                if (s_pend != Pend::Read) {
                    const Pend what = s_pend;
                    s_pend = Pend::Read;
                    char why[24];
                    if (st == S::Negative) snprintf(why, sizeof(why), "7F %02X %02X", s_ex.reply()[1], s_ex.nrc());
                    else snprintf(why, sizeof(why), "%s", Diag::Port::statusId(st));
                    if (what == Pend::Session) {
                        if (st == S::Ok) {
                            s_inSes = true;
                            s_tpAt = now;
                            LOGI("diag", "session 10 C0: open (50 C0); tester present every 2 s");
                        } else {
                            s_sesRefused = true;
                            LOGW("diag", "session 10 C0: %s; polling goes on without it", why);
                        }
                    } else if (what == Pend::Tester) {
                        if (st == S::Ok) s_tpAt = now;
                        else {
                            s_inSes = false;
                            LOGW("diag", "tester present 3E 01: %s; the session is gone, opened again "
                                           "before the next read", why);
                        }
                    } else {
                        LOGI("diag", "session closed (10 81): %s", why);
                    }
                    s_ex.clear();
                    return;
                }
                const bool was90 = s_was90;
                s_was90 = false;
                Diag::ClimValues cv;
                Diag::Clim2190 d90;
                const bool good = st == S::Ok && (was90 ? Diag::decode2190(s_ex.reply(), s_ex.replyLen(), d90)
                                                        : Diag::decode21C1(s_ex.reply(), s_ex.replyLen(), cv));
                char b[3 * 24 + 1];
                hex(b, sizeof(b), s_ex.reply(), s_ex.replyLen() < 24 ? s_ex.replyLen() : 24);

                portENTER_CRITICAL(&s_mux);
                s_v.last = Diag::Port::statusId(st);
                s_v.nrc = s_ex.nrc();
                s_v.replyLen = s_ex.replyLen() < sizeof(s_v.reply) ? s_ex.replyLen() : sizeof(s_v.reply);
                memcpy(s_v.reply, s_ex.reply(), s_v.replyLen);
                if (good && !was90) { ++s_v.ok; s_v.cabinX10 = cv.cabinX10; s_v.sunWm2 = cv.sunWm2; s_v.haveValues = true; }
                else if (good) ++s_v.ok;
                else if (st == S::Timeout) ++s_v.timeouts;
                else if (st == S::Negative) ++s_v.negatives;
                else ++s_v.bad;
                portEXIT_CRITICAL(&s_mux);
                s_resultAt = now;

                if (good) {
                    s_timeoutsInRow = 0;
                    s_backoff = false;
                    if (was90) apply2190(d90, now);
                    else if (s_state) {
                        s_state->set(Vehicle::SIG_CABIN_TEMP, cv.cabinX10, now, CLIM_ORIGIN);
                        s_state->set(Vehicle::SIG_CLIM_SUN, cv.sunWm2, now, CLIM_ORIGIN);
                    }
                } else if (st == S::Timeout) {
                    if (++s_timeoutsInRow >= 3) {
                        s_nextAt = now + BACKOFF_MS;
                        s_timeoutsInRow = 0;
                        s_backoff = true;
                        LOGI("diag", "climate: no answer 3 times, next try in %u s",
                                       (unsigned)(BACKOFF_MS / 1000));
                    }
                } else if (st == S::Negative) {
                    // The ECU said no: asking again changes nothing. 21 90 alone
                    // leaves the pass; 21 C1 refused stops the polling.
                    if (was90) s_no90 = true;
                    else       s_stopped = true;
                }
                // 21 C1 answered: 21 90 follows at once, unless it was refused
                // this run. After 21 90 (or without it) the pass is over.
                s_chain90 = !was90 && st == S::Ok && !s_no90;

                // A probe, and the first result of a polling run or any
                // failure, says everything; a good poll only once a minute.
                uint32_t& at = was90 ? s_summary90At : s_summaryAt;
                if (s_probing || !good || at == 0 || (uint32_t)(now - at) >= SUMMARY_MS) {
                    const char* what = was90 ? "21 90" : "21C1";
                    if (good && was90)
                        LOGI("diag", "climate 2190: setpoint %u.%u C, blower %u, distribution %u, recirc %u, "
                                       "A/C %u, clear %u (DDT codes); reply %s", (unsigned)(d90.setX10 / 10),
                                       (unsigned)(d90.setX10 % 10), (unsigned)d90.blower, (unsigned)d90.dist,
                                       (unsigned)d90.recirc, (unsigned)d90.ac, (unsigned)d90.clear, b);
                    else if (good)
                        LOGI("diag", "climate 21C1: cabin %d.%d C, evaporator %d.%d C, sun %u W/m2, "
                                       "outside %d C, coolant %d C, battery %u.%02u V; reply %s",
                                       cv.cabinX10 / 10, abs(cv.cabinX10 % 10), cv.evapX10 / 10, abs(cv.evapX10 % 10),
                                       (unsigned)cv.sunWm2, cv.outsideC, cv.coolantC, (unsigned)(cv.battX100 / 100),
                                       (unsigned)(cv.battX100 % 100), b);
                    else if (st == S::Negative)
                        LOGW("diag", "climate %s refused: 7F 21 %02X%s; %s", what, s_ex.nrc(),
                                       s_ex.nrc() == 0x80 || s_ex.nrc() == 0x7F ? " (not in this session)" : "",
                                       was90 ? "the panel's state is not read this run" : "polling stopped");
                    else
                        LOGW("diag", "climate %s: %s%s%s", what, Diag::Port::statusId(st),
                                       s_ex.replyLen() ? "; reply " : "", s_ex.replyLen() ? b : "");
                    if (!s_probing) at = now;
                }
                if (!s_chain90) s_probing = false;
                s_ex.clear();
            }

            void publish(uint32_t now, const char* state)
            {
                const bool tx = ::Mcp2518Source::instance().transmitting();
                portENTER_CRITICAL(&s_mux);
                s_v.on = s_on.load(std::memory_order_relaxed);
                s_v.session = s_session.load(std::memory_order_relaxed);
                s_v.inSession = s_inSes;
                s_v.intervalS = s_interval.load(std::memory_order_relaxed);
                s_v.state = state;
                s_v.tx = tx;
                s_v.lastAgoMs = s_resultAt ? now - s_resultAt : 0;
                portEXIT_CRITICAL(&s_mux);
            }

            // The sweep, while one runs: true when it owns this pass.
            bool sweepLoop(uint32_t now, ::Mcp2518Source& bus)
            {
                using S = Diag::Port::Status;
                if (s_sweep < 0) {
                    if (!s_sweepReq.load()) return false;
                    if (s_ex.status() == S::Waiting) return false;      // a poll first
                    if (s_uStep >= 0) return false;                     // the indicators' pass first
                    if (s_eStep >= 0 || s_eOwn != EOwn::None) return false;   // the engine first
                    s_sweepReq.store(false);
                    if (obdHoldsTx(now)) {
                        LOGW("diag", "sweep: the OBD adapter is in use, nothing sent");
                        return false;
                    }
                    if (!s_anyFrame || (uint32_t)(now - s_lastFrameMs) >= BUS_QUIET_MS) {
                        LOGW("diag", "sweep: the car bus is quiet (ignition off?), nothing sent");
                        return false;
                    }
                    if (!s_sched.ensureTx(now)) {
                        LOGW("diag", "sweep: the controller would not transmit (rate not locked), nothing sent");
                        return false;
                    }
                    s_ex.clear();
                    s_pend = Pend::Read;
                    s_sweep = 0;
                    s_sched.setExclusive(&s_ex);           // nothing else on the bus meanwhile
                    s_sweepSent = false;
                    s_sweepAt = now + SWEEP_GAP_MS;
                    s_sweepIds0 = s_busIds;
                    s_sweepIdsMin = s_busIds;
                    LOGI("diag", "sweep: %u steps to 0x744; bus before: %u fps, %u ids", (unsigned)SWEEP_N,
                                   (unsigned)s_busFps, (unsigned)s_busIds);
                    publish(now, "sweep");
                    return true;
                }
                const Step& st = SWEEP[s_sweep];
                if (!s_sweepSent) {
                    if ((int32_t)(now - s_sweepAt) < 0) return true;
                    if (bus.txFault()) {
                        LOGW("diag", "sweep: bus fault before step %d, stopped (bus %u fps, %u ids)",
                                       s_sweep + 1, (unsigned)s_busFps, (unsigned)s_busIds);
                        s_sweep = -1;
                        s_sched.setExclusive(nullptr);
                        return true;
                    }
                    LOGI("diag", "sweep %d/%u: %s; bus %u fps, %u ids", s_sweep + 1, (unsigned)SWEEP_N, st.what,
                                   (unsigned)s_busFps, (unsigned)s_busIds);
                    s_ex.start(st.req, 2, now);
                    s_sweepSent = true;
                    portENTER_CRITICAL(&s_mux);
                    ++s_v.sent;
                    portEXIT_CRITICAL(&s_mux);
                    return true;
                }
                if (s_ex.status() == S::Waiting) return true;
                char b[3 * 24 + 1];
                hex(b, sizeof(b), s_ex.reply(), s_ex.replyLen() < 24 ? s_ex.replyLen() : 24);
                const S r = s_ex.status();
                if (r == S::Negative)
                    LOGW("diag", "sweep %d/%u: %02X %02X -> 7F %02X %02X (refused)", s_sweep + 1,
                                   (unsigned)SWEEP_N, st.req[0], st.req[1], st.req[0], s_ex.nrc());
                else
                    if (r == S::Ok) LOGI("diag", "sweep %d/%u: %02X %02X -> %s%s%s", s_sweep + 1,
                                   (unsigned)SWEEP_N, st.req[0], st.req[1], Diag::Port::statusId(r),
                                   s_ex.replyLen() ? ", reply " : "", s_ex.replyLen() ? b : "");
                else            LOGW("diag", "sweep %d/%u: %02X %02X -> %s%s%s", s_sweep + 1,
                                   (unsigned)SWEEP_N, st.req[0], st.req[1], Diag::Port::statusId(r),
                                   s_ex.replyLen() ? ", reply " : "", s_ex.replyLen() ? b : "");
                Diag::Clim2190 d90;
                if (r == S::Ok && Diag::decode2190(s_ex.reply(), s_ex.replyLen(), d90)) {
                    LOGI("diag", "sweep: 2190 setpoint %u.%u C, blower %u, distribution %u, recirc %u, "
                                   "A/C %u, clear %u (DDT codes, Clim_X84_SERIE)", (unsigned)(d90.setX10 / 10),
                                   (unsigned)(d90.setX10 % 10), (unsigned)d90.blower, (unsigned)d90.dist,
                                   (unsigned)d90.recirc, (unsigned)d90.ac, (unsigned)d90.clear);
                    apply2190(d90, now);
                }
                Diag::ClimValues cv;
                if (r == S::Ok && Diag::decode21C1(s_ex.reply(), s_ex.replyLen(), cv)) {
                    LOGI("diag", "sweep: cabin %d.%d C, sun %u W/m2", cv.cabinX10 / 10, abs(cv.cabinX10 % 10),
                                   (unsigned)cv.sunWm2);
                    if (s_state) {
                        s_state->set(Vehicle::SIG_CABIN_TEMP, cv.cabinX10, now, CLIM_ORIGIN);
                        s_state->set(Vehicle::SIG_CLIM_SUN, cv.sunWm2, now, CLIM_ORIGIN);
                    }
                }
                portENTER_CRITICAL(&s_mux);
                s_v.last = Diag::Port::statusId(r);
                s_v.nrc = s_ex.nrc();
                s_v.replyLen = s_ex.replyLen() < sizeof(s_v.reply) ? s_ex.replyLen() : sizeof(s_v.reply);
                memcpy(s_v.reply, s_ex.reply(), s_v.replyLen);
                portEXIT_CRITICAL(&s_mux);
                s_resultAt = now;
                s_ex.clear();
                ++s_sweep;
                s_sweepSent = false;
                s_sweepAt = now + SWEEP_GAP_MS;
                if (s_sweep >= SWEEP_N) {
                    LOGI("diag", "sweep done; bus now %u fps, %u ids (before %u, lowest during %u)",
                                   (unsigned)s_busFps, (unsigned)s_busIds, (unsigned)s_sweepIds0,
                                   (unsigned)s_sweepIdsMin);
                    s_sweep = -1;
                    s_sched.setExclusive(nullptr);
                    s_inSes = false;            // the sweep ended with 10 81
                    s_nextAt = now + SWEEP_GAP_MS;
                }
                return true;
            }

            void uchPublish(const char* state)
            {
                portENTER_CRITICAL(&s_mux);
                s_v.uchOn = s_uchOn.load(std::memory_order_relaxed);
                s_v.uchState = state;
                portEXIT_CRITICAL(&s_mux);
            }

            void uchStart(int8_t step, uint32_t now)
            {
                s_uStep = step;
                s_uex.clear();
                s_uex.start(UCH_PASS[step].req, 2, now);
            }

            // One reply of the pass: log it, keep it, pick the next step.
            void uchResult(uint32_t now)
            {
                using S = Diag::Port::Status;
                const S st = s_uex.status();
                const uint8_t n = s_uex.replyLen();
                const uint8_t* r = s_uex.reply();
                char b[3 * 40 + 1];
                hex(b, sizeof(b), r, n < 40 ? n : 40);
                char why[24];
                if (st == S::Negative) snprintf(why, sizeof(why), "7F %02X %02X", r[1], s_uex.nrc());
                else snprintf(why, sizeof(why), "%s", Diag::Port::statusId(st));
                int8_t next = -1;
                const bool timeout = st == S::Timeout;
                switch (s_uStep) {
                    case U_OPEN:
                        s_uSes = st == S::Ok;
                        if (!s_uSes) LOGW("diag", "uch 10 C0: %s%s", why, timeout ? "; the UCH does not answer, "
                                                                     "pass dropped" : "; 21 14 without the session");
                        next = timeout ? -1 : U_14;
                        break;
                    case U_14: {
                        Diag::Indicators ind;
                        const bool good = st == S::Ok && Diag::decode2114(r, n, ind);
                        portENTER_CRITICAL(&s_mux);
                        s_v.uchLast = Diag::Port::statusId(st);
                        s_v.uchNrc = s_uex.nrc();
                        if (good) {
                            ++s_v.uchOk;
                            s_v.have14 = true;
                            s_v.r14Len = n < sizeof(s_v.r14) ? n : sizeof(s_v.r14);
                            memcpy(s_v.r14, r, s_v.r14Len);
                            s_v.rOpen = ind.rightOpen; s_v.rLamp = ind.rightLamp;
                            s_v.lOpen = ind.leftOpen;  s_v.lLamp = ind.leftLamp;
                            s_v.rOpenMem = ind.rightOpenStored; s_v.lOpenMem = ind.leftOpenStored;
                        } else {
                            ++s_v.uchFail;
                        }
                        portEXIT_CRITICAL(&s_mux);
                        if (good) {
                            s_uAt = now;
                            if (s_state) {
                                s_state->set(Vehicle::SIG_IND_FAULT_L, (ind.leftOpen ? 1 : 0) | (ind.leftLamp ? 2 : 0), now, UCH_ORIGIN);
                                s_state->set(Vehicle::SIG_IND_FAULT_R, (ind.rightOpen ? 1 : 0) | (ind.rightLamp ? 2 : 0), now, UCH_ORIGIN);
                            }
                            const bool changed = !s_uLogged || ind.b6 != s_uLast6 || ind.b22 != s_uLast22;
                            if (changed || s_uProbing || (uint32_t)(now - s_uLogAt) >= UCH_LOG_MS) {
                                LOGI("diag", "uch 21 14: b6=%02X b22=%02X; right(DF012) %s%s, left(DF013) %s%s; "
                                     "stored: right %s, left %s; reply %s",
                                     ind.b6, ind.b22,
                                     ind.rightOpen ? "OPEN/SHORT " : "", ind.rightLamp ? "LAMP OUT" : ind.rightOpen ? "" : "ok",
                                     ind.leftOpen ? "OPEN/SHORT " : "", ind.leftLamp ? "LAMP OUT" : ind.leftOpen ? "" : "ok",
                                     ind.rightOpenStored ? "open" : "-", ind.leftOpenStored ? "open" : "-", b);
                                s_uLogAt = now;
                            }
                            s_uLogged = true;
                            s_uLast6 = ind.b6;
                            s_uLast22 = ind.b22;
                            next = U_15;
                        } else {
                            LOGW("diag", "uch 21 14: %s%s%s", why, n ? "; reply " : "", n ? b : "");
                            if (st == S::Negative) {
                                s_uStopped = true;
                                LOGW("diag", "uch: the UCH refused 21 14, the indicators' read stopped");
                            }
                            next = s_uSes ? U_CLOSE : -1;
                        }
                        break;
                    }
                    case U_15: {
                        uint16_t l = 0, rr = 0, vb = 0;
                        const bool good = st == S::Ok && Diag::decode2115(r, n, l, rr);
                        if (good && n >= 12) vb = (uint16_t)(((uint32_t)(r[10] << 8 | r[11]) * 1955 + 5000) / 10000);
                        if (good && s_state) {
                            s_state->set(Vehicle::SIG_IND_CUR_L, l, now, UCH_ORIGIN);
                            s_state->set(Vehicle::SIG_IND_CUR_R, rr, now, UCH_ORIGIN);
                        }
                        if (good) {
                            portENTER_CRITICAL(&s_mux);
                            s_v.have15 = true;
                            s_v.curL = l; s_v.curR = rr; s_v.vbatX100 = vb;
                            s_v.r15Len = n < sizeof(s_v.r15) ? n : sizeof(s_v.r15);
                            memcpy(s_v.r15, r, s_v.r15Len);
                            portEXIT_CRITICAL(&s_mux);
                        }
                        // Every change of the raw currents, to fit the scale on the car.
                        if (s_uProbing || !good || s_uLogAt == now || l != s_uLastL || rr != s_uLastR)
                            LOGI("diag", "uch 21 15: %s; current left %u, right %u (raw, b3-4 / b5-6), "
                                           "Vbat %u.%02u V; reply %s", why, (unsigned)l, (unsigned)rr,
                                           (unsigned)(vb / 100), (unsigned)(vb % 100), n ? b : "-");
                        s_uLastL = l;
                        s_uLastR = rr;
                        next = s_uSes ? U_CLOSE : -1;
                        break;
                    }
                    default:
                        if (st != S::Ok) LOGW("diag", "uch 10 81: %s", why);
                        s_uSes = false;
                        break;
                }
                s_uex.clear();
                if (next >= 0 && obdOwns(Diag::UCH_REQ, now)) {
                    // The app holds the UCH (and maybe its session): no more of ours, no 10 81.
                    LOGI("diag", "uch: the OBD adapter talks to the UCH, the pass is dropped");
                    next = -1;
                    s_uSes = false;
                }
                if (next >= 0) uchStart(next, now);
                else {
                    s_uStep = -1;
                    s_uProbing = false;
                    s_uNextAt = now + (uint32_t)s_uchIv.load(std::memory_order_relaxed) * 1000u;
                }
            }

            // The indicators' pass: true while it owns the bus this loop.
            bool uchLoop(uint32_t now, ::Mcp2518Source& bus)
            {
                using S = Diag::Port::Status;
                const uint32_t gen = s_uGen.load(std::memory_order_acquire);
                if (gen != s_uSeenGen) {
                    s_uSeenGen = gen;
                    s_uStopped = false;
                    s_uNextAt = now;
                    s_uLogged = false;
                    bus.clearTxFault();
                }
                s_uex.tick(now);
                if (s_uStep >= 0) {
                    if (s_uex.status() != S::Waiting) uchResult(now);
                    if (s_uStep >= 0) { uchPublish("pass"); return true; }
                }
                const bool on = s_uchOn.load(std::memory_order_relaxed);
                const bool probe = s_uchProbe.load(std::memory_order_relaxed);
                if (!on && !probe) { uchPublish("off"); return false; }
                if (bus.txFault()) { s_uchProbe.store(false); uchPublish("fault"); return false; }
                if (!s_anyFrame || (uint32_t)(now - s_lastFrameMs) >= BUS_QUIET_MS) {
                    s_uchProbe.store(false);
                    uchPublish("quiet");
                    return false;
                }
                if (!probe && (s_uStopped || (int32_t)(now - s_uNextAt) < 0)) {
                    uchPublish(s_uStopped ? "stopped" : "idle");
                    return false;
                }
                if (obdOwns(Diag::UCH_REQ, now)) { uchPublish("obd"); return false; }
                // The climate first: its request out, or its 21 90 about to follow.
                if (s_ex.status() == S::Waiting || s_chain90) return false;
                if (!s_sched.ensureTx(now)) {
                    s_uchProbe.store(false);
                    s_uNextAt = now + 5000;
                    uchPublish("refused");
                    return false;
                }
                s_uchProbe.store(false);
                s_uProbing = probe;
                s_uSes = false;
                uchStart(U_OPEN, now);
                uchPublish("pass");
                return true;
            }

            void engPublish(const char* state)
            {
                portENTER_CRITICAL(&s_mux);
                s_v.engOn = s_engOn.load(std::memory_order_relaxed);
                s_v.engState = state;
                s_v.engFlag181 = s_f181;
                s_v.engFlag551 = s_f551;
                s_v.engRun = s_run;
                s_v.watchOn = s_watchOn.load(std::memory_order_relaxed);
                s_v.watchState = !s_v.watchOn ? "off" : s_wStopped ? "stopped" : s_eOwn == EOwn::Watch ? "waiting" : "idle";
                s_v.watchOk = s_wOk;
                s_v.watchTimeouts = s_wTimeouts;
                portEXIT_CRITICAL(&s_mux);
            }

            int reqIndex(uint8_t pid)
            {
                for (size_t i = 0; i < S3k::reqCount(); ++i) if (S3k::req(i).pid == pid) return (int)i;
                return -1;
            }

            void startEng(EOwn who, uint8_t pid, uint32_t now)
            {
                s_eex.clear();
                s_eOwn = who;
                s_ePid = pid;
                if (pid == PID_DTC) { static const uint8_t R[] = {0x17, 0xFF, 0x00}; s_eex.start(R, 3, now); }
                else { const uint8_t R[] = {0x21, pid}; s_eex.start(R, 2, now); }
            }

            void keepLive(int idx, const uint8_t* r, uint8_t n, uint32_t now)
            {
                if (idx < 0 || idx >= (int)(sizeof(s_live) / sizeof(s_live[0]))) return;
                portENTER_CRITICAL(&s_mux);
                s_live[idx].len = n;
                s_live[idx].at = now;
                memcpy(s_live[idx].b, r, n);
                portEXIT_CRITICAL(&s_mux);
            }

            // A field of a reply by DDT's name, as a number (battery for the view).
            bool fieldNumber(const S3k::Req& q, const uint8_t* r, uint8_t n, const char* name, float& out)
            {
                for (uint16_t i = 0; i < q.count; ++i) {
                    const S3k::Field& f = S3k::field(q.first + i);
                    if (strcmp(S3k::str(f.name), name)) continue;
                    char v[24];
                    if (!S3k::value(r, n, f, v, sizeof(v))) return false;
                    out = strtof(v, nullptr);
                    return true;
                }
                return false;
            }

            void logLine(const char* text, void* ctx)
            {
                LOGI("diag", "engine %02X: %s", (unsigned)(uintptr_t)ctx, text);
            }

            // A reply of 21 pid, written out: the raw bytes, then DDT's names.
            void describeReply(uint8_t pid, const uint8_t* r, uint8_t n, const char* why)
            {
                const int idx = reqIndex(pid);
                if (idx < 0) return;
                const S3k::Req& q = S3k::req(idx);
                static char b[3 * Diag::REPLY_MAX + 1];
                hex(b, sizeof(b), r, n);
                LOGI("diag", "engine 21 %02X %s (%s): %u bytes %s", pid, S3k::str(q.name), why, (unsigned)n, b);
                S3k::describe(q, r, n, 280, logLine, (void*)(uintptr_t)pid);
            }

            void dtcResult(const uint8_t* r, uint8_t n, const char* why)
            {
                Diag::EngDtc d[Diag::ENG_DTC_MAX];
                uint8_t k = 0;
                const bool whole = Diag::decodeEngDtc(r, n, d, Diag::ENG_DTC_MAX, k);
                static char b[3 * Diag::REPLY_MAX + 1];
                hex(b, sizeof(b), r, n);
                static char list[400];
                size_t m = 0;
                list[0] = 0;
                for (uint8_t i = 0; i < k && m + 64 < sizeof(list); ++i) {
                    const char* nm = Diag::engDtcName(d[i].code);
                    m += snprintf(list + m, sizeof(list) - m, "%sP%04X%s%s (%sstatus %02X)", i ? ", " : "", d[i].code,
                                  nm[0] ? " " : "", nm,
                                  (d[i].status & 0x20) ? "present, " : (d[i].status & 0x40) ? "stored, " : "", d[i].status);
                }
                if (k) LOGW("diag", "engine DTC (%s): %u code(s)%s: %s; reply %s", why, (unsigned)(whole ? r[1] : k),
                            whole ? "" : " (reply cut)", list, b);
                else   LOGI("diag", "engine DTC (%s): none; reply %s", why, b);
                if (s_state) s_state->set(Vehicle::SIG_ENG_DTC_N, whole ? r[1] : k, millis(), ENG_ORIGIN);
                portENTER_CRITICAL(&s_mux);
                s_v.engDtcN = (int8_t)k;
                for (uint8_t i = 0; i < ENG_DTC_VIEW; ++i) {
                    s_v.engDtc[i] = i < k ? d[i].code : 0;
                    s_v.engDtcSt[i] = i < k ? d[i].status : 0;
                }
                portEXIT_CRITICAL(&s_mux);
            }

            // A positive reply, whoever asked: the view and the live copy.
            void engGood(uint8_t pid, const uint8_t* r, uint8_t n, uint32_t now)
            {
                if (pid == PID_DTC) return;
                const int idx = reqIndex(pid);
                keepLive(idx, r, n, now);
                float vb;
                if (pid == 0xA0 && idx >= 0 && fieldNumber(S3k::req(idx), r, n, "Tension batterie mesuree", vb)) {
                    portENTER_CRITICAL(&s_mux);
                    s_v.engBattMv = (uint16_t)(vb * 1000 + 0.5f);
                    portEXIT_CRITICAL(&s_mux);
                    if (s_state) s_state->set(Vehicle::SIG_ENG_BATT, (int32_t)(vb * 100 + 0.5f), now, ENG_ORIGIN);
                }
            }

            // One reply of the stop-frame, to the log: raw always, decoded with DDT's names.
            void passResult(uint32_t now)
            {
                using S = Diag::Port::Status;
                const S st = s_eex.status();
                const uint8_t n = s_eex.replyLen();
                const uint8_t* r = s_eex.reply();
                const uint8_t pid = s_ePid;
                bool abort = false;
                if (st == S::Ok && pid == PID_DTC) {
                    s_eNoAnswerRow = 0;
                    s_eTimeoutsInPass = 0;
                    dtcResult(r, n, s_eWhy);
                } else if (st == S::Ok && n >= 2 && r[1] == pid) {
                    s_eTimeoutsInPass = 0;
                    engGood(pid, r, n, now);
                    describeReply(pid, r, n, s_eWhy);
                } else {
                    static char b[3 * Diag::REPLY_MAX + 1];
                    hex(b, sizeof(b), r, n);
                    if (st == S::Negative)
                        LOGW("diag", "engine %s %02X (%s): refused 7F %02X %02X", pid == PID_DTC ? "17 FF 00" : "21", pid == PID_DTC ? 0 : pid,
                             s_eWhy, pid == PID_DTC ? 0x17 : 0x21, s_eex.nrc());
                    else
                        LOGW("diag", "engine %s %02X (%s): %s%s%s", pid == PID_DTC ? "17 FF 00" : "21", pid == PID_DTC ? 0 : pid, s_eWhy,
                             Diag::Port::statusId(st), n ? "; reply " : "", n ? b : "");
                    if (st == S::Timeout) {
                        // No answer to the first request: the ECU is not there or asleep.
                        if (s_eStep == 0) {
                            abort = true;
                            portENTER_CRITICAL(&s_mux);
                            ++s_v.engNoAnswer;
                            portEXIT_CRITICAL(&s_mux);
                            if (++s_eNoAnswerRow >= 3) {
                                s_eStopped = true;
                                LOGW("diag", "engine: no answer on 0x7E0 three passes in a row, the stop-frame read stopped");
                            }
                        } else if (++s_eTimeoutsInPass >= 3) {
                            abort = true;
                            LOGW("diag", "engine: three reads in a row unanswered, the pass (%s) stopped", s_eWhy);
                        }
                    }
                }
                s_eex.clear();
                s_eOwn = EOwn::None;
                if (abort || ++s_eStep > (int16_t)S3k::reqCount()) {
                    s_eStep = -1;
                    s_eDoneAt = now;
                    portENTER_CRITICAL(&s_mux);
                    ++s_v.engPasses;
                    portEXIT_CRITICAL(&s_mux);
                } else {
                    s_eAt = now + PASS_GAP_MS;
                }
            }

            // One reply of the watch: the live copy, the raw bytes in the log,
            // A0 and A2 by name every WATCH_LOG_MS.
            void watchResult(uint32_t now)
            {
                using S = Diag::Port::Status;
                const S st = s_eex.status();
                const uint8_t n = s_eex.replyLen();
                const uint8_t* r = s_eex.reply();
                const uint8_t pid = s_ePid;
                static char b[3 * Diag::REPLY_MAX + 1];
                hex(b, sizeof(b), r, n);
                if (st == S::Ok && (pid == PID_DTC || (n >= 2 && r[1] == pid))) {
                    s_wSilentRow = 0;
                    ++s_wOk;
                    if (pid == PID_DTC) {
                        // Written out (and the view's list) only when the codes change.
                        static uint8_t last[Diag::REPLY_MAX];
                        static uint8_t lastN = 0xFF;
                        if (n != lastN || memcmp(last, r, n)) { dtcResult(r, n, "watch"); memcpy(last, r, n); lastN = n; }
                    } else {
                        engGood(pid, r, n, now);
                        LOGI("diag", "engw %02X: %s", pid, b);
                    }
                } else if (st == S::Negative) {
                    const int idx = reqIndex(pid);
                    if (idx >= 0 && idx < 32) s_wRefused |= 1u << idx;
                    LOGW("diag", "engw %02X: refused 7F %02X %02X, left out of the watch", pid, pid == PID_DTC ? 0x17 : 0x21, s_eex.nrc());
                } else {
                    ++s_wTimeouts;
                    LOGW("diag", "engw %02X: %s%s%s", pid, Diag::Port::statusId(st), n ? "; reply " : "", n ? b : "");
                    if (st == S::Timeout && ++s_wSilentRow >= 3) {
                        s_wStopped = true;
                        LOGW("diag", "engine watch: no answer three times in a row, stopped (switch it on again to retry)");
                    }
                }
                s_eex.clear();
                s_eOwn = EOwn::None;
                if (s_wSumAt == 0 || (uint32_t)(now - s_wSumAt) >= WATCH_LOG_MS) {
                    s_wSumAt = now;
                    for (uint8_t p : {(uint8_t)0xA0, (uint8_t)0xA2}) {
                        const int idx = reqIndex(p);
                        if (idx < 0) continue;
                        Live l;
                        portENTER_CRITICAL(&s_mux);
                        l = s_live[idx];
                        portEXIT_CRITICAL(&s_mux);
                        if (l.len && (uint32_t)(now - l.at) < WATCH_LOG_MS) S3k::describe(S3k::req(idx), l.b, l.len, 280, logLine, (void*)(uintptr_t)p);
                    }
                }
            }

            // The watch's next read: A0, A2, then the next of the rest in turn.
            uint8_t watchNextPid()
            {
                for (uint8_t tries = 0; tries < 40; ++tries) {
                    const uint8_t slot = s_wSlot;
                    s_wSlot = (uint8_t)((s_wSlot + 1) % 3);
                    if (slot < 2) {
                        const uint8_t p = slot == 0 ? 0xA0 : 0xA2;
                        const int idx = reqIndex(p);
                        if (idx >= 0 && !(s_wRefused & (1u << idx))) return p;
                        continue;
                    }
                    const uint8_t total = (uint8_t)(S3k::reqCount() + 1);   // + 17 FF 00
                    for (uint8_t k = 0; k < total; ++k) {
                        const uint8_t t = s_wTurn;
                        s_wTurn = (uint8_t)((s_wTurn + 1) % total);
                        if (t == S3k::reqCount()) return PID_DTC;
                        const uint8_t p = S3k::req(t).pid;
                        if (p == 0xA0 || p == 0xA2 || p == 0x80 || p == 0x81 || p == 0x82) continue;   // fast, or static identification
                        if (s_wRefused & (1u << t)) continue;
                        return p;
                    }
                }
                return 0;
            }

            // The engine's reads: true while one owns the bus this loop.
            bool engLoop(uint32_t now, ::Mcp2518Source& bus)
            {
                using S = Diag::Port::Status;
                const uint32_t gen = s_eGen.load(std::memory_order_acquire);
                if (gen != s_eSeenGen) {
                    s_eSeenGen = gen;
                    s_eStopped = false;
                    s_eNoAnswerRow = 0;
                    s_eRetryAt = now;
                    s_wStopped = false;
                    s_wSilentRow = 0;
                    s_wRefused = 0;
                    bus.clearTxFault();
                }
                s_eex.tick(now);
                if (s_eOwn != EOwn::None) {
                    if (s_eex.status() == S::Waiting) { engPublish(s_eStep >= 0 ? "pass" : "idle"); return true; }
                    if (s_eOwn == EOwn::Pass) passResult(now);
                    else watchResult(now);
                }
                if (s_eStep >= 0) {                                      // the stop-frame holds the bus between its steps
                    if ((int32_t)(now - s_eAt) < 0) { engPublish("pass"); return true; }
                    if (bus.txFault()) {
                        LOGW("diag", "engine: bus fault, the pass (%s) stopped at step %d", s_eWhy, s_eStep + 1);
                        s_eStep = -1;
                        engPublish("fault");
                        return false;
                    }
                    if (obdOwns(Diag::ENG_REQ, now)) { engPublish("obd"); return false; }   // the pass waits
                    startEng(EOwn::Pass, s_eStep == 0 ? PID_DTC : S3k::req(s_eStep - 1).pid, now);
                    engPublish("pass");
                    return true;
                }
                const bool on = s_engOn.load(std::memory_order_relaxed);
                const bool probe = s_engProbe.load(std::memory_order_relaxed);
                const bool watch = s_watchOn.load(std::memory_order_relaxed) && !s_wStopped;
                if (!on && !probe) s_ePend = nullptr;
                if (!on && !probe && !watch) { engPublish("off"); return false; }
                if (bus.txFault()) { s_engProbe.store(false); engPublish("fault"); return false; }
                if (!s_anyFrame || (uint32_t)(now - s_lastFrameMs) >= BUS_QUIET_MS) {
                    s_engProbe.store(false);
                    engPublish("quiet");
                    return false;
                }
                // Another read first: the climate's request or its 21 90, the
                // indicators' pass, the sweep.
                if (s_ex.status() == S::Waiting || s_chain90 || s_uStep >= 0 || s_sweep >= 0) return false;
                if (obdOwns(Diag::ENG_REQ, now)) { engPublish("obd"); return false; }
                if ((int32_t)(now - s_eRetryAt) < 0) { engPublish("refused"); return false; }

                // The stop-frame: a probe, a flag (rate-limited), the boot's one pass.
                const char* why = nullptr;
                if (probe) why = "probe";
                else if (on && !s_eStopped) {
                    if (s_ePend && s_eFlagPasses < ENG_FLAG_MAX &&
                        (s_eFlagAt == 0 || (uint32_t)(now - s_eFlagAt) >= ENG_FLAG_GAP_MS)) why = s_ePend;
                    else if (!s_eBootDone && s_seen551 && (uint32_t)(now - s_first551At) >= ENG_BOOT_DELAY_MS) why = "boot";
                }
                const bool watchDue = watch && (int32_t)(now - s_wNextAt) >= 0;
                if (!why && !watchDue) { engPublish(on && s_eStopped ? "stopped" : "idle"); return false; }
                if (!s_sched.ensureTx(now)) {
                    s_eRetryAt = now + 5000;
                    engPublish("refused");
                    return false;
                }
                if (why) {
                    if (probe) s_engProbe.store(false);
                    else if (why == s_ePend) { s_ePend = nullptr; s_eFlagAt = now; ++s_eFlagPasses; }
                    else s_eBootDone = true;
                    s_eWhy = why;
                    s_eStep = 0;
                    s_eTimeoutsInPass = 0;
                    LOGI("diag", "engine stop-frame (%s): 17 FF 00 and %u reads (21 xx, every one DDT lists) to 0x7E0; "
                                   "engine %s, coolant %d C, 0x551 b3=%02X, 0x181 flag %u", why, (unsigned)S3k::reqCount(),
                                   runName(s_run), (int)s_coolRaw - 40, s_b3, s_f181 ? 1 : 0);
                    startEng(EOwn::Pass, PID_DTC, now);
                    engPublish("pass");
                    return true;
                }
                const uint8_t pid = watchNextPid();
                s_wNextAt = now + (uint32_t)s_watchIv.load(std::memory_order_relaxed) * 1000u / 3u;
                if (!pid) { engPublish("idle"); return false; }
                startEng(EOwn::Watch, pid, now);
                engPublish("idle");
                return true;
            }

            bool engHoldsTx() { return s_watchOn.load(std::memory_order_relaxed) && !s_wStopped; }

            // The passive watch of the engine's frames (no request): start,
            // stop, stall, and the two fault flags, each on its change.
            void engWatch(const Frame& f, uint32_t now)
            {
                if (f.extended) return;
                if (f.id == 0x181 && f.len >= 6) {
                    s_rpm = (uint16_t)((f.data[0] << 8 | f.data[1]) / 8);
                    if (s_startSumAt) {
                        if (s_rpm < s_rpmMin) s_rpmMin = s_rpm;
                        if (s_rpm > s_rpmMax) s_rpmMax = s_rpm;
                    }
                    const bool fl = (f.data[5] & 0x80) != 0;
                    if (fl != s_f181) {
                        s_f181 = fl;
                        if (fl) {
                            LOGW("diag", "engine flag ON: 0x181 b5 bit7 (limp mode?), rpm %u, coolant %d C; frame %02X %02X %02X %02X %02X %02X",
                                 (unsigned)s_rpm, (int)s_coolRaw - 40, f.data[0], f.data[1], f.data[2], f.data[3], f.data[4], f.data[5]);
                            if (!s_ePend) s_ePend = "flag 181";
                        } else {
                            LOGI("diag", "engine flag off: 0x181 b5 bit7, rpm %u", (unsigned)s_rpm);
                        }
                    }
                } else if (f.id == 0x551 && f.len >= 6) {
                    const uint8_t run = f.data[5] & 3, b3 = f.data[3];
                    s_coolRaw = f.data[0];
                    if (!s_seen551) {
                        s_seen551 = true;
                        s_first551At = now;
                        LOGI("diag", "engine at the first frame: %s (0x551 b5=%02X), coolant %d C, b3=%02X%s", runName(run),
                             f.data[5], (int)f.data[0] - 40, b3, run == 2 ? "; the start itself was before the board listened" : "");
                        s_run = run;
                        s_runAt = now;
                        s_b3 = b3;
                    } else if (run != s_run) {
                        const uint32_t held = now - s_runAt;
                        if (s_run == 3 && run == 2) {
                            s_runStartAt = now ? now : 1;
                            LOGI("diag", "engine started: cranked %u ms, coolant %d C, b3=%02X", (unsigned)held, (int)f.data[0] - 40, b3);
                            s_startSumAt = now + 3000;
                            s_rpmMin = 0xFFFF;
                            s_rpmMax = 0;
                        } else if (s_run == 1 && s_stallWarned) {
                            LOGW("diag", "engine %s after %u ms in 'stopping' (stall?)", runName(run), (unsigned)held);
                        } else {
                            LOGI("diag", "engine %s -> %s (0x551 b5=%02X), rpm %u, coolant %d C, b3=%02X", runName(s_run),
                                 runName(run), f.data[5], (unsigned)s_rpm, (int)f.data[0] - 40, b3);
                        }
                        s_run = run;
                        s_runAt = now;
                        s_stallWarned = false;
                    } else if (run == 1 && !s_stallWarned && now - s_runAt >= 1000) {
                        // A normal stop passes through 01 in under a second; a stall holds it.
                        s_stallWarned = true;
                        LOGW("diag", "engine stalled? 0x551 b5 stays 01 for 1 s; coolant %d C", (int)f.data[0] - 40);
                    }
                    if (b3 != s_b3) {
                        LOGI("diag", "engine 0x551 b3 %02X -> %02X (%s)", s_b3, b3, runName(run));
                        s_b3 = b3;
                    }
                    const bool fl = run == 2 && (b3 & 0x04);
                    if (fl != s_f551) {
                        s_f551 = fl;
                        if (fl) {
                            LOGW("diag", "engine flag ON: 0x551 b3 bit2 with the engine running (fault lamp?), coolant %d C",
                                 (int)f.data[0] - 40);
                            if (!s_ePend) s_ePend = "flag 551";
                        }
                    }
                    if (s_startSumAt && (int32_t)(now - s_startSumAt) >= 0) {
                        LOGI("diag", "engine start +3 s: rpm %u..%u, b3=%02X, flags 181 %u / 551 %u, coolant %d C",
                             (unsigned)(s_rpmMin == 0xFFFF ? 0 : s_rpmMin), (unsigned)s_rpmMax, b3, s_f181 ? 1 : 0,
                             s_f551 ? 1 : 0, (int)f.data[0] - 40);
                        s_startSumAt = 0;
                    }
                }
            }

            // The ticket's answer, and the car task lets go of it.
            void obdComplete(int32_t status, uint32_t now)
            {
                RR::Result r;
                r.status = status;
                if (!status) {
                    r.u[0] = (uint32_t)s_app.status();
                    r.u[1] = s_app.nrc();
                    r.u[2] = s_app.replyLen();
                    r.u[3] = now - s_jobStart;
                    r.u[4] = s_app.respId();
                }
                portENTER_CRITICAL(&s_mux);
                if (status) ++s_ov.refused;
                else if (s_app.status() == Diag::Port::Status::Ok) ++s_ov.ok;
                else if (s_app.status() == Diag::Port::Status::Negative) ++s_ov.neg;
                else if (s_app.status() == Diag::Port::Status::Timeout) ++s_ov.timeouts;
                else ++s_ov.bad;
                portEXIT_CRITICAL(&s_mux);
                s_obdRR.complete(s_cur, r, now);
                RR::unref(s_curArgs.buf);                // the car task's own reference
                s_curArgs = RR::Args();
                s_app.clear();
                s_have = false;
            }

            // The app's ticket, when one is there. The car task. true while its
            // request is on the bus (everything else waits).
            bool obdLoop(uint32_t now, ::Mcp2518Source& bus)
            {
                using P = Diag::Port::Status;
                if (!s_obdReady) return false;
                if (s_have) {
                    if (s_app.status() == P::Waiting) return true;
                    const char* g = s_app.gate();
                    if (s_app.status() == P::SendFailed && g[0])
                        obdComplete(codeIndex(!strcmp(g, "quiet") ? "obd_quiet" : !strcmp(g, "fault") ? "obd_fault" :
                                              !strcmp(g, "trial") ? "obd_trial" : "obd_tx"), now);
                    else {
                        LOGD("obd", "%03X: %s, %u bytes, %u ms", (unsigned)s_app.tx(), Diag::Port::statusId(s_app.status()),
                             (unsigned)s_app.replyLen(), (unsigned)(now - s_jobStart));
                        obdComplete(0, now);
                    }
                    return false;
                }
                RR::Ticket t;
                if (!xQueueReceive(s_obdQ, &t, 0)) return false;
                if (!s_obdRR.take(t, s_curArgs)) return false;     // the caller gave up before
                s_cur = t;
                s_have = true;
                s_jobStart = now;
                if (s_sweep >= 0) { obdComplete(codeIndex("obd_busy"), now); return false; }
                RR::Payload* pl = s_curArgs.buf;
                const uint32_t tx = s_curArgs.u[0];
                const uint16_t n = (uint16_t)s_curArgs.u[1];
                // The arm and the standing read again now, at the send: the
                // queue may have held the job while the car started moving or
                // the arm ran out.
                const Diag::Obd::Verdict v = s_app.startObd(tx, pl->data(), n, pl->data() + Diag::Obd::MSG_MAX,
                                                            Diag::Obd::MSG_MAX, now, s_curArgs.u[2], armedNow(), standing());
                if (v != Diag::Obd::Verdict::Ok) { obdComplete(codeIndex(Diag::Obd::code(v)), now); return false; }
                s_obdAt = now ? now : 1;
                s_obdTxId = tx;
                s_obdLastMs.store(s_obdAt);
                s_obdLastTx.store(s_obdTxId);
                s_sched.lease(LEASE_APP, now + OBD_TX_HOLD_MS);
                if (Diag::Obd::tierOf(pl->data(), n) == Diag::Obd::Tier::Modify) {
                    static char b[3 * 24 + 1];
                    hex(b, sizeof(b), pl->data(), n < 24 ? (uint8_t)n : 24);
                    LOGW("obd", "%03X <- %s%s (armed: clear / write / actuator)", (unsigned)tx, b, n > 24 ? " ..." : "");
                }
                schedTick(now, bus);
                return true;
            }

            const char* wstate(Diag::Ddt::State s)
            {
                switch (s) { case Diag::Ddt::State::Idle: return "idle"; case Diag::Ddt::State::Waiting: return "waiting";
                             case Diag::Ddt::State::Parked: return "parked"; default: return "off"; }
            }

            // The DDT watch: its rows' requests through the scheduler (the car task).
            // ---- the other blocks (src/diag/Blocks.h): 21 80 once, 17 FF 00 every interval ----
            Diag::Port s_bex(0x740, 0x760, nullptr, 0, Diag::REPLY_TIMEOUT_MS);   // retargeted per request
            Diag::Blocks::Poller s_blk;
            std::atomic<bool>     s_bOn[Diag::Blocks::N];
            std::atomic<uint16_t> s_bIv[Diag::Blocks::N];
            std::atomic<uint32_t> s_bGen{0};
            uint32_t s_bSeenGen = 0;
            int      s_bCur = -1;                    // the block whose request is out
            uint8_t  s_bLastSt[Diag::Blocks::N] = {};

            const char* blkWord(Diag::Blocks::State st)
            {
                switch (st) {
                    case Diag::Blocks::State::Off: return "off";
                    case Diag::Blocks::State::Idle: return "idle";
                    case Diag::Blocks::State::Waiting: return "waiting";
                    case Diag::Blocks::State::Stopped: return "stopped";
                }
                return "off";
            }

            void blkResult(uint32_t now)
            {
                using P = Diag::Port::Status;
                const uint8_t i = (uint8_t)s_bCur;
                s_bCur = -1;
                const P st = s_bex.status();
                const Diag::Blocks::Def& d = Diag::Blocks::def(i);
                if (st == P::SendFailed && s_bex.gate()[0]) { s_blk.again(i); s_bex.clear(); return; }   // not sent: no miss
                const bool ident = s_blk.wasIdent(i);
                const uint16_t n = s_bex.replyLen();
                const uint8_t* r = s_bex.reply();
                static char b[3 * 64 + 1];
                hex(b, sizeof(b), r, (uint8_t)(n < 64 ? n : 64));
                const Diag::Blocks::Result res = st == P::Ok ? Diag::Blocks::Result::Ok
                                               : st == P::Negative ? Diag::Blocks::Result::Negative
                                               : st == P::Timeout ? Diag::Blocks::Result::Timeout : Diag::Blocks::Result::Other;
                const int before = s_blk.dtcN(i);
                int dtcN = -1;
                const bool got = s_blk.done(i, res, r, n, now, dtcN);
                if (ident) {
                    if (st == P::Ok) LOGI("diag", "block %s 0x%03X: identification 21 80: %s", d.key, d.tx, b);
                    else LOGI("diag", "block %s 0x%03X: identification 21 80: %s%s%s", d.key, d.tx, Diag::Port::statusId(st),
                              st == P::Negative ? " (refused)" : "", "");
                } else if (got) {
                    if (s_state) s_state->set((uint8_t)(Vehicle::SIG_DTC_ABS + i), dtcN, now, Vehicle::Origin::diag(d.tx));
                    if (dtcN != before) {
                        // The codes as they came: 2 bytes each and a status (0x20 present, 0x40 stored).
                        static char list[300];
                        size_t m = 0;
                        list[0] = 0;
                        for (int k = 0; k < dtcN && 2 + 3 * k + 2 < (int)n && m + 24 < sizeof(list); ++k) {
                            const uint8_t* p = r + 2 + 3 * k;
                            m += snprintf(list + m, sizeof(list) - m, "%s%02X%02X (%s%02X)", k ? ", " : "", p[0], p[1],
                                          (p[2] & 0x20) ? "present " : (p[2] & 0x40) ? "stored " : "", p[2]);
                        }
                        if (dtcN) LOGW("diag", "block %s 0x%03X: %d fault code(s): %s; reply %s", d.key, d.tx, dtcN, list, b);
                        else      LOGI("diag", "block %s 0x%03X: no fault codes", d.key, d.tx);
                    }
                } else if (st == P::Negative) {
                    LOGW("diag", "block %s 0x%03X: 17 FF 00 refused (7F 17 %02X), stopped until switched on again", d.key, d.tx, s_bex.nrc());
                } else {
                    LOGW("diag", "block %s 0x%03X: 17 FF 00: %s%s", d.key, d.tx, Diag::Port::statusId(st),
                         s_blk.state(i) == Diag::Blocks::State::Stopped ? "; no answer 3 times, stopped until switched on again" : "");
                }
                s_bex.clear();
            }

            // The other blocks: never blocks the loop; the scheduler keeps one request on the bus.
            void blkLoop(uint32_t now)
            {
                using P = Diag::Port::Status;
                const uint32_t gen = s_bGen.load(std::memory_order_acquire);
                if (gen != s_bSeenGen) {
                    s_bSeenGen = gen;
                    for (uint8_t i = 0; i < Diag::Blocks::N; ++i) {
                        const bool on = s_bOn[i].load(std::memory_order_relaxed);
                        s_blk.setInterval(i, s_bIv[i].load(std::memory_order_relaxed));
                        if (on != s_blk.on(i) || (on && s_blk.state(i) == Diag::Blocks::State::Stopped)) s_blk.setOn(i, on, now);
                    }
                }
                if (s_bCur >= 0) {
                    if (s_bex.status() == P::Waiting) return;
                    blkResult(now);
                }
                if (!s_blk.any()) { s_sched.lease(LEASE_BLK, 0); return; }
                s_sched.lease(LEASE_BLK, now + 2000);           // polling: normal mode stays
                if (s_sched.quiet(now)) return;
                // Not while the starter turns, nor in the first 3 s of a start.
                if (s_run == 3 || (s_runStartAt && (uint32_t)(now - s_runStartAt) < 3000)) return;
                const uint8_t* req = nullptr;
                uint8_t n = 0;
                const int i = s_blk.next(now, req, n);
                if (i < 0) return;
                const Diag::Blocks::Def& d = Diag::Blocks::def((uint8_t)i);
                if (s_sched.held(d.tx, now) || !s_sched.ensureTx(now)) { s_blk.again((uint8_t)i); return; }
                s_bex.setPair(d.tx, d.rx);
                if (!s_bex.start(req, n, now)) { s_blk.again((uint8_t)i); return; }
                s_bCur = i;
            }

            void ddtLoop(uint32_t now)
            {
                using P = Diag::Port::Status;
                if (!s_m) return;
                if (s_rowsNew.exchange(false)) {
                    Diag::Ddt::RowSet rs;
                    portENTER_CRITICAL(&s_mux);
                    rs = s_m->staged;
                    portEXIT_CRITICAL(&s_mux);
                    const uint8_t live = s_m->watch.load(rs.rows, rs.n);
                    for (uint8_t i = 0; i < Diag::Ddt::ROWS; ++i)
                        Vehicle::setDdtSignal(i, i < rs.n ? rs.rows[i].name : "", i < rs.n ? rs.rows[i].unit : "",
                                              i < rs.n ? rs.rows[i].decimals : 0);
                    s_ddtRow = -1;
                    memset(s_m->at, 0, sizeof(s_m->at));
                    LOGI("diag", "DDT watch: %u row(s), %u live", (unsigned)rs.n, (unsigned)live);
                }
                const bool on = s_ddtOn.load(std::memory_order_relaxed);
                if (on && !s_ddtWasOn) s_m->watch.unpark();
                s_ddtWasOn = on;
                // A request out: its result first.
                if (s_ddtRow >= 0 && s_ddtPort.status() != P::Waiting) {
                    const uint8_t i = (uint8_t)s_ddtRow;
                    const P st = s_ddtPort.status();
                    int32_t v = 0;
                    if (st == P::SendFailed && s_ddtPort.gate()[0]) s_m->watch.again(i);   // not sent: no miss
                    else if (s_m->watch.done(i, st == P::Ok, st == P::Negative || st == P::Refused, s_ddtPort.reply(),
                                          s_ddtPort.replyLen(), now, v) && s_state) {
                        s_state->set((uint8_t)(Vehicle::SIG_DDT_0 + i), v, now, Vehicle::Origin::diag(s_m->watch.row(i).tx));
                        s_m->at[i] = now ? now : 1;
                    }
                    if (s_m->watch.state(i) == Diag::Ddt::State::Parked)
                        LOGW("diag", "DDT watch: %s parked (%s)", s_m->watch.row(i).name, Diag::Port::statusId(st));
                    s_ddtPort.clear();
                    s_ddtRow = -1;
                }
                // The view.
                portENTER_CRITICAL(&s_mux);
                s_m->wv.n = s_m->watch.count();
                for (uint8_t i = 0; i < s_m->wv.n; ++i) {
                    s_m->wv.r[i].state = on ? wstate(s_m->watch.state(i)) : "off";
                    s_m->wv.r[i].have = s_m->at[i] != 0;
                    s_m->wv.r[i].agoMs = s_m->at[i] ? now - s_m->at[i] : 0;
                }
                portEXIT_CRITICAL(&s_mux);
                if (!on || !s_m->watch.count() || s_ddtRow >= 0) { s_sched.lease(LEASE_DDT, 0); return; }
                s_sched.lease(LEASE_DDT, now + 2000);          // polling: normal mode stays
                if (s_sched.quiet(now)) return;
                const int i = s_m->watch.next(now);
                if (i < 0) return;
                const Diag::Ddt::Row& r = s_m->watch.row((uint8_t)i);
                if (s_sched.held(r.tx, now)) { s_m->watch.again((uint8_t)i); return; }   // the app talks to it
                const Diag::Obd::Verdict v = s_ddtPort.startObd(r.tx, r.req, r.n, s_m->room, sizeof(s_m->room), now, 1000,
                                                                false, false);         // read tier only
                if (v != Diag::Obd::Verdict::Ok) { int32_t x; s_m->watch.done((uint8_t)i, false, true, nullptr, 0, now, x); return; }
                s_ddtRow = i;
            }

            void load()
            {
                Preferences p;
                p.begin("diag", true);
                // On by default (owner 2026-12-14): the engine and the climate,
                // the climate in its 10 C0 session (this car's climate answers
                // nothing without it); every other block off.
                const bool on = p.getBool("on", true);
                uint8_t iv = p.getUChar("iv", INTERVAL_DEFAULT_S);
                s_session.store(p.getBool("ses", true));
                s_uchOn.store(p.getBool("uch", false));
                uint16_t uiv = p.getUShort("uiv", UCH_IV_DEFAULT_S);
                s_engOn.store(p.getBool("eng", true));
                s_watchOn.store(p.getBool("engw", true));
                uint8_t wiv = p.getUChar("ewiv", WATCH_IV_DEFAULT_S);
                s_obdOn.store(p.getBool("obd", false));
                s_ddtOn.store(p.getBool("ddtw", false));
                for (uint8_t i = 0; i < Diag::Blocks::N; ++i) {
                    char k[16];
                    snprintf(k, sizeof(k), "b_%s", Diag::Blocks::def(i).key);
                    s_bOn[i].store(p.getBool(k, false));            // every other block off by default
                    snprintf(k, sizeof(k), "bi_%s", Diag::Blocks::def(i).key);
                    uint16_t v = p.getUShort(k, Diag::Blocks::IV_DEFAULT_S);
                    if (v < Diag::Blocks::IV_MIN_S || v > Diag::Blocks::IV_MAX_S) v = Diag::Blocks::IV_DEFAULT_S;
                    s_bIv[i].store(v);
                }
                s_bGen.fetch_add(1);
                p.end();
                if (iv < INTERVAL_MIN_S || iv > INTERVAL_MAX_S) iv = INTERVAL_DEFAULT_S;
                if (uiv < UCH_IV_MIN_S || uiv > UCH_IV_MAX_S) uiv = UCH_IV_DEFAULT_S;
                if (wiv < WATCH_IV_MIN_S || wiv > WATCH_IV_MAX_S) wiv = WATCH_IV_DEFAULT_S;
                s_uchIv.store(uiv);
                s_watchIv.store(wiv);
                s_on.store(on);
                s_interval.store(iv);
                Vehicle::setDiagPeriodMs(on ? iv * 1000u : 0u);
            }
        }

        void begin(Vehicle::State* state)
        {
            s_state = state;
            load();
            // The adapter's room: a request and a reply of ISO-TP's largest, in PSRAM.
            s_obdRR.begin();
            s_obdQ = xQueueCreate(RR::SLOTS, sizeof(RR::Ticket));
            s_m = new (PsHeap::calloc(1, sizeof(Mem))) Mem();
            s_ex.setRoom(s_m->rc, Diag::REPLY_MAX);
            s_bex.setRoom(s_m->rb, sizeof(s_m->rb));
            s_uex.setRoom(s_m->ru, Diag::REPLY_MAX);
            s_eex.setRoom(s_m->re, Diag::REPLY_MAX);
            s_sched.add(s_app);                      // priority: the app, engine, UCH, climate (the sweep: exclusive)
            s_sched.add(s_eex);
            s_sched.add(s_uex);
            s_sched.add(s_ex);
            s_sched.add(s_bex);                      // the other blocks: after the climate
            s_ddtPort.noHold();
            s_sched.add(s_ddtPort);                  // the DDT watch: last of all
            s_obdReady = s_obdQ != nullptr;
            LOGI("obd", "OBD adapter %s%s", s_obdOn.load() ? "ON" : "off", s_obdReady ? "" : " (no queue)");
            LOGI("diag", "climate read %s, every %u s%s", s_on.load() ? "ON" : "off",
                           (unsigned)s_interval.load(), s_session.load() ? ", in a 10 C0 session" : "");
            LOGI("diag", "indicators read (UCH 0x745) %s", s_uchOn.load() ? "ON" : "off");
            LOGI("diag", "engine stop-frame (0x7E0: 17 FF 00 + %u reads, no session) %s; engine watch %s",
                           (unsigned)S3k::reqCount(), s_engOn.load() ? "ON" : "off", s_watchOn.load() ? "ON" : "off");
        }

        void frame(const Frame& f, uint32_t nowMs)
        {
            s_lastFrameMs = nowMs;
            s_anyFrame = true;
            ++s_winFrames;
            if (!f.extended && f.id < 2048) s_idBits[f.id >> 3] |= (uint8_t)(1u << (f.id & 7));
            if (!f.extended) s_sched.frame(f.id, f.data, f.len, nowMs);
            engWatch(f, nowMs);
            if (!f.extended && f.id == BELT_ID && f.len >= 2) {
                const uint8_t b = f.data[1];
                if (!s_haveBelt || b != s_belt) {
                    LOGI("diag", "belts 0x651 b2=%02X: driver belt %u%u (%s), passenger seated %u%u (%s), "
                                   "passenger belt %u%u (%s)", b, (b >> 1) & 1, b & 1, field2(b & 3),
                                   (b >> 5) & 1, (b >> 4) & 1, field2((b >> 4) & 3),
                                   (b >> 7) & 1, (b >> 6) & 1, field2((b >> 6) & 3));
                    s_belt = b;
                    s_haveBelt = true;
                }
                s_beltAt = nowMs;
            }
        }

        void loop(uint32_t now)
        {
            ::Mcp2518Source& bus = ::Mcp2518Source::instance();
            if ((uint32_t)(now - s_winStart) >= 1000) {
                uint16_t ids = 0;
                for (uint8_t b : s_idBits) ids = (uint16_t)(ids + __builtin_popcount(b));
                s_busIds = ids;
                s_busFps = (uint16_t)(s_winFrames * 1000u / (uint32_t)(now - s_winStart ? now - s_winStart : 1));
                memset(s_idBits, 0, sizeof(s_idBits));
                s_winFrames = 0;
                s_winStart = now;
                if (s_sweep >= 0 && ids < s_sweepIdsMin) s_sweepIdsMin = ids;
            }
            // A new image on its OTA trial: nothing on the car bus until it is
            // confirmed (owner, 2026-12-12: the climate read's switch of the
            // controller is the riskiest thing at boot; the image first).
            if (App::OtaTrial::onTrial()) return publish(now, "off");
            // Normal mode: who holds it now (CAN architecture step 4: one decision, the scheduler's).
            {
                const uint32_t until = now + LEASE_MS;
                const bool clim = s_on.load(std::memory_order_relaxed) || s_probe.load(std::memory_order_relaxed) || s_chain90 ||
                                  s_inSes || s_ex.status() == Diag::Port::Status::Waiting;
                s_sched.lease(LEASE_CLIM, clim ? until : 0);
                s_sched.lease(LEASE_ENG, (engHoldsTx() || s_eStep >= 0 || s_eOwn != EOwn::None) ? until : 0);
                s_sched.lease(LEASE_UCH, s_uStep >= 0 ? until : 0);
                s_sched.lease(LEASE_SWEEP, (s_sweep >= 0 || s_sweepReq.load()) ? until : 0);
            }
            schedTick(now, bus);
            struct TickAfter { uint32_t now; ::Mcp2518Source& bus; ~TickAfter() { schedTick(now, bus); } } tickAfter{now, bus};
            s_ex.tick(now);
            using S = Diag::Port::Status;
            if (sweepLoop(now, bus)) return;
            if (s_ex.status() != S::Idle && s_ex.status() != S::Waiting) result(now);

            const uint32_t gen = s_gen.load(std::memory_order_acquire);
            if (gen != s_seenGen) {           // set(): a fresh start
                s_seenGen = gen;
                s_stopped = false;
                s_sesRefused = false;
                s_no90 = false;
                s_chain90 = false;
                s_was90 = false;
                s_summary90At = 0;
                s_timeoutsInRow = 0;
                s_backoff = false;
                s_summaryAt = 0;
                s_nextAt = now;
                bus.clearTxFault();
            }
            if (obdLoop(now, bus)) return;
            ddtLoop(now);
            blkLoop(now);
            if (engLoop(now, bus)) return;
            if (uchLoop(now, bus)) return;
            const bool on = s_on.load(std::memory_order_relaxed);
            const bool probe = s_probe.load(std::memory_order_relaxed);
            const bool waiting = s_ex.status() == S::Waiting;

            if (!on && !probe && !waiting && !s_chain90) {   // a probe's pass finishes first
                if (s_inSes && bus.transmitting() && s_anyFrame && (uint32_t)(now - s_lastFrameMs) < BUS_QUIET_MS &&
                    !obdOwns(Diag::CLIM_REQ, now)) {
                    static const uint8_t END[] = {0x10, 0x81};
                    s_inSes = false;
                    s_pend = Pend::End;
                    s_ex.start(END, sizeof(END), now);
                    return publish(now, "off");
                }
                s_inSes = false;
                return publish(now, "off");
            }
            if (bus.txFault()) {
                s_probe.store(false);
                return publish(now, "fault");
            }
            if (!s_anyFrame || (uint32_t)(now - s_lastFrameMs) >= BUS_QUIET_MS) {
                // The car is off: our frame would get no ACK. A probe asked now is
                // dropped, not kept for whenever the bus wakes.
                s_probe.store(false);
                return publish(now, "quiet");
            }
            if (waiting) return publish(now, "waiting");
            if (obdOwns(Diag::CLIM_REQ, now)) return publish(now, "obd");   // the app talks to the climate ECU

            // diag.session: open 10 C0 before the read, keep it with 3E 01.
            if (on && !probe && !s_stopped && s_session.load(std::memory_order_relaxed) && !s_sesRefused &&
                (!s_inSes ? (int32_t)(now - s_nextAt) >= 0 : (uint32_t)(now - s_tpAt) >= TESTER_MS)) {
                if (!s_sched.ensureTx(now)) {
                    s_nextAt = now + 5000;
                    return publish(now, "refused");
                }
                static const uint8_t OPEN[] = {0x10, 0xC0}, TP[] = {0x3E, 0x01};
                s_pend = s_inSes ? Pend::Tester : Pend::Session;
                if (s_inSes) s_tpAt = now;
                s_ex.start(s_inSes ? TP : OPEN, 2, now);
                return publish(now, "waiting");
            }
            if (!s_session.load(std::memory_order_relaxed)) s_inSes = false;
            const bool due = probe || s_chain90 || (on && !s_stopped && (int32_t)(now - s_nextAt) >= 0);
            if (!due) {
                // A probe done with polling off: back to listen-only.
                return publish(now, s_stopped ? "stopped" : s_backoff ? "backoff" : "idle");
            }
            if (!s_sched.ensureTx(now)) {
                s_probe.store(false);
                s_nextAt = now + 5000;
                return publish(now, "refused");   // the rate is not locked yet
            }
            if (probe) s_probing = true;
            s_probe.store(false);
            s_pend = Pend::Read;
            s_was90 = s_chain90;
            s_chain90 = false;
            if (s_ex.start(s_was90 ? REQ_90 : REQ_C1, 2, now)) {
                portENTER_CRITICAL(&s_mux);
                ++s_v.sent;
                portEXIT_CRITICAL(&s_mux);
            }
            if (!s_was90 && (int32_t)(s_nextAt - now) <= 0)
                s_nextAt = now + (uint32_t)s_interval.load(std::memory_order_relaxed) * 1000u;
            publish(now, "waiting");
        }

        const char* set(bool on, uint8_t intervalS)
        {
            if (intervalS < INTERVAL_MIN_S || intervalS > INTERVAL_MAX_S) return "param interval";
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool("on", on);
            p.putUChar("iv", intervalS);
            p.end();
            s_interval.store(intervalS);
            s_on.store(on);
            Vehicle::setDiagPeriodMs(on ? intervalS * 1000u : 0u);
            s_gen.fetch_add(1, std::memory_order_release);
            LOGI("diag", "climate read %s, every %u s", on ? "ON" : "off", (unsigned)intervalS);
            return nullptr;
        }

        const char* setSession(bool on)
        {
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool("ses", on);
            p.end();
            s_session.store(on);
            s_gen.fetch_add(1, std::memory_order_release);
            LOGI("diag", "polling in a 10 C0 session: %s", on ? "ON" : "off");
            return nullptr;
        }

        const char* setUch(bool on)
        {
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool("uch", on);
            p.end();
            s_uchOn.store(on);
            s_uGen.fetch_add(1, std::memory_order_release);
            LOGI("diag", "indicators read (UCH 0x745): %s", on ? "ON" : "off");
            return nullptr;
        }

        const char* setBlock(uint8_t i, bool on)
        {
            if (i >= Diag::Blocks::N) return "param id";
            char k[16];
            snprintf(k, sizeof(k), "b_%s", Diag::Blocks::def(i).key);
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool(k, on);
            p.end();
            s_bOn[i].store(on);
            s_bGen.fetch_add(1, std::memory_order_release);
            LOGI("diag", "block %s 0x%03X (21 80 once, 17 FF 00 every %u s): %s", Diag::Blocks::def(i).key,
                 Diag::Blocks::def(i).tx, (unsigned)s_bIv[i].load(), on ? "ON" : "off");
            return nullptr;
        }

        const char* setBlockInterval(uint8_t i, uint16_t s)
        {
            if (i >= Diag::Blocks::N) return "param id";
            if (s < Diag::Blocks::IV_MIN_S || s > Diag::Blocks::IV_MAX_S) return "param intervalS";
            char k[16];
            snprintf(k, sizeof(k), "bi_%s", Diag::Blocks::def(i).key);
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putUShort(k, s);
            p.end();
            s_bIv[i].store(s);
            s_bGen.fetch_add(1, std::memory_order_release);
            return nullptr;
        }

        void blockView(uint8_t i, BlockView& out)
        {
            if (i >= Diag::Blocks::N) return;
            out.on = s_bOn[i].load(std::memory_order_relaxed);
            out.intervalS = s_bIv[i].load(std::memory_order_relaxed);
            // The car task's; a torn read shows one poll late.
            out.state = out.on ? blkWord(s_blk.state(i)) : "off";
            const uint32_t at = s_blk.lastAt(i);
            out.agoMs = at ? millis() - at : 0;
            out.dtcN = s_blk.dtcN(i);
        }

        const char* setUchInterval(uint16_t s)
        {
            if (s < UCH_IV_MIN_S || s > UCH_IV_MAX_S) return "param intervalS";
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putUShort("uiv", s);
            p.end();
            s_uchIv.store(s);
            LOGI("diag", "indicators read (UCH 0x745): every %u s", (unsigned)s);
            return nullptr;
        }

        const char* setWatchInterval(uint8_t s)
        {
            if (s < WATCH_IV_MIN_S || s > WATCH_IV_MAX_S) return "param intervalS";
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putUChar("ewiv", s);
            p.end();
            s_watchIv.store(s);
            LOGI("diag", "engine watch: A0 every %u s, a read every %u ms", (unsigned)s, (unsigned)(s * 1000u / 3u));
            return nullptr;
        }

        const char* setEng(bool on)
        {
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool("eng", on);
            p.end();
            s_engOn.store(on);
            s_eGen.fetch_add(1, std::memory_order_release);
            LOGI("diag", "engine stop-frame (0x7E0): %s", on ? "ON" : "off");
            return nullptr;
        }

        const char* setWatch(bool on)
        {
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool("engw", on);
            p.end();
            s_watchOn.store(on);
            s_eGen.fetch_add(1, std::memory_order_release);
            LOGI("diag", "engine watch (0x7E0, A0/A2 every %u s, the rest in turn): %s",
                 (unsigned)s_watchIv.load(), on ? "ON" : "off");
            return nullptr;
        }

        bool live(uint8_t idx, uint8_t* out, uint8_t& len, uint32_t& agoMs)
        {
            if (idx >= sizeof(s_live) / sizeof(s_live[0])) return false;
            uint32_t at;
            portENTER_CRITICAL(&s_mux);
            len = s_live[idx].len;
            at = s_live[idx].at;
            memcpy(out, s_live[idx].b, len);
            portEXIT_CRITICAL(&s_mux);
            agoMs = millis() - at;
            return len > 0;
        }

        void engProbe()
        {
            s_eGen.fetch_add(1, std::memory_order_release);
            s_engProbe.store(true);
        }

        void uchProbe()
        {
            s_uGen.fetch_add(1, std::memory_order_release);
            s_uchProbe.store(true);
        }

        void sweep()
        {
            s_gen.fetch_add(1, std::memory_order_release);
            s_sweepReq.store(true);
        }

        void probe()
        {
            s_gen.fetch_add(1, std::memory_order_release);
            s_probe.store(true);
        }

        const char* setObd(bool on)
        {
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool("obd", on);
            p.end();
            s_obdOn.store(on);
            if (!on) s_armUntil.store(0);
            LOGI("obd", "OBD adapter: %s", on ? "ON" : "off");
            return nullptr;
        }

        bool obdOn() { return s_obdOn.load(std::memory_order_relaxed); }

        const char* setDdt(bool on)
        {
            Preferences p;
            if (!p.begin("diag", false)) return "nvs";
            p.putBool("ddtw", on);
            p.end();
            s_ddtOn.store(on);
            LOGI("diag", "DDT watch: %s", on ? "ON" : "off");
            return nullptr;
        }
        bool ddtOn() { return s_ddtOn.load(std::memory_order_relaxed); }
        const char* ddtState()
        {
            if (!s_ddtOn.load()) return "off";
            WatchView v;
            watchView(v);
            bool any = false, live = false;
            for (uint8_t i = 0; i < v.n; ++i) { any = true; live |= strcmp(v.r[i].state, "parked") != 0; }
            return !any ? "idle" : live ? "polling" : "parked";
        }

        void setWatchRows(const Diag::Ddt::RowSet& set)
        {
            if (!s_m) return;
            portENTER_CRITICAL(&s_mux);
            s_m->staged = set;
            portEXIT_CRITICAL(&s_mux);
            s_rowsNew.store(true);
        }

        void watchRows(Diag::Ddt::RowSet& out)
        {
            out.n = 0;
            if (!s_m) return;
            portENTER_CRITICAL(&s_mux);
            out = s_m->staged;
            portEXIT_CRITICAL(&s_mux);
        }

        void watchView(WatchView& out)
        {
            out = WatchView();
            if (!s_m) return;
            portENTER_CRITICAL(&s_mux);
            out = s_m->wv;
            portEXIT_CRITICAL(&s_mux);
            for (uint8_t i = 0; i < out.n; ++i)
                if (out.r[i].have && s_state) out.r[i].v = s_state->get((uint8_t)(Vehicle::SIG_DDT_0 + i));
        }

        const char* obdArm(bool on)
        {
            if (!on) {
                if (s_armUntil.exchange(0)) LOGI("obd", "clear / write disarmed");
                return nullptr;
            }
            if (!s_obdOn.load()) return "obd_off";
            if (!standing()) return "obd_moving";
            const uint32_t u = millis() + OBD_ARM_MS;
            s_armUntil.store(u ? u : 1);
            LOGW("obd", "clear / write ARMED for %u min (standing)", (unsigned)(OBD_ARM_MS / 60000));
            return nullptr;
        }

        const char* obdSubmit(const ObdReq& in, uint32_t& id)
        {
            id = 0;
            auto refuse = [&](const char* code) {
                portENTER_CRITICAL(&s_mux);
                ++s_ov.refused;
                portEXIT_CRITICAL(&s_mux);
                return code;
            };
            if (!s_obdReady) return refuse("obd_mem");
            if (!s_obdOn.load()) return refuse("obd_off");
            if (App::OtaTrial::onTrial()) return refuse("obd_trial");
            if (!in.req || in.n == 0 || in.n > Diag::Obd::MSG_MAX) return refuse("obd_param");
            if (in.rx && in.rx != Diag::Obd::replyId(in.tx) && !(in.tx == Diag::Obd::FUNCTIONAL && in.rx >= 0x7E8 && in.rx <= 0x7EF))
                return refuse("obd_addr");
            const Diag::Obd::Verdict v = Diag::Obd::check(in.tx, in.req, in.n, armedNow(), standing());
            if (v != Diag::Obd::Verdict::Ok) return refuse(Diag::Obd::code(v));
            // The request's bytes, then its reply room.
            RR::Payload* pl = RR::Payload::make(2u * Diag::Obd::MSG_MAX);
            if (!pl) return refuse("obd_mem");
            memcpy(pl->data(), in.req, in.n);
            pl->len = in.n;
            RR::Args a;
            a.op = 1;
            a.u[0] = in.tx;
            a.u[1] = in.n;
            a.u[2] = in.timeoutMs;
            a.buf = pl;
            RR::Ticket t;
            if (s_obdRR.submit(a, t, postTicket, nullptr, millis()) != RR::Channel::Call::Ok) return refuse("obd_busy");
            id = ticketId(t);
            return nullptr;
        }

        ObdPoll obdPoll(uint32_t id, ObdRes& res, uint8_t* out, uint16_t cap)
        {
            res = ObdRes();
            RR::Result r;
            RR::Payload* pl = nullptr;
            switch (s_obdRR.poll(ticketOf(id), r, &pl)) {
                case RR::Table::Poll::Pending: return ObdPoll::Pending;
                case RR::Table::Poll::Gone:    return ObdPoll::Gone;
                default: break;
            }
            if (r.status) {
                res.code = r.status > 0 && r.status < CODES_N ? CODES[r.status] : "obd_busy";
            } else {
                res.st = Diag::Port::statusId((Diag::Port::Status)r.u[0]);
                res.nrc = (uint8_t)r.u[1];
                res.ms = r.u[3];
                res.respId = r.u[4];
                const uint16_t n = (uint16_t)(r.u[2] < cap ? r.u[2] : cap);
                if (out && pl && n) memcpy(out, pl->data() + Diag::Obd::MSG_MAX, n);
                res.len = out ? n : 0;
            }
            RR::unref(pl);
            return ObdPoll::Done;
        }

        void obdDrop(uint32_t id) { s_obdRR.drop(ticketOf(id)); }

        void obdCall(const ObdReq& in, ObdRes& res, uint8_t* out, uint16_t cap)
        {
            res = ObdRes();
            uint32_t id = 0;
            if (const char* why = obdSubmit(in, id)) { res.code = why; return; }
            // Blocking, for the ELM task (its own client): poll until the answer.
            const uint32_t waitMs = in.timeoutMs + Diag::Obd::PENDING_MS + 3000, t0 = millis();
            for (;;) {
                const ObdPoll p = obdPoll(id, res, out, cap);
                if (p == ObdPoll::Done) return;
                if (p == ObdPoll::Gone) { res.code = "obd_busy"; return; }
                if ((uint32_t)(millis() - t0) >= waitMs) { obdDrop(id); res.st = "timeout"; res.ms = waitMs; return; }
                vTaskDelay(pdMS_TO_TICKS(5));
            }
        }

        void obdView(ObdView& out)
        {
            portENTER_CRITICAL(&s_mux);
            out = s_ov;
            portEXIT_CRITICAL(&s_mux);
            out.on = s_obdOn.load();
            const uint32_t u = s_armUntil.load(), now = millis();
            out.armed = u && (int32_t)(u - now) > 0;
            out.armLeftS = out.armed ? (u - now + 999) / 1000 : 0;
            out.standing = s_state && s_state->has(Vehicle::SIG_SPEED) ? (standing() ? 1 : 0) : -1;
            out.state = !out.on ? "off" : obdBusy() ? "busy" : "idle";
            out.lastTx = s_obdLastTx.load();
            const uint32_t at = s_obdLastMs.load();
            out.lastAgoMs = at ? now - at : 0;
        }

        void view(View& out)
        {
            portENTER_CRITICAL(&s_mux);
            out = s_v;
            portEXIT_CRITICAL(&s_mux);
            out.uchAgoMs = s_uAt ? millis() - s_uAt : 0;
            out.engAgoMs = s_eDoneAt ? millis() - s_eDoneAt : 0;
            out.engWhy = s_eWhy;
            out.uchIntervalS = s_uchIv.load(std::memory_order_relaxed);
            out.watchIntervalS = s_watchIv.load(std::memory_order_relaxed);
            // The car task writes these two bytes alone; a torn read shows one frame late.
            out.haveBelt = s_haveBelt;
            out.belt = s_belt;
            out.beltAgoMs = s_haveBelt ? millis() - s_beltAt : 0;
        }
    }
}
#endif
