// The bench emulator's firmware (env:benchsim, docs/design/benchsim.md): a second
// LilyGO T-2CAN that plays the car (CAN A: broadcast, the climate / UCH /
// engine ECUs) and the AFFA3 panel (CAN B) toward a MegaOpen board, so that
// board can be exercised on the desk. The logic is src/benchsim/core (pure,
// host-tested); this file is the two controllers, the console, WiFi and OTA.
//
// NOT A MEGAOPEN IMAGE. It transmits on both buses by design and must never be
// flashed onto a board in a car. tools/benchsim.py refuses the car's board.
#include <Arduino.h>
#include <SPI.h>
#include <ACAN2517FD.h>
#include <driver/twai.h>
#include <WiFi.h>
#include <WebServer.h>
#include <HTTPUpdateServer.h>
#include <Preferences.h>
#include <esp_attr.h>
#include <soc/rtc_cntl_reg.h>
#include <soc/usb_serial_jtag_reg.h>
#include "../board/BoardProfile.h"
#include "core/Hub.h"
#include "core/Wiring.h"
#include "../diag/IsoTp.h"
#include "gen/PageGz.h"
#include "../canprobe/CanProbe.h"

#if __has_include("../secrets.h")
#  include "../secrets.h"
#endif

namespace
{
    using Bsim::Msg;

    // ---- the log: USB console + a ring for /log ------------------------------------

    struct LogSink : Bsim::Log {
        static constexpr int N = 320, W = 240;
        char     ring[N][W];
        uint32_t seq = 0;   // lines written; line k is ring[k % N]
        // The ring only: the console task prints it. A USB-Serial-JTAG write
        // blocks while the PC has the port closed (measured: the buses stopped
        // with it), so nothing that holds the lock ever touches Serial.
        void line(const char* t) override
        {
            snprintf(ring[seq % N], W, "%s", t);
            ++seq;
        }
    };
    LogSink g_log;

    // The CAN task and the web server's (the Arduino loop) share the hub, the
    // controllers and the log ring: one recursive lock. The CAN task holds it
    // for one pass at a time; a web request for the time it reads or commands.
    SemaphoreHandle_t g_mx = nullptr;
    struct Lock {
        Lock() { xSemaphoreTakeRecursive(g_mx, portMAX_DELAY); }
        ~Lock() { xSemaphoreGiveRecursive(g_mx); }
    };

    // ---- the two controllers ---------------------------------------------------------

    struct Ctrl : Bsim::Port {
        uint32_t tx = 0, txFail = 0, rx = 0;
        virtual bool    begin(bool carRole) = 0;   // carRole: transmit without needing an ACK
        virtual bool    recv(Msg& m) = 0;
        virtual uint8_t tec() = 0;
        virtual uint8_t rec() = 0;
        virtual void    service() {}
        virtual bool    sendOnce(const Msg& m) { return send(m); }
    };

    SPIClass   g_spi(HSPI);
    ACAN2517FD g_mcp(Board::PIN_CAN2_CS, g_spi, Board::PIN_CAN2_INT);
    volatile bool s_mcpInt = false;
    void IRAM_ATTR mcpIsr() { s_mcpInt = true; }

    // CAN A: the MCP2518FD. In the car role a frame is sent ONCE (no
    // retransmission): toward the DUT's listen-only controller nobody ACKs,
    // the TEC climbs to error passive in 16 frames, and from then on each
    // frame goes out once with a recessive (passive) error flag that leaves it
    // valid for a listening node. With retransmission on it would repeat the
    // first frame for ever.
    struct McpCtl : Ctrl {
        bool on = false;
        bool begin(bool carRole) override
        {
            if (on) g_mcp.end();
            on = false;
            ACAN2517FDSettings s(ACAN2517FDSettings::OSC_40MHz, 500UL * 1000UL, DataBitRateFactor::x1);
            s.mRequestedMode = ACAN2517FDSettings::Normal20B;
            s.mControllerTransmitFIFORetransmissionAttempts =
                carRole ? ACAN2517FDSettings::Disabled : ACAN2517FDSettings::UnlimitedNumber;
            s.mDriverTransmitFIFOSize = 64;
            s.mControllerTransmitFIFOSize = 8;
            s.mControllerTXQSize = 0;
            s.mControllerTransmitFIFOPayload = ACAN2517FDSettings::PAYLOAD_8;
            s.mControllerReceiveFIFOPayload = ACAN2517FDSettings::PAYLOAD_8;
            s.mControllerReceiveFIFOSize = 24;
            s.mDriverReceiveFIFOSize = 256;
            const uint32_t err = g_mcp.begin(s, mcpIsr);
            if (err) {
                Bsim::sayf(g_log, "ERR mcp begin 0x%lX", (unsigned long)err);
                g_mcp.end();
                return false;
            }
            on = true;
            s_mcpInt = true;
            return true;
        }
        void service() override
        {
            if (!on) return;
            if (s_mcpInt || digitalRead(Board::PIN_CAN2_INT) == LOW) {
                s_mcpInt = false;
                g_mcp.isr_poll_core();
            }
        }
        bool recv(Msg& m) override
        {
            if (!on) return false;
            CANFDMessage f;
            while (g_mcp.receive(f)) {
                if (f.type != CANFDMessage::CAN_DATA || f.ext) continue;
                m.id = f.id;
                m.len = f.len > 8 ? 8 : f.len;
                memset(m.d, 0, 8);
                memcpy(m.d, f.data, m.len);
                ++rx;
                return true;
            }
            return false;
        }
        bool send(const Msg& m) override
        {
            if (!on) return false;
            CANFDMessage f;
            f.id = m.id;
            f.ext = false;
            f.type = CANFDMessage::CAN_DATA;
            f.len = m.len;
            memcpy(f.data, m.d, m.len);
            const bool ok = g_mcp.tryToSend(f);
            ok ? ++tx : ++txFail;
            return ok;
        }
        uint8_t tec() override { return on ? (uint8_t)(g_mcp.errorCounters() >> 8) : 0; }
        uint8_t rec() override { return on ? (uint8_t)g_mcp.errorCounters() : 0; }
    };

