#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/FogTest.h"
#include "diag/Scheduler.h"

// «Тест протитуманок» (src/diag/FogTest.h): the frame made from the UCH's own,
// when ours may go, and every end. The frames are the car's: mo-4580 boot
// 2151, can-000225 (the front fogs switched on by hand at 5120816 ms).

using namespace Diag;
using W = FogTest::Why;

namespace
{
    struct Sent { uint32_t at, id; std::vector<uint8_t> d; };
    std::vector<Sent> g_sent;
    bool g_ok = true;
    uint32_t g_now = 0;
    bool fakeSend(uint32_t id, const uint8_t* d, uint8_t len, void*)
    {
        if (!g_ok) return false;
        g_sent.push_back(Sent{g_now, id, std::vector<uint8_t>(d, d + len)});
        return true;
    }

    const uint8_t LOG_OFF[8]  = {0x06, 0x16, 0x04, 0x00, 0x28, 0x7a, 0x0f, 0x00};   // 5120367
    const uint8_t LOG_FOG[8]  = {0x06, 0x17, 0x04, 0x00, 0x28, 0x7a, 0x0f, 0x00};   // 5120816
    const uint8_t PARKED[8]   = {0x00, 0x06, 0x00, 0x00, 0x28, 0x7a, 0x0f, 0x00};   // key on, no lights
    const uint8_t UPC_OFF[4]  = {0x82, 0x60, 0xd6, 0x11};                           // 5120817
    const uint8_t UPC_FOG[4]  = {0x82, 0x68, 0xcb, 0x11};                           // 5120917

    // The car: the UCH every 100 ms, the UPC every 100 ms, a pass every ms.
    struct Car {
        FogTest  t{fakeSend, nullptr};
        uint8_t  uch[8];
        bool     uchOn = true, standing = true, err = false, keep = true;
        bool     upcHolds = true;
        uint32_t uchPhase = 0;
        Car() { memcpy(uch, PARKED, 8); }
        void pass()
        {
            const uint32_t now = g_now;
            if (uchOn && now % 100 == uchPhase) t.frame(0x60D, uch, 8, now);
            if (now % 100 == 50) {
                const bool fog = t.running() && !g_sent.empty() && (upcHolds || (now / 100) % 2);
                t.frame(0x625, fog ? UPC_FOG : UPC_OFF, 4, now);
            }
            if (keep) t.keep(now);
            t.tick(now, standing, err);
            ++g_now;
        }
        void run(uint32_t ms) { for (uint32_t i = 0; i < ms; ++i) pass(); }
        void begin() { run(350); TEST_ASSERT_EQUAL(W::None, t.ready(g_now, standing)); t.start(g_now); g_sent.clear(); }
    };
}

void setUp() { g_sent.clear(); g_ok = true; g_now = 1000; }
void tearDown() {}

void test_the_frame_is_the_uchs_with_two_bits()
{
    uint8_t out[8];
    FogTest::compose(LOG_OFF, out);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(LOG_FOG, out, 8);          // what the UCH itself sends for the fogs
    FogTest::compose(PARKED, out);
    const uint8_t want[8] = {0x04, 0x07, 0x00, 0x00, 0x28, 0x7a, 0x0f, 0x00};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, out, 8);
    // any other frame: nothing but those two bits changes
    for (uint16_t v = 0; v < 256; ++v) {
        uint8_t in[8];
        for (uint8_t i = 0; i < 8; ++i) in[i] = (uint8_t)(v * 31 + i * 57);
        FogTest::compose(in, out);
        TEST_ASSERT_EQUAL_HEX8(in[0] | 0x04, out[0]);
        TEST_ASSERT_EQUAL_HEX8(in[1] | 0x01, out[1]);
        TEST_ASSERT_EQUAL_HEX8_ARRAY(in + 2, out + 2, 6);
    }
}

void test_nothing_goes_unasked()
{
    Car c;
    c.run(5000);
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
}

