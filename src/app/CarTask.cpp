#include "../Features.h"
#include "CarTask.h"
#include "../utils/PsHeap.h"
#include <Preferences.h>
#include "Rt.h"
#include "CarDiag.h"
#include "../vehicle/CanDecode.h"
#include "../vehicle/Derived.h"
#include "../vehicle/Itpms.h"
#include "../utils/LogBus.h"
#include "../utils/Snapshot.h"
#include "freertos/queue.h"
#include <esp_heap_caps.h>
#include <WiFi.h>
#include "HuLink.h"
#include <new>
#include <atomic>
#include <string.h>
#if FEATURE_CAPTURE
#include "../capture/CanRecorder.h"
#endif

namespace App
{
    namespace Car
    {
        namespace
        {
            constexpr uint8_t  CMD_DEPTH  = 16;
            constexpr uint32_t PUBLISH_MS = 250;
            constexpr uint32_t LOG_MS     = 10000;   // the [car] line
            constexpr uint8_t  BUSY_PASSES = 16;     // full drains in a row before a tick of sleep
            uint32_t           s_paced = 0;          // times that sleep was taken ([car] paced=)
            constexpr uint32_t BUS_SILENT_MS = 5000; // no frame from any source: the values are stale

            enum class Op : uint8_t { Pin, Unpin, Test, Fire, Try, TyreCal, TyreSwap };
            struct Cmd {
                Op       op = Op::Pin;
                uint8_t  sig = 0;
                int32_t  value = 0;
                uint32_t ms = 0;        // Test: how long
                uint16_t row = 0;       // Fire, Try: the rule
                uint16_t gen = 0;       // Fire: the rule set the row index is of
            };

            // The tests running now: a few at once is plenty for one person
            // pressing a list of test buttons. The soonest to end is reused
            // when all are taken.
            constexpr uint8_t MAX_TESTS = 8;
            constexpr uint8_t NO_SIG    = 0xFF;
            struct Tests {
                uint8_t  sig[MAX_TESTS];
                uint32_t untilMs[MAX_TESTS];
                Tests() { for (uint8_t i = 0; i < MAX_TESTS; ++i) { sig[i] = NO_SIG; untilMs[i] = 0; } }
            };

            Setup              s_s;
            Vehicle::CanDecode s_decode;
            Vehicle::Derived   s_derived;
            volatile uint8_t   s_rmLights = Vehicle::Derived::LIGHTS_KMH, s_rmBrake = Vehicle::Derived::BRAKE_KMH;
            // The tyre check (Vehicle::Itpms): Settings > Tyres as three bytes any
            // task writes, the view the page reads.
            Vehicle::Itpms     s_itpms;
            volatile uint8_t   s_tyThr = 15, s_tyBarF = 22, s_tyBarR = 20;
            Snapshot<Vehicle::Itpms::View> s_tyrePub;
            // Settings › Gears: written by any task, applied by this one.
            portMUX_TYPE       s_gearMux = portMUX_INITIALIZER_UNLOCKED;
            uint16_t           s_gearSet[6] = {91, 147, 207, 275, 359, 431};
            volatile bool      s_gearDirty = false;

            // The gear learner: steady ratios with the clutch up, binned (2 units
            // a bin, km/h per 1000 rpm x10), sampled at most every 200 ms; the
            // peaks go to the log once a minute ([gear]). This task's own.
            constexpr uint16_t LEARN_BINS = 300;
            constexpr uint32_t LEARN_SAMPLE_MS = 200, LEARN_LOG_MS = 60000;
            uint16_t s_hist[LEARN_BINS] = {};
            int32_t  s_lastRatio = 0;
            uint32_t s_learnAt = 0, s_learnLogAt = 0, s_learnN = 0;

            void learn(const Vehicle::State& st, uint32_t now)
            {
                using namespace Vehicle;
                if ((uint32_t)(now - s_learnAt) < LEARN_SAMPLE_MS) return;
                s_learnAt = now;
                if (!st.has(SIG_SPEED) || !st.has(SIG_RPM)) return;
                const int32_t v = st.get(SIG_SPEED), rpm = st.get(SIG_RPM);
                const bool clutch = st.has(SIG_CLUTCH) && st.get(SIG_CLUTCH);
                const bool neutral = st.has(SIG_NEUTRAL) && st.get(SIG_NEUTRAL);
                const bool rev = st.has(SIG_REVERSE) && st.get(SIG_REVERSE);
                if (v < 1500 || rpm < 1100 || clutch || neutral || rev) { s_lastRatio = 0; return; }
                const int32_t ratio = (int32_t)((int64_t)v * 100 / rpm);
                // Steady: within 3 % of the last sample (no shift, no slip).
                const bool steady = s_lastRatio && (ratio > s_lastRatio ? ratio - s_lastRatio : s_lastRatio - ratio) * 100 <= s_lastRatio * 3;
                s_lastRatio = ratio;
                if (!steady || ratio / 2 >= LEARN_BINS) return;
                if (s_hist[ratio / 2] < 0xFFFF) ++s_hist[ratio / 2];
                ++s_learnN;
            }

            // The peaks: bins (smoothed over 3) above their neighbours within
            // ±8 %, each with at least 25 samples (5 s steady), up to 6.
            // The peaks: bins (smoothed over 3) above their neighbours within
            // ±8 %, each with at least 25 samples (5 s steady), up to max. Any
            // task: the bins are read without a lock (a count off by one at worst).
            uint8_t peaks(uint16_t* ratio, uint32_t* secs, uint8_t max)
            {
                uint8_t found = 0;
                for (uint16_t b = 1; b + 1 < LEARN_BINS && found < max; ++b) {
                    const uint32_t c = (uint32_t)s_hist[b - 1] + s_hist[b] + s_hist[b + 1];
                    if (c < 25) continue;
                    const uint16_t w = (uint16_t)(b * 8 / 100 + 1);
                    bool top = true;
                    for (uint16_t k = b > w ? b - w : 1; k <= b + w && k + 1 < LEARN_BINS && top; ++k) {
                        if (k == b) continue;
                        const uint32_t ck = (uint32_t)s_hist[k - 1] + s_hist[k] + s_hist[k + 1];
                        if (ck > c || (ck == c && k < b)) top = false;
                    }
                    if (!top) continue;
                    ratio[found] = (uint16_t)(b * 2 + 1);
                    secs[found] = c * LEARN_SAMPLE_MS / 1000;
                    ++found;
                }
                return found;
            }