    // CAN B: the S3's TWAI. In the car role NO_ACK (self-test) mode: a frame
    // counts as sent without an ACK, and frames from others are still
    // received and acknowledged.
    struct TwaiCtl : Ctrl {
        bool on = false;
        bool begin(bool carRole) override
        {
            if (on) { twai_stop(); twai_driver_uninstall(); }
            on = false;
            twai_general_config_t g = TWAI_GENERAL_CONFIG_DEFAULT((gpio_num_t)Board::PIN_CAN_TX, (gpio_num_t)Board::PIN_CAN_RX,
                                                                  carRole ? TWAI_MODE_NO_ACK : TWAI_MODE_NORMAL);
            g.rx_queue_len = 128;
            g.tx_queue_len = 32;
            g.alerts_enabled = TWAI_ALERT_BUS_OFF | TWAI_ALERT_BUS_RECOVERED | TWAI_ALERT_ERR_PASS;
            const twai_timing_config_t t = TWAI_TIMING_CONFIG_500KBITS();
            const twai_filter_config_t f = TWAI_FILTER_CONFIG_ACCEPT_ALL();
            if (twai_driver_install(&g, &t, &f) != ESP_OK) { Bsim::sayf(g_log, "ERR twai install"); return false; }
            if (twai_start() != ESP_OK) { twai_driver_uninstall(); Bsim::sayf(g_log, "ERR twai start"); return false; }
            on = true;
            return true;
        }
        void service() override
        {
            if (!on) return;
            uint32_t a = 0;
            if (twai_read_alerts(&a, 0) != ESP_OK) return;
            if (a & TWAI_ALERT_BUS_OFF) { Bsim::sayf(g_log, "W twai bus-off: recovering"); twai_initiate_recovery(); }
            if (a & TWAI_ALERT_BUS_RECOVERED) twai_start();
        }
        bool recv(Msg& m) override
        {
            if (!on) return false;
            twai_message_t f;
            while (twai_receive(&f, 0) == ESP_OK) {
                if (f.extd || f.rtr) continue;
                m.id = f.identifier;
                m.len = f.data_length_code > 8 ? 8 : f.data_length_code;
                memset(m.d, 0, 8);
                memcpy(m.d, f.data, m.len);
                ++rx;
                return true;
            }
            return false;
        }
        bool sendFlags(const Msg& m, bool once)
        {
            if (!on) return false;
            twai_message_t f = {};
            f.identifier = m.id;
            f.data_length_code = m.len;
            f.ss = once ? 1 : 0;
            memcpy(f.data, m.d, m.len);
            const bool ok = twai_transmit(&f, 0) == ESP_OK;
            ok ? ++tx : ++txFail;
            return ok;
        }
        bool send(const Msg& m) override { return sendFlags(m, false); }
        bool sendOnce(const Msg& m) override { return sendFlags(m, true); }
        uint8_t tec() override
        {
            twai_status_info_t s;
            return on && twai_get_status_info(&s) == ESP_OK ? (uint8_t)(s.tx_error_counter > 255 ? 255 : s.tx_error_counter) : 0;
        }
        uint8_t rec() override
        {
            twai_status_info_t s;
            return on && twai_get_status_info(&s) == ESP_OK ? (uint8_t)(s.rx_error_counter > 255 ? 255 : s.rx_error_counter) : 0;
        }
    };

    McpCtl  g_mcpCtl;
    TwaiCtl g_twaiCtl;
    Ctrl*   ctl(Bsim::Ctl c) { return c == Bsim::Ctl::Mcp ? static_cast<Ctrl*>(&g_mcpCtl) : &g_twaiCtl; }

    Bsim::Hub     g_hub;
    Bsim::Verdict g_wiring;
    Ctrl*         g_car = &g_mcpCtl;
    Ctrl*         g_panel = &g_twaiCtl;
    uint16_t      g_wrongSide = 0;   // frames of the other role heard since the roles were set
    char          g_name[16];

    // ---- the wiring probe -------------------------------------------------------------

    void classify(Bsim::Probe& p, const Msg& m)
    {
        if (m.id == 0x3AF) ++p.sync;
        else if (m.id == 0x3CF) ++p.ownProbe;       // the DUT never sends 0x3CF: our other port's probe
        else if (m.id >= 0x700 && m.id <= 0x7EF && m.id != 0x7E8 && m.id != 0x764 && m.id != 0x765) ++p.diag;
        else ++p.other;
    }

