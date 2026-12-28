#include "Rings.h"
#include "CarDiag.h"
#include "Blackbox.h"
#if FEATURE_DIAG
#include <Arduino.h>
#include <Preferences.h>
#include <atomic>
#include <string.h>
#include "freertos/FreeRTOS.h"
#include "freertos/semphr.h"
#include "esp_heap_caps.h"
#include "../bus/Mcp2518Source.h"
#include "../diag/ObdGate.h"
#include "../diag/Scheduler.h"
#include "../utils/FlashGate.h"
#include "../utils/LogBus.h"
#include "../rings/SecretMask.h"
#include "../vehicle/VehicleState.h"

namespace App
{
    namespace CarDiag
    {
        namespace
        {
            // ---- the one transmit path to CAN A (check_rules TX_CALLERS) ----
            ::Rings::SecretMask s_secretTx;          // a tester's requests carrying the APV code
            bool sendFrame(uint32_t id, const uint8_t* d, uint8_t len, void*)
            {
                const bool ok = ::Mcp2518Source::instance().send(id, d, len);
                // Into the rings and the live stream, flagged TX: what the board said to the car,
                // the UCH's key secrets blanked (Rings::SecretMask; the frame on the bus is whole).
                uint8_t buf[8];
                const uint8_t* rec = s_secretTx.view(id, false, d, len, buf);
                if (ok) App::Rings::frame(App::Rings::BUS_CAR, id, false, rec, len, true);
                return ok;
            }
            bool sendTx(bool on, uint32_t now, void*) { return ::Mcp2518Source::instance().setTransmit(on, now); }

            Diag::Scheduler s_sched(sendFrame, sendTx, nullptr);
            Diag::Port      s_app;                   // the app's: first
            uint8_t         s_engRoom[Diag::REPLY_MAX];
            Diag::Port      s_eng(Diag::ENG_REQ, Diag::ENG_RESP, s_engRoom, sizeof(s_engRoom), Diag::REPLY_TIMEOUT_MS);
            enum : uint8_t { LEASE_APP = 0, LEASE_ENG, LEASE_FOG };
            constexpr uint32_t LEASE_MS = 200;       // renewed every loop while it holds

            Diag::FogTest   s_fog(sendFrame, nullptr);   // 0x60D, the owner's one exception (form #688)

            Vehicle::State* s_state = nullptr;
            const Vehicle::Origin ENG_ORIGIN = Vehicle::Origin::diag(Diag::ENG_REQ);
            bool     s_anyFrame = false;
            uint32_t s_lastFrameMs = 0;

            // ---- the switches: any task writes, the car task reads ----
            std::atomic<bool>     s_engOn{true};
            std::atomic<uint32_t> s_eGen{0};         // bumped by setEng(true): clears a latched fault
            uint32_t              s_eSeenGen = 0;
            std::atomic<bool>     s_obdOn{false};
            std::atomic<uint32_t> s_armUntil{0};     // millis(); 0 not armed

            // ---- the app's one request ----
            SemaphoreHandle_t s_lock = nullptr;      // around s_slot
            Diag::ReqSlot     s_slot;
            Diag::AppServe    s_serve;               // the car task's
            std::atomic<uint32_t> s_obdLastMs{0}, s_obdLastTx{0};

            // ---- the fog test: the link task asks, the car task runs ----
            enum : uint8_t { FOG_NONE = 0, FOG_START, FOG_STOP };
            std::atomic<uint8_t>  s_fogAsk{FOG_NONE}, s_fogStopWhy{0};
            std::atomic<uint32_t> s_fogKeepAt{0};
            std::atomic<bool>     s_fogOn{false};
            uint8_t  s_fogPeriod = 0, s_fogTec = 0, s_fogRec = 0;
            uint32_t s_fogSaidAt = 0;

            // ---- the views, under s_mux ----
            portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
            ObdView      s_ov;
            StopView     s_sv;
            FogView      s_fv;
            uint8_t      s_stopBuf[Diag::REPLY_MAX];

            // ---- the stop-frame (the car task's) ----
            Diag::Eng::Trigger s_trig;
            bool               s_eWaiting = false;
            Diag::Eng::Steps   s_eSteps;           // the stop-frame's steps: 10 C0, then 17 FF 00 (test_diag)
            Diag::Eng::Event   s_eEvent = Diag::Eng::Event::None;
            bool               s_eAgain = false;   // the next read is a retry (Trigger::retry)
            bool               s_eIsRetry = false; // the read in flight is one