            void learnLog(uint32_t now)
            {
                if ((uint32_t)(now - s_learnLogAt) < LEARN_LOG_MS || s_learnN < 25) return;
                s_learnLogAt = now;
                char out[160];
                int n = 0;
                uint16_t pr[6];
                uint32_t ps[6];
                const uint8_t found = peaks(pr, ps, 6);
                for (uint8_t i = 0; i < found; ++i)
                    n += snprintf(out + n, sizeof(out) - n, " %u (%lu s)", (unsigned)pr[i], (unsigned long)ps[i]);
                uint16_t g[6];
                portENTER_CRITICAL(&s_gearMux);
                memcpy(g, s_gearSet, sizeof(g));
                portEXIT_CRITICAL(&s_gearMux);
                LOGI("gear", "steady ratios seen (km/h per 1000 rpm x10, clutch up):%s; table %u %u %u %u %u %u",
                               found ? out : " none yet", g[0], g[1], g[2], g[3], g[4], g[5]);
            }

            // The odometers come rarely (0x5FD, 0x5C5: at ignition, then per km):
            // a board that starts or reboots after that frame had none for the
            // drive. The last ones are kept in NVS ("odo": km, kmC), saved on a
            // change at most once a minute, and stand in after a boot until the
            // car sends its own.
            constexpr uint32_t ODO_SAVE_MS = 60000;
            int32_t  s_odoSaved = -1, s_odoCSaved = -1;
            uint32_t s_odoAt = 0;

            // What this task wants kept in NVS ("odo"). It only publishes:
            // net_svc writes it (Car::store), so no frame waits for a flash
            // write. `restored` = read from NVS at start, nothing to write.
            struct Keep {
                int32_t km = -1, kmC = -1;
                Vehicle::Derived::Service svc;
                Vehicle::Itpms::Cal tyre;
                bool restored = false;
            };
            Keep           s_keepNow;      // this task's
            Snapshot<Keep> s_keep;

            void svcRestore();
            extern Vehicle::Derived::Service s_svcSaved;
            void tyreRestore();
            extern Vehicle::Itpms::Cal s_tyreSaved;

            void odoRestore(uint32_t now)
            {
                if (!s_s.state) return;
                Preferences p;
                p.begin("odo", true);
                const int32_t km = (int32_t)p.getUInt("km", 0), kmC = (int32_t)p.getUInt("kmC", 0);
                p.end();
                s_odoSaved = km;
                s_odoCSaved = kmC;
                if (km && !s_s.state->has(Vehicle::SIG_ODOMETER)) s_s.state->set(Vehicle::SIG_ODOMETER, km, now);
                if (kmC && !s_s.state->has(Vehicle::SIG_ODO_CLUSTER)) s_s.state->set(Vehicle::SIG_ODO_CLUSTER, kmC, now);
                if (km || kmC)
                    LOGI("car", "odometer from NVS: %ld km (cluster %ld km), until the car sends it",
                                   (long)km, (long)kmC);
                svcRestore();
                tyreRestore();
                s_keepNow.km = km;
                s_keepNow.kmC = kmC;
                s_keepNow.svc = s_svcSaved;
                s_keepNow.tyre = s_tyreSaved;
                s_keepNow.restored = true;
                s_keep.publish(s_keepNow);
            }

            // service_calc's edge (Derived::Service): saved when it moves, once
            // in 150 km; "odo" svB/svO/svS, svK = known.
            Vehicle::Derived::Service s_svcSaved;   // the last one published

            void svcRestore()
            {
                Preferences p;
                p.begin("odo", true);
                Vehicle::Derived::Service v;
                v.known = p.getBool("svK", false);
                v.base = p.getInt("svB", 0);
                v.odo = p.getInt("svO", 0);
                v.step = p.getInt("svS", 0);
                p.end();
                s_svcSaved = v;
                s_derived.setService(v);
                if (v.known)
                    LOGI("car", "service: edge %ld km at cluster %ld km (step %ld), from NVS",
                                   (long)v.base, (long)v.odo, (long)v.step);
            }

            void svcKeep()
            {
                const Vehicle::Derived::Service& v = s_derived.service();
                if (v == s_svcSaved) return;
                s_svcSaved = v;
                s_keepNow.svc = v;
                s_keepNow.restored = false;
                s_keep.publish(s_keepNow);
                LOGI("car", "service: %s %ld km at cluster %ld km (step %ld)", v.known ? "edge" : "edge lost,",
                               (long)v.base, (long)v.odo, (long)v.step);
            }

            // The tyre check's calibration (Itpms::Cal): "odo" tyK, ty0..ty3 (ppm,
            // FL FR RL RR). Saved when a calibration ends or the sides are swapped.
            Vehicle::Itpms::Cal s_tyreSaved;
            uint8_t             s_tyreSt = 0xFF, s_tyreLow = 0;   // the last ones logged

            void tyreRestore()
            {
                Preferences p;
                p.begin("odo", true);
                Vehicle::Itpms::Cal c;
                c.known = p.getBool("tyK", false);
                c.ppm[0] = p.getInt("ty0", 0);
                c.ppm[1] = p.getInt("ty1", 0);
                c.ppm[2] = p.getInt("ty2", 0);
                c.ppm[3] = p.getInt("ty3", 0);
                p.end();
                s_tyreSaved = c;
                s_itpms.setCal(c);
                if (c.known)
                    LOGI("tyre", "calibration from NVS: FL %ld FR %ld RL %ld RR %ld ppm",
                         (long)c.ppm[0], (long)c.ppm[1], (long)c.ppm[2], (long)c.ppm[3]);
            }

