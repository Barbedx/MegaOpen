#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../../diag/EngStop.h"   // ENG_REQ / ENG_RESP, EngDtc, decodeEngDtc

// The emulator's reference decoders for the climate ECU and the UCH replies
// (1.23.x's src/diag/ClimDiag.*, gone from MegaOpen in 2.0, which reads only
// the engine's stop-frame). test_benchsim checks the emulated ECUs' replies
// against them. Pure (no Arduino).
namespace Diag
{
    constexpr uint32_t CLIM_REQ  = 0x744;
    constexpr uint32_t CLIM_RESP = 0x764;
    constexpr uint32_t UCH_REQ   = 0x745;
    constexpr uint32_t UCH_RESP  = 0x765;

    // `61 C1 ...` as DDT numbers it (byte 1 = 0x61): 4 outside -40 °C,
    // 6 coolant -40 °C, 8 evaporator x0.5 -40 °C, 9 cabin x0.5 -40 °C,
    // 10 sun x3 W/m², 12 battery x0.078 V. false: too short or not 61 C1.
    struct ClimValues {
        int16_t  cabinX10 = 0;      // °C x10
        int16_t  evapX10 = 0;       // °C x10
        int16_t  outsideC = 0;
        int16_t  coolantC = 0;
        uint16_t sunWm2 = 0;
        uint16_t battX100 = 0;      // V x100; 0 when the reply stops before byte 12
    };
    bool decode21C1(const uint8_t* r, uint8_t n, ClimValues& out);

    // `61 90 ...`, "trame déportée LDB vers LDA" in Clim_X84_SERIE: the
    // panel's own state. Not in the DDT file of our software version
    // (Redesign_P0), but the car's ECU answered it on 2026-10-28, in the
    // 10 C0 session: `61 90 0A 00 00 ...` = AUTO, 20.0 °C. DDT's bit 0 is
    // the MSB (21 C2's lamp bits read right only that way): byte 3 bits 7-5
    // recirculation (0 auto, 1 recycle, 2 outside), bits 4-0 the setpoint
    // (x+30)/2 °C; byte 4 high nibble distribution (0 auto, 1 face, 2
    // feet/face, 3 all, 4 feet/screen, 5 screen), low nibble blower (0 auto,
    // 1 stop, 2..9 = 1..8); byte 5 high nibble «voir clair», low nibble the
    // A/C request (0 auto, 1 off, 2 on).
    struct Clim2190 {
        uint8_t  recirc = 0, dist = 0, blower = 0, ac = 0, clear = 0;
        uint16_t setX10 = 0;        // °C x10
    };
    bool decode2190(const uint8_t* r, uint8_t n, Clim2190& out);

    // `61 14 ...` from the UCH (Trame 14, the generic faults). Bytes as pyren
    // and DDT count them: byte 1 = 0x61, so byte k is r[k - 1]. pyren's bits
    // are MSB-first (b6.1 = 0x40); DDT's table gives the same masks counted
    // from the LSB (6.6 = 0x40).
    //   byte 6, present: 0x40 right open/short to earth (DF012 CO.0),
    //   0x80 right lamp out (DF012 1.DEF), 0x08 left open/short (DF013 CO.0),
    //   0x10 left lamp out (DF013 1.DEF);
    //   byte 22, stored: 0x40 right open/short, 0x08 left open/short.
    // false: too short or not 61 14.
    struct Indicators {
        bool rightOpen = false, rightLamp = false, leftOpen = false, leftLamp = false;   // now
        bool rightOpenStored = false, leftOpenStored = false;                          // memorised
        uint8_t b6 = 0, b22 = 0;   // the two bytes as they came
    };
    bool decode2114(const uint8_t* r, uint8_t n, Indicators& out);

    // `61 15 ...` (Trame 15): bytes 3-4 the left indicator current, 5-6 the
    // right, big-endian raw counts (DDT gives no unit). false: too short.
    bool decode2115(const uint8_t* r, uint8_t n, uint16_t& left, uint16_t& right);
}