    void drainInto(Bsim::Probe& pm, Bsim::Probe& pt, uint32_t ms)
    {
        const uint32_t until = millis() + ms;
        Msg m;
        while ((int32_t)(millis() - until) < 0) {
            g_mcpCtl.service();
            while (g_mcpCtl.recv(m)) classify(pm, m);
            while (g_twaiCtl.recv(m)) classify(pt, m);
            delay(1);
        }
    }

    void applyRoles()
    {
        g_car = ctl(g_wiring.car);
        g_panel = ctl(g_wiring.panel);
        g_car->begin(true);
        g_panel->begin(false);
        g_wrongSide = 0;
    }

    void runWiring()
    {
        Bsim::sayf(g_log, "WIRING probing: the panel's 3CF 61 11 01 on each port, ACK and 0x3AF watched");
        g_mcpCtl.begin(true);      // one-shot: a NACKed probe raises the TEC once
        g_twaiCtl.begin(false);
        Bsim::Probe pm, pt;
        Msg probe;
        probe.id = 0x3CF;
        const uint8_t pb[8] = {0x61, 0x11, 0x01, 0xA3, 0xA3, 0xA3, 0xA3, 0xA3};
        memcpy(probe.d, pb, 8);
        drainInto(pm, pt, 200);
        for (int round = 0; round < 4; ++round) {
            for (int side = 0; side < 2; ++side) {
                Ctrl* c = side ? static_cast<Ctrl*>(&g_twaiCtl) : &g_mcpCtl;
                Bsim::Probe& p = side ? pt : pm;
                const uint8_t before = c->tec();
                if (!c->sendOnce(probe)) continue;
                ++p.sent;
                drainInto(pm, pt, 40);
                const uint8_t after = c->tec();
                if (after > before) ++p.nacked;
                else ++p.acked;
            }
            drainInto(pm, pt, 150);
        }
        drainInto(pm, pt, 1000);   // the DUT's answer (BA / B0) to the last probes
        g_wiring = Bsim::decide(pm, pt);
        Bsim::sayf(g_log, "WIRING mcp(CAN A): sent=%u ack=%u nack=%u 3AF=%u diag=%u other=%u own=%u",
                   pm.sent, pm.acked, pm.nacked, pm.sync, pm.diag, pm.other, pm.ownProbe);
        Bsim::sayf(g_log, "WIRING twai(CAN B): sent=%u ack=%u nack=%u 3AF=%u diag=%u other=%u own=%u",
                   pt.sent, pt.acked, pt.nacked, pt.sync, pt.diag, pt.other, pt.ownProbe);
        Bsim::sayf(g_log, "WIRING verdict=%s certain=%u car=%s(%s) panel=%s(%s): %s",
                   g_wiring.joined ? "joined" : (g_wiring.straight() ? "straight" : "crossed"), g_wiring.certain ? 1 : 0,
                   Bsim::ctlName(g_wiring.car), Bsim::ctlPort(g_wiring.car), Bsim::ctlName(g_wiring.panel),
                   Bsim::ctlPort(g_wiring.panel), g_wiring.why);
        Bsim::sayf(g_log, "WIRING this board's %s <-> the DUT's CAN A (car); this board's %s <-> the DUT's CAN B (panel)",
                   Bsim::ctlPort(g_wiring.car), Bsim::ctlPort(g_wiring.panel));
        applyRoles();
    }

    // ---- network: STA from MegaOpen's own NVS (read only), an AP, OTA ----------------

    WebServer        g_http(80);
    HTTPUpdateServer g_ota;

    void jsonStr(String& o, const char* t)
    {
        o += '"';
        for (; *t; ++t) {
            const char c = *t;
            if (c == '"' || c == '\\') { o += '\\'; o += c; }
            else if ((unsigned char)c < 0x20) o += ' ';
            else o += c;
        }
        o += '"';
    }

    // GET /api/poll?g=<glass seq>&l=<log seq>: the status, the car's controls,
    // the glass when it changed, the log lines after l.
    void poll()
    {
        const long g = g_http.hasArg("g") ? g_http.arg("g").toInt() : -1;
        uint32_t l = (uint32_t)g_http.arg("l").toInt();
        String o;
        o.reserve(6000);
        {
            Lock lk;
            char b[1600];
            snprintf(b, sizeof(b),
                     "{\"st\":{\"name\":\"%s\",\"up\":%lu,\"wiring\":\"%s\",\"certain\":%s,\"car\":\"%s\",\"panelCtl\":\"%s\","
                     "\"panel\":\"%s\",\"ctx\":%lu,\"crx\":%lu,\"ctec\":%u,\"ptx\":%lu,\"prx\":%lu,\"rq\":[%lu,%lu,%lu]},\"car\":",
                     g_name, (unsigned long)millis(), g_wiring.joined ? "joined" : (g_wiring.straight() ? "straight" : "crossed"),
                     g_wiring.certain ? "true" : "false", Bsim::ctlName(g_wiring.car), Bsim::ctlName(g_wiring.panel),
                     Bsim::PanelSim::stateName(g_hub.panel.state()), (unsigned long)g_car->tx, (unsigned long)g_car->rx,
                     g_car->tec(), (unsigned long)g_panel->tx, (unsigned long)g_panel->rx, (unsigned long)g_hub.clim.requests,
                     (unsigned long)g_hub.uch.requests, (unsigned long)g_hub.eng.requests);
            o += b;
            g_hub.car.json(b, sizeof(b));
            o += b;
            o += ",\"clim\":";
            g_hub.clim.climJson(b, sizeof(b));
            o += b;
            const uint32_t gs = g_hub.panel.glass.seq();
            o += ",\"gseq\":";
            o += String(gs);
            if (g < 0 || (uint32_t)g != gs) {
                g_hub.panel.glass.json(b, sizeof(b));
                o += ",\"glass\":";
                o += b;
            }
            o += ",\"log\":[";
            const uint32_t first = g_log.seq > (uint32_t)LogSink::N ? g_log.seq - LogSink::N : 0;
            if (l < first) l = first;
            for (uint32_t k = l; k < g_log.seq; ++k) {
                if (k > l) o += ',';
                o += '[';
                o += String(k + 1);
                o += ',';
                jsonStr(o, g_log.ring[k % LogSink::N]);
                o += ']';
            }
            o += "]}";
        }
        g_http.send(200, "application/json", o);
    }

