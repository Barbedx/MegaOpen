#pragma once
#include "../Features.h"
#if FEATURE_CAN2
#include <Arduino.h>
#include <atomic>
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "IVehicleSource.h"
#include "TxGate.h"
#include "../utils/Snapshot.h"

// The car's bus on the T-2CAN: CAN A, an MCP2518FD on SPI (docs/design/event-
// tasks.md, Step 5).
//
// LISTEN-ONLY, IN THE CHIP. The controller's own ListenOnly mode never drives
// the bus — no ACK, no error frames, no TX — so a firmware bug cannot touch the
// car. The one exception is CarDiag (src/app/CarDiag.h: the app's requests
// through the firewall, the engine stop-frame): setTransmit() puts the chip in normal mode, only while
// Bus::TxGate says so (a heard bus, no latched fault), and send() is its only
// way out. Any sign of trouble
// on the bus (TEC past the warning level, error passive, bus off) drops it
// straight back to listen-only and latches txFault().
//
// Classic CAN only: FD frames are counted and dropped (Frame carries 8 bytes),
// and so are remote frames, which carry no payload.
//
// OUR ISR, NOT THE LIBRARY'S. The library's isr() would wake its own
// "ACAN2517Handler" task (priority 16, any core), which drains the chip with
// interrupts masked and appends to the receive ring while another task removes
// from it, with no lock. Ours raises a flag and notifies the car task, so that
// task blocks for ever (1 kB, 0 wakes) and every SPI and ring access happens
// on the car task: begin(), the chip service, receive(), the error counters,
// the restarts. Nothing else may call into this object except status().
//
// THE LEVEL IS THE TRUTH. INT is armed on a falling edge only after the chip
// has gone listen-only, and a frame in between leaves INT low with no edge to
// come. Every wake services the chip on the flag OR on INT simply
// being low; `intKicks` counts the times the level found what no edge said.
//
// ONE RATE: 500 kbit/s (Bus::TxGate::BITRATE; the X84's bus, owner
// 2026-12-14: no autobaud since 2.0). Each mode change is end() and a fresh
// begin(): end() detaches the ISR, resets the chip, deletes the library's
// handler task and frees its rings; begin() creates them again. So nothing —
// task, ISR, buffer — outlives its mode (ACAN2517FD 2.1.16, ACAN2517FD.cpp:505,
// :509, :543-575).
class Mcp2518Source : public IVehicleSource {
public:
    static Mcp2518Source& instance();

    // setup(): the task our ISR notifies (the car task). nullptr = flag only.
    void setNotifyTask(TaskHandle_t t);

    // ---- the car task --------------------------------------------------------
    const char* name() const override { return "can2"; }
    bool        begin() override;
    void        service(uint32_t nowMs) override;
    size_t      drain(Frame* out, size_t max, uint32_t nowMs) override;
    bool        notifies() const override { return true; }
    // 500k while the controller runs; 0 when it is down.
    uint32_t    bitrate() const override;
    Stats       stats() const override;

    // ---- the diagnostic requests (car task; src/app/CarDiag.cpp is the only user) --
    // Normal mode (the chip ACKs and may send) or back to listen-only: a
    // controller restart either way, a few ms of frames lost. false: refused
    // (Bus::TxGate: the controller down, a latched fault, a quiet bus).
    // `once`: every frame goes out one time, never repeated by the controller
    // (the fog test, src/diag/FogTest.h: a clash with the UCH's own frame is
    // then one error, not a row of them). It ends with setTransmit(false),
    // or with setTransmit(true): the plain normal mode.
    bool setTransmit(bool on, uint32_t nowMs, bool once = false);
    bool transmitting() const { return _tx; }
    // CiTREC now (car task, an SPI read of ~20 us): REC 7:0, TEC 15:8, flags 21:16.
    uint32_t errorsNow();
    // One classic 11-bit frame. false: listen-only, or the chip's queue is full.
    bool send(uint32_t id, const uint8_t* data, uint8_t len);
    // Normal mode ended on its own (bus trouble); setTransmit(true) is refused
    // until clearTxFault().
    bool txFault() const { return _txFault; }
    void clearTxFault() { _txFault = false; }

    struct Status {
        bool     live = false;        // the controller is running, listen-only
        bool     tx = false;          // normal mode (the diagnostic read), not listen-only
        bool     txFault = false;     // normal mode ended on bus trouble
        uint32_t txFrames = 0;        // frames sent since boot
        uint32_t bps = 0;             // 500k while live, 0 down
        uint32_t fps = 0;             // frames in the last second
        uint32_t frames = 0, fdDropped = 0, remoteDropped = 0;
        uint32_t intKicks = 0;        // INT found low with no edge seen
        uint32_t maskMaxUs = 0;       // longest chip service, interrupts masked
        uint32_t hwOverflows = 0;     // chip FIFO overruns (saturates at 255)
        uint32_t ringPeak = 0;        // driver ring high-water, of 256
        uint32_t trec = 0;            // CiTREC: REC 7:0, TEC 15:8, flags 21:16
        uint32_t bdiag1 = 0;          // CiBDIAG1: error flags 31:16, error-free count 15:0
        uint32_t restarts = 0;        // controller begin()s, mode changes included
        uint32_t beginErr = 0;        // the last begin()'s error bits, 0 = ok
    };
    // Published by the car task about 4 times a second; any task reads a copy.
    const Snapshot<Status>& status() const { return _snap; }

private:
    Mcp2518Source() = default;

    // Car task. end() if running, then begin() at 500k: listen-only, or
    // normal mode while _tx.
    bool start(uint32_t nowMs);
    void stop();
    void publish(uint32_t nowMs);

    bool     _live = false;
    bool     _begun = false;          // begin() ran (succeeded or not) since the last end()
    bool     _spiUp = false;
    bool     _tx = false, _txFault = false, _once = false;
    uint32_t _txFrames = 0, _txCheckAtMs = 0;

    // Counters: the car task's own.
    uint32_t _frames = 0, _fdDropped = 0, _remoteDropped = 0;
    uint32_t _intKicks = 0, _maskMaxUs = 0;
    bool     _anyRx = false;          // a frame since the controller started
    uint32_t _lastRxMs = 0;           // its time (Bus::TxGate)
    uint32_t _restarts = 0, _beginErr = 0;
    uint32_t _retryAtMs = 0;          // a failed begin() is retried from here
    uint32_t _fpsCount = 0, _fpsAtMs = 0, _fps = 0;
    uint32_t _publishAtMs = 0;
    uint32_t _trec = 0, _bdiag1 = 0;
    Snapshot<Status> _snap;
};
#endif
