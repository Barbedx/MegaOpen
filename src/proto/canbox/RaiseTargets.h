#pragma once
#include <stdint.h>
#include "Rav4Emitter.h"
#include "Protocol.h"   // TargetView, NO_MSG

// Every field the RAV4 profile can carry to the head unit, one row each.
// GET /api/map shows each row's binding and value.
//
// A row names its Vehicle::Sig and the Rav4Emitter message that carries it;
// name, unit, range and decimals come from the signal's own metadata
// (Signals.cpp), so only the wire command is here.
// ADDING A TOYOTA FUNCTION: a Sig, a builder in Rav4Emitter, and one row here.
namespace Canbox
{
    namespace RaiseTargets
    {
        uint8_t    count();
        TargetView at(uint8_t i);
    }
}
