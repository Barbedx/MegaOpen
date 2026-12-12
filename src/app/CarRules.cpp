#include "../Features.h"
#include "CarTask.h"
#include "CarTaskOwn.h"
#include <string.h>
#include "../utils/LogBus.h"
#include "../utils/Snapshot.h"

// The car task's rules (App::Car, CarTask.cpp runs them after the formulas):
// the staged set, its popup (one pending, newest wins) and the ring of the
// popups shown, which the apps read (alertsSince).
namespace App
{
    namespace Car
    {
        namespace Own
        {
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
        }

        using namespace Own;

        Staged<Vehicle::RuleSet>& ruleSet() { return s_ruleSet; }
        RuleStats ruleStats() { return s_rulePub.read(); }
        bool ruleLive(uint16_t row, Vehicle::Rules::Live& out) { return s_rules.live(row, out); }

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

        uint32_t alertsReplayFrom(uint32_t maxAgeMs)
        {
            const uint32_t now = millis();
            portENTER_CRITICAL(&s_logMux);
            uint32_t mark = s_logSeq;
            const uint32_t oldest = s_logSeq > ALERT_LOG ? s_logSeq - ALERT_LOG + 1 : 1;
            for (uint32_t q = oldest; q <= s_logSeq; ++q)
                if (now - s_log[(q - 1) % ALERT_LOG].ms < maxAgeMs) { mark = q - 1; break; }
            portEXIT_CRITICAL(&s_logMux);
            return mark;
        }

        void alertJson(JsonObject o, const AlertEntry& e, uint32_t now)
        {
            o["seq"]   = e.seq;
            o["agoMs"] = now - e.ms;
            o["sig"]   = e.rule;                 // the rule's name: the app's phrase key
            o["rule"]  = e.row == 0xFFFF ? -1 : (int)e.row;
            o["value"] = e.value;
            o["text"]  = e.text;
        }
    }
}
