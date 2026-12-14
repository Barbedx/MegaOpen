#pragma once
#include "../vehicle/DecodeTable.h"
#include "../proto/canbox/FieldMap.h"
#include "../vehicle/Formulas.h"
#include "../vehicle/Rules.h"
#include "../diag/DdtWatch.h"

// The car's configuration, built into the image (docs/design/megaopen-2.0.md
// §14, decision 7): the decode rows (vehicle/decode_defaults.inc), the
// formulas, the rules and the DDT watch rows are the factory tables, the head
// unit's field map the protocol's own (no override). A change is a rebuild
// and a flash from the tablet; nothing is read from or written to flash at
// start. Called by setup() (main.cpp) and the tasks that build their tables
// from it (HuLink, KeyPath).
namespace CarDefaults
{
    inline void decode(Vehicle::DecodeTable& t) { t.factory(); }
    inline void fields(Canbox::FieldMap& m) { m.clearAll(); }
    inline void formulas(Vehicle::FormulaSet& set) { set.factory(); }
    inline void rules(Vehicle::RuleSet& set) { set.factory(); }
    inline void watch(Diag::Ddt::RowSet& set) { set.factory(); }
}
