// BENCH-ONLY: the CAN wire probe (src/canprobe/CanProbe.h). Built by
// env:t2can_canprobe (MO_CANPROBE=1) and env:benchsim only.
#if MO_CANPROBE || MO_BENCHSIM
#include "CanProbe.h"
#include "CanWire.h"
#include <Arduino.h>
#include <SPI.h>
#include <ACAN2517FD.h>
#include <driver/twai.h>
#include <driver/gpio.h>
#include <soc/twai_struct.h>
#include <soc/gpio_reg.h>
#include <esp_heap_caps.h>
#include <esp_timer.h>
#include "../board/BoardProfile.h"

namespace
{
    CanProbe::Say s_say = nullptr;

    void say(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
    void say(const char* fmt, ...)
    {
        char b[240];
        va_list ap;
        va_start(ap, fmt);
        vsnprintf(b, sizeof(b), fmt, ap);
        va_end(ap);
        if (s_say) s_say(b);
    }

    inline uint32_t IRAM_ATTR ccount()
    {
        uint32_t c;
        asm volatile("rsr %0, ccount" : "=a"(c));
        return c;
    }

    // ---- the RX pin, sampled ----------------------------------------------------------

    constexpr int EDGES_MAX = 12000;
    constexpr int BITS_MAX = 24000;

    struct Window {
        uint32_t* edge;   // cycle count at each level change
        int       n;
        uint8_t   lvl0;   // the level at the window's start
        uint32_t  t0, t1; // the window's first and last cycle
        uint32_t  loops;  // samples taken (the sampling period = (t1 - t0) / loops)
    };

    // Interrupts off on this core for the window: nothing preempts the loop.
    // kickAt (cycles into the window, 0 = never): the TWAI's TX buffer is written
    // and a transmission requested from inside the window, so the frame starts
    // after a stretch of idle we saw (the control; the driver is installed).
    void IRAM_ATTR sample(Window& w, uint32_t cycles, int pin, uint32_t kickAt = 0)
    {
        const uint32_t mask = 1u << pin;
        portDISABLE_INTERRUPTS();
        uint32_t last = REG_READ(GPIO_IN_REG) & mask;
        w.lvl0 = last ? 1 : 0;
        const uint32_t t0 = ccount();
        uint32_t loops = 0, c = t0;
        int n = 0;
        bool kicked = false;
        while (n < EDGES_MAX) {
            const uint32_t v = REG_READ(GPIO_IN_REG) & mask;
            c = ccount();
            ++loops;
            if (v != last) {
                w.edge[n++] = c;
                last = v;
            }
            if (kickAt && c - t0 >= kickAt) {
                kickAt = 0;
                kicked = true;
                // 0x5C0, 4 bytes DE AD BE EF (SJA1000 frame format: info, id high, id low, data).
                TWAI.tx_rx_buffer[0].val = 4;
                TWAI.tx_rx_buffer[1].val = 0x5C0 >> 3;
                TWAI.tx_rx_buffer[2].val = (0x5C0 & 7) << 5;
                TWAI.tx_rx_buffer[3].val = 0xDE;
                TWAI.tx_rx_buffer[4].val = 0xAD;
                TWAI.tx_rx_buffer[5].val = 0xBE;
                TWAI.tx_rx_buffer[6].val = 0xEF;
                TWAI.command_reg.val = 1;   // TR
            }
            if (c - t0 >= cycles) break;
        }
        // The kicked frame is ours, not the driver's: its TX interrupt is read
        // (and so cleared) here, or the driver's ISR would count a frame it never sent.
        if (kicked) (void)TWAI.interrupt_reg.val;
        portENABLE_INTERRUPTS();
        w.n = n;
        w.t0 = t0;
        w.t1 = c;
        w.loops = loops;
    }

    uint32_t s_mhz = 240;
    inline uint32_t ns(uint32_t cycles) { return (uint32_t)((uint64_t)cycles * 1000u / s_mhz); }

    // The window's runs, as CanWire segments, handed out in chunks.
    template <typename F>
    void forRuns(const Window& w, F f)
    {
        CanWire::Seg seg[256];
        int k = 0;
        uint32_t from = w.t0;
        uint8_t lvl = w.lvl0;
        for (int i = 0; i <= w.n; ++i) {
            const uint32_t to = i < w.n ? w.edge[i] : w.t1;
            seg[k++] = CanWire::Seg{ns(to - from), lvl};
            if (k == 256) { f(seg, k); k = 0; }
            from = to;
            lvl ^= 1;
        }
        if (k) f(seg, k);
    }

    // Widths in 125 ns bins up to 16 us, per level.
    struct Hist {
        uint16_t bin[2][128];
        uint32_t over[2];
        uint32_t minNs[2];
        uint64_t timeAt[2];
        void clear() { memset(this, 0, sizeof(*this)); minNs[0] = minNs[1] = 0xFFFFFFFF; }
        void add(const CanWire::Seg* s, int n, bool skipFirst, bool skipLast)
        {
            for (int i = 0; i < n; ++i) {
                timeAt[s[i].lvl] += s[i].ns;
                if ((i == 0 && skipFirst) || (i == n - 1 && skipLast)) continue;   // cut by the window's edges
                const uint32_t b = s[i].ns / 125;
                if (b < 128) { if (bin[s[i].lvl][b] < 0xFFFF) ++bin[s[i].lvl][b]; }
                else ++over[s[i].lvl];
                if (s[i].ns < minNs[s[i].lvl]) minNs[s[i].lvl] = s[i].ns;
            }
        }
    };

    void sayHist(const char* tag, const Hist& h, int lvl)
    {
        char b[200];
        int o = snprintf(b, sizeof(b), "%s widths lvl%d (us:count):", tag, lvl);
        for (int i = 0; i < 128 && o < (int)sizeof(b) - 16; ++i)
            if (h.bin[lvl][i]) o += snprintf(b + o, sizeof(b) - o, " %u.%03u:%u", (unsigned)(i * 125 / 1000), (unsigned)(i * 125 % 1000), h.bin[lvl][i]);
        if (h.over[lvl]) o += snprintf(b + o, sizeof(b) - o, " >16:%lu", (unsigned long)h.over[lvl]);
        say("%s", b);
    }

    // The bit time: the shortest width that is common (>= 3 runs and 2 % of
    // them), refined as the mean of the runs within +-30 % of it.
    uint32_t estimateBit(const Hist& h)
    {
        uint32_t total = 0;
        for (int l = 0; l < 2; ++l)
            for (int i = 0; i < 128; ++i) total += h.bin[l][i];
        if (!total) return 0;
        const uint32_t need = total / 50 > 3 ? total / 50 : 3;
        for (int i = 2; i < 128; ++i) {   // bins under 250 ns are glitches, not bits
            const uint32_t c = (uint32_t)h.bin[0][i] + h.bin[1][i];
            if (c < need) continue;
            const uint32_t centre = i * 125 + 62;
            uint64_t sum = 0;
            uint32_t n = 0;
            for (int j = 2; j < 128; ++j) {
                const uint32_t w = j * 125 + 62;
                if (w * 10 < centre * 7 || w * 10 > centre * 13) continue;
                const uint32_t cj = (uint32_t)h.bin[0][j] + h.bin[1][j];
                sum += (uint64_t)w * cj;
                n += cj;
            }
            return n ? (uint32_t)(sum / n) : centre;
        }
        return 0;
    }

    struct Dec {
        uint32_t bitNs;
        uint8_t  dom;
        CanWire::Stats st;
        CanWire::Frame f[3];
        int nf;
    };

    void decodeAll(Window* w, int nw, uint8_t* bits, Dec& d)
    {
        d.st = CanWire::Stats();
        d.nf = 0;
        for (int i = 0; i < nw; ++i) {
            int nb = 0;
            // The first run is cut by the window: if it is recessive, count it as idle.
            if (w[i].lvl0 != d.dom)
                while (nb < CanWire::IDLE_BITS) bits[nb++] = 1;
            forRuns(w[i], [&](const CanWire::Seg* s, int n) {
                nb += CanWire::toBits(s, n, d.bitNs, d.dom, bits + nb, BITS_MAX - nb, &d.st);
            });
            CanWire::Frame tmp[3];
            const int got = CanWire::decodeBits(bits, nb, tmp, 3, &d.st);
            // Keep CRC-good frames first.
            for (int k = 0; k < got && d.nf < 3; ++k)
                if (tmp[k].crcOk) d.f[d.nf++] = tmp[k];
            if (d.nf == 0 && got) d.f[d.nf++] = tmp[0];
        }
    }

    void sayFrame(const char* tag, const Dec& d, const CanWire::Frame& f)
    {
        char data[40];
        int o = 0;
        for (int k = 0; k < f.len; ++k) o += snprintf(data + o, sizeof(data) - o, "%02X", f.data[k]);
        data[o] = 0;
        say("%s frame @%luns dom=%u: id=%03lX%s dlc=%u data=%s crc=%04X calc=%04X %s crcDelim=%d ack=%d", tag,
            (unsigned long)d.bitNs, d.dom, (unsigned long)f.id, f.ide ? "(ext)" : "", f.dlc, data, f.crc, f.crcCalc,
            f.crcOk ? "CRC-OK" : "CRC-BAD", f.crcDelim, f.ack);
        say("%s   raw bits SOF..CRC (0=dominant, stuffed, %u): %s", tag, f.nraw, f.raw);
    }

    // ---- the MCP2518FD's registers, raw SPI ------------------------------------------

    uint32_t mcpRead(SPIClass& spi, uint16_t addr)
    {
        spi.beginTransaction(SPISettings(4000000, MSBFIRST, SPI_MODE0));
        digitalWrite(Board::PIN_CAN2_CS, LOW);
        spi.transfer((uint8_t)(0x30 | ((addr >> 8) & 0x0F)));
        spi.transfer((uint8_t)addr);
        uint32_t v = 0;
        for (int i = 0; i < 4; ++i) v |= (uint32_t)spi.transfer(0) << (8 * i);
        digitalWrite(Board::PIN_CAN2_CS, HIGH);
        spi.endTransaction();
        return v;
    }

    void mcpWrite(SPIClass& spi, uint16_t addr, uint32_t v)
    {
        spi.beginTransaction(SPISettings(4000000, MSBFIRST, SPI_MODE0));
        digitalWrite(Board::PIN_CAN2_CS, LOW);
        spi.transfer((uint8_t)(0x20 | ((addr >> 8) & 0x0F)));
        spi.transfer((uint8_t)addr);
        for (int i = 0; i < 4; ++i) spi.transfer((uint8_t)(v >> (8 * i)));
        digitalWrite(Board::PIN_CAN2_CS, HIGH);
        spi.endTransaction();
    }

    constexpr uint16_t R_CON = 0x000, R_NBTCFG = 0x004, R_TBC = 0x010, R_TSCON = 0x014, R_INT = 0x01C, R_TREC = 0x034,
                       R_BDIAG0 = 0x038, R_BDIAG1 = 0x03C, R_OSC = 0xE00, R_IOCON = 0xE04, R_DEVID = 0xE14;

    void mcpRegs(SPIClass& spi, const char* when)
    {
        const uint32_t trec = mcpRead(spi, R_TREC), d0 = mcpRead(spi, R_BDIAG0), d1 = mcpRead(spi, R_BDIAG1),
                       in = mcpRead(spi, R_INT), con = mcpRead(spi, R_CON);
        say("MCP %s: opmode=%lu TREC=%08lX (tec=%lu rec=%lu%s%s%s) BDIAG0=%08lX (nrec=%lu ntec=%lu) BDIAG1=%08lX "
            "[EFMSG=%lu%s%s%s%s%s%s%s] CiINT=%08lX%s%s%s",
            when, (unsigned long)((con >> 21) & 7), (unsigned long)trec, (unsigned long)((trec >> 8) & 0xFF),
            (unsigned long)(trec & 0xFF), (trec & (1u << 21)) ? " BUSOFF" : "", (trec & (1u << 20)) ? " TXPASSIVE" : "",
            (trec & (1u << 19)) ? " RXPASSIVE" : "", (unsigned long)d0, (unsigned long)(d0 & 0xFF),
            (unsigned long)((d0 >> 8) & 0xFF), (unsigned long)d1, (unsigned long)(d1 & 0xFFFF),
            (d1 & (1u << 16)) ? " NBIT0" : "", (d1 & (1u << 17)) ? " NBIT1" : "", (d1 & (1u << 18)) ? " NACK" : "",
            (d1 & (1u << 19)) ? " NFORM" : "", (d1 & (1u << 20)) ? " NSTUFF" : "", (d1 & (1u << 21)) ? " NCRC" : "",
            (d1 & (1u << 23)) ? " TXBO" : "", (unsigned long)in, (in & (1u << 15)) ? " IVMIF" : "",
            (in & (1u << 13)) ? " CERRIF" : "", (in & (1u << 14)) ? " WAKIF" : "");
    }

    ACAN2517FD* s_mcp = nullptr;
    volatile bool s_mcpInt = false;
    void IRAM_ATTR mcpIsr() { s_mcpInt = true; }

    bool mcpUp(SPIClass& spi, ACAN2517FDSettings::OperationMode mode)
    {
        if (!s_mcp) s_mcp = new ACAN2517FD(Board::PIN_CAN2_CS, spi, Board::PIN_CAN2_INT);
        ACAN2517FDSettings s(ACAN2517FDSettings::OSC_40MHz, 500UL * 1000UL, DataBitRateFactor::x1);
        s.mRequestedMode = mode;
        s.mControllerTransmitFIFORetransmissionAttempts = ACAN2517FDSettings::Disabled;   // one shot: no endless repeat unACKed
        s.mDriverTransmitFIFOSize = 16;
        s.mControllerTransmitFIFOSize = 4;
        s.mControllerTXQSize = 0;
        s.mControllerTransmitFIFOPayload = ACAN2517FDSettings::PAYLOAD_8;
        s.mControllerReceiveFIFOPayload = ACAN2517FDSettings::PAYLOAD_8;
        s.mControllerReceiveFIFOSize = 24;
        s.mDriverReceiveFIFOSize = 64;
        const uint32_t err = s_mcp->begin(s, mcpIsr);
        if (err) {
            say("MCP begin mode %d FAILED err=0x%lX", (int)mode, (unsigned long)err);
            s_mcp->end();
            return false;
        }
        return true;
    }

    void mcpPoll()
    {
        if (s_mcpInt || digitalRead(Board::PIN_CAN2_INT) == LOW) {
            s_mcpInt = false;
            s_mcp->isr_poll_core();
        }
    }

    // ---- the TWAI ------------------------------------------------------------------------

    bool twaiUp(twai_mode_t mode)
    {
        twai_general_config_t g = TWAI_GENERAL_CONFIG_DEFAULT((gpio_num_t)Board::PIN_CAN_TX, (gpio_num_t)Board::PIN_CAN_RX, mode);
        g.rx_queue_len = 64;
        g.tx_queue_len = 8;
        g.alerts_enabled = TWAI_ALERT_ALL;
        const twai_timing_config_t t = TWAI_TIMING_CONFIG_500KBITS();
        const twai_filter_config_t f = TWAI_FILTER_CONFIG_ACCEPT_ALL();
        if (twai_driver_install(&g, &t, &f) != ESP_OK) { say("TWAI install FAILED"); return false; }
        if (twai_start() != ESP_OK) { twai_driver_uninstall(); say("TWAI start FAILED"); return false; }
        TWAI.interrupt_enable_reg.beie = 0;   // the driver's ISR would read (and clear) the error capture
        (void)TWAI.error_code_capture_reg.val;
        return true;
    }

    void twaiDown()
    {
        twai_stop();
        twai_driver_uninstall();
        gpio_reset_pin((gpio_num_t)Board::PIN_CAN_RX);
        gpio_reset_pin((gpio_num_t)Board::PIN_CAN_TX);
    }

    struct Ecc {
        uint32_t n = 0, kind[4] = {0, 0, 0, 0}, first[4] = {0, 0, 0, 0};
        int nf = 0;
        void poll()
        {
            const uint32_t e = TWAI.error_code_capture_reg.val & 0xFF;
            if (!e) return;
            ++n;
            ++kind[(e >> 6) & 3];
            if (nf < 4) first[nf++] = e;
        }
    };

    struct Ids {
        uint32_t id[6] = {0}, cnt[6] = {0};
        int n = 0;
        void add(uint32_t v)
        {
            for (int i = 0; i < n; ++i)
                if (id[i] == v) { ++cnt[i]; return; }
            if (n < 6) { id[n] = v; cnt[n++] = 1; }
        }
        void print(char* b, size_t sz) const
        {
            int o = 0;
            b[0] = 0;
            for (int i = 0; i < n; ++i) o += snprintf(b + o, sz - o, " %03lX x%lu", (unsigned long)id[i], (unsigned long)cnt[i]);
        }
    };
}

namespace CanProbe
{
    void setSay(Say s) { s_say = s; }