            // After a sample: a calibration that ended goes to NVS (through
            // net_svc), a verdict that changed goes to the log.
            void tyreKeep()
            {
                const Vehicle::Itpms::Cal& c = s_itpms.cal();
                if (!(c == s_tyreSaved)) {
                    s_tyreSaved = c;
                    s_keepNow.tyre = c;
                    s_keepNow.restored = false;
                    s_keep.publish(s_keepNow);
                    LOGI("tyre", "calibration: FL %ld FR %ld RL %ld RR %ld ppm against the mean of the four",
                         (long)c.ppm[0], (long)c.ppm[1], (long)c.ppm[2], (long)c.ppm[3]);
                }
                const uint8_t st = s_itpms.state();
                if (st == s_tyreSt && s_itpms.low() == s_tyreLow) return;
                const Vehicle::Itpms::View v = s_itpms.view();
                s_tyreSt = v.st;
                s_tyreLow = v.low;
                static const char* const kSt[] = {"no wheel data", "not calibrated", "calibrating", "waiting for a straight road", "ok", "LOW"};
                static const char* const kWheel[] = {"", " FL", " FR", " RL", " RR"};
                if (v.st == Vehicle::Itpms::ST_LOW)
                    LOGW("tyre", "%s%s: FL %+ld FR %+ld RL %+ld RR %+ld, diagonal %+ld (%% x100)", kSt[v.st], kWheel[v.low],
                         (long)v.dev[0], (long)v.dev[1], (long)v.dev[2], (long)v.dev[3], (long)v.diag);
                else
                    LOGI("tyre", "%s", kSt[v.st]);
            }

            // With [car], while there is a block to show.
            void tyreLine()
            {
                const Vehicle::Itpms::View v = s_itpms.view();
                if (!v.have || v.st == Vehicle::Itpms::ST_NONE) return;
                LOGS("tyre", "st=%u low=%u FL %+ld FR %+ld RL %+ld RR %+ld diag %+ld (%% x100) blocks=%lu block=%u%% why=%u",
                     (unsigned)v.st, (unsigned)v.low, (long)v.dev[0], (long)v.dev[1], (long)v.dev[2], (long)v.dev[3],
                     (long)v.diag, (unsigned long)v.blocks, (unsigned)v.blockPct, (unsigned)v.why);
            }

            void odoKeep(uint32_t now)
            {
                const Vehicle::State* st = s_s.state;
                if (!st || (uint32_t)(now - s_odoAt) < ODO_SAVE_MS) return;
                const int32_t km = st->has(Vehicle::SIG_ODOMETER) ? st->get(Vehicle::SIG_ODOMETER) : s_odoSaved;
                const int32_t kmC = st->has(Vehicle::SIG_ODO_CLUSTER) ? st->get(Vehicle::SIG_ODO_CLUSTER) : s_odoCSaved;
                if ((km == s_odoSaved || km <= 0) && (kmC == s_odoCSaved || kmC <= 0)) return;
                s_odoAt = now;
                if (km > 0) s_odoSaved = km;
                if (kmC > 0) s_odoCSaved = kmC;
                s_keepNow.km = s_odoSaved;
                s_keepNow.kmC = s_odoCSaved;
                s_keepNow.restored = false;
                s_keep.publish(s_keepNow);
            }

            // Every 10 s while the car moves or runs: what the gear and the
            // reminders are computed from, so a drive can be read afterwards.
            void driveLine()
            {
                using namespace Vehicle;
                const State* st = s_s.state;
                if (!st || !st->has(SIG_SPEED)) return;
                const int32_t v = st->get(SIG_SPEED), rpm = st->has(SIG_RPM) ? st->get(SIG_RPM) : 0;
                if (v == 0 && rpm == 0) return;
                auto g = [&](uint8_t s) -> long { return st->has(s) ? (long)st->get(s) : -9; };
                LOGS("drive", "%ld.%02ld km/h %ld rpm ratio %ld gear %ld clutch %ld N %ld R %ld "
                               "lights pos/dip/main %ld/%ld/%ld handbrake %ld; no_lights %ld handbrake_moving %ld; "
                               "odometer %ld (age %ld s), cluster %ld; fuel %ld L (apv %ld) low %ld",
                               (long)(v / 100), (long)(v % 100), (long)rpm, g(SIG_GEAR_RATIO), g(SIG_GEAR),
                               g(SIG_CLUTCH), g(SIG_NEUTRAL), g(SIG_REVERSE), g(SIG_LIGHT_POS),
                               g(SIG_LIGHT_DIPPED), g(SIG_LIGHT_MAIN), g(SIG_HANDBRAKE),
                               g(SIG_DRIVE_NO_LIGHTS), g(SIG_DRIVE_HANDBRAKE), g(SIG_ODOMETER),
                               st->has(SIG_ODOMETER) ? (long)(st->ageMs(SIG_ODOMETER, millis()) / 1000) : -1L,
                               g(SIG_ODO_CLUSTER), g(SIG_FUEL_LEVEL), g(SIG_FUEL_LEVEL_APV), g(SIG_FUEL_LOW));
            }
            // The formulas: httpd stages a set, this task applies and runs it.
            Staged<Vehicle::FormulaSet> s_formulaSet;
            Vehicle::Formulas           s_formulas;
            Snapshot<Expr::SigSet>      s_targetsPub;
            uint32_t                    s_formulaTick = 0;
            Expr::SigSet                s_changed;
            // The rules: httpd stages a set, this task applies it and runs it
            // after the formulas (the same changed set and tick).
            Staged<Vehicle::RuleSet> s_ruleSet;
            Vehicle::Rules           s_rules;
            RuleStats                s_ruleSt;
            Snapshot<RuleStats>      s_rulePub;
            // The one pending popup (newest wins), shown when the glass is free.
            struct Pending { bool has = false, test = false; uint16_t row = 0; int32_t value = 0; uint32_t ms = 0; char text[48] = ""; };
            // An event's popup waits for the glass this long, then it is old news.
            constexpr uint32_t EVENT_POPUP_TTL_MS = 4000;
            Pending                  s_pend;
            // The recent alerts, a ring under its own lock (alertsSince()).
            portMUX_TYPE s_logMux = portMUX_INITIALIZER_UNLOCKED;
            AlertEntry   s_log[ALERT_LOG];
            uint32_t     s_logSeq = 0;
            StaticQueue_t      s_cmdBuf;
            uint8_t            s_cmdStore[CMD_DEPTH * sizeof(Cmd)];
            QueueHandle_t      s_cmd = nullptr;
            TaskHandle_t       s_task = nullptr;
            int                s_id = -1;
            std::atomic<uint32_t> s_cmdDrops{0};
            Snapshot<Stats>    s_stats;
            // Two tables placed in begin() (their rows are PsArrays, in PSRAM).
            Staged<Vehicle::DecodeTable, true> s_table;
            // The owner's: the tests running, and the constants it pinned.
            Tests              s_tests;
            Snapshot<Tests>    s_testsPub;
            uint8_t            s_constSig[Vehicle::DecodeTable::MAX_CONSTS];
            uint8_t            s_nConst = 0;