    void netBegin()
    {
        String ssid, pass;
        Preferences p;
        // Its own (the `wifi` command), else MegaOpen 1.x's, read only:
        // flashing MegaOpen back finds them intact. MegaOpen 2.0's migration
        // drops `ssid`/`pass` (no WiFi there): a 2.0 run on this board left
        // the emulator off the network (2026-12-15, mo-8428).
        if (p.begin("benchsim", true)) {
            ssid = p.getString("ssid", "");
            pass = p.getString("pass", "");
            p.end();
        }
        if (!ssid.length() && p.begin("megaopen", true)) {
            ssid = p.getString("ssid", "");
            pass = p.getString("pass", "");
            p.end();
        }
#ifdef MO_WIFI_SSID
        if (!ssid.length()) { ssid = MO_WIFI_SSID; pass = MO_WIFI_PASS; }
#endif
        WiFi.persistent(false);
        WiFi.mode(WIFI_AP_STA);
        WiFi.setHostname("benchsim");
        char ap[24];
        snprintf(ap, sizeof(ap), "BenchSim-%s", g_name + 3);
        WiFi.softAP(ap, "megaopen");
        if (ssid.length()) WiFi.begin(ssid.c_str(), pass.c_str());
        Bsim::sayf(g_log, "NET AP %s (192.168.4.1), STA %s", ap, ssid.length() ? ssid.c_str() : "(none)");

        g_ota.setup(&g_http, "/update");   // GET: a form; POST: the image (curl -F "firmware=@x.bin" http://ip/update)
        // The page (web/benchsim/, gzipped by tools/benchsim_page.py): the glass,
        // the panel's keys, the car, the ECUs, the log. One poll feeds it.
        g_http.on("/", HTTP_GET, []() {
            g_http.sendHeader("Content-Encoding", "gzip");
            g_http.sendHeader("Cache-Control", "no-cache");
            g_http.send_P(200, "text/html", (const char*)BENCHSIM_PAGE_GZ, BENCHSIM_PAGE_GZ_LEN);
        });
        g_http.on("/api/poll", HTTP_GET, []() { poll(); });
        g_http.on("/api/frames", HTTP_POST, []() {
            // A replay batch from the page: `f <id> <hex>` lines.
            const String body = g_http.arg("plain");
            uint32_t n = 0;
            {
                Lock lk;
                int a = 0;
                while (a < (int)body.length()) {
                    int e = body.indexOf('\n', a);
                    if (e < 0) e = body.length();
                    const String line = body.substring(a, e);
                    if (line.startsWith("f ")) { g_hub.command(line.c_str(), millis(), *g_car, *g_panel, g_log); ++n; }
                    a = e + 1;
                }
            }
            g_http.send(200, "text/plain", String(n));
        });
        g_http.on("/api/status", HTTP_GET, []() {
            Lock lk;
            char b[600];
            snprintf(b, sizeof(b),
                     "{\"app\":\"benchsim\",\"name\":\"%s\",\"ip\":\"%s\",\"uptimeMs\":%lu,\"mode\":\"%s\",\"checkinj\":%s,"
                     "\"wiring\":{\"verdict\":\"%s\",\"certain\":%s,\"car\":\"%s\",\"panel\":\"%s\"},"
                     "\"panel\":\"%s\",\"car\":{\"tx\":%lu,\"rx\":%lu,\"tec\":%u},\"panelBus\":{\"tx\":%lu,\"rx\":%lu,\"tec\":%u},"
                     "\"logSeq\":%lu,\"heap\":%u}",
                     g_name, WiFi.localIP().toString().c_str(), (unsigned long)millis(), Bsim::carModeName(g_hub.car.mode()),
                     g_hub.car.checkInj() ? "true" : "false",
                     g_wiring.joined ? "joined" : (g_wiring.straight() ? "straight" : "crossed"), g_wiring.certain ? "true" : "false",
                     Bsim::ctlName(g_wiring.car), Bsim::ctlName(g_wiring.panel), Bsim::PanelSim::stateName(g_hub.panel.state()),
                     (unsigned long)g_car->tx, (unsigned long)g_car->rx, g_car->tec(), (unsigned long)g_panel->tx,
                     (unsigned long)g_panel->rx, g_panel->tec(), (unsigned long)g_log.seq, (unsigned)ESP.getFreeHeap());
            g_http.send(200, "application/json", b);
        });
        g_http.on("/log", HTTP_GET, []() {
            Lock lk;
            uint32_t since = (uint32_t)g_http.arg("since").toInt();
            const uint32_t first = g_log.seq > (uint32_t)LogSink::N ? g_log.seq - LogSink::N : 0;
            if (since < first) since = first;
            String out;
            for (uint32_t k = since; k < g_log.seq; ++k) {
                out += String(k + 1);
                out += ' ';
                out += g_log.ring[k % LogSink::N];
                out += '\n';
            }
            g_http.send(200, "text/plain", out);
        });
        g_http.begin();
    }