            struct Lock {
                Lock() { if (s_lock) xSemaphoreTake(s_lock, portMAX_DELAY); }
                ~Lock() { if (s_lock) xSemaphoreGive(s_lock); }
            };

            bool standing()
            {
                if (!s_state || !s_anyFrame) return false;
                const uint8_t k = s_state->origin(Vehicle::SIG_SPEED).kind;
                const bool fromCar = k == Vehicle::Origin::Frame || k == Vehicle::Origin::Diag;
                return Diag::Obd::standing(s_state->pinned(Vehicle::SIG_SPEED), fromCar, s_state->stamp(Vehicle::SIG_SPEED),
                                           s_state->decoded(Vehicle::SIG_SPEED), s_lastFrameMs, millis());
            }
            bool armedNow()
            {
                const uint32_t u = s_armUntil.load();
                return u && (int32_t)(u - millis()) > 0;
            }
            bool quiet(uint32_t now) { return !s_anyFrame || (uint32_t)(now - s_lastFrameMs) >= BUS_QUIET_MS; }
            // 0x60D says acc and ignition off (both known): no request of the app's or an ELM
            // session's goes on the bus (#469: the polls went on after locking, ~33/s to 0x7E0).
            bool keyOff()
            {
                if (!s_state) return false;
                if (!s_state->has(Vehicle::SIG_KEY_ON) || !s_state->has(Vehicle::SIG_KEY_ACC)) return false;
                return s_state->get(Vehicle::SIG_KEY_ON) == 0 && s_state->get(Vehicle::SIG_KEY_ACC) == 0;
            }

            const char* runName(uint8_t r)
            {
                switch (r) { case 0: return "off"; case 1: return "stopping"; case 2: return "running"; case 3: return "cranking"; }
                return "?";
            }

            void hex(char* out, size_t cap, const uint8_t* b, uint16_t n)
            {
                size_t k = 0;
                out[0] = 0;
                for (uint16_t i = 0; i < n && k + 4 < cap; ++i) k += snprintf(out + k, cap - k, "%s%02X", i ? " " : "", b[i]);
            }

            void count(const Diag::DiagResult& r)
            {
                portENTER_CRITICAL(&s_mux);
                switch (r.st) {
                    case Diag::DiagSt::Ok:       ++s_ov.ok; break;
                    case Diag::DiagSt::Negative: ++s_ov.neg; break;
                    case Diag::DiagSt::Timeout:  ++s_ov.timeouts; break;
                    case Diag::DiagSt::Refused:  ++s_ov.refused; break;
                    case Diag::DiagSt::Bad:      ++s_ov.bad; break;
                }
                portEXIT_CRITICAL(&s_mux);
            }

            // The app's request: its result back to the slot, the next one onto the port.
            void appLoop(uint32_t now)
            {
                Diag::DiagResult r;
                Diag::ReqSlot::Job j;
                bool done, refusedNow, started;
                {
                    Lock l;
                    done = s_serve.finish(s_slot, s_app, now, r);
                }
                if (done) {
                    count(r);
                    LOGD("obd", "%03X: status %u code %02X, %u bytes, %u ms", (unsigned)s_obdLastTx.load(), (unsigned)r.st,
                         (unsigned)r.code, (unsigned)r.len, (unsigned)r.ms);
                }
                {
                    Lock l;
                    const Diag::AppServe::Step st = s_serve.next(s_slot, s_app, now, s_obdOn.load(std::memory_order_relaxed),
                                                                 armedNow(), standing(), r, j, keyOff());
                    refusedNow = st == Diag::AppServe::Step::Refused;
                    started = st == Diag::AppServe::Step::Started;
                }
                if (refusedNow) { count(r); return; }
                if (!started) return;
                s_obdLastMs.store(now ? now : 1);
                s_obdLastTx.store(j.tx);
                s_sched.lease(LEASE_APP, now + OBD_TX_HOLD_MS);
                if (Diag::Obd::tierOf(j.req, j.n) == Diag::Obd::Tier::Modify) {
                    char b[3 * 24 + 1];
                    hex(b, sizeof(b), j.req, j.n < 24 ? j.n : 24);
                    LOGW("obd", "%03X <- %s%s (armed: clear / write / actuator)", (unsigned)j.tx, b, j.n > 24 ? " ..." : "");
                }
            }