            // The task's own: one wake's frames, and this window's evidence.
            // Static, not on the stack: 64 frames are 1.3 kB.
            Frame    s_buf[DRAIN_MAX];
            uint32_t s_frames = 0, s_fpsCount = 0, s_fps = 0;
            uint32_t s_drainMax = 0, s_busyMaxUs = 0;
            uint32_t s_rate[MAX_SOURCES] = {};

            // Vehicle::verified(): measured rows, and no pin (a constant or a
            // test); a derived signal, when every input is. Run after anything
            // that changes either.
            // The board's own numbers as signals (Vehicle::fromBoard), once a
            // second: a field of the head unit, a formula or a rule takes
            // them by name like a car value.
            void boardSignals(uint32_t now)
            {
                Vehicle::State* st = s_s.state;
                if (!st) return;
                st->set(Vehicle::SIG_BOARD_HEAP, (int32_t)(heap_caps_get_free_size(MALLOC_CAP_INTERNAL) / 1024), now);
                st->set(Vehicle::SIG_BOARD_HEAP_MIN, (int32_t)(heap_caps_get_minimum_free_size(MALLOC_CAP_INTERNAL) / 1024), now);
                st->set(Vehicle::SIG_BOARD_PSRAM, (int32_t)(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024), now);
                st->set(Vehicle::SIG_BOARD_UPTIME, (int32_t)(now / 60000), now);
                if (WiFi.isConnected()) st->set(Vehicle::SIG_WIFI_RSSI, WiFi.RSSI(), now);
                else st->clear(Vehicle::SIG_WIFI_RSSI);
                const int32_t q = App::HuLink::quietMs(now);
                if (q >= 0) st->set(Vehicle::SIG_HU_QUIET, q / 1000, now);
            }

            void refreshVerified()
            {
                const Vehicle::DecodeTable& t = s_table.live();
                auto pinned = [](uint8_t s) { return s_s.state && s_s.state->pinned(s); };
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
                    const uint8_t* in = nullptr;
                    const uint8_t n = Vehicle::Derived::inputs(s, in);
                    bool ok = !pinned(s);
                    if (n) for (uint8_t i = 0; i < n; ++i) ok = ok && t.measured(in[i]) && !pinned(in[i]);
                    else   ok = ok && (t.measured(s) || Vehicle::fromDiag(s) ||   // read from the ECU: as good as measured
                                       Vehicle::fromBoard(s));                    // the board's own numbers
                    Vehicle::setVerified(s, ok);
                }
                // A formula's target, not fed by a row: as good as its inputs
                // (twice, so a formula over a formula settles).
                for (int round = 0; round < 2; ++round)
                    for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
                        Expr::SigSet in;
                        if (t.rowOf(s) >= 0 || t.constOf(s) >= 0 || !s_formulas.inputsOf(s, in)) continue;
                        bool ok = !pinned(s);
                        for (uint8_t i = 0; ok && i < Vehicle::SIG_COUNT; ++i)
                            if (in.has(i)) ok = Vehicle::verified(i);
                        Vehicle::setVerified(s, ok);
                    }
            }

