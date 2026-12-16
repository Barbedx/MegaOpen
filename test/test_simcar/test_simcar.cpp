#include <unity.h>
#include <string.h>
#include <string>
#include <vector>
#include <initializer_list>
#include "benchsim/core/Hub.h"
#include "benchsim/core/S3000.h"
#include "vehicle/CanDecode.h"
#include "vehicle/VehicleState.h"
#include "vehicle/Formulas.h"
#include "diag/IsoTp.h"
#include "diag/EngStop.h"
#include "diag/ObdGate.h"

// 2.0.3 on a simulated car (the bench has one board, so no BenchSim board can
// play the car): the board's own code (Diag::IsoTp, Diag::Obd, the stop-frame's
// Trigger / Steps / allowed, CanDecode, the factory formulas) against the bench
// emulator's car and engine ECU (src/benchsim/core), which answers as this
// car's S3000 does: its own reads only in the 10 C0 session (boot 2155).
// Time runs in 1 ms steps; every frame the emulator sends reaches every part
// of the board that listens on CAN A, and the formulas run every 100 ms.

using namespace Bsim;
using namespace Vehicle;

namespace
{
    struct Lines : Log {
        std::vector<std::string> v;
        void line(const char* t) override { v.push_back(t); }
        int count(const char* part) const
        {
            int n = 0;
            for (const auto& s : v) n += s.find(part) != std::string::npos;
            return n;
        }
    };
    struct Bus : Port {
        std::vector<Msg> out;
        bool send(const Msg& m) override { out.push_back(m); return true; }
    };

    struct Sim {
        Hub hub;
        Lines log;
        Bus car, panel;
        std::vector<Msg> fromBoard;
        uint8_t room[256];
        Diag::IsoTp tp{&Sim::send, this, room, sizeof(room)};
        CanDecode dec;
        State st;
        Formulas f;
        Diag::Eng::Trigger trig;
        uint32_t now = 1, nextPass = 0;

        Sim()
        {
            TEST_ASSERT_TRUE(dec.loadDefaults());
            FormulaSet set;
            set.factory();
            FormulaProblem p;
            TEST_ASSERT_TRUE_MESSAGE(f.apply(set, p), p.e.code ? p.e.code : "apply");
        }
        static bool send(uint32_t id, const uint8_t* d, uint8_t len, void* ctx)
        {
            Msg m;
            m.id = id;
            m.len = len;
            memcpy(m.d, d, len);
            static_cast<Sim*>(ctx)->fromBoard.push_back(m);
            return true;
        }
        void ms()
        {
            for (const Msg& m : fromBoard) hub.onCar(m, now, car, log);
            fromBoard.clear();
            hub.tick(now, car, panel, log);
            for (const Msg& m : car.out) {
                tp.onFrame(m.id, m.d, m.len, now);
                Frame fr;
                fr.id = m.id;
                fr.len = m.len;
                memcpy(fr.data, m.d, 8);
                fr.source = Frame::SRC_VH_CAN;
                dec.apply(fr, st, now);
                trig.frame(m.id, m.d, m.len, now);
            }
            car.out.clear();
            panel.out.clear();
            tp.tick(now);
            if (now >= nextPass) {
                Expr::SigSet ch;
                st.takeChanged(ch);
                f.step(st, ch, now, true);
                nextPass = now + 100;
            }
            ++now;
        }
        void run(uint32_t n) { for (uint32_t i = 0; i < n; ++i) ms(); }
        Diag::IsoTp::Status ask(const uint8_t* q, uint8_t n)
        {
            tp.clear();
            TEST_ASSERT_TRUE(tp.start(0x7E0, 0x7E8, q, n, now, 1000));
            for (uint32_t i = 0; i < 8000 && tp.status() == Diag::IsoTp::Status::Waiting; ++i) ms();
            return tp.status();
        }
        // The app's request (Companion's DIAG_REQ, the adapter off): the board's gate, then the bus.
        Diag::IsoTp::Status app(std::initializer_list<uint8_t> q)
        {
            std::vector<uint8_t> r(q);
            TEST_ASSERT_TRUE_MESSAGE(Diag::Obd::appRead(0x7E0, r.data(), (uint16_t)r.size()), "the board's gate refused it");
            return ask(r.data(), (uint8_t)r.size());
        }
        void set(const char* c, const char* v) { TEST_ASSERT_TRUE_MESSAGE(hub.car.setControl(c, v, now), c); }
        int32_t warn() { return st.has(SIG_DRIVE_HANDBRAKE) ? st.get(SIG_DRIVE_HANDBRAKE) : -1; }
    };
    using St = Diag::IsoTp::Status;

