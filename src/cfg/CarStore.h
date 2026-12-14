#pragma once
#include "../vehicle/DecodeTable.h"
#include "../proto/canbox/FieldMap.h"
#include "../proto/canbox/Protocol.h"
#include "../vehicle/Formulas.h"
#include "../vehicle/Rules.h"
#include "../diag/DdtWatch.h"

// The car's configuration on the board: /cfg/car.json in LittleFS (CarFile's
// document, by signal NAME), held in PSRAM while the board runs. NVS is 20 kB
// and keeps the small board settings only (Cfg::Config).
//
// Setup reads it once (begin, then load*); httpd writes it (save*), each save
// rewritten whole through /cfg/car.tmp, so a power cut leaves the old file or
// the new one, never half of one. One writer at a time (a mutex).
namespace CarStore
{
    // After the flash log mounted LittleFS (LogFile::begin). No file yet: a
    // new one, every part the factory's.
    // The reminders' speeds a settings migration carried (Migrations::Carry,
    // -1 = none) for an older file's upgrade (CarFile::upgrade).
    void begin(int16_t lightsKmh = -1, int16_t brakeKmh = -1);
    // Whether the file is the configuration's home on this boot (LittleFS
    // mounted, the document in memory). False: saves fail, loads are factory.
    bool ready();

    // The file's decode table, else the factory's. `from`: "file" or "factory".
    void loadDecode(Vehicle::DecodeTable& t, const char*& from);
    // The protocol's field map from the file; none = empty.
    void loadFields(const Canbox::Protocol& p, Canbox::FieldMap& m);

    // Into the document and the file. False: not written (no file system,
    // flash full, no memory); the running board has the change all the same.
    bool saveDecode(const Vehicle::DecodeTable& t);
    // Back to the factory table: the file's `decode` (the owner's differences) is dropped.
    bool factoryDecode();
    bool saveFields(const Canbox::Protocol& p, const Canbox::FieldMap& m);

    // The formulas; none in the file = the factory set (FormulaSet::factory).
    void loadFormulas(Vehicle::FormulaSet& set);
    bool saveFormulas(const Vehicle::FormulaSet& set);
    // Back to the factory set: the file's `formulas` is dropped.
    bool factoryFormulas();

    // ---- for the copy on GitHub (net/CfgSync.h) -------------------------------
    // The document as indented text, NUL-terminated, in a PsHeap block the
    // caller frees (heap_caps_free); `n` its length. nullptr: not ready, busy
    // or no memory. Indented: the copy is read and edited by a person.
    char* text(size_t& n);
    // The file as it is now, copied to /cfg/car.prev (before a copy from
    // GitHub replaces it). False: not written.
    bool backup();
    // Called after every write of the file, on the writer's task.
    void onSaved(void (*fn)());

    // The DDT watch's rows; none in the file = none.
    void loadWatch(Diag::Ddt::RowSet& set);
    bool saveWatch(const Diag::Ddt::RowSet& set);

    // The rules; none in the file = the factory set (RuleSet::factory).
    void loadRules(Vehicle::RuleSet& set);
    bool saveRules(const Vehicle::RuleSet& set);
    // Back to the factory set: the file's `rules` is dropped.
    bool factoryRules();
}
