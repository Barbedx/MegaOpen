#pragma once
// BENCH-ONLY: the CAN wire probe (env:t2can_canprobe on a MegaOpen board,
// env:benchsim on the emulator). Never in a product image, never in a car:
// it transmits on both ports. What it measures, with the controllers' own
// error counters only as a footnote:
//   capture()   the TWAI's RX pin (the transceiver's RXD) sampled with the CPU
//               cycle counter, the TWAI driver off and TX held recessive (or
//               dominant: the contention test); the runs' widths, the idle
//               level, and the frames decoded (src/canprobe/CanWire.h) at each
//               bit time and polarity, with their raw bits;
//   mcp*()      the MCP2518FD: its id/revision and registers over SPI, its
//               oscillator measured against the S3's clock (its time base
//               counter), a listen in ListenOnly or Normal20B with CiTREC and
//               CiBDIAG0/1, and a flood of one-shot frames;
//   twai*()     the S3's TWAI: listen-only, and a flood in NO_ACK mode.
// Lines go to the Say callback, each one self-contained.
#include <stdint.h>

class SPIClass;

namespace CanProbe
{
    using Say = void (*)(const char* line);
    void setSay(Say s);

    // Pins come from Board:: (the T-2CAN's): TWAI RX/TX, the MCP's SPI.
    void capture(const char* tag, bool txDominant, int windows, uint32_t windowUs);
    // The control: our own TWAI sends (NO_ACK) while the pin is sampled.
    void selfCapture(const char* tag);
    // The TX->RX path without a controller: a frame bit-banged on TX, RX compared bit by bit.
    void echo(const char* tag, uint32_t bitNs, uint16_t id);

    void mcpInfo(SPIClass& spi);
    void mcpListen(SPIClass& spi, bool normal, uint32_t ms);
    void mcpFlood(SPIClass& spi, uint16_t id, uint32_t ms, uint32_t everyUs);

    void twaiListen(uint32_t ms);
    void twaiFlood(uint16_t id, uint32_t ms, uint32_t everyUs);

    // The MegaOpen board's run at boot (env:t2can_canprobe): see CanProbe.cpp for the schedule.
    void dutSequence(SPIClass& spi);
}
