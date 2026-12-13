#include "CarDiag.h"
#if FEATURE_DIAG
#include <Arduino.h>
#include <Preferences.h>
#include <atomic>
#include "OtaTrial.h"
#include "../bus/Mcp2518Source.h"
#include "../diag/ClimDiag.h"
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
            Diag::Exchange  s_ex(sendFrame, nullptr);

            // The switches: any task writes, the car task reads.
            std::atomic<bool>     s_on{false};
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
            std::atomic<bool> s_session{false};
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
            Diag::Exchange s_uex(sendFrame, nullptr, Diag::UCH_REQ, Diag::UCH_RESP);
            std::atomic<bool>     s_uchOn{false};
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
                s_state->set(Vehicle::SIG_CLIM_SET, d.setX10, now);
                s_state->set(Vehicle::SIG_CLIM_BLOWER, d.blower, now);
                s_state->set(Vehicle::SIG_CLIM_DIST, d.dist, now);
                s_state->set(Vehicle::SIG_CLIM_RECIRC, d.recirc, now);
                s_state->set(Vehicle::SIG_CLIM_AC_REQ, d.ac, now);
                s_state->set(Vehicle::SIG_CLIM_CLEAR, d.clear, now);
            }

            void result(uint32_t now)
            {
                using S = Diag::Exchange::Status;
                const S st = s_ex.status();
                if (s_pend != Pend::Read) {
                    const Pend what = s_pend;
                    s_pend = Pend::Read;
                    char why[24];
                    if (st == S::Negative) snprintf(why, sizeof(why), "7F %02X %02X", s_ex.reply()[1], s_ex.nrc());
                    else snprintf(why, sizeof(why), "%s", Diag::Exchange::statusId(st));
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
                s_v.last = Diag::Exchange::statusId(st);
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
                        s_state->set(Vehicle::SIG_CABIN_TEMP, cv.cabinX10, now);
                        s_state->set(Vehicle::SIG_CLIM_SUN, cv.sunWm2, now);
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
                        LOGW("diag", "climate %s: %s%s%s", what, Diag::Exchange::statusId(st),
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
                using S = Diag::Exchange::Status;
                if (s_sweep < 0) {
                    if (!s_sweepReq.load()) return false;
                    if (s_ex.status() == S::Waiting) return false;      // a poll first
                    if (s_uStep >= 0) return false;                     // the indicators' pass first
                    s_sweepReq.store(false);
                    if (!s_anyFrame || (uint32_t)(now - s_lastFrameMs) >= BUS_QUIET_MS) {
                        LOGW("diag", "sweep: the car bus is quiet (ignition off?), nothing sent");
                        return false;
                    }
                    if (!bus.transmitting() && !bus.setTransmit(true, now)) {
                        LOGW("diag", "sweep: the controller would not transmit (rate not locked), nothing sent");
                        return false;
                    }
                    s_ex.clear();
                    s_pend = Pend::Read;
                    s_sweep = 0;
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
                                   (unsigned)SWEEP_N, st.req[0], st.req[1], Diag::Exchange::statusId(r),
                                   s_ex.replyLen() ? ", reply " : "", s_ex.replyLen() ? b : "");
                else            LOGW("diag", "sweep %d/%u: %02X %02X -> %s%s%s", s_sweep + 1,
                                   (unsigned)SWEEP_N, st.req[0], st.req[1], Diag::Exchange::statusId(r),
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
                        s_state->set(Vehicle::SIG_CABIN_TEMP, cv.cabinX10, now);
                        s_state->set(Vehicle::SIG_CLIM_SUN, cv.sunWm2, now);
                    }
                }
                portENTER_CRITICAL(&s_mux);
                s_v.last = Diag::Exchange::statusId(r);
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
                using S = Diag::Exchange::Status;
                const S st = s_uex.status();
                const uint8_t n = s_uex.replyLen();
                const uint8_t* r = s_uex.reply();
                char b[3 * 40 + 1];
                hex(b, sizeof(b), r, n < 40 ? n : 40);
                char why[24];
                if (st == S::Negative) snprintf(why, sizeof(why), "7F %02X %02X", r[1], s_uex.nrc());
                else snprintf(why, sizeof(why), "%s", Diag::Exchange::statusId(st));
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
                        s_v.uchLast = Diag::Exchange::statusId(st);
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
                if (next >= 0) uchStart(next, now);
                else {
                    s_uStep = -1;
                    s_uProbing = false;
                    s_uNextAt = now + UCH_INTERVAL_MS;
                }
            }

            // The indicators' pass: true while it owns the bus this loop.
            bool uchLoop(uint32_t now, ::Mcp2518Source& bus)
            {
                using S = Diag::Exchange::Status;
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
                // The climate first: its request out, or its 21 90 about to follow.
                if (s_ex.status() == S::Waiting || s_chain90) return false;
                if (!bus.transmitting() && !bus.setTransmit(true, now)) {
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

            void load()
            {
                Preferences p;
                p.begin("diag", true);
                const bool on = p.getBool("on", false);
                uint8_t iv = p.getUChar("iv", INTERVAL_DEFAULT_S);
                s_session.store(p.getBool("ses", false));
                s_uchOn.store(p.getBool("uch", false));
                p.end();
                if (iv < INTERVAL_MIN_S || iv > INTERVAL_MAX_S) iv = INTERVAL_DEFAULT_S;
                s_on.store(on);
                s_interval.store(iv);
                Vehicle::setDiagPeriodMs(on ? iv * 1000u : 0u);
            }
        }

        void begin(Vehicle::State* state)
        {
            s_state = state;
            load();
            LOGI("diag", "climate read %s, every %u s%s", s_on.load() ? "ON" : "off",
                           (unsigned)s_interval.load(), s_session.load() ? ", in a 10 C0 session" : "");
            LOGI("diag", "indicators read (UCH 0x745) %s", s_uchOn.load() ? "ON" : "off");
        }

        void frame(const Frame& f, uint32_t nowMs)
        {
            s_lastFrameMs = nowMs;
            s_anyFrame = true;
            ++s_winFrames;
            if (!f.extended && f.id < 2048) s_idBits[f.id >> 3] |= (uint8_t)(1u << (f.id & 7));
            if (!f.extended && f.id == Diag::CLIM_RESP) s_ex.onFrame(f.id, f.data, f.len, nowMs);
            if (!f.extended && f.id == Diag::UCH_RESP) s_uex.onFrame(f.id, f.data, f.len, nowMs);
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
            s_ex.tick(now);
            using S = Diag::Exchange::Status;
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
            if (uchLoop(now, bus)) return;
            const bool on = s_on.load(std::memory_order_relaxed);
            const bool probe = s_probe.load(std::memory_order_relaxed);
            const bool waiting = s_ex.status() == S::Waiting;

            if (!on && !probe && !waiting && !s_chain90) {   // a probe's pass finishes first
                if (s_inSes && bus.transmitting() && s_anyFrame && (uint32_t)(now - s_lastFrameMs) < BUS_QUIET_MS) {
                    static const uint8_t END[] = {0x10, 0x81};
                    s_inSes = false;
                    s_pend = Pend::End;
                    s_ex.start(END, sizeof(END), now);
                    return publish(now, "off");
                }
                s_inSes = false;
                if (bus.transmitting()) bus.setTransmit(false, now);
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
                if (!waiting && bus.transmitting()) bus.setTransmit(false, now);
                return publish(now, "quiet");
            }
            if (waiting) return publish(now, "waiting");

            // diag.session: open 10 C0 before the read, keep it with 3E 01.
            if (on && !probe && !s_stopped && s_session.load(std::memory_order_relaxed) && !s_sesRefused &&
                (!s_inSes ? (int32_t)(now - s_nextAt) >= 0 : (uint32_t)(now - s_tpAt) >= TESTER_MS)) {
                if (!bus.transmitting() && !bus.setTransmit(true, now)) {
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
                if (!on && bus.transmitting()) bus.setTransmit(false, now);
                return publish(now, s_stopped ? "stopped" : s_backoff ? "backoff" : "idle");
            }
            if (!bus.transmitting() && !bus.setTransmit(true, now)) {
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

        void view(View& out)
        {
            portENTER_CRITICAL(&s_mux);
            out = s_v;
            portEXIT_CRITICAL(&s_mux);
            out.uchAgoMs = s_uAt ? millis() - s_uAt : 0;
            // The car task writes these two bytes alone; a torn read shows one frame late.
            out.haveBelt = s_haveBelt;
            out.belt = s_belt;
            out.beltAgoMs = s_haveBelt ? millis() - s_beltAt : 0;
        }
    }
}
#endif