    // ---- the wire probe (src/canprobe/CanProbe.h) ----------------------------------------
    // `wire ...` takes both controllers away from the emulator until `wire off`:
    //   wire flood both|twai|mcp  send 0x5E1 on the TWAI (NO_ACK mode) and/or
    //                             0x5E2 on the MCP (Normal20B, one shot), one a ms each
    //   wire listen               send nothing: GPIO6 sampled (TX recessive) and the
    //                             MCP in ListenOnly, in turns, each logged
    //   wire cap | wire contention | wire self | wire echo [ns/bit] | wire mcpinfo | wire mcplisten [normal]
    //                             one measurement now
    //   wire off                  back to the emulator (the roles as probed)
    enum class Wire : uint8_t { Off, Idle, Flood, Listen };
    Wire     g_wire = Wire::Off;
    bool     g_floodTwai = false, g_floodMcp = false;
    uint32_t g_floodSeq = 0, g_floodNext = 0, g_floodTwaiOk = 0, g_floodMcpOk = 0, g_floodT0 = 0;

    void wireSay(const char* l) { Bsim::sayf(g_log, "WIRE %s", l); }

    void wireRelease()
    {
        if (g_mcpCtl.on) { g_mcp.end(); g_mcpCtl.on = false; }
        if (g_twaiCtl.on) { twai_stop(); twai_driver_uninstall(); g_twaiCtl.on = false; }
    }

    void wirePass()
    {
        if (g_wire == Wire::Flood) {
            g_mcpCtl.service();
            g_twaiCtl.service();
            const uint32_t now = micros();
            if ((int32_t)(now - g_floodNext) >= 0) {
                g_floodNext = now + 1000;
                Msg m;
                m.len = 8;
                const uint8_t d[8] = {(uint8_t)(g_floodSeq >> 8), (uint8_t)g_floodSeq, 0xCA, 0xFE, 0x55, 0xAA, 0x0F, 0xF0};
                memcpy(m.d, d, 8);
                ++g_floodSeq;
                if (g_floodTwai) { m.id = 0x5E1; if (g_twaiCtl.sendOnce(m)) ++g_floodTwaiOk; }
                if (g_floodMcp) { m.id = 0x5E2; if (g_mcpCtl.sendOnce(m)) ++g_floodMcpOk; }
            }
            Msg r;
            while (g_mcpCtl.recv(r)) {}
            while (g_twaiCtl.recv(r)) {}
            static uint32_t s_hb = 0;
            if (millis() - s_hb >= 2000) {
                s_hb = millis();
                Bsim::sayf(g_log, "WIRE flooding %lus: twai 5E1 sent=%lu tec=%u rec=%u heard=%lu | mcp 5E2 sent=%lu tec=%u rec=%u heard=%lu",
                           (unsigned long)((millis() - g_floodT0) / 1000), (unsigned long)g_floodTwaiOk, g_twaiCtl.tec(),
                           g_twaiCtl.rec(), (unsigned long)g_twaiCtl.rx, (unsigned long)g_floodMcpOk, g_mcpCtl.tec(),
                           g_mcpCtl.rec(), (unsigned long)g_mcpCtl.rx);
            }
        } else if (g_wire == Wire::Listen) {
            CanProbe::capture("emu rx", false, 3, 35000);
            CanProbe::mcpListen(g_spi, false, 1500);
        }
    }