    int32_t field(const Diag::IsoTp& tp, const char* name)
    {
        const S3k::Req* q = S3k::find(0xA0);
        for (uint16_t k = 0; q && k < q->count; ++k) {
            const S3k::Field& fl = S3k::field(q->first + k);
            if (strcmp(S3k::str(fl.name), name)) continue;
            char v[48];
            if (!S3k::value(tp.reply(), (uint8_t)tp.replyLen(), fl, v, sizeof(v))) return -9999;
            return atoi(v);
        }
        return -9999;
    }
}

void setUp() {}
void tearDown() {}

// ---- 2: the engine's session (Companion's EngineSession, the board's half) --------

void test_engine_session_reads_through_the_board()
{
    Sim s;
    s.set("engine", "1");
    s.set("rpm", "2100");
    s.run(500);
    // Outside the session the car's S3000 says `7F 21 80` (why #419 exists).
    TEST_ASSERT_TRUE(s.app({0x21, 0xA0}) == St::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x80, s.tp.nrc());
    // The session, then 21 A0 (a long reply: first frame, our flow control, consecutive frames).
    TEST_ASSERT_TRUE(s.app({0x10, 0xC0}) == St::Ok);
    TEST_ASSERT_EQUAL_HEX8(0x50, s.tp.reply()[0]);
    TEST_ASSERT_TRUE(s.app({0x21, 0xA0}) == St::Ok);
    TEST_ASSERT_EQUAL_UINT16(S3k::find(0xA0)->minBytes, s.tp.replyLen());
    TEST_ASSERT_EQUAL_INT32(2100, field(s.tp, "Regime moteur"));
    TEST_ASSERT_TRUE(s.log.count("FC eng 30 00 00") > 0);
    // Kept with 3E 01 every 2 s (EngineSession's pace) for 20 s: still in the session.
    for (int i = 0; i < 10; ++i) {
        TEST_ASSERT_TRUE(s.app({0x3E, 0x01}) == St::Ok);
        s.run(2000);
    }
    TEST_ASSERT_TRUE(s.app({0x21, 0xA0}) == St::Ok);
    TEST_ASSERT_TRUE(s.app({0x17, 0xFF, 0x00}) == St::Ok);
    TEST_ASSERT_EQUAL_HEX8(0x57, s.tp.reply()[0]);
    // Without the tester present the session lapses, as the car's: the reads say so again.
    s.run(Ecu::SESSION_MS + 500);
    TEST_ASSERT_TRUE(s.app({0x21, 0xA0}) == St::Negative);
    TEST_ASSERT_EQUAL(0, s.log.count("NEG eng 7F 10"));
    TEST_ASSERT_EQUAL(0, s.log.count("NEG eng 7F 3E"));
}

// ---- 3: the board's stop-frame (10 C0, then 17 FF 00) ------------------------------

