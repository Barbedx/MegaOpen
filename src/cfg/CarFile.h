#pragma once
#include <stddef.h>
#include <stdint.h>
#include <ArduinoJson.h>
#include "../vehicle/DecodeTable.h"
#include "../proto/canbox/FieldMap.h"
#include "../proto/canbox/Protocol.h"
#include "../vehicle/Formulas.h"
#include "../vehicle/Rules.h"
#include "../diag/DdtWatch.h"

// The car's configuration as one JSON document (docs/design/rules.md, slice 1):
// what /cfg/car.json in LittleFS holds (CarStore) and what a settings file
// carries (/api/config). Every reference to a signal is its NAME, so a
// firmware that adds, removes or reorders signals reads the same file; a row
// whose name this firmware does not know is skipped and counted, never
// guessed at.
//
//   {"v":1,
//    "decode":{"rows":[{"sig":"speed","can":{...DecodeJson::canJson...}}],
//              "consts":[{"sig":"batt_v","value":1250}]},
//    "hu":{"raise112":{"fields":[{"field":"range","from":"sig","src":"range_calc",
//                                 "mul":1,"div":1,"add":0}]}},
//    "formulas":[{"name":"fuel_pct","f":"fuel_level * 100 / 60","unit":"",
//                 "dec":0,"bool":false,"on":true}],
//    "rules":[{"name":"fuel_low","on":true,"when":"rises(fuel_low)","pause":300,
//              "do":[{"effect":"popup","arg":""}]},
//             {"name":"source","on":true,"gesture":{"trigger":"combo","keys":["VolUp","VolDown"],
//              "swallow":true},"when":"","pause":0,"do":[{"effect":"key","codeHex":"07"}]}]}
//
// No `decode`: the factory table (decode_defaults.inc). Field maps are kept
// per protocol: another protocol's entry is left as it is.
//
// Portable: env:native tests it (test_carfile).
namespace CarFile
{
    // 2 (audit step 6b): the formulas hold the driving reminders.
    // 3 (1.12.17): the low-fuel rule waits for a steady lamp (RuleSet::FUEL_LOW_WHEN).
    // 4 (2.0): a saved rule set gains the door rule (RuleSet::doorOpen).
    // 5 (2.0.3): the handbrake reminder warns on the gas, not on a gear (#447).
    constexpr int VERSION = 5;

    // ---- an older file brought up to VERSION -----------------------------------
    // Before 2, the driving reminders were C++ (Derived) with their speeds in
    // NVS; a saved `formulas` set lacks their rows. Adds the missing ones from
    // these speeds (km/h, 0 = off, -1 = the factory's): into `formulas` when
    // the file has it; with none (the factory set), only for a speed that is
    // not the factory's, as the whole factory set. Before 3, the low-fuel rule
    // as the factory wrote it (`rises(fuel_low)`) takes RuleSet::FUEL_LOW_WHEN
    // and, with the factory's 300 s, FUEL_LOW_PAUSE_S; a rule the owner changed
    // is left alone. Before 4, a saved `rules` set without a row named
    // door_open gains RuleSet::doorOpen(). Before 5, a saved drive_handbrake
    // row whose formula is the one the factory wrote (#317's, a gear going
    // in) takes FormulaSet::handbrake() at its speed; one the owner changed
    // is left alone. Sets "v". True: changed.
    bool upgrade(JsonObject car, int16_t lightsKmh, int16_t brakeKmh);

    // ---- the decode table ---------------------------------------------------
    // The file keeps the owner's differences from the factory, by signal:
    // `rows` and `consts` replace the factory's binding of their signals,
    // `off` drops it; a signal not named takes the factory's.
    void putDecode(JsonObject car, const Vehicle::DecodeTable& t);
    // `car["decode"]` over the factory table into `t`. nullptr = read, with
    // `skipped` names this firmware does not know; "decode: missing" = no
    // section (`t` the factory's); else why, `t` empty.
    const char* getDecode(JsonObjectConst car, Vehicle::DecodeTable& t, uint16_t& skipped);

    // ---- a protocol's field map -------------------------------------------------
    void putFields(JsonObject car, const Canbox::Protocol& p, const Canbox::FieldMap& m);
    // Absent: an empty map. nullptr = read (unknown fields or sources skipped
    // and counted); else why, `m` empty.
    const char* getFields(JsonObjectConst car, const Canbox::Protocol& p, Canbox::FieldMap& m, uint16_t& skipped);

    // ---- the formulas (Vehicle::FormulaSet) --------------------------------------
    void putFormulas(JsonObject car, const Vehicle::FormulaSet& set);
    // `car["formulas"]`, as written; checked by the caller (Formulas::check).
    // nullptr = read; "formulas: missing" = none (the caller's factory set).
    const char* getFormulas(JsonObjectConst car, Vehicle::FormulaSet& set);
    // One row both ways, for /api/formulas too.
    void        formulaRowTo(JsonObject o, const Vehicle::FormulaRow& r);
    const char* formulaRowFrom(JsonObjectConst o, Vehicle::FormulaRow& r);

    // ---- the rules (Vehicle::RuleSet) ---------------------------------------------
    void putRules(JsonObject car, const Vehicle::RuleSet& set);
    // `car["rules"]`, as written; checked by the caller (Rules::check).
    // nullptr = read; "rules: missing" = none (the caller's factory set).
    const char* getRules(JsonObjectConst car, Vehicle::RuleSet& set);
    // One row both ways, for /api/rules too. An action: {effect, and the field
    // Keys::EFFECTS[].field names: action | codeHex | codeHex+data | arg}.
    void        ruleRowTo(JsonObject o, const Vehicle::RuleRow& r);
    const char* ruleRowFrom(JsonObjectConst o, Vehicle::RuleRow& r);

    // ---- the DDT watch (Diag::Ddt, CAN architecture step 9) -----------------------
    // `car["watch"]`: [{"tx":"7E0","req":"21A0","ms":1000,"byte":3,"bit":0,
    // "len":16,"signed":false,"mul":1,"div":100,"add":0,"name":"ddt_batt",
    // "unit":"V","dec":2}], at most Diag::Ddt::ROWS.
    void        putWatch(JsonObject car, const Diag::Ddt::RowSet& set);
    // nullptr = read; "watch: missing" = none; else why, the set empty.
    const char* getWatch(JsonObjectConst car, Diag::Ddt::RowSet& set);
    void        watchRowTo(JsonObject o, const Diag::Ddt::Row& r);
    const char* watchRowFrom(JsonObjectConst o, Diag::Ddt::Row& r);

    // ---- one field rule, as /api/hu/fields and the file write it ----------------
    // {"from":"own"|"sig"|"k"|"off","src","mul","div","add"}; the length written.
    int ruleJson(char* b, size_t cap, const Canbox::FieldRule& r);
    // The same back, for field `field`. `from` "auto" = no rule (`clear` set).
    // nullptr = ok, else why (an e.<code> with its key: "src: param").
    const char* ruleFrom(JsonObjectConst o, uint8_t field, Canbox::FieldRule& r, bool& clear);
}
