#pragma once
#include <stddef.h>
#include <stdint.h>

// One diagnostic read on CAN A: the climate ECU's `21 C1` (DDT2000
// Climatisation_regulee_Redesign_P0_X84_SERIE, "Informations Systeme n°1"),
// which carries the cabin temperature no broadcast frame has. KWP2000 over
// ISO-TP, physical addressing, 0x744 -> 0x764.
//
// THE ONLY TRANSMIT ON THE CAR BUS. CAN A is listen-only (CLAUDE.md) except
// for what this file lets out, all of it to 0x744:
//   * the polling reads `21 C1` and `21 90` (allowed()), and for the owner's
//     one-shot sweep (App::CarDiag::sweep()) the other reads DDT lists for
//     this ECU: `21 80`, `21 C0`, `21 C2`, `21 A0` (trame étude);
//   * `10 C0` (open the extended session, as PyRen and DDT4all do first,
//     "ECU uses SDS 10C0"), `3E 01` (tester present), `10 81` (back to the
//     default session): the sweep, and the polling read when diag.session
//     is on (off by default);
//   * flow control `30 00 00`, only in answer to a first frame from 0x764
//     while a request waits.
// A session is opened only when the owner asks (the sweep's button, or the
// diag.session switch): opening one is what the owner saw reboot the cluster
// once, and the sweep checks that by hand, the bus watched around each step. No functional (0x7DF)
// address, no write, no clear. Frames are sent as PyRen's ELM sends them with
// CAF0: the bytes given, no padding.
//
// Another ECU (owner's opt-in 2026-12-13, Авто › «Поворотники (UCH)»,
// off by default): the UCH, 0x745 -> 0x765, for the indicator faults DF012 /
// DF013. Its allowlist: `10 C0`, `21 14` (Trame 14, the faults), `21 15`
// (Trame 15, the analog readings: the indicator currents), `10 81`; flow
// control as above, only to a first frame from 0x765.
//
// The engine ECU (owner's decision 2026-12-13, after the Check Injection of
// that evening; Авто › «Стоп-кадр двигуна», NVS "diag/eng", ON by default):
// the Sagem S3000, 0x7E0 -> 0x7E8, reads only and in the default session (DDT
// S3000_A791_Can_1_X84: no deny_sds on these): `17 FF 00` (the fault codes),
// `21 A0` (general: battery, coolant, air, rpm, idle target), `21 A2`
// (throttle / pedal), `21 A6` (OBD: misfire). No session (10), no tester
// present, no clear (14), no write. Flow control as above, only to a first
// frame from 0x7E8.
//
// Pure (no Arduino): the host tests drive it with a fake send and a fake clock.
namespace Diag
{
    constexpr uint32_t CLIM_REQ  = 0x744;
    constexpr uint32_t CLIM_RESP = 0x764;
    constexpr uint32_t UCH_REQ   = 0x745;
    constexpr uint32_t UCH_RESP  = 0x765;
    constexpr uint32_t ENG_REQ   = 0x7E0;
    constexpr uint32_t ENG_RESP  = 0x7E8;
    constexpr uint32_t REPLY_TIMEOUT_MS = 1000;   // the first frame, and between frames
    constexpr uint32_t PENDING_TIMEOUT_MS = 5000; // after `7F 21 78`, response pending
    constexpr uint8_t  REPLY_MAX = 64;

    // The allowlist, the one choke point: the request bytes (no ISO-TP PCI)
    // this file may send: the reads `21 80 / C0 / C1 / C2 / 90 / A0`, and
    // `10 C0`, `3E 01`, `10 81`. Nothing else: no write (3B), no clear (14),
    // no routine (31), no reset (11), no IO control (30).
    bool allowed(const uint8_t* req, uint8_t n);
    // Per ECU: CLIM_REQ the list above, UCH_REQ `10 C0`, `21 14`, `21 15`,
    // `10 81`; ENG_REQ `17 FF 00`, `21 A0`, `21 A2`, `21 A6`; any other id nothing.
    bool allowed(uint32_t reqId, const uint8_t* req, uint8_t n);

    // false: not sent (the controller refused or is listen-only).
    using SendFn = bool (*)(uint32_t id, const uint8_t* data, uint8_t len, void* ctx);