    void wireCommand(const char* a)
    {
        while (*a == ' ') ++a;
        CanProbe::setSay(wireSay);
        if (!strncmp(a, "off", 3)) {
            wireRelease();
            g_wire = Wire::Off;
            applyRoles();
            Bsim::sayf(g_log, "WIRE off: the emulator again");
            return;
        }
        wireRelease();
        if (!strncmp(a, "flood", 5)) {
            const char* w = a + 5;
            while (*w == ' ') ++w;
            g_floodTwai = !strncmp(w, "both", 4) || !strncmp(w, "twai", 4);
            g_floodMcp = !strncmp(w, "both", 4) || !strncmp(w, "mcp", 3);
            if (g_floodTwai) g_twaiCtl.begin(true);   // NO_ACK mode
            if (g_floodMcp) g_mcpCtl.begin(true);     // Normal20B, one shot
            g_floodSeq = g_floodTwaiOk = g_floodMcpOk = 0;
            g_twaiCtl.rx = g_mcpCtl.rx = 0;
            g_floodNext = micros();
            g_floodT0 = millis();
            g_wire = Wire::Flood;
            Bsim::sayf(g_log, "WIRE flood: twai(5E1)=%d mcp(5E2)=%d", g_floodTwai, g_floodMcp);
        } else if (!strncmp(a, "listen", 6)) {
            g_wire = Wire::Listen;
            Bsim::sayf(g_log, "WIRE listen: silent; GPIO6 sampled and the MCP in ListenOnly, in turns");
        } else {
            g_wire = Wire::Idle;   // both controllers off until `wire off` or another `wire`
            if (!strncmp(a, "cap", 3)) CanProbe::capture("emu rx", false, 3, 35000);
            else if (!strncmp(a, "contention", 10)) CanProbe::capture("emu contention", true, 3, 5000);
            else if (!strncmp(a, "self", 4)) CanProbe::selfCapture("emu");
            else if (!strncmp(a, "echo", 4)) CanProbe::echo("emu", a[4] ? (uint32_t)atoi(a + 4) : 2000, 0x5C0);
            else if (!strncmp(a, "mcpinfo", 7)) CanProbe::mcpInfo(g_spi);
            else if (!strncmp(a, "mcplisten", 9)) CanProbe::mcpListen(g_spi, strstr(a, "normal") != nullptr, 3000);
            else Bsim::sayf(g_log, "ERR wire: flood both|twai|mcp, listen, cap, contention, self, echo [ns], mcpinfo, mcplisten [normal], off");
        }
    }

    // ---- commands from the console and from /cmd -------------------------------------

    void status()
    {
        Bsim::sayf(g_log, "STATUS name=%s app=benchsim ip=%s up=%lus wiring=%s car=%s panel=%s mcp tec=%u rec=%u twai tec=%u rec=%u",
                   g_name, WiFi.localIP().toString().c_str(), (unsigned long)(millis() / 1000),
                   g_wiring.joined ? "joined" : (g_wiring.straight() ? "straight" : "crossed"), Bsim::ctlName(g_wiring.car),
                   Bsim::ctlName(g_wiring.panel), g_mcpCtl.tec(), g_mcpCtl.rec(), g_twaiCtl.tec(), g_twaiCtl.rec());
    }

    // `selftest`, only with our two ports on one wire: MegaOpen's own ISO-TP
    // client (Diag::IsoTp) on the panel-side controller asks the emulated ECUs
    // on the car-side one, so the replies cross the real bus between the
    // MCP2518FD and the TWAI. Proves the ECU side on hardware without a DUT.
    bool selfSend(uint32_t id, const uint8_t* d, uint8_t len, void*)
    {
        Msg m;
        m.id = id;
        m.len = len;
        memcpy(m.d, d, len);
        return g_panel->send(m);
    }

    void selftest()
    {
        if (!g_wiring.joined) { Bsim::sayf(g_log, "ERR selftest needs our CAN A and CAN B on one wire (wiring=joined)"); return; }
        struct Q { uint32_t tx, rx; uint8_t n; uint8_t q[3]; uint16_t want; };
        static const Q QS[] = {
            {0x7E0, 0x7E8, 3, {0x17, 0xFF, 0x00}, 2}, {0x7E0, 0x7E8, 2, {0x21, 0xA0}, 21}, {0x7E0, 0x7E8, 2, {0x21, 0xA6}, 39},
            {0x744, 0x764, 2, {0x21, 0xC1}, 18},      {0x744, 0x764, 2, {0x10, 0xC0}, 2},  {0x744, 0x764, 2, {0x21, 0x90}, 8},
            {0x745, 0x765, 2, {0x21, 0x14}, 26},      {0x745, 0x765, 2, {0x21, 0x15}, 12},
        };
        static uint8_t room[256];
        Diag::IsoTp tp(selfSend, nullptr, room, sizeof(room));
        int fails = 0;
        for (const Q& q : QS) {
            tp.clear();
            const uint32_t t0 = millis();
            if (!tp.start(q.tx, q.rx, q.q, q.n, t0, 1000)) { Bsim::sayf(g_log, "SELFTEST FAIL %03X: not sent", (unsigned)q.tx); ++fails; continue; }
            while (tp.status() == Diag::IsoTp::Status::Waiting && millis() - t0 < 4000) {
                const uint32_t now = millis();
                g_mcpCtl.service();
                g_twaiCtl.service();
                Msg m;
                while (g_car->recv(m)) g_hub.onCar(m, now, *g_car, g_log);
                while (g_panel->recv(m)) tp.onFrame(m.id, m.d, m.len, now);
                g_hub.tick(now, *g_car, *g_panel, g_log);
                tp.tick(now);
                delay(1);
            }
            const bool ok = tp.status() == Diag::IsoTp::Status::Ok && tp.replyLen() == q.want;
            Bsim::sayf(g_log, "SELFTEST %s %03X %02X %02X: %s, %u B in %lu ms", ok ? "PASS" : "FAIL", (unsigned)q.tx, q.q[0], q.q[1],
                       Diag::IsoTp::statusId(tp.status()), (unsigned)tp.replyLen(), (unsigned long)(millis() - t0));
            if (!ok) ++fails;
        }
        Bsim::sayf(g_log, "SELFTEST RESULT %s (%d failed)", fails ? "FAIL" : "PASS", fails);
    }