            // An engine flag's blackbox event: the CAN ring with the
            // stop-frame's reply (none when it was not read).
            void blackbox(Diag::Eng::Event ev, const uint8_t* reply, uint16_t n)
            {
                uint32_t seq = 0;
                const ::Rings::Bb::Event e =
                    ev == Diag::Eng::Event::Flag181 ? ::Rings::Bb::Event::Eng181 : ::Rings::Bb::Event::Eng551;
                if (App::Blackbox::save(e, seq, reply, n) == App::Blackbox::Save::Ok)
                    LOGI("diag", "engine stop-frame (%s): blackbox event seq %lu, reply %u bytes", Diag::Eng::eventName(ev),
                         (unsigned long)seq, (unsigned)n);
            }

            void stopPublish(const char* state)
            {
                portENTER_CRITICAL(&s_mux);
                s_sv.on = s_engOn.load(std::memory_order_relaxed);
                s_sv.state = state;
                s_sv.reads = s_trig.reads();
                s_sv.run = s_trig.run();
                s_sv.flag181 = s_trig.flag181();
                s_sv.flag551 = s_trig.flag551();
                portEXIT_CRITICAL(&s_mux);
            }

            // The stop-frame's reply: kept for the blackbox, the codes to the log.
            void stopResult(uint32_t now)
            {
                using S = Diag::Port::Status;
                const S st = s_eng.status();
                const uint16_t n = s_eng.replyLen();
                const uint8_t* r = s_eng.reply();
                // codes only from the read step's own `57` reply (Diag::Eng::isCodes, test_diag);
                // a read that never went out keeps nothing (the port still holds the session's reply)
                const bool codes = s_eSteps.result(st == S::Ok, r, n);
                const uint16_t keep = s_eSteps.readSent() && (st == S::Ok || st == S::Negative) ? (n < sizeof(s_stopBuf) ? n : sizeof(s_stopBuf)) : 0;
                Diag::EngDtc d[Diag::ENG_DTC_MAX];
                uint8_t k = 0;
                const bool whole = codes && Diag::decodeEngDtc(r, (uint8_t)keep, d, Diag::ENG_DTC_MAX, k);
                portENTER_CRITICAL(&s_mux);
                memcpy(s_stopBuf, r, keep);
                s_sv.len = keep;
                s_sv.st = Diag::Port::statusId(st);
                s_sv.dtcN = codes ? (int8_t)k : -1;
                for (uint8_t i = 0; i < STOP_DTC_VIEW; ++i) {
                    s_sv.dtc[i] = i < k ? d[i].code : 0;
                    s_sv.dtcSt[i] = i < k ? d[i].status : 0;
                }
                portEXIT_CRITICAL(&s_mux);
                static char b[3 * Diag::REPLY_MAX + 1];
                hex(b, sizeof(b), r, keep);
                const char* why = Diag::Eng::eventName(s_eEvent);
                if (codes) {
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
                    if (s_state) s_state->set(Vehicle::SIG_ENG_DTC_N, whole ? r[1] : k, now, ENG_ORIGIN);
                } else {
                    s_eAgain = s_trig.retry(s_eEvent);
                    LOGW("diag", "engine 17 FF 00 (%s): %s%s%s%s", why, s_eSteps.readSent() ? Diag::Port::statusId(st) : "not sent", keep ? "; reply " : "",
                         keep ? b : "", s_eAgain ? "; read again soon (5 s, then every 60 s) while the flag stays" : "");
                }
                // The blackbox event (decision 6a) with this reply first; it
                // also stays in HELLO's "stop" and /api/diag until the next read.
                // A retry that got nothing adds no second copy of the ring.
                if (codes || !s_eIsRetry) blackbox(s_eEvent, s_stopBuf, keep);
                s_eng.clear();
            }