    void capture(const char* tag, bool txDominant, int windows, uint32_t windowUs)
    {
        s_mhz = getCpuFrequencyMhz();
        const int rx = Board::PIN_CAN_RX, tx = Board::PIN_CAN_TX;
        gpio_reset_pin((gpio_num_t)rx);
        gpio_reset_pin((gpio_num_t)tx);
        pinMode(rx, INPUT);
        pinMode(tx, OUTPUT);
        digitalWrite(tx, txDominant ? LOW : HIGH);
        delayMicroseconds(200);
        if (windows > 4) windows = 4;
        Window w[4];
        uint32_t* buf = (uint32_t*)heap_caps_malloc(sizeof(uint32_t) * EDGES_MAX * windows, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
        uint8_t* bits = (uint8_t*)heap_caps_malloc(BITS_MAX, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
        if (!buf || !bits) {
            say("%s capture: no memory (%u free)", tag, (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL));
            free(buf);
            free(bits);
            digitalWrite(tx, HIGH);
            return;
        }
        for (int i = 0; i < windows; ++i) {
            w[i].edge = buf + EDGES_MAX * i;
            sample(w[i], windowUs * s_mhz, rx);
            delay(2);
        }
        digitalWrite(tx, HIGH);   // recessive again
        uint32_t edges = 0, loops = 0, cyc = 0;
        bool full = false;
        Hist h;
        h.clear();
        for (int i = 0; i < windows; ++i) {
            edges += w[i].n;
            loops += w[i].loops;
            cyc += w[i].t1 - w[i].t0;
            full |= w[i].n >= EDGES_MAX;
            int chunk = 0;
            const int total = w[i].n + 1;
            int seen = 0;
            forRuns(w[i], [&](const CanWire::Seg* s, int n) {
                h.add(s, n, chunk == 0, seen + n == total);
                ++chunk;
                seen += n;
            });
        }
        const uint64_t tt = h.timeAt[0] + h.timeAt[1];
        say("%s capture GPIO%d, TX(GPIO%d) held %s: %d x %lu us, sample every %lu ns, edges=%lu%s, start level=%u, "
            "time low=%lu.%lu%% high=%lu.%lu%%",
            tag, rx, tx, txDominant ? "DOMINANT (low)" : "recessive (high)", windows, (unsigned long)windowUs,
            (unsigned long)(loops ? ns(cyc) / loops : 0), (unsigned long)edges, full ? " (buffer full)" : "", w[0].lvl0,
            (unsigned long)(tt ? h.timeAt[0] * 100 / tt : 0), (unsigned long)(tt ? h.timeAt[0] * 1000 / tt % 10 : 0),
            (unsigned long)(tt ? h.timeAt[1] * 100 / tt : 0), (unsigned long)(tt ? h.timeAt[1] * 1000 / tt % 10 : 0));
        if (edges) {
            say("%s shortest run: low %lu ns, high %lu ns", tag, (unsigned long)(h.minNs[0] == 0xFFFFFFFF ? 0 : h.minNs[0]),
                (unsigned long)(h.minNs[1] == 0xFFFFFFFF ? 0 : h.minNs[1]));
            sayHist(tag, h, 0);
            sayHist(tag, h, 1);
            const uint32_t est = estimateBit(h);
            const uint32_t cands[] = {est, 1000, 2000, 4000};
            Dec best;
            best.nf = 0;
            best.st = CanWire::Stats();
            bool have = false;
            static Dec d;   // ~1 kB: off the stack
            for (int c = 0; c < 4; ++c) {
                if (!cands[c] || (c > 0 && cands[c] == est)) continue;
                char line[200];
                int o = snprintf(line, sizeof(line), "%s decode at %lu ns%s:", tag, (unsigned long)cands[c], c == 0 ? " (estimated)" : "");
                for (uint8_t dom = 0; dom < 2; ++dom) {
                    d.bitNs = cands[c];
                    d.dom = dom;
                    decodeAll(w, windows, bits, d);
                    o += snprintf(line + o, sizeof(line) - o, " [dom=%s sof=%lu frames=%lu crcOK=%lu stuffErr=%lu]",
                                  dom ? "high" : "low", (unsigned long)d.st.sofs, (unsigned long)d.st.frames,
                                  (unsigned long)d.st.crcOk, (unsigned long)d.st.stuffErr);
                    const bool better = !have || d.st.crcOk > best.st.crcOk ||
                                        (d.st.crcOk == best.st.crcOk && d.st.frames > best.st.frames);
                    if (better && d.nf) { best = d; have = true; }
                }
                say("%s", line);
            }
            if (have) {
                for (int k = 0; k < best.nf; ++k) sayFrame(tag, best, best.f[k]);
            } else {
                say("%s no frame start found at any bit time / polarity", tag);
            }
            // The first runs of the first window with edges, as they came.
            for (int i = 0; i < windows; ++i) {
                if (!w[i].n) continue;
                char line[200];
                int o = snprintf(line, sizeof(line), "%s first runs (lvl:ns):", tag);
                int k = 0;
                forRuns(w[i], [&](const CanWire::Seg* s, int n) {
                    for (int j = 0; j < n && k < 24 && o < (int)sizeof(line) - 14; ++j, ++k)
                        o += snprintf(line + o, sizeof(line) - o, " %u:%lu", s[j].lvl, (unsigned long)s[j].ns);
                });
                say("%s", line);
                break;
            }
        }
        free(buf);
        free(bits);
        gpio_reset_pin((gpio_num_t)rx);
        pinMode(tx, OUTPUT);
        digitalWrite(tx, HIGH);
    }

    void mcpInfo(SPIClass& spi)
    {
        pinMode(Board::PIN_CAN2_CS, OUTPUT);
        digitalWrite(Board::PIN_CAN2_CS, HIGH);
        // Reset (instruction 0x0000) so the registers are the chip's own, then read.
        spi.beginTransaction(SPISettings(1000000, MSBFIRST, SPI_MODE0));
        digitalWrite(Board::PIN_CAN2_CS, LOW);
        spi.transfer(0);
        spi.transfer(0);
        digitalWrite(Board::PIN_CAN2_CS, HIGH);
        spi.endTransaction();
        delay(5);
        const uint32_t devid = mcpRead(spi, R_DEVID), osc = mcpRead(spi, R_OSC), con = mcpRead(spi, R_CON),
                       iocon = mcpRead(spi, R_IOCON);
        say("MCP chip: DEVID=%08lX (ID=%lu REV=%lu; 0 = an MCP2517FD) OSC=%08lX (PLLEN=%lu SCLKDIV=%lu CLKODIV=%lu "
            "PLLRDY=%lu OSCRDY=%lu SCLKRDY=%lu) CiCON=%08lX (opmode=%lu, 4 = config after reset) IOCON=%08lX",
            (unsigned long)devid, (unsigned long)((devid >> 4) & 0xF), (unsigned long)(devid & 0xF), (unsigned long)osc,
            (unsigned long)(osc & 1), (unsigned long)((osc >> 4) & 1), (unsigned long)((osc >> 5) & 3),
            (unsigned long)((osc >> 8) & 1), (unsigned long)((osc >> 10) & 1), (unsigned long)((osc >> 12) & 1),
            (unsigned long)con, (unsigned long)((con >> 21) & 7), (unsigned long)iocon);
        // Its oscillator against ours: the time base counter at SYSCLK / 40 over ~300 ms of esp_timer.
        if (!mcpUp(spi, ACAN2517FDSettings::ListenOnly)) return;
        const uint32_t nbt = mcpRead(spi, R_NBTCFG);
        say("MCP CiNBTCFG=%08lX: BRP=%lu TSEG1=%lu TSEG2=%lu SJW=%lu -> %lu tq/bit; at 40 MHz SYSCLK = %lu bit/s",
            (unsigned long)nbt, (unsigned long)(nbt >> 24) + 1, (unsigned long)((nbt >> 16) & 0xFF) + 1,
            (unsigned long)((nbt >> 8) & 0x7F) + 1, (unsigned long)(nbt & 0x7F) + 1,
            (unsigned long)(1 + ((nbt >> 16) & 0xFF) + 1 + ((nbt >> 8) & 0x7F) + 1),
            (unsigned long)(40000000UL / (((nbt >> 24) + 1) * (1 + ((nbt >> 16) & 0xFF) + 1 + ((nbt >> 8) & 0x7F) + 1))));
        mcpWrite(spi, R_TSCON, (1u << 16) | 39u);   // TBCEN, TBCPRE = 39
        delay(2);
        const uint32_t a = mcpRead(spi, R_TBC);
        const int64_t ta = esp_timer_get_time();
        delay(300);
        const uint32_t b = mcpRead(spi, R_TBC);
        const int64_t tb = esp_timer_get_time();
        const uint64_t ticks = (uint64_t)(b - a);
        const uint64_t us = (uint64_t)(tb - ta);
        say("MCP oscillator: TBC %lu -> %lu = %llu ticks of SYSCLK/40 in %llu us of the S3's clock => SYSCLK = %llu Hz "
            "(40 MHz expected; 20 MHz would mean a 20 MHz crystal)",
            (unsigned long)a, (unsigned long)b, (unsigned long long)ticks, (unsigned long long)us,
            (unsigned long long)(us ? ticks * 40ull * 1000000ull / us : 0));
        mcpRegs(spi, "after ListenOnly begin");
        s_mcp->end();
    }

    void mcpListen(SPIClass& spi, bool normal, uint32_t ms)
    {
        if (!mcpUp(spi, normal ? ACAN2517FDSettings::Normal20B : ACAN2517FDSettings::ListenOnly)) return;
        const char* m = normal ? "Normal20B" : "ListenOnly";
        mcpRegs(spi, normal ? "Normal20B start" : "ListenOnly start");
        Ids ids;
        uint32_t rx = 0;
        const uint32_t t0 = millis();
        while (millis() - t0 < ms) {
            mcpPoll();
            CANFDMessage f;
            while (s_mcp->receive(f)) { ++rx; ids.add(f.id); }
            delay(1);
        }
        char b[120];
        ids.print(b, sizeof(b));
        say("MCP %s listen %lu ms: rx=%lu ids:%s", m, (unsigned long)ms, (unsigned long)rx, b);
        mcpRegs(spi, normal ? "Normal20B end" : "ListenOnly end");
        s_mcp->end();
    }

    void mcpFlood(SPIClass& spi, uint16_t id, uint32_t ms, uint32_t everyUs)
    {
        if (!mcpUp(spi, ACAN2517FDSettings::Normal20B)) return;
        uint32_t q = 0, full = 0, rx = 0, seq = 0;
        Ids ids;
        const uint32_t t0 = millis();
        uint32_t next = micros();
        while (millis() - t0 < ms) {
            mcpPoll();
            if ((int32_t)(micros() - next) >= 0) {
                next += everyUs;
                CANFDMessage f;
                f.id = id;
                f.ext = false;
                f.type = CANFDMessage::CAN_DATA;
                f.len = 8;
                const uint8_t d[8] = {(uint8_t)(seq >> 8), (uint8_t)seq, 0xCA, 0xFE, 0x55, 0xAA, 0x0F, 0xF0};
                memcpy(f.data, d, 8);
                ++seq;
                s_mcp->tryToSend(f) ? ++q : ++full;
            }
            CANFDMessage f;
            while (s_mcp->receive(f)) { ++rx; ids.add(f.id); }
            delayMicroseconds(100);
        }
        char b[120];
        ids.print(b, sizeof(b));
        say("MCP flood id %03X (8 B, one shot, Normal20B) %lu ms every %lu us: queued=%lu refused=%lu; heard rx=%lu ids:%s", id,
            (unsigned long)ms, (unsigned long)everyUs, (unsigned long)q, (unsigned long)full, (unsigned long)rx, b);
        mcpRegs(spi, "after flood");
        s_mcp->end();
    }

    void twaiListen(uint32_t ms)
    {
        if (!twaiUp(TWAI_MODE_LISTEN_ONLY)) return;
        Ids ids;
        Ecc e;
        uint32_t rx = 0;
        const uint32_t t0 = millis();
        while (millis() - t0 < ms) {
            twai_message_t r;
            if (twai_receive(&r, pdMS_TO_TICKS(1)) == ESP_OK) { ++rx; ids.add(r.identifier); }
            e.poll();
        }
        twai_status_info_t st = {};
        twai_get_status_info(&st);
        char b[120];
        ids.print(b, sizeof(b));
        say("TWAI listen-only %lu ms: rx=%lu ids:%s | tec=%lu rec=%lu busErr=%lu ECC n=%lu bit=%lu form=%lu stuff=%lu other=%lu "
            "first=%02lX %02lX %02lX %02lX",
            (unsigned long)ms, (unsigned long)rx, b, (unsigned long)st.tx_error_counter, (unsigned long)st.rx_error_counter,
            (unsigned long)st.bus_error_count, (unsigned long)e.n, (unsigned long)e.kind[0], (unsigned long)e.kind[1],
            (unsigned long)e.kind[2], (unsigned long)e.kind[3], (unsigned long)e.first[0], (unsigned long)e.first[1],
            (unsigned long)e.first[2], (unsigned long)e.first[3]);
        twaiDown();
    }

    void twaiFlood(uint16_t id, uint32_t ms, uint32_t everyUs)
    {
        if (!twaiUp(TWAI_MODE_NO_ACK)) return;
        uint32_t ok = 0, fail = 0, seq = 0, rx = 0;
        Ecc e;
        Ids ids;
        const uint32_t t0 = millis();
        uint32_t next = micros();
        while (millis() - t0 < ms) {
            if ((int32_t)(micros() - next) >= 0) {
                next += everyUs;
                twai_message_t m = {};
                m.identifier = id;
                m.data_length_code = 8;
                const uint8_t d[8] = {(uint8_t)(seq >> 8), (uint8_t)seq, 0xCA, 0xFE, 0x55, 0xAA, 0x0F, 0xF0};
                memcpy(m.data, d, 8);
                ++seq;
                twai_transmit(&m, 0) == ESP_OK ? ++ok : ++fail;
            }
            twai_message_t r;
            while (twai_receive(&r, 0) == ESP_OK) { ++rx; ids.add(r.identifier); }
            e.poll();
            delayMicroseconds(100);
        }
        twai_status_info_t st = {};
        twai_get_status_info(&st);
        char b[120];
        ids.print(b, sizeof(b));
        say("TWAI flood id %03X (8 B, NO_ACK mode) %lu ms every %lu us: queued=%lu refused=%lu txFailed=%lu | heard rx=%lu ids:%s | "
            "tec=%lu rec=%lu state=%d ECC n=%lu bit=%lu form=%lu stuff=%lu other=%lu first=%02lX %02lX %02lX %02lX",
            id, (unsigned long)ms, (unsigned long)everyUs, (unsigned long)ok, (unsigned long)fail, (unsigned long)st.tx_failed_count,
            (unsigned long)rx, b, (unsigned long)st.tx_error_counter, (unsigned long)st.rx_error_counter, (int)st.state,
            (unsigned long)e.n, (unsigned long)e.kind[0], (unsigned long)e.kind[1], (unsigned long)e.kind[2], (unsigned long)e.kind[3],
            (unsigned long)e.first[0], (unsigned long)e.first[1], (unsigned long)e.first[2], (unsigned long)e.first[3]);
        twaiDown();
    }

    // The path without a controller: a frame's bits put on TX by hand (bit-banged,
    // interrupts off) at bitNs a bit, RX sampled in the same loop at 3/4 of each
    // bit. Every bit where RX differs from TX is listed: an RX that stays
    // dominant past our dominant is another node driving the pair.
    void IRAM_ATTR echo(const char* tag, uint32_t bitNs, uint16_t id)
    {
        s_mhz = getCpuFrequencyMhz();
        const int rx = Board::PIN_CAN_RX, tx = Board::PIN_CAN_TX;
        gpio_reset_pin((gpio_num_t)rx);
        gpio_reset_pin((gpio_num_t)tx);
        pinMode(rx, INPUT);
        pinMode(tx, OUTPUT);
        digitalWrite(tx, HIGH);
        delay(2);
        static uint8_t txb[200], rxb[200];
        const uint8_t data[4] = {0xDE, 0xAD, 0xBE, 0xEF};
        int n = CanWire::encode(id, data, 4, 1, txb, sizeof(txb));
        // 20 recessive bits after the frame: what answers late shows there too.
        for (int k = 0; k < 20 && n < 200; ++k) txb[n++] = 1;
        const uint32_t bitCyc = bitNs * s_mhz / 1000;
        const uint32_t rxMask = 1u << rx, txMask = 1u << tx;
        static uint32_t ed[1024];
        int ne = 0;
        uint8_t lvl0;
        uint32_t t0, tEnd;
        portDISABLE_INTERRUPTS();
        {
            uint32_t last = REG_READ(GPIO_IN_REG) & rxMask;
            lvl0 = last ? 1 : 0;
            t0 = ccount();
            for (int i = 0; i < n; ++i) {
                const uint32_t bs = t0 + (uint32_t)i * bitCyc;
                while ((int32_t)(ccount() - bs) < 0) {}
                if (txb[i]) REG_WRITE(GPIO_OUT_W1TS_REG, txMask);
                else REG_WRITE(GPIO_OUT_W1TC_REG, txMask);
                bool sampled = false;
                uint32_t c;
                while ((int32_t)((c = ccount()) - (bs + bitCyc)) < 0) {
                    const uint32_t v = REG_READ(GPIO_IN_REG) & rxMask;
                    if (v != last) { if (ne < 1024) ed[ne++] = c; last = v; }
                    if (!sampled && c - bs >= bitCyc * 3 / 4) { rxb[i] = v ? 1 : 0; sampled = true; }
                }
            }
            tEnd = ccount();
        }
        REG_WRITE(GPIO_OUT_W1TS_REG, txMask);
        portENABLE_INTERRUPTS();
        char line[230];
        int o = snprintf(line, sizeof(line), "%s echo %luns/bit id %03X: tx ", tag, (unsigned long)bitNs, id);
        for (int i = 0; i < n && o < 225; ++i) line[o++] = (char)('0' + txb[i]);
        line[o] = 0;
        say("%s", line);
        o = snprintf(line, sizeof(line), "%s echo %luns/bit id %03X: rx ", tag, (unsigned long)bitNs, id);
        for (int i = 0; i < n && o < 225; ++i) line[o++] = (char)('0' + rxb[i]);
        line[o] = 0;
        say("%s", line);
        int diff = 0, firstDiff = -1, extDom = 0, lostDom = 0;
        for (int i = 0; i < n; ++i)
            if (txb[i] != rxb[i]) {
                ++diff;
                if (firstDiff < 0) firstDiff = i;
                (rxb[i] == 0) ? ++extDom : ++lostDom;
            }
        say("%s echo %luns/bit: %d bits, %d differ (first at bit %d): rx dominant where tx recessive=%d, rx recessive where tx dominant=%d; "
            "rx edges=%d",
            tag, (unsigned long)bitNs, n, diff, firstDiff, extDom, lostDom, ne);
        o = snprintf(line, sizeof(line), "%s echo rx runs from %u (lvl:ns):", tag, lvl0);
        uint32_t from = t0;
        uint8_t l = lvl0;
        for (int i = 0; i <= ne && o < (int)sizeof(line) - 14; ++i) {
            const uint32_t to = i < ne ? ed[i] : tEnd;
            o += snprintf(line + o, sizeof(line) - o, " %u:%lu", l, (unsigned long)ns(to - from));
            from = to;
            l ^= 1;
        }
        say("%s", line);
        gpio_reset_pin((gpio_num_t)rx);
        pinMode(tx, OUTPUT);
        digitalWrite(tx, HIGH);
    }

    // The control: our own TWAI sends (NO_ACK) and the pin is sampled at the
    // same time, so the method is proven on a signal that is known to be there.
    void selfCapture(const char* tag)
    {
        if (!twaiUp(TWAI_MODE_NO_ACK)) return;
        // Sample without touching the pins: the driver owns them.
        s_mhz = getCpuFrequencyMhz();
        Window w;
        uint32_t* buf = (uint32_t*)heap_caps_malloc(sizeof(uint32_t) * EDGES_MAX, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
        uint8_t* bits = (uint8_t*)heap_caps_malloc(BITS_MAX, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
        if (buf && bits) {
            w.edge = buf;
            sample(w, 2000 * s_mhz, Board::PIN_CAN_RX, 100 * s_mhz);
            static Dec d;
            d.bitNs = 2000;
            d.dom = 0;
            decodeAll(&w, 1, bits, d);
            say("%s control (own TWAI sends 5C0 DEADBEEF 100 us into the window, NO_ACK mode, pin sampled): edges=%d sof=%lu frames=%lu crcOK=%lu", tag, w.n,
                (unsigned long)d.st.sofs, (unsigned long)d.st.frames, (unsigned long)d.st.crcOk);
            if (d.nf) sayFrame(tag, d, d.f[0]);
            char line[220];
            int o = snprintf(line, sizeof(line), "%s control runs from level %u (lvl:ns):", tag, w.lvl0);
            int k = 0;
            forRuns(w, [&](const CanWire::Seg* s, int n) {
                for (int j = 0; j < n && k < 40 && o < (int)sizeof(line) - 14; ++j, ++k)
                    o += snprintf(line + o, sizeof(line) - o, " %u:%lu", s[j].lvl, (unsigned long)s[j].ns);
            });
            say("%s", line);
        }
        free(buf);
        free(bits);
        twaiDown();
    }

    // The MegaOpen board's run (env:t2can_canprobe), in setup() before the app
    // owns either bus. Times from the probe's start; the PC drives the
    // emulator to match (flood both ports until ~T+13 s, then listen):
    //   T+0     the MCP's id, registers and oscillator; the TWAI control capture
    //   T+2     RX, the emulator flooding: GPIO6 with TX recessive (3 windows),
    //           with TX dominant (contention), TWAI listen-only 2 s,
    //           MCP ListenOnly 3 s, MCP Normal20B 3 s
    //   T+16    TX, the emulator listening: TWAI flood 0x5D1 8 s, then
    //           MCP flood 0x5D2 8 s
    void dutSequence(SPIClass& spi)
    {
        const uint32_t T = millis();
        auto at = [&](uint32_t s) {
            while (millis() - T < s * 1000) delay(10);
            say("[t+%lus]", (unsigned long)s);
        };
        say("DUT sequence start at %lu ms: TWAI rx=GPIO%d tx=GPIO%d, MCP cs=%d int=%d sck=%d mosi=%d miso=%d", (unsigned long)T,
            Board::PIN_CAN_RX, Board::PIN_CAN_TX, Board::PIN_CAN2_CS, Board::PIN_CAN2_INT, Board::PIN_CAN2_SCK,
            Board::PIN_CAN2_MOSI, Board::PIN_CAN2_MISO);
        mcpInfo(spi);
        selfCapture("B");
        at(2);
        capture("B rx", false, 3, 35000);
        capture("B contention", true, 3, 5000);
        twaiListen(2000);
        mcpListen(spi, false, 3000);
        mcpListen(spi, true, 3000);
        at(16);
        twaiFlood(0x5D1, 8000, 1000);
        mcpFlood(spi, 0x5D2, 8000, 1000);
        say("DUT sequence done at t+%lus", (unsigned long)((millis() - T) / 1000));
    }
}
#endif
