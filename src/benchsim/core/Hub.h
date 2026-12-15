#pragma once
#include "Bench.h"
#include "CarSim.h"
#include "Ecu.h"
#include "PanelSim.h"

// Everything the emulator plays, and its command line (docs/design/benchsim.md):
//   mode drive|replay|silent        the car's broadcast (replay: frames come from `f`)
//   f <id> <hex>                    one frame on the car bus (tools/benchsim.py replay)
//   checkinj on|off                 0x181 b5 bit7 + 0x551 b3 bit2, MIL, and P0300/P0301 in 17 FF 00
//   ecu clim|uch|eng|all ok|pending|timeout|negative
//   uch fault none|left|right|both  DF013 / DF012 in 21 14
//   key <load|srcnext|srcprev|volup|voldown|pause|rollup|rolldown> [hold]
//   panel on|off                    the panel emulation
//   trace car|panel on|off          every DUT frame on that bus as a line
//   wiring                          probe again which port faces which bus
//   stats                           one STATS line
namespace Bsim
{
    class Hub {
    public:
        enum class Action : uint8_t { None, Wiring };

        Hub();
        void   begin(uint32_t now);
        void   onCar(const Msg& m, uint32_t now, Port& car, Log& log);
        void   onPanel(const Msg& m, uint32_t now, Port& panel, Log& log);
        void   tick(uint32_t now, Port& car, Port& panel, Log& log);
        Action command(const char* line, uint32_t now, Port& car, Port& panel, Log& log);
        void   stats(Log& log) const;

        CarSim   car;
        Ecu      clim, uch, eng;
        PanelSim panel;
        uint32_t carRx = 0, carUnclaimed = 0, panelRx = 0, replayed = 0, replayRefused = 0;
        bool     traceCar = false;

    private:
        Ecu* ecus_[3];
    };
}