    class Exchange {
    public:
        enum class Status : uint8_t {
            Idle,        // nothing asked
            Waiting,     // the request is out, the reply not complete
            Ok,          // a positive reply (SID + 0x40) is in reply()
            Negative,    // `7F SID NRC`: nrc()
            Timeout,     // no frame for REPLY_TIMEOUT_MS
            Refused,     // not on the allowlist: nothing was sent
            SendFailed,  // the controller did not take the frame
            Bad,         // a reply that is not ISO-TP sense (sequence, length)
        };

        // reqId: CLIM_REQ (its reply on CLIM_RESP) or UCH_REQ (UCH_RESP).
        Exchange(SendFn send, void* ctx, uint32_t reqId = CLIM_REQ, uint32_t respId = CLIM_RESP)
            : _send(send), _ctx(ctx), _reqId(reqId), _respId(respId) {}

        // One request at a time; false (and nothing sent) while one waits.
        bool start(const uint8_t* req, uint8_t n, uint32_t nowMs);
        // Every frame of the car bus may come here; only respId is read.
        void onFrame(uint32_t id, const uint8_t* data, uint8_t len, uint32_t nowMs);
        void tick(uint32_t nowMs);
        // Back to Idle after a result was read.
        void clear() { _st = Status::Idle; }

        Status         status() const { return _st; }
        uint8_t        nrc() const { return _nrc; }
        const uint8_t* reply() const { return _buf; }
        uint8_t        replyLen() const { return _have; }
        static const char* statusId(Status s);

    private:
        void done(Status s) { _st = s; }

        SendFn   _send;
        void*    _ctx;
        uint32_t _reqId, _respId;
        Status   _st = Status::Idle;
        uint8_t  _sid = 0;
        uint8_t  _nrc = 0;
        uint8_t  _buf[REPLY_MAX] = {};
        uint8_t  _want = 0, _have = 0, _seq = 0;
        uint32_t _lastMs = 0;
        uint32_t _limitMs = REPLY_TIMEOUT_MS;
    };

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

    // ---- the engine ECU (S3000, DDT S3000_A791_Can_1_X84) ----
    // `57 N (code hi, code lo, status) x N`: the code is the OBD P-code's
    // number (0x0335 = P0335); status bit 0x40 stored, 0x20 present (DDT's
    // bit 1 / bit 2 counted from the MSB), the low bits the failure type.
    // false: not 57, or shorter than N says (out still gets what came).
    struct EngDtc { uint16_t code = 0; uint8_t status = 0; };
    constexpr uint8_t ENG_DTC_MAX = 20;          // 2 + 3 x 20 fits REPLY_MAX
    bool decodeEngDtc(const uint8_t* r, uint8_t n, EngDtc* out, uint8_t cap, uint8_t& count);
    // DDT's short name for a code, "" when it is not in the S3000 list.
    const char* engDtcName(uint16_t code);

    // `61 A0`, DDT byte k = r[k - 1]: 3 battery x0.03215 +8 V, 4 coolant and
    // 5 air x0.625 -40 °C, 6-7 manifold x0.0578 +103 mbar, 9-10 rpm,
    // 11-12 idle target rpm, 14 speed km/h.
    struct Eng21A0 {
        uint16_t battMv = 0;
        int16_t  coolantX10 = 0, airX10 = 0;     // °C x10
        uint16_t mapMbar = 0, rpm = 0, idleTarget = 0;
        uint8_t  kmh = 0;
    };
    bool decode21A0(const uint8_t* r, uint8_t n, Eng21A0& out);

    // `61 A2`, % x10: 4 / 5 throttle tracks 1 / 2 (/512), 12 pedal, 13 / 14
    // pedal tracks (/256), 33-34 throttle corrected, 35-36 its setpoint
    // (/1024), 37 / 38 the learnt limp-home position, tracks 1 / 2 (/256).
    struct Eng21A2 {
        uint16_t thr1 = 0, thr2 = 0, pedal = 0, pedal1 = 0, pedal2 = 0;
        uint16_t thr = 0, thrSet = 0, limp1 = 0, limp2 = 0;
    };
    bool decode21A2(const uint8_t* r, uint8_t n, Eng21A2& out);

    // `61 A6`: byte 4 bits 7-4 misfire seen on cylinders 1-4 (as 0x8 = cyl 1),
    // byte 8 0x10 «mode dégradé misfire actif», bytes 17-18 km run with the
    // MIL on (DDT bits counted from the MSB).
    struct Eng21A6 { uint8_t misfire = 0; bool degraded = false; uint16_t milKm = 0; };
    bool decode21A6(const uint8_t* r, uint8_t n, Eng21A6& out);
}