            void engLoop(uint32_t now, ::Mcp2518Source& bus)
            {
                using S = Diag::Port::Status;
                const uint32_t gen = s_eGen.load(std::memory_order_acquire);
                if (gen != s_eSeenGen) { s_eSeenGen = gen; bus.clearTxFault(); }
                if (s_eWaiting) {
                    if (s_eng.status() == S::Waiting) return stopPublish("waiting");
                    if (s_eSteps.step() == 0) {
                        // the session's reply, whatever it is (a timeout too): logged, the read goes anyway
                        const S st = s_eng.status();
                        LOGI("diag", "engine stop-frame (%s): 10 C0 -> %s", Diag::Eng::eventName(s_eEvent),
                             st == S::Ok ? "50 C0" : Diag::Port::statusId(st));
                        s_eng.clear();
                        uint8_t n = 0;
                        const uint8_t* q = s_eSteps.next(n);
                        const bool queued = q && s_eng.start(q, n, now);
                        s_eSteps.queued(queued);
                        if (queued) return stopPublish("waiting");
                        // not queued: over, no codes (Steps::result), one failed read for Trigger::retry
                        LOGW("diag", "engine stop-frame (%s): 17 FF 00 not queued (%s)", Diag::Eng::eventName(s_eEvent),
                             Diag::Port::statusId(s_eng.status()));
                    } else {
                        uint8_t n = 0;
                        s_eSteps.next(n);   // the read ended: over
                    }
                    s_eWaiting = false;
                    stopResult(now);
                }
                const Diag::Eng::Event ev = s_trig.due(now);
                if (!s_engOn.load(std::memory_order_relaxed)) {
                    // The flag still keeps the CAN ring, without the read.
                    if (ev != Diag::Eng::Event::None) blackbox(ev, nullptr, 0);
                    s_trig.drop();
                    return stopPublish("off");
                }
                if (ev == Diag::Eng::Event::None) return stopPublish(bus.txFault() ? "fault" : "idle");
                if (bus.txFault() || quiet(now)) {
                    LOGW("diag", "engine stop-frame (%s) not read: %s", Diag::Eng::eventName(ev), bus.txFault() ? "bus fault" : "quiet bus");
                    blackbox(ev, nullptr, 0);
                    s_trig.drop();
                    return stopPublish(bus.txFault() ? "fault" : "idle");
                }
                uint8_t reqN = 0;
                const uint8_t* req = s_eSteps.begin(reqN);
                s_trig.taken(now);
                s_eEvent = ev;
                s_eIsRetry = s_eAgain;
                s_eAgain = false;
                portENTER_CRITICAL(&s_mux);
                s_sv.event = (uint8_t)ev;
                s_sv.upMs = now;
                portEXIT_CRITICAL(&s_mux);
                if (!s_eng.start(req, reqN, now)) {
                    LOGW("diag", "engine stop-frame (%s): not queued (%s)", Diag::Eng::eventName(ev), Diag::Port::statusId(s_eng.status()));
                    s_eng.clear();
                    blackbox(ev, nullptr, 0);
                    return stopPublish("idle");
                }
                s_eWaiting = true;
                LOGW("diag", "engine stop-frame (%s, %u of %u this boot): 10 C0, 17 FF 00 to 0x7E0; engine %s, rpm %u, 0x551 b3=%02X",
                     Diag::Eng::eventName(ev), (unsigned)s_trig.reads(), (unsigned)Diag::Eng::MAX, runName(s_trig.run()),
                     (unsigned)s_trig.rpm(), s_trig.b3());
                stopPublish("waiting");
            }

            // ---- the fog test (src/diag/FogTest.h) ----
            void fogPublish(uint32_t now)
            {
                portENTER_CRITICAL(&s_mux);
                s_fv.state = s_fog.running() ? 1 : 0;
                s_fv.why = s_fog.why();
                s_fv.period = s_fog.period();
                s_fv.tec = s_fogTec;
                s_fv.rec = s_fogRec;
                s_fv.leftMs = (uint16_t)s_fog.leftMs(now);
                s_fv.st = s_fog.stats();
                portEXIT_CRITICAL(&s_mux);
            }

            void fogRefuse(Diag::FogTest::Why why)
            {
                LOGW("fog", "0x60D test not started: %s", Diag::FogTest::whyName(why));
                portENTER_CRITICAL(&s_mux);
                s_fv = FogView();
                s_fv.why = why;
                portEXIT_CRITICAL(&s_mux);
            }