            // Who feeds what: a CAN row or a constant first, then a formula,
            // then Derived's math; each stands down for the one before it.
            void rebind()
            {
                const Vehicle::DecodeTable& t = s_table.live();
                Expr::SigSet table;
                for (uint16_t i = 0; i < t.row.size(); ++i) table.set(t.row[i].sig);
                for (uint16_t i = 0; i < t.k.size(); ++i)   table.set(t.k[i].sig);
                s_formulas.setBound(table);
                s_derived.clearBound();
                const Expr::SigSet& f = s_formulas.targets();
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s)
                    if (table.has(s) || f.has(s)) s_derived.setBound(s, true);
            }

            // ---- the rules --------------------------------------------------------------
            // One popup pending at a time, newest wins; shown when the glass is
            // free. A state's popup is dropped if its rule no longer holds by then;
            // an event's (changed, rises, falls) is owed whatever the formula
            // says a pass later, for EVENT_POPUP_TTL_MS (a test shows
            // regardless). The apps read the shown ones from the ring.
            void queuePopup(uint16_t row, int32_t value, const char* text, bool test)
            {
                if (s_pend.has) ++s_ruleSt.overwritten;
                s_pend.has = true;
                s_pend.test = test;
                s_pend.row = row;
                s_pend.value = value;
                s_pend.ms = millis();
                snprintf(s_pend.text, sizeof(s_pend.text), "%s", text);
            }

            // The row's actions: the popup through the queue above, the rest
            // posted to the task that owns each (App::RuleActions::perform).
            void performRow(uint16_t row, bool test)
            {
                const Vehicle::RuleSet& set = s_ruleSet.live();
                if (row >= set.rows.size() || !s_s.state) return;
                const Vehicle::RuleRow& r = set.rows[row];
                if (!test) ++s_ruleSt.fired;
                LOGI("rule", "%s%s", r.name, test ? " (test)" : "");
                for (uint8_t k = 0; k < r.nAct && k < Vehicle::RuleRow::MAX_ACTIONS; ++k) {
                    const Vehicle::RuleAction& a = r.act[k];
                    if (a.effect == Keys::Effect::Popup) {
                        char text[48];
                        const Expr::SigSet& in = s_rules.inputsOf(row);
                        Vehicle::Rules::popupText(text, sizeof(text), r, a.arg, in, *s_s.state);
                        queuePopup(row, Vehicle::Rules::popupValue(r, in, *s_s.state), text, test);
                    } else if (s_s.perform) {
                        s_s.perform(a);
                    }
                }
                s_rulePub.publish(s_ruleSt);
            }

            void onFire(uint16_t row, void*) { performRow(row, false); }

            void applyRules()
            {
                Vehicle::RuleProblem p;
                if (!s_rules.apply(s_ruleSet.live(), p))
                    LOGW("rule", "rule %u: %s at %u, that rule is off", (unsigned)(p.row + 1),
                         p.e.code ? p.e.code : "?", (unsigned)p.e.pos);
                // Every rule starts afresh: what it reads counts as changed.
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) s_changed.set(s);
                uint16_t on = 0, gestures = 0;
                for (uint16_t i = 0; i < s_rules.rows(); ++i) {
                    Vehicle::Rules::Live l;
                    if (!s_rules.live(i, l) || !l.running) continue;
                    ++on;
                    if (l.gesture) ++gestures;
                }
                LOGI("rule", "%u rule(s) running, %u of them gestures", (unsigned)on, (unsigned)gestures);
            }

            void popups(uint32_t now)
            {
                if (!s_pend.has) return;
                if (s_s.glassFree && !s_s.glassFree()) return;
                const Vehicle::RuleSet& set = s_ruleSet.live();
                const bool valid = s_pend.row < set.rows.size();
                const bool holds = valid && (set.rows[s_pend.row].isGesture() ||
                                             (s_rules.event(s_pend.row)
                                                  ? (uint32_t)(now - s_pend.ms) < EVENT_POPUP_TTL_MS
                                                  : s_rules.holds(s_pend.row)));
                s_pend.has = false;
                if (!valid || (!holds && !s_pend.test)) {
                    ++s_ruleSt.dropped;
                    s_rulePub.publish(s_ruleSt);
                    return;
                }
                const Vehicle::RuleRow& r = set.rows[s_pend.row];
                if (s_s.alert) s_s.alert(r.name, s_pend.text);
                ++s_ruleSt.shown;
                AlertEntry e;
                e.ms = now;
                e.row = s_pend.row;
                e.value = s_pend.value;
                snprintf(e.rule, sizeof(e.rule), "%s", r.name);
                memcpy(e.text, s_pend.text, sizeof(e.text));
                portENTER_CRITICAL(&s_logMux);
                e.seq = ++s_logSeq;
                s_log[(e.seq - 1) % ALERT_LOG] = e;
                portEXIT_CRITICAL(&s_logMux);
                s_rulePub.publish(s_ruleSt);
            }

            // signalsRenamed could not run (a lock was busy): the next chores pass.
            bool s_renamePending = false;

            void applyFormulas()
            {
                Vehicle::FormulaProblem p;
                if (!s_formulas.apply(s_formulaSet.live(), p))
                    LOGW("car", "formula row %u: %s at %u, that row is off", (unsigned)(p.row + 1),
                         p.e.code ? p.e.code : "?", (unsigned)p.e.pos);
                s_targetsPub.publish(s_formulas.targets());
                rebind();
                refreshVerified();
                // Every row starts afresh: what it reads counts as changed.
                for (uint8_t s = 0; s < Vehicle::SIG_COUNT; ++s) s_changed.set(s);
                if (s_s.signalsRenamed) s_renamePending = !s_s.signalsRenamed();
                LOGI("car", "formulas: %u row(s) running", (unsigned)s_formulas.rows());
            }

            // After a pass's frames: what changed, through the formulas.
            void runFormulas(uint32_t now)
            {
                if (!s_s.state) return;
                Expr::SigSet ch;
                s_s.state->takeChanged(ch);
                for (int i = 0; i < 8; ++i) s_changed.w[i] |= ch.w[i];
                const bool tick = (uint32_t)(now - s_formulaTick) >= FORMULA_TICK_MS;
                if (tick) s_formulaTick = now;
                s_formulas.step(*s_s.state, s_changed, now, tick);
                s_rules.step(*s_s.state, s_changed, now, tick, onFire, nullptr);
                s_changed.clear();
            }

            bool testing(uint8_t sig)
            {
                for (uint8_t i = 0; i < MAX_TESTS; ++i) if (s_tests.sig[i] == sig) return true;
                return false;
            }

            void endTest(uint8_t sig)
            {
                for (uint8_t i = 0; i < MAX_TESTS; ++i) if (s_tests.sig[i] == sig) s_tests.sig[i] = NO_SIG;
            }

            // The signal goes back to its binding: its constant, else CAN.
            void giveBack(uint8_t sig)
            {
                const Vehicle::DecodeTable& t = s_table.live();
                const int k = t.constOf(sig);
                if (k >= 0) s_s.state->pin(sig, t.k[k].value);
                else        s_s.state->unpin(sig);
            }

            void pinConsts()
            {
                const Vehicle::DecodeTable& t = s_table.live();
                for (uint16_t i = 0; i < t.k.size(); ++i)
                    if (!testing(t.k[i].sig)) s_s.state->pin(t.k[i].sig, t.k[i].value);
            }

            void applyCmd(const Cmd& c, uint32_t now)
            {
                Vehicle::State& st = *s_s.state;
                switch (c.op) {
                    case Op::Pin:
                        endTest(c.sig);
                        st.pin(c.sig, c.value);
                        break;
                    case Op::Unpin:
                        endTest(c.sig);
                        giveBack(c.sig);
                        break;
                    case Op::Test: {
                        uint8_t slot = 0;
                        for (uint8_t i = 0; i < MAX_TESTS; ++i) {
                            if (s_tests.sig[i] == c.sig) { slot = i; break; }
                            if (s_tests.sig[slot] == NO_SIG) continue;
                            if (s_tests.sig[i] == NO_SIG ||
                                (int32_t)(s_tests.untilMs[i] - s_tests.untilMs[slot]) < 0) slot = i;
                        }
                        // All taken: the one that ends soonest ends now.
                        if (s_tests.sig[slot] != NO_SIG && s_tests.sig[slot] != c.sig) {
                            const uint8_t old = s_tests.sig[slot];
                            s_tests.sig[slot] = NO_SIG;
                            giveBack(old);
                        }
                        s_tests.sig[slot] = c.sig;
                        s_tests.untilMs[slot] = now + c.ms;
                        st.pin(c.sig, c.value);
                        break;
                    }
                    case Op::Fire:
                        // A gesture the keys task saw: its "only if" and pause decide.
                        if (c.gen != s_ruleSet.live().gen) {
                            LOGI("rule", "gesture for row %u of an older rule set: dropped", (unsigned)(c.row + 1));
                            return;
                        }
                        if (s_rules.gestureFire(c.row, now)) performRow(c.row, false);
                        return;
                    case Op::Try:
                        performRow(c.row, true);
                        return;
                    case Op::TyreCal:
                        s_itpms.calibrate();
                        LOGI("tyre", "calibration asked: %u s of straight, steady driving above 40 km/h",
                             (unsigned)(Vehicle::Itpms::CAL_BLOCKS * Vehicle::Itpms::BLOCK * Vehicle::Itpms::WIN / 50));
                        return;
                    case Op::TyreSwap:
                        s_itpms.swapSides();
                        return;
                }
                s_testsPub.publish(s_tests);
                refreshVerified();
            }

            void expireTests(uint32_t now)
            {
                bool changed = false;
                for (uint8_t i = 0; i < MAX_TESTS; ++i) {
                    if (s_tests.sig[i] == NO_SIG || (int32_t)(s_tests.untilMs[i] - now) > 0) continue;
                    const uint8_t sig = s_tests.sig[i];
                    s_tests.sig[i] = NO_SIG;
                    giveBack(sig);
                    changed = true;
                }
                if (changed) s_testsPub.publish(s_tests);
                if (changed) refreshVerified();
            }

            // A new table is live: CanDecode reads it in place, the constants
            // that went are unpinned and the new ones pinned.
            void applyTable()
            {
                const Vehicle::DecodeTable& t = s_table.live();
                if (!s_decode.load(t.row.data(), t.row.size())) {
                    // load() refused: nothing decodes (it holds no rows then).
                    LOGI("car", "decode map REFUSED by CanDecode: no signals decoded");
                }
                // A row or a constant wins over a formula and Derived's math.
                rebind();
                if (!s_s.state) { refreshVerified(); return; }
                for (uint8_t i = 0; i < s_nConst; ++i)
                    if (t.constOf(s_constSig[i]) < 0 && !testing(s_constSig[i]))
                        s_s.state->unpin(s_constSig[i]);
                s_nConst = (uint8_t)t.k.size();
                for (uint16_t i = 0; i < t.k.size(); ++i) s_constSig[i] = t.k[i].sig;
                pinConsts();
                refreshVerified();
            }

            // The owner's chores between frames: commands, a staged table,
            // tests running out, the alert rules.
            void chores(uint32_t now)
            {
                if (!s_s.state) return;
                Cmd c;
                while (s_cmd && xQueueReceive(s_cmd, &c, 0) == pdTRUE) applyCmd(c, now);
                if (s_table.applyIfDirty()) applyTable();
                if (s_renamePending && s_s.signalsRenamed && s_s.signalsRenamed()) s_renamePending = false;
                if (s_formulaSet.applyIfDirty()) applyFormulas();
                if (s_ruleSet.applyIfDirty()) applyRules();
                expireTests(now);
                popups(now);
            }

            void post(const Cmd& c)
            {
                if (!s_s.state) return;
                // No task: the loop drains the queue (service()), so State
                // keeps one writer.
                if (!s_cmd || xQueueSend(s_cmd, &c, 0) != pdTRUE) {
                    s_cmdDrops.fetch_add(1, std::memory_order_relaxed);
                    return;
                }
                if (s_task) xTaskNotifyGive(s_task);
            }

            Vehicle::DecodeTable* newTable(bool psram)
            {
                void* m = psram ? PsHeap::malloc(sizeof(Vehicle::DecodeTable))
                                : heap_caps_malloc(sizeof(Vehicle::DecodeTable), MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
                configASSERT(m);   // setup: there is no running without it
                return new (m) Vehicle::DecodeTable();
            }

            // The car file's table, else the factory's. Setup only.
            void loadTable(const Vehicle::DecodeTable* from, const char* fromName)
            {
                const bool ps = psramFound();
                s_table.place(newTable(ps), newTable(ps));
                s_table.edit([&](Vehicle::DecodeTable& t) {
                    if (from) t = *from;
                    else      t.factory();
                });
                s_table.applyIfDirty();
                applyTable();
                const Vehicle::DecodeTable& t = s_table.live();
                LOGI("car", "decode map: %s, %u rows, %u constants, in %s", from ? fromName : "factory",
                               (unsigned)t.row.size(), (unsigned)t.k.size(), ps ? "PSRAM" : "DRAM");
            }

            void frame(const Frame& f, uint32_t now)
            {
                if (s_s.state && s_decode.apply(f, *s_s.state, now)) {
                    s_derived.setReminderSpeeds(s_rmLights, s_rmBrake);
                    if (s_gearDirty) {
                        Vehicle::Derived::Gears gs;
                        portENTER_CRITICAL(&s_gearMux);
                        for (int i = 0; i < 6; ++i) gs.ratio[i] = s_gearSet[i];
                        s_gearDirty = false;
                        portEXIT_CRITICAL(&s_gearMux);
                        s_derived.setGears(gs);
                    }
                    s_derived.update(*s_s.state, now);
                    Vehicle::Itpms::Cfg tc;
                    tc.thr = s_tyThr; tc.barF = s_tyBarF; tc.barR = s_tyBarR;
                    s_itpms.setCfg(tc);
                    s_itpms.update(*s_s.state, now, s_derived);
                    tyreKeep();
                    learn(*s_s.state, now);
                    odoKeep(now);
                    svcKeep();
                }
#if FEATURE_DIAG
                CarDiag::frame(f, now);      // the climate's reply, and the bus is alive
#endif
                if (s_s.tap) s_s.tap(f);
                if (s_s.sniffer) {
                    // 11-bit and 29-bit ids apart: bit 31 marks
                    // an extended one in the table.
                    const uint32_t id = f.extended ? (f.id | 0x80000000u) : f.id;
                    s_s.sniffer->ingest(id, f.data, f.len, now);
                }
#if FEATURE_CAPTURE
                Capture::push(f, Capture::CAR, millis());
#endif
            }

            void publish(uint32_t)
            {
                Stats s;
                s.frames        = s_frames;
                s.fps           = s_fps;
                s.drainMax      = s_drainMax;
                s.decodeHits    = s_decode.hits();
                s.decodeUnknown = s_decode.unknown();
                s.decodeShort   = s_decode.short_();
                s.cmdDrops      = s_cmdDrops.load(std::memory_order_relaxed);
                s.busyMaxUs     = s_busyMaxUs;
                for (uint8_t i = 0; i < s_s.n; ++i) s.srcDropped += s_s.src[i]->stats().dropped;
                s.sources       = s_s.n;
                s_stats.publish(s);
                s_tyrePub.publish(s_itpms.view());
            }

            void logWindow()
            {
                // fps = frames in the last second; drainMax = most frames one
                // wake took from one source (64 = it had to come back); decode
                // = frames matched/unmatched by the table; busyMax = the
                // longest wake. Then each source: frames/dropped.
                char src[96];
                int n = 0;
                src[0] = '\0';
                for (uint8_t i = 0; i < s_s.n && n < (int)sizeof(src) - 1; ++i) {
                    const IVehicleSource::Stats st = s_s.src[i]->stats();
                    n += snprintf(src + n, sizeof(src) - n, "%s%s=%lu/%lu", i ? " " : "",
                                  s_s.src[i]->name(), (unsigned long)st.frames,
                                  (unsigned long)st.dropped);
                }
                LOGS("car", "fps=%lu frames=%lu drainMax=%lu decode=%lu/%lu short=%lu "
                               "busyMax=%luus cmdDrops=%lu paced=%lu src %s",
                               (unsigned long)s_fps, (unsigned long)s_frames,
                               (unsigned long)s_drainMax, (unsigned long)s_decode.hits(),
                               (unsigned long)s_decode.unknown(), (unsigned long)s_decode.short_(),
                               (unsigned long)s_busyMaxUs,
                               (unsigned long)s_cmdDrops.load(std::memory_order_relaxed),
                               (unsigned long)s_paced, src);
                s_drainMax = 0;
                s_busyMaxUs = 0;
                driveLine();
                tyreLine();
                learnLog(millis());
            }

            void run(void*)
            {
                // The sources' hardware becomes this task's here.
                bool polled = false;
                for (uint8_t i = 0; i < s_s.n; ++i) {
                    s_s.src[i]->begin();
                    if (!s_s.src[i]->notifies()) polled = true;
                }
                const TickType_t idle = pdMS_TO_TICKS(polled ? 2 : 20);
                odoRestore(millis());
                uint32_t publishAt = millis(), logAt = publishAt, fpsAt = publishAt;
                bool more = false;
                uint8_t busyRun = 0;
                // The bus heard, then silent for BUS_SILENT_MS: its values are
                // no longer the car's (key off, a connector, a rate search).
                uint32_t heardAt = 0;
                bool heard = false;

                for (;;) {
                    // A source that filled its 64 comes straight back, after
                    // anything else at this priority has had a turn.
                    // A bus that fills every pass (a babbling node) must not
                    // starve what runs below this task (httpd, net_svc, the
                    // log): after BUSY_PASSES in a row, one tick of sleep.
                    if (!more) { busyRun = 0; ulTaskNotifyTake(pdTRUE, idle); }
                    else if (++busyRun >= BUSY_PASSES) { busyRun = 0; ++s_paced; vTaskDelay(1); }
                    else taskYIELD();

                    const uint32_t t0 = micros();
                    const uint32_t now = millis();

                    chores(now);
                    // A web reset/baseline lands here when no frame arrives.
                    if (s_s.sniffer) s_s.sniffer->applyRequests();

                    more = false;
                    for (uint8_t i = 0; i < s_s.n; ++i) {
                        IVehicleSource* src = s_s.src[i];
                        src->service(now);
                        const size_t got = src->drain(s_buf, DRAIN_MAX, now);
                        for (size_t k = 0; k < got; ++k) frame(s_buf[k], now);
                        s_frames += (uint32_t)got;
                        s_fpsCount += (uint32_t)got;
                        if (got > s_drainMax) s_drainMax = (uint32_t)got;
                        if (got >= DRAIN_MAX) more = true;
                        if (got) { heard = true; heardAt = now; }

                        // A rate found (or set): the recorder's file header says it.
                        const uint32_t bps = src->bitrate();
                        if (bps && bps != s_rate[i]) {
                            s_rate[i] = bps;
#if FEATURE_CAPTURE
                            Capture::setBitrate(Capture::CAR, bps);
#endif
                        }
                    }

                    if (heard && (uint32_t)(now - heardAt) >= BUS_SILENT_MS && s_s.state) {
                        heard = false;
                        s_s.state->busSilent(now);
                        LOGI("car", "bus silent for %u s: speed and rpm 0, the other car values dropped",
                             (unsigned)(BUS_SILENT_MS / 1000));
                    }
                    runFormulas(now);            // after the frames: their values are in
#if FEATURE_DIAG
                    CarDiag::loop(now);          // after the frames: their replies are in
#endif
                    if ((uint32_t)(now - fpsAt) >= 1000) {
                        boardSignals(now);
                        fpsAt = now;
                        s_fps = s_fpsCount;
                        s_fpsCount = 0;
                    }
                    const uint32_t busy = micros() - t0;
                    if (busy > s_busyMaxUs) s_busyMaxUs = busy;
                    if ((uint32_t)(now - publishAt) >= PUBLISH_MS) {
                        publishAt = now;
                        publish(now);
                    }
                    if ((uint32_t)(now - logAt) >= LOG_MS) {
                        logAt = now;
                        logWindow();
                    }
                    Tasks::beat(s_id, busy);
                }
            }
        }

        void begin(const Setup& s)
        {
            s_s = s;
            if (s_s.n > MAX_SOURCES) s_s.n = MAX_SOURCES;
            s_cmd = xQueueCreateStatic(CMD_DEPTH, sizeof(Cmd), s_cmdStore, &s_cmdBuf);
            loadTable(s.decode, s.decodeFrom);
            {
                Vehicle::FormulaSet fs;
                if (s.formulas) fs = *s.formulas;
                else            fs.factory();
                s_formulaSet.init(fs);
                applyFormulas();
            }
            {
                Vehicle::RuleSet rs;
                if (s.rules) rs = *s.rules;
                else         rs.factory();
                s_ruleSet.init(rs);
                applyRules();
            }
            if (s_s.sniffer) {
                // Off where the capture recorder is the tool (T-2CAN): a busy car
                // bus then costs no table search per frame. /api/can/sniff.
                s_s.sniffer->setEnabled(!FEATURE_CAN2);
            }
        }

        void start()
        {
            // With no source too: the commands, the staged maps and the test
            // expiry are this task's in every build (State has one writer).
            // Critical: a hung car task is a frozen State, sent on to the head
            // unit as if it were current.
            TaskSpec spec;
            spec.name     = "car";
            spec.fn       = run;
            spec.stack    = Plan::CAR_STACK;
            spec.prio     = Plan::CAR_PRIO;
            spec.core     = Plan::CAR_CORE;
            spec.critical = true;
            spec.idOut    = &s_id;
            s_task = spawn(spec);
            LOGI("car", "task: %u source(s), %u decode rows", (unsigned)s_s.n,
                           (unsigned)s_decode.rows());
        }

        TaskHandle_t task()    { return s_task; }

        uint8_t gearPeaks(uint16_t* ratio, uint32_t* secs, uint8_t max) { return peaks(ratio, secs, max); }

        void setGears(const uint16_t ratio[6])
        {
            portENTER_CRITICAL(&s_gearMux);
            const bool same = !memcmp(s_gearSet, ratio, sizeof(s_gearSet));
            if (!same) {
                memcpy(s_gearSet, ratio, sizeof(s_gearSet));
                s_gearDirty = true;
            }
            portEXIT_CRITICAL(&s_gearMux);
        }

        void setReminderSpeeds(uint8_t lightsKmh, uint8_t brakeKmh)
        {
            s_rmLights = lightsKmh;
            s_rmBrake = brakeKmh;
        }

        void setTyres(uint8_t thr, uint8_t barFront, uint8_t barRear)
        {
            s_tyThr = thr;
            s_tyBarF = barFront;
            s_tyBarR = barRear;
        }

        Vehicle::Itpms::View tyres() { return s_tyrePub.read(); }
        void tyresCalibrate() { Cmd c; c.op = Op::TyreCal; post(c); }
        void tyresSwapped()   { Cmd c; c.op = Op::TyreSwap; post(c); }

        void pin(uint8_t sig, int32_t value)
        {
            Cmd c;
            c.op = Op::Pin;
            c.sig = sig;
            c.value = value;
            post(c);
        }

        void unpin(uint8_t sig)
        {
            Cmd c;
            c.op = Op::Unpin;
            c.sig = sig;
            post(c);
        }

        void store()
        {
            static uint32_t seen = 0;
            static Keep     w;          // what NVS holds, as far as this task knows
            if (s_keep.seq() == seen) return;
            Keep k;
            seen = s_keep.read(k);
            if (k.restored) { w = k; return; }
            Preferences p;
            p.begin("odo", false);
            if (k.km > 0 && k.km != w.km) p.putUInt("km", (uint32_t)k.km);
            if (k.kmC > 0 && k.kmC != w.kmC) p.putUInt("kmC", (uint32_t)k.kmC);
            if (!(k.svc == w.svc)) {
                p.putBool("svK", k.svc.known);
                p.putInt("svB", k.svc.base);
                p.putInt("svO", k.svc.odo);
                p.putInt("svS", k.svc.step);
            }
            if (!(k.tyre == w.tyre)) {
                p.putBool("tyK", k.tyre.known);
                p.putInt("ty0", k.tyre.ppm[0]);
                p.putInt("ty1", k.tyre.ppm[1]);
                p.putInt("ty2", k.tyre.ppm[2]);
                p.putInt("ty3", k.tyre.ppm[3]);
            }
            p.end();
            w = k;
        }

        void test(uint8_t sig, int32_t value, uint32_t forMs)
        {
            Cmd c;
            c.op = Op::Test;
            c.sig = sig;
            c.value = value;
            c.ms = forMs;
            post(c);
        }

        uint32_t testLeftMs(uint8_t sig, uint32_t nowMs)
        {
            const Tests t = s_testsPub.read();
            for (uint8_t i = 0; i < MAX_TESTS; ++i) {
                if (t.sig[i] != sig) continue;
                const int32_t left = (int32_t)(t.untilMs[i] - nowMs);
                return left > 0 ? (uint32_t)left : 0;
            }
            return 0;
        }

        Staged<Vehicle::DecodeTable, true>& decodeTable() { return s_table; }

        Stats stats() { return s_stats.read(); }
        Staged<Vehicle::FormulaSet>& formulaSet() { return s_formulaSet; }
        Expr::SigSet formulaTargets() { return s_targetsPub.read(); }
        Staged<Vehicle::RuleSet>& ruleSet() { return s_ruleSet; }
        RuleStats ruleStats() { return s_rulePub.read(); }
        bool ruleLive(uint16_t row, Vehicle::Rules::Live& out) { return s_rules.live(row, out); }
        void fireRule(uint16_t row, uint16_t gen) { Cmd c; c.op = Op::Fire; c.row = row; c.gen = gen; post(c); }
        void testRule(uint16_t row) { Cmd c; c.op = Op::Try;  c.row = row; post(c); }

        void injectAlert(const char* rule, int32_t value, const char* text)
        {
            AlertEntry e;
            e.ms = millis();
            snprintf(e.rule, sizeof(e.rule), "%s", rule ? rule : "");
            e.row = 0xFFFF;                // no rule: a test
            e.value = value;
            snprintf(e.text, sizeof(e.text), "%s", text ? text : "");
            portENTER_CRITICAL(&s_logMux);
            e.seq = ++s_logSeq;
            s_log[(e.seq - 1) % ALERT_LOG] = e;
            portEXIT_CRITICAL(&s_logMux);
            LOGI("rule", "test for the apps: %s", e.text);
        }

        uint8_t alertsSince(uint32_t since, AlertEntry* out, uint8_t cap, uint32_t& last)
        {
            uint8_t n = 0;
            portENTER_CRITICAL(&s_logMux);
            last = s_logSeq;
            const uint32_t oldest = s_logSeq > ALERT_LOG ? s_logSeq - ALERT_LOG + 1 : 1;
            for (uint32_t q = since + 1 < oldest ? oldest : since + 1; q <= s_logSeq && n < cap; ++q)
                out[n++] = s_log[(q - 1) % ALERT_LOG];
            portEXIT_CRITICAL(&s_logMux);
            return n;
        }
    }
}
