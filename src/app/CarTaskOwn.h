#pragma once
#include "CarTask.h"
#include "freertos/FreeRTOS.h"
#include "../vehicle/Derived.h"
#include "../vehicle/Rules.h"
#include "../vehicle/Expr.h"
#include "../utils/Staged.h"

// The car task's own state and steps, shared by its files: CarTask.cpp (the
// task, the decode, the formulas, the commands), CarRules.cpp (the rules and
// their popups), CarKeep.cpp (the odometer and the service edge in NVS),
// CarLearn.cpp (the gear learner). One task owns all of it; nothing here is
// for another task (they use CarTask.h).
namespace App
{
    namespace Car
    {
        namespace Own
        {
            extern Setup             s_s;
            extern Vehicle::Derived  s_derived;
            extern portMUX_TYPE      s_gearMux;
            extern uint16_t          s_gearSet[6];
            // What changed since the formulas and the rules last ran.
            extern Expr::SigSet      s_changed;

            // CarLearn.cpp
            void    learn(const Vehicle::State& st, uint32_t now);
            uint8_t peaks(uint16_t* ratio, uint32_t* secs, uint8_t max);
            void    learnLog(uint32_t now);

            // CarKeep.cpp
            void odoRestore(uint32_t now);
            void odoReseed(uint32_t now);   // after State::busSilent
            void odoKeep(uint32_t now);
            void svcKeep();

            // CarRules.cpp
            extern Staged<Vehicle::RuleSet> s_ruleSet;
            extern Vehicle::Rules           s_rules;
            void performRow(uint16_t row, bool test);
            void onFire(uint16_t row, void*);
            void applyRules();
            void popups(uint32_t now);
        }
    }
}