            void fogBegin(uint32_t now, ::Mcp2518Source& bus)
            {
                using W = Diag::FogTest::Why;
                if (s_fog.running()) return;
                bool slotBusy;
                {
                    // with submit(): from here on no request enters the slot
                    Lock l;
                    slotBusy = s_slot.state() != Diag::ReqSlot::State::Free;
                    if (!slotBusy) s_fogOn.store(true);
                }
                W w = s_fog.ready(now, standing());
                if (w == W::None && (slotBusy || s_sched.busy())) w = W::Busy;
                if (w == W::None && bus.txFault()) w = W::CanError;
                if (w == W::None && !bus.setTransmit(true, now, true)) w = W::TxRefused;
                if (w != W::None) {
                    s_fogOn.store(false);
                    return fogRefuse(w);
                }
                s_fogTec = s_fogRec = 0;
                s_fogPeriod = 0;
                s_fogSaidAt = now;
                s_fogKeepAt.store(now);
                s_fog.start(now);
                LOGW("fog", "0x60D test ON for %u s: the UCH's frame with the position lights and the front fogs, every %u ms",
                     (unsigned)(Diag::FogTest::RUN_MS / 1000), (unsigned)s_fog.period());
            }

            void fogLoop(uint32_t now, ::Mcp2518Source& bus)
            {
                const uint8_t ask = s_fogAsk.exchange(FOG_NONE);
                if (ask == FOG_START) fogBegin(now, bus);
                if (!s_fog.running()) return;
                if (ask == FOG_STOP) s_fog.stop((Diag::FogTest::Why)s_fogStopWhy.load());
                s_fog.keep(s_fogKeepAt.load());
                const uint32_t trec = bus.errorsNow();
                const uint8_t tec = (uint8_t)(trec >> 8), rec = (uint8_t)trec;
                if (tec > s_fogTec) s_fogTec = tec;
                if (rec > s_fogRec) s_fogRec = rec;
                // engLoop ran before this, the scheduler's sending tick comes after: a stop-frame
                // queued in this pass ends the test before its first frame goes.
                const bool eng = s_sched.busy();
                s_fog.tick(now, standing() && s_state->get(Vehicle::SIG_SPEED) == 0, tec != 0 || bus.txFault() || !bus.transmitting(), eng);
                const Diag::FogTest::Stats& st = s_fog.stats();
                if (s_fog.running() && s_fog.period() != s_fogPeriod) {
                    if (s_fogPeriod) LOGI("fog", "the UPC does not hold the fogs: every %u ms now", (unsigned)s_fog.period());
                    s_fogPeriod = s_fog.period();
                }
                if (!s_fog.running() || (uint32_t)(now - s_fogSaidAt) >= 1000) {
                    s_fogSaidAt = now;
                    LOGI("fog", "ours=%lu refused=%lu, UCH 60D=%u, UPC 625=%u with fogs=%u changes=%u, tec=%u rec=%u",
                         (unsigned long)st.sent, (unsigned long)st.refused, (unsigned)st.uch, (unsigned)st.upc,
                         (unsigned)st.upcOn, (unsigned)st.changes, (unsigned)s_fogTec, (unsigned)s_fogRec);
                }
                if (!s_fog.running()) {
                    s_fogOn.store(false);
                    s_sched.lease(LEASE_FOG, 0);
                    // out of the one-shot mode: listen-only, or the plain normal mode for the
                    // stop-frame that waits (its read must not meet a controller restart)
                    if (!eng || !bus.setTransmit(true, now)) bus.setTransmit(false, now);
                    LOGW("fog", "0x60D test over: %s", Diag::FogTest::whyName(s_fog.why()));
                } else {
                    s_sched.lease(LEASE_FOG, now + LEASE_MS);
                }
                fogPublish(now);
            }

            void load()
            {
                Preferences p;
                p.begin("diag", true);
                s_engOn.store(p.getBool("eng", true));
                s_obdOn.store(p.getBool("obd", false));
                p.end();
            }

            const char* save(const char* key, bool on)
            {
                FlashGate::wait(FlashGate::SAVE_MS);
                Preferences p;
                if (!p.begin("diag", false)) return "nvs";
                p.putBool(key, on);
                p.end();
                return nullptr;
            }
        }