    // `wifi SSID PASS`: the home WiFi, kept in this image's own NVS namespace
    // and joined at once; `wifi`: the station's state. The password is never said.
    void wifiCommand(const char* a)
    {
        while (*a == ' ') ++a;
        if (!*a) {
            Bsim::sayf(g_log, "WIFI STA %s ip=%s", WiFi.status() == WL_CONNECTED ? "connected" : "not connected",
                       WiFi.localIP().toString().c_str());
            return;
        }
        const char* sp = strchr(a, ' ');
        if (!sp || sp == a || !sp[1]) { Bsim::sayf(g_log, "ERR wifi SSID PASS"); return; }
        const String ssid(a, (unsigned)(sp - a)), pass(sp + 1);
        Preferences p;
        if (!p.begin("benchsim", false)) { Bsim::sayf(g_log, "ERR wifi: NVS"); return; }
        p.putString("ssid", ssid);
        p.putString("pass", pass);
        p.end();
        WiFi.disconnect();
        WiFi.begin(ssid.c_str(), pass.c_str());
        Bsim::sayf(g_log, "OK wifi %s stored, joining", ssid.c_str());
    }

    void command(const char* line)
    {
        if (!strncmp(line, "status", 6)) { status(); return; }
        if (!strncmp(line, "selftest", 8)) { selftest(); return; }
        if (!strncmp(line, "wire", 4)) { wireCommand(line + 4); return; }
        if (!strncmp(line, "wifi", 4) && (line[4] == 0 || line[4] == ' ')) { wifiCommand(line + 4); return; }
        if (g_hub.command(line, millis(), *g_car, *g_panel, g_log) == Bsim::Hub::Action::Wiring) runWiring();
    }

    char     g_line[200];
    uint16_t g_lineLen = 0;

    void readConsole()
    {
        // A replay streams hundreds of lines a second: read all that is there.
        for (int budget = 4096; budget > 0 && Serial.available(); --budget) {
            const int c = Serial.read();
            if (c < 0) break;
            if (c == '\n' || c == '\r') {
                if (g_lineLen) {
                    g_line[g_lineLen] = 0;
                    command(g_line);
                    g_lineLen = 0;
                }
            } else if (g_lineLen + 1 < sizeof(g_line)) {
                g_line[g_lineLen++] = (char)c;
            }
        }
    }
}

namespace
{
    // Coming from a MegaOpen image by OTA, the USB PHY is still on USB-OTG
    // (TinyUSB set RTC_CNTL_USB_CONF, which a soft reset keeps), so this
    // image's console (the USB-Serial-JTAG) never shows on the PC. Hand the
    // PHY back, detach the pads so the host notices, and restart once (an
    // RTC_NOINIT word bounds it to one try per power-on).
    RTC_NOINIT_ATTR uint32_t s_usbFix;
    void usbBackToJtag()
    {
        if (!(READ_PERI_REG(RTC_CNTL_USB_CONF_REG) & RTC_CNTL_SW_HW_USB_PHY_SEL)) return;
        if (s_usbFix == 0xB5B5B5B5u) return;
        s_usbFix = 0xB5B5B5B5u;
        CLEAR_PERI_REG_MASK(RTC_CNTL_USB_CONF_REG, RTC_CNTL_SW_HW_USB_PHY_SEL | RTC_CNTL_SW_USB_PHY_SEL | RTC_CNTL_USB_PAD_ENABLE);
        CLEAR_PERI_REG_MASK(USB_SERIAL_JTAG_CONF0_REG, USB_SERIAL_JTAG_USB_PAD_ENABLE);
        pinMode(19, OUTPUT_OPEN_DRAIN);
        pinMode(20, OUTPUT_OPEN_DRAIN);
        digitalWrite(19, LOW);
        digitalWrite(20, LOW);
        delay(300);
        esp_restart();
    }
}

static void canTask(void*);
static void consoleTask(void*);

void setup()
{
    usbBackToJtag();
    g_mx = xSemaphoreCreateRecursiveMutex();
    Serial.setRxBufferSize(8192);
    Serial.begin(115200);
    Serial.setTxTimeoutMs(0);   // no PC on the port: drop, never block the buses
    snprintf(g_name, sizeof(g_name), "mo-%04X", (unsigned)(uint16_t)(ESP.getEfuseMac() & 0xFFFF));
    delay(300);
    Bsim::sayf(g_log, "BENCHSIM %s up (built %s %s): car on CAN A, panel on CAN B until the probe says otherwise", g_name,
               __DATE__, __TIME__);
    g_spi.begin(Board::PIN_CAN2_SCK, Board::PIN_CAN2_MISO, Board::PIN_CAN2_MOSI);
    netBegin();
    runWiring();
    g_hub.begin(millis());
    Bsim::sayf(g_log, "MODE drive; panel on; type help");
    g_http.on("/cmd", HTTP_GET, []() {
        String out;
        {
            Lock lk;
            const uint32_t from = g_log.seq;
            command(g_http.arg("c").c_str());
            for (uint32_t k = from; k < g_log.seq; ++k) {
                out += g_log.ring[k % LogSink::N];
                out += '\n';
            }
        }
        g_http.send(200, "text/plain", out.length() ? out : String("OK\n"));
    });
    // The buses on their own task above the loop's: a slow web client (the
    // WebServer waits up to 5 s for a request's bytes) must not stop the car.
    xTaskCreatePinnedToCore(canTask, "can", 12288, nullptr, 5, nullptr, 1);
    xTaskCreatePinnedToCore(consoleTask, "console", 4096, nullptr, 1, nullptr, 0);
}