void test_stop_frame_reads_the_codes_in_the_session()
{
    Sim s;
    s.set("engine", "1");
    s.run(3000);
    TEST_ASSERT_TRUE(s.trig.due(s.now) == Diag::Eng::Event::None);
    TEST_ASSERT_EQUAL_UINT8(Diag::Eng::RUN_RUNNING, s.trig.run());
    Bus p;
    s.hub.command("checkinj on", s.now, s.car, p, s.log);
    Diag::Eng::Event ev = Diag::Eng::Event::None;
    for (int i = 0; i < 3000 && ev == Diag::Eng::Event::None; ++i) { s.ms(); ev = s.trig.due(s.now); }
    TEST_ASSERT_TRUE(ev != Diag::Eng::Event::None);

    // CarDiag::engLoop's walk: begin, each step through Diag::allowed, next, result.
    Diag::Eng::Steps steps;
    uint8_t n = 0;
    const uint8_t* q = steps.begin(n);
    s.trig.taken(s.now);
    std::vector<std::string> sent;
    St last = St::Idle;
    while (q) {
        TEST_ASSERT_TRUE(Diag::allowed(0x7E0, q, n));
        char h[16];
        snprintf(h, sizeof(h), "%02X %02X", q[0], q[1]);
        sent.push_back(h);
        last = s.ask(q, n);
        q = steps.next(n);
        if (q) steps.queued(true);
    }
    TEST_ASSERT_EQUAL(2, (int)sent.size());
    TEST_ASSERT_EQUAL_STRING("10 C0", sent[0].c_str());
    TEST_ASSERT_EQUAL_STRING("17 FF", sent[1].c_str());
    TEST_ASSERT_TRUE(last == St::Ok);
    TEST_ASSERT_TRUE(steps.result(true, s.tp.reply(), s.tp.replyLen()));
    Diag::EngDtc d[4];
    uint8_t cnt = 0;
    TEST_ASSERT_TRUE(Diag::decodeEngDtc(s.tp.reply(), (uint8_t)s.tp.replyLen(), d, 4, cnt));
    TEST_ASSERT_EQUAL(2, cnt);
    TEST_ASSERT_EQUAL_HEX16(0x0300, d[0].code);
    TEST_ASSERT_EQUAL_HEX16(0x0301, d[1].code);
    // Nothing else is the stop-frame's to send.
    const uint8_t a0[] = {0x21, 0xA0}, clr[] = {0x14, 0xFF, 0x00}, tp1[] = {0x3E, 0x01};
    TEST_ASSERT_FALSE(Diag::allowed(0x7E0, a0, 2));
    TEST_ASSERT_FALSE(Diag::allowed(0x7E0, clr, 3));
    TEST_ASSERT_FALSE(Diag::allowed(0x7E0, tp1, 2));
    // 2.0.2's stop-frame (17 FF 00 alone) gets `7F 17 80` from this ECU: the bug 2.0.3 fixes.
    s.run(Ecu::SESSION_MS + 500);
    const uint8_t codes[] = {0x17, 0xFF, 0x00};
    TEST_ASSERT_TRUE(s.ask(codes, 3) == St::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x80, s.tp.nrc());
}

// ---- 4: «Зніміть з ручника» on the car's frames ------------------------------------

void test_handbrake_on_the_cars_frames()
{
    Sim s;
    s.set("engine", "1");
    s.set("rpm", "800");
    s.set("handbrake", "1");
    s.set("speed", "0");
    s.set("throttle", "0");
    s.set("gear", "N");
    s.run(1500);
    TEST_ASSERT_EQUAL_INT32(0, s.warn());

    // A stop in gear, the clutch down, idling (the gas 0-2 %): quiet (2.0.2 warned here).
    s.set("clutch", "1");
    s.set("gear", "D");
    s.set("throttle", "1.5");
    s.run(3000);
    TEST_ASSERT_EQUAL_INT32(0, s.warn());
    // Reverse before the lever goes down: quiet.
    s.set("gear", "R");
    s.set("throttle", "0");
    s.run(3000);
    TEST_ASSERT_EQUAL_INT32(0, s.warn());

    // The gas's scale: the pedal set to 8 % reads 8 % on the board (x10 in the state).
    s.set("gear", "D");
    s.set("clutch", "0");
    s.set("throttle", "4");
    s.run(2000);
    TEST_ASSERT_INT32_WITHIN(5, 40, s.st.get(SIG_THROTTLE));
    TEST_ASSERT_EQUAL_INT32(0, s.warn());                 // 4 %: under the 5 % line
    s.set("throttle", "8");
    s.run(300);
    TEST_ASSERT_INT32_WITHIN(5, 80, s.st.get(SIG_THROTTLE));
    TEST_ASSERT_EQUAL_INT32(0, s.warn());                 // not yet 0.5 s
    s.run(700);
    TEST_ASSERT_EQUAL_INT32(1, s.warn());                 // pulling away with the handbrake up

    // The lever down: quiet again; moving with it up: warns.
    s.set("handbrake", "0");
    s.run(1500);
    TEST_ASSERT_EQUAL_INT32(0, s.warn());
    s.set("throttle", "0");
    s.set("handbrake", "1");
    s.run(1500);
    TEST_ASSERT_EQUAL_INT32(0, s.warn());
    s.set("speed", "6");
    s.run(1500);
    TEST_ASSERT_EQUAL_INT32(1, s.warn());
    s.set("speed", "0");
    s.run(1500);
    TEST_ASSERT_EQUAL_INT32(0, s.warn());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_engine_session_reads_through_the_board);
    RUN_TEST(test_stop_frame_reads_the_codes_in_the_session);
    RUN_TEST(test_handbrake_on_the_cars_frames);
    return UNITY_END();
}