        void begin(Vehicle::State* state)
        {
            s_state = state;
            load();
            s_lock = xSemaphoreCreateMutex();
            // A request and a reply of ISO-TP's largest, in PSRAM.
            uint8_t* req = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            uint8_t* rep = (uint8_t*)heap_caps_malloc(Diag::Obd::MSG_MAX, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
            if (req && rep && s_lock) s_slot.begin(req, rep, Diag::Obd::MSG_MAX);
            else LOGW("obd", "no memory for the app's request: refused obd_mem");
            // Priority: the stop-frame, then the app. It is one read a fault
            // (8 a boot at most) and must land while the fault is there; behind
            // the app it waited for a gap and for the app's hold on 0x7E0,
            // which an engine poll never lets run out (the bench, 2026-12-15).
            s_eng.urgent();
            s_sched.add(s_eng);
            s_sched.add(s_app);
            LOGI("obd", "OBD adapter %s", s_obdOn.load() ? "ON" : "off");
            LOGI("diag", "engine stop-frame (0x7E0: 10 C0, 17 FF 00 on the fault flags) %s", s_engOn.load() ? "ON" : "off");
        }

        void frame(const Frame& f, uint32_t nowMs)
        {
            s_lastFrameMs = nowMs;
            s_anyFrame = true;
            if (f.extended) return;
            s_sched.frame(f.id, f.data, f.len, nowMs);
            s_fog.frame(f.id, f.data, f.len, nowMs);
            const Diag::Eng::Trigger::Change c = s_trig.frame(f.id, f.data, f.len, nowMs);
            if (c.first)
                LOGI("diag", "engine at the first frame: %s (0x551 b5=%02X), b3=%02X", runName(c.to), f.data[5], f.data[3]);
            if (c.run)
                LOGI("diag", "engine %s -> %s (0x551 b5=%02X), rpm %u, b3=%02X", runName(c.from), runName(c.to), f.data[5],
                     (unsigned)s_trig.rpm(), f.data[3]);
            if (c.rose181) LOGW("diag", "engine flag ON: 0x181 b5 bit7 (limp mode?), rpm %u, engine %s", (unsigned)s_trig.rpm(), runName(s_trig.run()));
            if (c.fell181) LOGI("diag", "engine flag off: 0x181 b5 bit7, rpm %u", (unsigned)s_trig.rpm());
            if (c.rose551) LOGW("diag", "engine flag ON: 0x551 b3 bit2 with the engine running (fault lamp?)");
            if (c.mil) {
                // the ECU's MIL (0x551 byte 4, X84 matrix): blinking is a misfire bad enough for the catalyst
                portENTER_CRITICAL(&s_mux);
                s_sv.mil = c.milTo;
                s_sv.milBlinks = s_trig.milBlinks();
                s_sv.milBlinkMs = s_trig.milBlinkMs(nowMs);
                portEXIT_CRITICAL(&s_mux);
                const bool warn = c.milTo == Diag::Eng::MIL_BLINK || c.milTo == Diag::Eng::MIL_ON;
                const unsigned blinks = s_trig.milBlinks();
                const unsigned long blinkS = (unsigned long)(s_trig.milBlinkMs(nowMs) / 1000);
                if (warn) LOGW("diag", "engine MIL: %s -> %s, rpm %u, coolant %d C, engine %s; blinking %u time(s), %lu s this boot",
                               Diag::Eng::milName(c.milFrom), Diag::Eng::milName(c.milTo), (unsigned)s_trig.rpm(),
                               (int)s_trig.coolant(), runName(s_trig.run()), blinks, blinkS);
                else LOGI("diag", "engine MIL: %s -> %s, rpm %u, coolant %d C; blinking %u time(s), %lu s this boot",
                          Diag::Eng::milName(c.milFrom), Diag::Eng::milName(c.milTo), (unsigned)s_trig.rpm(),
                          (int)s_trig.coolant(), blinks, blinkS);
            }
            if (c.fell551) LOGI("diag", "engine flag off: 0x551 b3 bit2");
            if (c.dropped) LOGW("diag", "engine flag: %u stop-frames this boot already, no read", (unsigned)Diag::Eng::MAX);
            if (c.gone) LOGI("diag", "engine stop-frame: the flag went off while the read waited out the minute; not read");
        }

        void loop(uint32_t now)
        {
            ::Mcp2518Source& bus = ::Mcp2518Source::instance();
            // The scheduler first (the replies that came finish), the clients,
            // then the scheduler again (what they queued goes out now).
            s_sched.tick(now, false, bus.txFault(), bus.transmitting());
            appLoop(now);
            engLoop(now, bus);
            fogLoop(now, bus);
            s_sched.lease(LEASE_ENG, s_eWaiting ? now + LEASE_MS : 0);
            s_sched.tick(now, false, bus.txFault(), bus.transmitting());
        }

        const char* setEng(bool on)
        {
            if (const char* e = save("eng", on)) return e;
            s_engOn.store(on);
            if (on) s_eGen.fetch_add(1, std::memory_order_release);
            LOGI("diag", "engine stop-frame: %s", on ? "ON" : "off");
            return nullptr;
        }

        const char* setObd(bool on)
        {
            if (const char* e = save("obd", on)) return e;
            s_obdOn.store(on);
            if (!on) s_armUntil.store(0);
            LOGI("obd", "OBD adapter: %s", on ? "ON" : "off");
            return nullptr;
        }
        bool obdOn() { return s_obdOn.load(std::memory_order_relaxed); }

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

        Diag::Refusal submit(Who who, uint32_t tx, uint32_t rx, const uint8_t* req, uint16_t n, uint32_t timeoutMs)
        {
            Diag::Refusal r;
            // An ELM session is the adapter's alone; the app's DIAG_REQ goes on
            // to the car task, which lets its reads through with the adapter
            // off (Diag::AppServe::next, decision 9b).
            if (who == Who::Elm && !s_obdOn.load(std::memory_order_relaxed)) r = Diag::Refusal::Off;
            else {
                Lock l;
                r = s_fogOn.load() ? Diag::Refusal::Busy : s_slot.submit(who, tx, rx, req, n, timeoutMs);
            }
            if (r != Diag::Refusal::None) {
                portENTER_CRITICAL(&s_mux);
                ++s_ov.refused;
                portEXIT_CRITICAL(&s_mux);
            }
            return r;
        }

        bool poll(Who who, Diag::DiagResult& res, const uint8_t*& reply)
        {
            Lock l;
            if (!s_slot.done(who)) return false;
            res = s_slot.result();
            reply = s_slot.reply();
            return true;
        }

        void release(Who who)
        {
            Lock l;
            s_slot.release(who);
        }

        void fogStart()
        {
            portENTER_CRITICAL(&s_mux);
            if (!s_fogOn.load()) { s_fv = FogView(); s_fv.state = 2; }
            portEXIT_CRITICAL(&s_mux);
            s_fogKeepAt.store(millis());
            s_fogAsk.store(FOG_START);
        }
        void fogKeep() { s_fogKeepAt.store(millis()); }
        void fogStop(Diag::FogTest::Why why)
        {
            s_fogStopWhy.store((uint8_t)why);
            // also takes back a start the car task has not seen yet
            const uint8_t was = s_fogAsk.exchange(FOG_STOP);
            if (was != FOG_START || s_fogOn.load()) return;
            portENTER_CRITICAL(&s_mux);
            s_fv = FogView();
            s_fv.why = why;
            portEXIT_CRITICAL(&s_mux);
        }
        void fogView(FogView& out)
        {
            portENTER_CRITICAL(&s_mux);
            out = s_fv;
            portEXIT_CRITICAL(&s_mux);
            out.tecNow = (uint8_t)(::Mcp2518Source::instance().status().read().trec >> 8);
        }

        uint16_t battX100()
        {
            if (!s_state || !s_state->has(Vehicle::SIG_BATT_V)) return 0;
            const int32_t v = s_state->get(Vehicle::SIG_BATT_V);
            return v > 0 && v < 6000 ? (uint16_t)v : 0;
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
            Diag::ReqSlot::State st;
            {
                Lock l;
                st = s_slot.state();
            }
            out.state = st != Diag::ReqSlot::State::Free ? "busy" : !out.on ? "off" : "idle";
            out.lastTx = s_obdLastTx.load();
            const uint32_t at = s_obdLastMs.load();
            out.lastAgoMs = at ? now - at : 0;
        }

        void stopView(StopView& out)
        {
            portENTER_CRITICAL(&s_mux);
            out = s_sv;
            portEXIT_CRITICAL(&s_mux);
            out.on = s_engOn.load(std::memory_order_relaxed);
        }

        uint16_t stopReply(uint8_t* out, uint16_t cap)
        {
            portENTER_CRITICAL(&s_mux);
            const uint16_t n = s_sv.len < cap ? s_sv.len : cap;
            if (out && n) memcpy(out, s_stopBuf, n);
            portEXIT_CRITICAL(&s_mux);
            return out ? n : 0;
        }
    }
}
#endif