void test_twenty_seconds_then_it_stops_by_itself()
{
    Car c;
    c.begin();
    const uint32_t t0 = g_now;
    c.run(19990);
    TEST_ASSERT_TRUE(c.t.running());
    c.run(20);
    TEST_ASSERT_FALSE(c.t.running());
    TEST_ASSERT_EQUAL(W::Time, c.t.why());
    TEST_ASSERT_LESS_THAN(t0 + 20001, g_sent.back().at);
    const size_t n = g_sent.size();
    c.run(3000);
    TEST_ASSERT_EQUAL(n, g_sent.size());
    for (const Sent& s : g_sent) TEST_ASSERT_EQUAL_HEX32(0x60D, s.id);
    // 10 ms: at most 100 a second
    TEST_ASSERT_GREATER_THAN(1700, (int)n);
    TEST_ASSERT_LESS_THAN(2010, (int)n);
}

void test_ours_goes_right_after_the_uchs_and_never_when_its_next_is_due()
{
    Car c;
    c.begin();
    c.run(4000);
    for (const Sent& s : g_sent) TEST_ASSERT_LESS_THAN(94, (int)(s.at % 100));
    int after = 0;
    for (const Sent& s : g_sent) after += s.at % 100 == 0;
    TEST_ASSERT_GREATER_OR_EQUAL(39, after);
}

void test_the_extra_frame_of_a_change_keeps_the_periodic_one_guarded()
{
    // a door opens at +37 ms: the UCH says it at once, and its 100 ms go on
    Car c;
    c.begin();
    while (g_now % 100 != 37) c.pass();
    c.uch[0] |= 0x08;                                        // the driver's door
    c.t.frame(0x60D, c.uch, 8, g_now);
    const uint32_t due = g_now - 37 + 100;
    g_sent.clear();
    c.run(300);
    TEST_ASSERT_TRUE(c.t.running());                         // an open door does not end it
    for (const Sent& s : g_sent) {
        TEST_ASSERT_EQUAL_HEX8(0x0C, s.d[0]);                // and it is in ours from the first frame
        const int32_t d = (int32_t)(s.at - due);
        TEST_ASSERT_FALSE_MESSAGE(d >= -6 && d < 0, "ours while the UCH's next frame is due");
    }
}

void test_every_field_follows_the_last_real_frame()
{
    Car c;
    c.begin();
    c.run(500);
    const uint8_t next[8] = {0x18, 0x46, 0x0C, 0x10, 0x29, 0x7b, 0x00, 0x01};   // doors, an indicator, locked
    memcpy(c.uch, next, 8);
    while (g_now % 100) c.pass();
    g_sent.clear();
    c.run(200);
    uint8_t want[8];
    FogTest::compose(next, want);
    TEST_ASSERT_GREATER_THAN(10, (int)g_sent.size());
    for (const Sent& s : g_sent) TEST_ASSERT_EQUAL_HEX8_ARRAY(want, s.d.data(), 8);
}

void test_stops()
{
    struct Case { W want; void (*what)(Car&); uint32_t within; };
    const Case cases[] = {
        {W::Stopped,  [](Car& c) { c.t.stop(W::Stopped); }, 1},
        {W::Moving,   [](Car& c) { c.standing = false; }, 1},
        {W::CanError, [](Car& c) { c.err = true; }, 1},
        {W::Asleep,   [](Car& c) { c.uchOn = false; }, 301},
        {W::Link,     [](Car& c) { c.keep = false; }, 3001},
        {W::AlreadyOn, [](Car& c) { c.uch[1] |= 0x01; }, 101},
        {W::KeyOff,   [](Car& c) { c.uch[1] &= (uint8_t)~0x06; }, 101},   // the UCH goes on
    };
    for (const Case& k : cases) {
        setUp();
        Car c;
        c.begin();
        c.run(1000);
        TEST_ASSERT_TRUE(c.t.running());
        k.what(c);
        c.run(k.within);
        TEST_ASSERT_FALSE_MESSAGE(c.t.running(), FogTest::whyName(k.want));
        TEST_ASSERT_EQUAL(k.want, c.t.why());
        const size_t n = g_sent.size();
        c.run(1000);
        TEST_ASSERT_EQUAL(n, g_sent.size());
    }
}

