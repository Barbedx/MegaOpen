#pragma once
#include <stdint.h>

// The ESP32-S3 USB OTG's IN FIFOs (pure; src/link/UsbPipe.cpp writes them,
// test/test_link checks the layout). 256 words of FIFO RAM: the shared RX
// FIFO from word 0 (GRXFSIZ words), FIFO 0 (EP0 IN, 16 words), then IN FIFOs
// 1..4 of equal depth: the layout Arduino 2.0.17's dcd_esp32sx.c means to
// set and, for a FIFO number that differs from its endpoint's number, does
// not (it writes DIEPTXF[epnum - 1]; UsbPipe.cpp says more).
// A DIEPTXFn value: depth in words << 16 | start word.
namespace UsbFifo
{
    constexpr uint32_t RAM_WORDS = 256;   // dcd_esp32sx EP_FIFO_SIZE / 4
    constexpr uint32_t EP0_WORDS = 16;
    constexpr uint8_t  TX_FIFOS = 4;      // IN FIFOs 1..4

    // FIFO f's (1..TX_FIFOS) register value for an RX FIFO of rxWords; 0 when
    // the RX FIFO leaves no room.
    inline uint32_t want(uint32_t rxWords, uint8_t f)
    {
        const uint32_t used = rxWords + EP0_WORDS;
        if (used >= RAM_WORDS || f < 1 || f > TX_FIFOS) return 0;
        const uint32_t depth = (RAM_WORDS - used) / TX_FIFOS;
        return depth << 16 | (used + depth * (f - 1));
    }

    // Whether FIFO f (value v) lies in the RAM above FIFO 0 and clear of
    // every other FIFO in `tx` (DIEPTXF1..4).
    inline bool clear(const uint32_t tx[TX_FIFOS], uint32_t rxWords, uint8_t f)
    {
        const uint32_t v = tx[f - 1], start = v & 0xFFFF, depth = v >> 16;
        if (!depth || start < rxWords + EP0_WORDS || start + depth > RAM_WORDS) return false;
        for (uint8_t g = 1; g <= TX_FIFOS; ++g) {
            if (g == f) continue;
            const uint32_t s2 = tx[g - 1] & 0xFFFF, d2 = tx[g - 1] >> 16;
            if (start < s2 + d2 && s2 < start + depth) return false;
        }
        return true;
    }
}
