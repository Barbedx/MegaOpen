#pragma once
#include <stddef.h>
#include <stdint.h>
#include "CanDecode.h"
#include "../utils/UiList.h"
#include "../utils/PsArray.h"

// The decode map: what the car task loads into CanDecode (staged, no reboot).
// Portable and native-tested (test_decode).
//
// A signal is bound one of three ways:
//   can    one or more CanDecode rows (the extraction in CanDecode.h);
//   const  a fixed value, applied as a pin (State: a pin wins over CAN);
//   off    neither: the emitter stays silent about it.
// decode_defaults.inc is the factory content (factory(), cfg/CarDefaults.h).
namespace Vehicle
{
    // /api/map rows' `src`.
    inline constexpr UiName MAP_SRC[] = {{"can", "CAN A"}, {"const", nullptr}, {"off", nullptr}};
    enum MapSrc : uint8_t { SRC_CAN = 0, SRC_CONST, SRC_OFF };

    struct DecodeConst {
        uint8_t sig;
        int32_t value;
    };

    struct DecodeTable {
        // Sanity caps, not sizes: the arrays grow as a car needs (PsArray,
        // in PSRAM).
        static constexpr uint16_t MAX_ROWS   = CanDecode::MAX_ROWS;   // 512
        static constexpr uint16_t MAX_CONSTS = 128;

        PsArray<DecodeRow>   row;   // sorted by id (CanDecode needs it)
        PsArray<DecodeConst> k;

        // decode_defaults.inc, no constants.
        void factory();
        // The first row / the constant bound to `sig`, or -1.
        int rowOf(uint8_t sig) const;
        int constOf(uint8_t sig) const;
        // Bound to CAN, and every row binding it is measured (no
        // DF_HYPOTHESIS): what Vehicle::verified() reports, pins aside.
        bool measured(uint8_t sig) const;
        // decode_defaults.inc binds `sig` and has measured it: a ✓ there is
        // the factory's, not one to take back.
        static bool factoryMeasured(uint8_t sig);
    };

    // The `can` object of /api/map: as the reply writes it.
    namespace DecodeJson
    {
        // {"id":"0x354","byte":0,"len":2,"shift":0,"mask":"FFFF","mul":1,
        //  "div":1,"add":0,"le":false,"signed":false,"hyp":true,"latch":false,
        //  "key":false,"state2":0,"holdMs":0}: the whole row but its signal;
        // the length written. `hyp`: not measured in the car (DF_HYPOTHESIS);
        // state2 0 none, 1 DF_STATE2, 2 with DF_STATE2_INV.
        int canJson(char* b, size_t cap, const DecodeRow& r);
    }
}