void test_no_frame_of_ours_on_an_old_one()
{
    // the UCH stops: ours end before its next one is due, not 300 ms later
    Car c;
    c.begin();
    c.run(1000);
    while (g_now % 100 != 1) c.pass();
    const uint32_t last = g_now - 1;
    c.uchOn = false;
    c.run(500);
    TEST_ASSERT_LESS_THAN(last + 94, g_sent.back().at);
}

void test_when_it_does_not_start()
{
    Car c;
    TEST_ASSERT_EQUAL(W::Asleep, c.t.ready(g_now, true));    // never heard
    c.run(200);
    TEST_ASSERT_EQUAL(W::None, c.t.ready(g_now, true));
    TEST_ASSERT_EQUAL(W::Moving, c.t.ready(g_now, false));
    TEST_ASSERT_EQUAL(W::Asleep, c.t.ready(g_now + 300, true));   // the bus went quiet
    const uint8_t off[8] = {0x00, 0x00, 0x00, 0x00, 0x28, 0x7a, 0x0f, 0x00};
    c.t.frame(0x60D, off, 8, g_now);
    TEST_ASSERT_EQUAL(W::KeyOff, c.t.ready(g_now, true));
    c.t.frame(0x60D, LOG_FOG, 8, g_now);
    TEST_ASSERT_EQUAL(W::AlreadyOn, c.t.ready(g_now, true));
    c.t.frame(0x60D, LOG_OFF, 8, g_now);
    c.t.start(g_now);
    TEST_ASSERT_EQUAL(W::Busy, c.t.ready(g_now, true));
}

void test_the_controller_takes_nothing()
{
    Car c;
    c.begin();
    g_ok = false;
    c.run(150);
    TEST_ASSERT_FALSE(c.t.running());
    TEST_ASSERT_EQUAL(W::TxRefused, c.t.why());
}

void test_faster_only_when_the_upc_does_not_hold()
{
    Car a;
    a.begin();
    a.run(6000);
    TEST_ASSERT_EQUAL(10, a.t.period());
    TEST_ASSERT_EQUAL(1, a.t.stats().changes);               // on, once
    TEST_ASSERT_GREATER_THAN(55, a.t.stats().upcOn);

    setUp();
    Car b;
    b.upcHolds = false;                                      // blinks at each 0x625
    b.begin();
    b.run(4990);
    TEST_ASSERT_EQUAL(10, b.t.period());
    b.run(1000);
    TEST_ASSERT_EQUAL(5, b.t.period());
    TEST_ASSERT_GREATER_THAN(50, b.t.stats().changes);
    g_sent.clear();
    b.run(1000);
    TEST_ASSERT_GREATER_THAN(170, (int)g_sent.size());
    TEST_ASSERT_LESS_THAN(201, (int)g_sent.size());
}

void test_the_apps_word_later_than_the_pass()
{
    // the link task stamps its word after the car task took `now`
    Car c;
    c.begin();
    c.keep = false;
    for (int i = 0; i < 200; ++i) { c.t.keep(g_now + 1 + i % 5); c.pass(); }
    TEST_ASSERT_TRUE(c.t.running());
    // ... and across millis()' wrap
    setUp();
    g_now = 0xFFFFFC00u;
    Car w;
    w.begin();
    w.keep = false;
    for (int i = 0; i < 1200; ++i) { w.t.keep(g_now + 2); w.uchPhase = g_now % 100; w.pass(); }
    TEST_ASSERT_TRUE(w.t.running());
    w.t.keep(g_now);
    for (int i = 0; i < 3002; ++i) { w.uchPhase = g_now % 100; w.pass(); }
    TEST_ASSERT_EQUAL(W::Link, w.t.why());
}