void loop()
{
    g_http.handleClient();
    delay(2);
}

static void canPass()
{
    const uint32_t now = millis();
    g_mcpCtl.service();
    g_twaiCtl.service();
    Msg m;
    for (int i = 0; i < 64 && g_car->recv(m); ++i) {
        if (m.id == 0x3AF && !g_wiring.joined) ++g_wrongSide;   // the panel's heartbeat on the car side: swapped
        g_hub.onCar(m, now, *g_car, g_log);
    }
    for (int i = 0; i < 64 && g_panel->recv(m); ++i) {
        if (m.id == 0x3AF && !g_wiring.certain && !g_wiring.joined) {
            g_wiring.certain = true;
            g_wiring.why = "the DUT's panel side (0x3AF) answered on the panel port";
            Bsim::sayf(g_log, "WIRING confirmed: car=%s(%s) panel=%s(%s)", Bsim::ctlName(g_wiring.car), Bsim::ctlPort(g_wiring.car),
                       Bsim::ctlName(g_wiring.panel), Bsim::ctlPort(g_wiring.panel));
        }
        if ((m.id == 0x7E0 || m.id == 0x744 || m.id == 0x745) && !g_wiring.joined) ++g_wrongSide;
        g_hub.onPanel(m, now, *g_panel, g_log);
    }
    // Wiring not proven: ask the car port too, once every 2 s, with the panel's
    // wake-up. Only the DUT's panel side answers it (0x3AF), and that swaps.
    static uint32_t s_ask = 0;
    if (!g_wiring.certain && !g_wiring.joined && now - s_ask >= 2000) {
        s_ask = now;
        Msg q;
        q.id = 0x3CF;
        const uint8_t w[8] = {0x61, 0x11, 0x01, 0xA3, 0xA3, 0xA3, 0xA3, 0xA3};
        memcpy(q.d, w, 8);
        g_car->sendOnce(q);
    }
    // One frame is enough: the DUT's car side never sends 0x3AF, its panel side never 0x7E0.
    if (g_wrongSide >= 1) {
        const Bsim::Ctl was = g_wiring.car;
        g_wiring.car = g_wiring.panel;
        g_wiring.panel = was;
        g_wiring.certain = true;
        g_wiring.why = "swapped at run time: the DUT's frames came in on the other port";
        Bsim::sayf(g_log, "WIRING swapped: car=%s(%s) panel=%s(%s)", Bsim::ctlName(g_wiring.car), Bsim::ctlPort(g_wiring.car),
                   Bsim::ctlName(g_wiring.panel), Bsim::ctlPort(g_wiring.panel));
        applyRoles();
    }
    g_hub.tick(now, *g_car, *g_panel, g_log);
    readConsole();

    static uint32_t s_hb = 0;
    if (now - s_hb >= 10000) {
        s_hb = now;
        if (g_wiring.joined)
            Bsim::sayf(g_log, "W WIRING joined: this board's CAN A and CAN B are on one wire; wire A to the DUT's A and B to its B, apart");
        Bsim::sayf(g_log, "HB up=%lus mode=%s car tx=%lu fail=%lu rx=%lu tec=%u | panel %s tx=%lu rx=%lu tec=%u | reqs clim=%lu uch=%lu eng=%lu",
                   (unsigned long)(now / 1000), Bsim::carModeName(g_hub.car.mode()), (unsigned long)g_car->tx,
                   (unsigned long)g_car->txFail, (unsigned long)g_car->rx, g_car->tec(),
                   Bsim::PanelSim::stateName(g_hub.panel.state()), (unsigned long)g_panel->tx, (unsigned long)g_panel->rx,
                   g_panel->tec(), (unsigned long)g_hub.clim.requests, (unsigned long)g_hub.uch.requests,
                   (unsigned long)g_hub.eng.requests);
    }
}

static void canTask(void*)
{
    for (;;) {
        {
            Lock lk;
            if (g_wire == Wire::Off) canPass();
            else { wirePass(); readConsole(); }
        }
        vTaskDelay(1);
    }
}

// The log ring to the USB console, outside the lock: this task alone may block
// in Serial (the PC not reading); a ring lapped meanwhile is said, not hidden.
static void consoleTask(void*)
{
    uint32_t sent = 0;
    static char line[LogSink::W];
    for (;;) {
        bool have = false;
        uint32_t lost = 0;
        {
            Lock lk;
            if (g_log.seq - sent > (uint32_t)LogSink::N) {
                lost = g_log.seq - LogSink::N - sent;
                sent = g_log.seq - LogSink::N;
            }
            if (sent < g_log.seq) {
                memcpy(line, g_log.ring[sent % LogSink::N], LogSink::W);
                ++sent;
                have = true;
            }
        }
        if (lost) Serial.printf("W console: %lu lines lost (the PC was not reading)\n", (unsigned long)lost);
        if (have) Serial.println(line);
        else vTaskDelay(5);
    }
}