// CarDiag::loop's order: engLoop queues, the fog test, then the scheduler sends.
namespace
{
    bool g_once = false, g_txOn = false;
    int  g_modeChanges = 0, g_engFrames = 0, g_engInOnce = 0;
    bool engSend(uint32_t, const uint8_t*, uint8_t, void*) { ++g_engFrames; if (g_once) ++g_engInOnce; return true; }
    bool engTx(bool on, uint32_t, void*) { g_txOn = on; ++g_modeChanges; return true; }
}

void test_the_engines_stop_frame_ends_it_before_its_first_frame()
{
    uint8_t room[64];
    Scheduler sched(engSend, engTx, nullptr);
    Port eng(0x7E0, 0x7E8, room, sizeof(room), 500);
    sched.add(eng);
    Car c;
    c.begin();
    g_once = g_txOn = true;
    c.run(1000);
    sched.frame(0x60D, c.uch, 8, g_now);
    const uint8_t q[2] = {0x10, 0xC0};
    TEST_ASSERT_TRUE(eng.start(q, 2, g_now));
    const size_t ours = g_sent.size();
    const bool busy = sched.busy();
    TEST_ASSERT_TRUE(busy);
    c.t.tick(g_now, true, false, busy);
    TEST_ASSERT_EQUAL(W::Busy, c.t.why());
    TEST_ASSERT_EQUAL(ours, g_sent.size());
    TEST_ASSERT_EQUAL(0, g_engFrames);
    g_once = false;                                          // setTransmit(true): the plain normal mode
    sched.tick(g_now, false, false, g_txOn);
    TEST_ASSERT_EQUAL(1, g_engFrames);
    TEST_ASSERT_EQUAL(0, g_engInOnce);
    TEST_ASSERT_EQUAL(0, g_modeChanges);                     // nothing restarts the controller under the read
    for (int i = 0; i < 100; ++i) { ++g_now; c.t.tick(g_now, true, false, sched.busy()); sched.tick(g_now, false, false, g_txOn); }
    TEST_ASSERT_EQUAL(0, g_modeChanges);
    TEST_ASSERT_TRUE(eng.status() == Port::Status::Waiting);
}

void test_a_second_run_starts_clean()
{
    Car c;
    c.begin();
    c.run(1000);
    c.t.stop(W::Stopped);
    c.run(100);
    c.t.start(g_now);
    TEST_ASSERT_EQUAL(0, c.t.stats().sent);
    TEST_ASSERT_EQUAL(20000, c.t.leftMs(g_now));
    c.run(19000);
    TEST_ASSERT_TRUE(c.t.running());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_frame_is_the_uchs_with_two_bits);
    RUN_TEST(test_nothing_goes_unasked);
    RUN_TEST(test_twenty_seconds_then_it_stops_by_itself);
    RUN_TEST(test_ours_goes_right_after_the_uchs_and_never_when_its_next_is_due);
    RUN_TEST(test_the_extra_frame_of_a_change_keeps_the_periodic_one_guarded);
    RUN_TEST(test_every_field_follows_the_last_real_frame);
    RUN_TEST(test_stops);
    RUN_TEST(test_no_frame_of_ours_on_an_old_one);
    RUN_TEST(test_when_it_does_not_start);
    RUN_TEST(test_the_controller_takes_nothing);
    RUN_TEST(test_faster_only_when_the_upc_does_not_hold);
    RUN_TEST(test_the_apps_word_later_than_the_pass);
    RUN_TEST(test_the_engines_stop_frame_ends_it_before_its_first_frame);
    RUN_TEST(test_a_second_run_starts_clean);
    return UNITY_END();
}
