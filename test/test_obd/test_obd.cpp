#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/ObdGate.h"
#include "diag/Scheduler.h"

// The OBD adapter's gate (src/diag/ObdGate.h): what the policy lets out, and
// ISO-TP both ways as the bus sees it.

using namespace Diag::Obd;

namespace
{
    // The app holds a Port on the scheduler (src/diag/Scheduler.h), here behind
    // one start / rx / tick call shape.
    bool txOk(bool, uint32_t, void*) { return true; }
    class Transfer {
    public:
        using Status = Diag::Port::Status;
        Transfer(SendFn send, void* ctx, uint8_t* room, uint16_t cap) : _s(send, txOk, ctx), _room(room), _cap(cap) { _s.add(_p); }
        Verdict start(uint32_t tx, const uint8_t* r, uint16_t n, uint32_t now, uint32_t timeoutMs, bool armed, bool standing)
        {
            alive(now);
            const Verdict v = _p.startObd(tx, r, n, _room, _cap, now, timeoutMs, armed, standing);
            if (v == Verdict::Ok) run(now);
            return v;
        }
        void onFrame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t now) { _s.frame(id, d, len, now); run(now); }
        void tick(uint32_t now) { alive(now); run(now); }
        void clear() { _p.clear(); }
        Status         status() const { return _p.status(); }
        uint8_t        nrc() const { return _p.nrc(); }
        const uint8_t* reply() const { return _p.reply(); }
        uint16_t       replyLen() const { return _p.replyLen(); }
        uint32_t       respId() const { return _p.respId(); }
    private:
        void alive(uint32_t now) { static const uint8_t z[2] = {0, 0}; _s.frame(0x354, z, 2, now); }
        void run(uint32_t now) { _s.tick(now, false, false, _tx); _tx = _s.transmitting(); }
        Diag::Scheduler _s;
        Diag::Port      _p;
        uint8_t*        _room;
        uint16_t        _cap;
        bool            _tx = false;
    };
}
using St = Transfer::Status;

namespace
{
    struct Sent { uint32_t id; std::vector<uint8_t> d; };
    std::vector<Sent> g_sent;
    bool g_sendOk = true;
    bool fakeSend(uint32_t id, const uint8_t* d, uint8_t len, void*)
    {
        if (!g_sendOk) return false;
        g_sent.push_back(Sent{id, std::vector<uint8_t>(d, d + len)});
        return true;
    }
    uint8_t g_buf[MSG_MAX];

    void rx(Transfer& t, uint32_t id, std::initializer_list<uint8_t> b, uint32_t now)
    {
        std::vector<uint8_t> v(b);
        t.onFrame(id, v.data(), (uint8_t)v.size(), now);
    }
    Verdict chk(uint32_t tx, std::initializer_list<uint8_t> b, bool armed = false, bool standing = false)
    {
        std::vector<uint8_t> v(b);
        return check(tx, v.data(), (uint16_t)v.size(), armed, standing);
    }
}

void setUp() { g_sent.clear(); g_sendOk = true; }
void tearDown() {}

// ---- the policy -------------------------------------------------------------------

void test_reads_pass_on_any_pair()
{
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x7E0, {0x21, 0xA0}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x744, {0x10, 0xC0}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x745, {0x10, 0x81}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x740, {0x17, 0xFF, 0x00}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x743, {0x22, 0xF1, 0x90}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x752, {0x3E, 0x01}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x7E0, {0x01, 0x0C}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x7E0, {0x1A, 0x80}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x7E0, {0x12, 0x00}));
}

// 23 reads any address (RAM, calibration): under the arm.
void test_read_memory_by_address_needs_the_arm()
{
    TEST_ASSERT_EQUAL(Verdict::Arm, chk(0x7E0, {0x23, 0x00, 0x10, 0x00, 0x04}));
    TEST_ASSERT_EQUAL(Verdict::Moving, chk(0x7E0, {0x23, 0x00, 0x10, 0x00, 0x04}, true, false));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x7E0, {0x23, 0x00, 0x10, 0x00, 0x04}, true, true));
}

// ---- standing ---------------------------------------------------------------------

void test_standing_needs_a_fresh_decoded_speed()
{
    const uint32_t now = 100000;
    TEST_ASSERT_TRUE(standing(false, true, now - 50, 0, now - 5, now));
    TEST_ASSERT_TRUE(standing(false, true, now - 50, 99, now - 5, now));            // 0.99 km/h
    TEST_ASSERT_FALSE(standing(false, true, now - 50, 100, now - 5, now));          // 1 km/h: moving
    TEST_ASSERT_FALSE(standing(false, true, now - 50, 5000, now - 5, now));
    TEST_ASSERT_FALSE(standing(false, true, 0, 0, now - 5, now));                   // never decoded
    TEST_ASSERT_FALSE(standing(true, true, now - 50, 0, now - 5, now));             // pinned by hand
    TEST_ASSERT_TRUE(standing(false, true, now - SPEED_MAX_AGE_MS, 0, now - 5, now));
    TEST_ASSERT_FALSE(standing(false, true, now - SPEED_MAX_AGE_MS - 1, 0, now - 5, now));   // the speed frame stopped
    // State::busSilent wrote a fresh 0, but the bus itself has been quiet.
    TEST_ASSERT_FALSE(standing(false, true, now - 10, 0, now - 2000, now));
    TEST_ASSERT_FALSE(standing(false, true, now - 10, 0, 0, now));
    TEST_ASSERT_FALSE(standing(false, true, now - 10, -1, now - 5, now));
    // The app's own SIG_SET (or a formula) is not the car saying it stands.
    TEST_ASSERT_FALSE(standing(false, false, now - 50, 0, now - 5, now));
    // Across millis()' wrap.
    TEST_ASSERT_TRUE(standing(false, true, 0xFFFFFF00u, 0, 0xFFFFFFF0u, 0x00000100u));
}

void test_unknown_ids_are_refused()
{
    TEST_ASSERT_EQUAL(Verdict::Addr, chk(0x7E3, {0x21, 0xA0}));
    TEST_ASSERT_EQUAL(Verdict::Addr, chk(0x60B, {0x21, 0xA0}));   // in pyren's table: a broadcast id here
    TEST_ASSERT_EQUAL(Verdict::Addr, chk(0x18DAF110, {0x21, 0xA0}));
    TEST_ASSERT_EQUAL(Verdict::Addr, chk(0x764, {0x21, 0xC1}));   // a reply id is no request id
    TEST_ASSERT_EQUAL_UINT32(0x7E8, replyId(0x7E0));
    TEST_ASSERT_EQUAL_UINT32(0x765, replyId(0x745));
    TEST_ASSERT_EQUAL_UINT32(0, replyId(0x700));
    for (size_t i = 0; i < pairCount(); ++i) {
        TEST_ASSERT_TRUE(pairTx(i) >= 0x700 && pairTx(i) <= 0x7EF);
        TEST_ASSERT_TRUE(replyId(pairTx(i)) >= 0x700 && replyId(pairTx(i)) <= 0x7EF);
    }
}

// Owner, 2026-12-22: a standing car is asked for only by what changes something. Every read, the
// plain diagnostic session it needs (10 C0) and a freeze frame go at any speed, armed or not; a
// clear, a write or a command on the move is refused even armed; the engineering and supplier
// sessions (10 86, 10 FA) never go. Do not put a speed check on a read again.
void test_reads_go_on_the_move_and_a_clear_does_not()
{
    const bool moving = false;   // chk's last argument is "standing"
    const std::initializer_list<uint8_t> reads[] = {
        {0x21, 0xC1}, {0x17, 0xFF, 0x00}, {0x19, 0x02, 0xAF}, {0x12, 0x00, 0x04, 0x50, 0x13}, {0x10, 0xC0}, {0x10, 0x81}, {0x3E, 0x01},
    };
    for (uint32_t tx : {0x7E0u, 0x744u, 0x745u, 0x740u, 0x742u, 0x74Du})
        for (const auto& r : reads) {
            TEST_ASSERT_EQUAL(Verdict::Ok, chk(tx, r, false, moving));
            TEST_ASSERT_EQUAL(Verdict::Ok, chk(tx, r, true, moving));
        }
    TEST_ASSERT_EQUAL(Verdict::Moving, chk(0x7E0, {0x14, 0xFF, 0x00}, true, moving));   // a clear, armed, on the move
    TEST_ASSERT_EQUAL(Verdict::Arm, chk(0x7E0, {0x14, 0xFF, 0x00}, false, moving));
    TEST_ASSERT_EQUAL(Verdict::Moving, chk(0x744, {0x30, 0x01, 0x00}, true, moving));   // a command to an output
    TEST_ASSERT_EQUAL(Verdict::Never, chk(0x745, {0x10, 0x86}, true, true));            // engineering session
    TEST_ASSERT_EQUAL(Verdict::Never, chk(0x745, {0x10, 0xFA}, true, true));            // supplier session
}

void test_modify_needs_the_arm_and_standing()
{
    const std::initializer_list<uint8_t> mods[] = {
        {0x14, 0xFF, 0x00}, {0x04}, {0x2E, 0xF1, 0x90, 0x01}, {0x3B, 0x81, 0x01}, {0x30, 0x01, 0x00},
        {0x2F, 0x01, 0x03}, {0x31, 0x01}, {0x32, 0x01}, {0x33, 0x01}, {0x27, 0x01}, {0x11, 0x01}, {0x08, 0x01},
    };
    for (const auto& m : mods) {
        TEST_ASSERT_EQUAL(Verdict::Arm, chk(0x745, m, false, true));
        TEST_ASSERT_EQUAL(Verdict::Moving, chk(0x745, m, true, false));
        TEST_ASSERT_EQUAL(Verdict::Ok, chk(0x745, m, true, true));
    }
}

void test_never_even_armed()
{
    const std::initializer_list<uint8_t> nevers[] = {
        {0x34, 0x00}, {0x35, 0x00}, {0x36, 0x01}, {0x37}, {0x28, 0x01}, {0x85, 0x02}, {0x11, 0x40},
        {0x10, 0x85}, {0x10, 0x02}, {0x10, 0x86}, {0x10, 0xFA}, {0x10}, {0x3D, 0x00}, {0x2C, 0x01}, {0xAA},
    };
    for (const auto& m : nevers) TEST_ASSERT_EQUAL(Verdict::Never, chk(0x7E0, m, true, true));
    TEST_ASSERT_EQUAL(Verdict::Param, chk(0x7E0, {}));
    std::vector<uint8_t> big(MSG_MAX + 1, 0x21);
    TEST_ASSERT_EQUAL(Verdict::Param, check(0x7E0, big.data(), (uint16_t)big.size(), true, true));
}

void test_functional_only_modes_01_03_07_09()
{
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(FUNCTIONAL, {0x01, 0x00}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(FUNCTIONAL, {0x03}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(FUNCTIONAL, {0x07}));
    TEST_ASSERT_EQUAL(Verdict::Ok, chk(FUNCTIONAL, {0x09, 0x02}));
    TEST_ASSERT_EQUAL(Verdict::Never, chk(FUNCTIONAL, {0x04}, true, true));
    TEST_ASSERT_EQUAL(Verdict::Never, chk(FUNCTIONAL, {0x02, 0x00}));
    TEST_ASSERT_EQUAL(Verdict::Never, chk(FUNCTIONAL, {0x21, 0xA0}));
    TEST_ASSERT_EQUAL(Verdict::Never, chk(FUNCTIONAL, {0x10, 0xC0}));
}

void test_codes()
{
    TEST_ASSERT_EQUAL_STRING("obd_arm", code(Verdict::Arm));
    TEST_ASSERT_EQUAL_STRING("obd_moving", code(Verdict::Moving));
    TEST_ASSERT_EQUAL_STRING("obd_never", code(Verdict::Never));
    TEST_ASSERT_EQUAL_STRING("obd_addr", code(Verdict::Addr));
    TEST_ASSERT_EQUAL_STRING("", code(Verdict::Ok));
}

// ---- the bucket -------------------------------------------------------------------

void test_bucket_burst_then_rate()
{
    Bucket b(100, 200);
    TEST_ASSERT_TRUE(b.take(200, 1000));
    TEST_ASSERT_FALSE(b.take(1, 1000));
    TEST_ASSERT_FALSE(b.take(2, 1010));       // 10 ms = 1 frame
    TEST_ASSERT_TRUE(b.take(1, 1010));
    TEST_ASSERT_TRUE(b.take(100, 2010));      // a second later: 100 more
    TEST_ASSERT_FALSE(b.take(1, 2010));
    TEST_ASSERT_TRUE(b.take(600, 4010));      // longer than the burst: goes when full
    TEST_ASSERT_EQUAL_UINT16(0, b.tokens(4010));
}

// ~11.9 h idle: (now - at) * rate = 2^32 + 4, which a 32-bit product wraps to 4 (no refill).
void test_bucket_after_a_long_idle()
{
    Bucket b(100, 200);
    TEST_ASSERT_TRUE(b.take(200, 1000));
    const uint32_t later = 1000u + 42949673u;
    TEST_ASSERT_EQUAL_UINT16(200, b.tokens(later));
    TEST_ASSERT_TRUE(b.take(200, later));
    TEST_ASSERT_FALSE(b.take(1, later));
    TEST_ASSERT_TRUE(b.take(1, later + 10));
    // And across millis()' wrap (49.7 days).
    Bucket w(100, 200);
    TEST_ASSERT_TRUE(w.take(200, 0xFFFFFF00u));
    TEST_ASSERT_TRUE(w.take(50, 0xFFFFFF00u + 600u));
}

void test_frames_for()
{
    TEST_ASSERT_EQUAL_UINT16(1, framesFor(2));
    TEST_ASSERT_EQUAL_UINT16(1, framesFor(7));
    TEST_ASSERT_EQUAL_UINT16(2, framesFor(8));    // FF 6 + CF 2
    TEST_ASSERT_EQUAL_UINT16(2, framesFor(13));
    TEST_ASSERT_EQUAL_UINT16(3, framesFor(14));
    TEST_ASSERT_EQUAL_UINT16(586, framesFor(4095));
}

// ---- the transfer -----------------------------------------------------------------

void test_refused_sends_nothing()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x14, 0xFF, 0x00};
    TEST_ASSERT_EQUAL(Verdict::Arm, t.start(0x7E0, r, 3, 0, 1000, false, true));
    TEST_ASSERT_EQUAL(St::Refused, t.status());
    TEST_ASSERT_EQUAL(0, g_sent.size());
    const uint8_t w[] = {0x34, 0x00};
    TEST_ASSERT_EQUAL(Verdict::Never, t.start(0x7E0, w, 2, 0, 1000, true, true));
    TEST_ASSERT_EQUAL(0, g_sent.size());
}

// CarDiag reads the arm and the standing again at the send: what the job
// had when queued does not count. Here: queued armed, sent after the arm ran
// out / the car moved -> nothing on the bus.
void test_modify_checked_again_at_the_send()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x14, 0xFF, 0x00};
    TEST_ASSERT_EQUAL(Verdict::Ok, check(0x7E0, r, 3, true, true));           // when queued
    TEST_ASSERT_EQUAL(Verdict::Arm, t.start(0x7E0, r, 3, 0, 1000, false, true));
    TEST_ASSERT_EQUAL(Verdict::Moving, t.start(0x7E0, r, 3, 0, 1000, true, false));
    TEST_ASSERT_EQUAL(0, g_sent.size());
}

void test_single_frame_both_ways()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x10, 0xC0};
    TEST_ASSERT_EQUAL(Verdict::Ok, t.start(0x745, r, 2, 0, 1000, false, false));
    TEST_ASSERT_EQUAL(1, g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[0].id);
    TEST_ASSERT_EQUAL(8, g_sent[0].d.size());       // padded to 8 with 00
    TEST_ASSERT_EQUAL_HEX8(0x00, g_sent[0].d[7]);
    TEST_ASSERT_EQUAL_HEX8(0x02, g_sent[0].d[0]);
    rx(t, 0x764, {0x02, 0x50, 0xC0}, 5);            // another ECU's: ignored
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    rx(t, 0x765, {0x02, 0x50, 0xC0}, 10);
    TEST_ASSERT_EQUAL(St::Ok, t.status());
    TEST_ASSERT_EQUAL_UINT16(2, t.replyLen());
    TEST_ASSERT_EQUAL_HEX8(0x50, t.reply()[0]);
}

void test_long_reply_past_64_bytes()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x21, 0x80};
    t.start(0x7E0, r, 2, 0, 1000, false, false);
    // 100 bytes: FF 6 + 14 CFs of 7 (the last carries 3).
    rx(t, 0x7E8, {0x10, 100, 0x61, 0x80, 0, 1, 2, 3}, 10);
    TEST_ASSERT_EQUAL(2, g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[1].id);
    TEST_ASSERT_EQUAL_HEX8(0x30, g_sent[1].d[0]);
    uint8_t v = 4;
    for (uint8_t sn = 1; sn <= 14; ++sn) {
        uint8_t f[8] = {(uint8_t)(0x20 | (sn & 0x0F))};
        for (int i = 1; i < 8; ++i) f[i] = v++;
        t.onFrame(0x7E8, f, 8, 10 + sn);
    }
    TEST_ASSERT_EQUAL(St::Ok, t.status());
    TEST_ASSERT_EQUAL_UINT16(100, t.replyLen());
    TEST_ASSERT_EQUAL_HEX8(97, t.reply()[99]);
}

void test_multi_frame_request_waits_for_flow_control()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    uint8_t r[20];
    r[0] = 0x2E;
    for (int i = 1; i < 20; ++i) r[i] = (uint8_t)i;
    TEST_ASSERT_EQUAL(Verdict::Ok, t.start(0x7E0, r, 20, 0, 1000, true, true));
    TEST_ASSERT_EQUAL(1, g_sent.size());
    TEST_ASSERT_EQUAL_HEX8(0x10, g_sent[0].d[0]);
    TEST_ASSERT_EQUAL_HEX8(20, g_sent[0].d[1]);
    t.tick(50);                                     // nothing until the FC
    TEST_ASSERT_EQUAL(1, g_sent.size());
    rx(t, 0x7E8, {0x30, 0x00, 0x05}, 60);           // all, 5 ms apart
    TEST_ASSERT_EQUAL(2, g_sent.size());
    TEST_ASSERT_EQUAL_HEX8(0x21, g_sent[1].d[0]);
    t.tick(62);
    TEST_ASSERT_EQUAL(2, g_sent.size());            // STmin holds
    t.tick(65);
    TEST_ASSERT_EQUAL(3, g_sent.size());
    TEST_ASSERT_EQUAL_HEX8(0x22, g_sent[2].d[0]);
    TEST_ASSERT_EQUAL(8, g_sent[2].d.size());       // 20 = 6 + 7 + 7: the last CF is full
    t.tick(70);
    TEST_ASSERT_EQUAL(3, g_sent.size());            // done
    rx(t, 0x7E8, {0x03, 0x6E, 0x01, 0x02}, 80);
    TEST_ASSERT_EQUAL(St::Ok, t.status());
}

void test_block_size_asks_again()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    uint8_t r[30] = {0x3B};
    t.start(0x745, r, 30, 0, 1000, true, true);     // FF + 4 CFs
    rx(t, 0x765, {0x30, 0x02, 0x00}, 10);           // two, then ask
    TEST_ASSERT_EQUAL(3, g_sent.size());
    t.tick(20);
    TEST_ASSERT_EQUAL(3, g_sent.size());
    rx(t, 0x765, {0x31, 0x00, 0x00}, 30);           // wait
    t.tick(40);
    TEST_ASSERT_EQUAL(3, g_sent.size());
    rx(t, 0x765, {0x30, 0x00, 0x00}, 50);
    TEST_ASSERT_EQUAL(5, g_sent.size());
    TEST_ASSERT_EQUAL_HEX8(0x24, g_sent[4].d[0]);
}

void test_pending_then_negative()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x21, 0xA0};
    t.start(0x7E0, r, 2, 0, 1000, false, false);
    rx(t, 0x7E8, {0x03, 0x7F, 0x21, 0x78}, 100);
    t.tick(1500);                                   // pending: past the 1 s timeout, still waiting
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    rx(t, 0x7E8, {0x03, 0x7F, 0x21, 0x12}, 2000);
    TEST_ASSERT_EQUAL(St::Negative, t.status());
    TEST_ASSERT_EQUAL_HEX8(0x12, t.nrc());
    TEST_ASSERT_EQUAL_UINT16(3, t.replyLen());
}

void test_timeout_and_its_clamp()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x21, 0xA0};
    t.start(0x7E0, r, 2, 0, 10, false, false);      // clamped to 100
    t.tick(99);
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    t.tick(100);
    TEST_ASSERT_EQUAL(St::Timeout, t.status());
}

void test_functional_takes_the_first_ecu()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x09, 0x02};
    t.start(FUNCTIONAL, r, 2, 0, 1000, false, false);
    TEST_ASSERT_EQUAL_HEX32(0x7DF, g_sent[0].id);
    rx(t, 0x7E8, {0x10, 0x14, 0x49, 0x02, 0x01, 'V', 'F', '1'}, 10);
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[1].id);   // FC to the ECU that answered
    rx(t, 0x7E9, {0x03, 0x7F, 0x09, 0x11}, 11);     // a second ECU: not ours
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    rx(t, 0x7E8, {0x21, 'B', 'M', '0', 'C', '0', '1', '2'}, 12);
    rx(t, 0x7E8, {0x22, '3', '4', '5', '6', '7', '8', '9'}, 13);
    TEST_ASSERT_EQUAL(St::Ok, t.status());
    TEST_ASSERT_EQUAL_HEX32(0x7E8, t.respId());
    TEST_ASSERT_EQUAL_UINT16(20, t.replyLen());
}

void test_bad_sequence_and_send_failure()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x21, 0x80};
    t.start(0x7E0, r, 2, 0, 1000, false, false);
    rx(t, 0x7E8, {0x10, 0x10, 0x61, 0x80, 0, 0, 0, 0}, 1);
    rx(t, 0x7E8, {0x22, 0, 0, 0, 0, 0, 0, 0}, 2);   // SN 2 before 1
    TEST_ASSERT_EQUAL(St::Bad, t.status());
    g_sendOk = false;
    TEST_ASSERT_EQUAL(Verdict::Ok, t.start(0x7E0, r, 2, 3, 1000, false, false));
    TEST_ASSERT_EQUAL(St::SendFailed, t.status());
}

void test_reply_over_the_room_is_bad()
{
    uint8_t small[64];
    Transfer t(fakeSend, nullptr, small, sizeof(small));
    const uint8_t r[] = {0x21, 0x80};
    t.start(0x7E0, r, 2, 0, 1000, false, false);
    rx(t, 0x7E8, {0x10, 65, 0x61, 0x80, 0, 0, 0, 0}, 1);
    TEST_ASSERT_EQUAL(St::Bad, t.status());
    TEST_ASSERT_EQUAL(1, g_sent.size());            // no FC for a reply we cannot hold
}


// ---- the adapter's ISO-TP, beyond the cases above.

void test_pin_a_7f_to_our_first_frame_ends_the_request()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    uint8_t r[20] = {0x2E};
    t.start(0x7E0, r, 20, 0, 1000, true, true);
    rx(t, 0x7E8, {0x03, 0x7F, 0x2E, 0x22}, 10);              // refused before any FC
    TEST_ASSERT_EQUAL(St::Negative, t.status());
    TEST_ASSERT_EQUAL_HEX8(0x22, t.nrc());
    t.tick(20);
    TEST_ASSERT_EQUAL(1, g_sent.size());                      // no consecutive frame after it
}

void test_pin_an_ecu_flow_control_outside_a_long_request_is_ignored()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x21, 0xA0};
    t.start(0x7E0, r, 2, 0, 1000, false, false);
    rx(t, 0x7E8, {0x30, 0x00, 0x00}, 5);
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    TEST_ASSERT_EQUAL(1, g_sent.size());
    t.tick(1000);                                             // and it did not restart the timer
    TEST_ASSERT_EQUAL(St::Timeout, t.status());
}

void test_pin_flow_control_overflow_and_short_are_bad()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    uint8_t r[20] = {0x2E};
    t.start(0x7E0, r, 20, 0, 1000, true, true);
    rx(t, 0x7E8, {0x32, 0x00, 0x00}, 5);
    TEST_ASSERT_EQUAL(St::Bad, t.status());
    t.clear();
    t.start(0x7E0, r, 20, 10, 1000, true, true);
    rx(t, 0x7E8, {0x30, 0x00}, 15);
    TEST_ASSERT_EQUAL(St::Bad, t.status());
}

void test_pin_a_full_controller_queue_retries_the_consecutive_frame()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    uint8_t r[20] = {0x2E};
    t.start(0x7E0, r, 20, 0, 1000, true, true);
    g_sendOk = false;                                         // the queue is full
    rx(t, 0x7E8, {0x30, 0x00, 0x00}, 5);
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    TEST_ASSERT_EQUAL(1, g_sent.size());
    g_sendOk = true;
    t.tick(6);
    TEST_ASSERT_EQUAL(3, g_sent.size());                      // both CFs, sequence 1 and 2
    TEST_ASSERT_EQUAL_HEX8(0x21, g_sent[1].d[0]);
    TEST_ASSERT_EQUAL_HEX8(0x22, g_sent[2].d[0]);
}

void test_pin_functional_locks_on_the_first_responder_whichever()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x01, 0x00};
    t.start(FUNCTIONAL, r, 2, 0, 1000, false, false);
    rx(t, 0x7E9, {0x10, 0x08, 0x41, 0x00, 1, 2, 3, 4}, 1);   // the gearbox first
    TEST_ASSERT_EQUAL_HEX32(0x7E1, g_sent[1].id);             // FC to its physical id
    rx(t, 0x7E8, {0x06, 0x41, 0x00, 9, 9, 9, 9}, 2);          // the engine: not ours now
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    rx(t, 0x7E9, {0x21, 5, 6}, 3);
    TEST_ASSERT_EQUAL(St::Ok, t.status());
    TEST_ASSERT_EQUAL_HEX32(0x7E9, t.respId());
    rx(t, 0x7F0, {0x02, 0x41, 0x00}, 4);                      // outside 7E8..7EF never
}

void test_pin_pending_then_a_long_reply()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x21, 0x80};
    t.start(0x745, r, 2, 0, 1000, false, false);
    rx(t, 0x765, {0x03, 0x7F, 0x21, 0x78}, 100);
    t.tick(4000);
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
    rx(t, 0x765, {0x10, 0x09, 0x61, 0x80, 1, 2, 3, 4}, 4500);
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent.back().id);         // FC
    rx(t, 0x765, {0x21, 5, 6, 7}, 4510);
    TEST_ASSERT_EQUAL(St::Ok, t.status());
    TEST_ASSERT_EQUAL_UINT16(9, t.replyLen());
}

// The front fogs' test output let go: it goes whatever the state (owner, form #688),
// and nothing next to it does.
void test_the_fogs_stop_always_goes()
{
    const uint8_t stop[] = {0x30, 0x83, 0x11};
    TEST_ASSERT_EQUAL(Verdict::Ok, check(0x74D, stop, 3, false, false));
    TEST_ASSERT_TRUE(appRead(0x74D, stop, 3));
    const uint8_t on[] = {0x30, 0x83, 0x00, 0x20}, dipped[] = {0x30, 0x81, 0x11}, longer[] = {0x30, 0x83, 0x11, 0x00};
    TEST_ASSERT_EQUAL(Verdict::Arm, check(0x74D, on, 4, false, true));
    TEST_ASSERT_EQUAL(Verdict::Moving, check(0x74D, on, 4, true, false));
    TEST_ASSERT_EQUAL(Verdict::Arm, check(0x74D, dipped, 3, false, true));
    TEST_ASSERT_EQUAL(Verdict::Arm, check(0x74D, longer, 4, false, true));
    TEST_ASSERT_EQUAL(Verdict::Arm, check(0x745, stop, 3, false, true));
    TEST_ASSERT_FALSE(appRead(0x74D, on, 4));
}

void test_pin_one_request_at_a_time()
{
    Transfer t(fakeSend, nullptr, g_buf, sizeof(g_buf));
    const uint8_t r[] = {0x21, 0x80};
    TEST_ASSERT_EQUAL(Verdict::Ok, t.start(0x7E0, r, 2, 0, 1000, false, false));
    TEST_ASSERT_EQUAL(Verdict::Param, t.start(0x745, r, 2, 1, 1000, false, false));
    TEST_ASSERT_EQUAL(1, g_sent.size());
    TEST_ASSERT_EQUAL(St::Waiting, t.status());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_reads_pass_on_any_pair);
    RUN_TEST(test_read_memory_by_address_needs_the_arm);
    RUN_TEST(test_standing_needs_a_fresh_decoded_speed);
    RUN_TEST(test_bucket_after_a_long_idle);
    RUN_TEST(test_modify_checked_again_at_the_send);
    RUN_TEST(test_unknown_ids_are_refused);
    RUN_TEST(test_reads_go_on_the_move_and_a_clear_does_not);
    RUN_TEST(test_modify_needs_the_arm_and_standing);
    RUN_TEST(test_never_even_armed);
    RUN_TEST(test_functional_only_modes_01_03_07_09);
    RUN_TEST(test_codes);
    RUN_TEST(test_bucket_burst_then_rate);
    RUN_TEST(test_frames_for);
    RUN_TEST(test_refused_sends_nothing);
    RUN_TEST(test_single_frame_both_ways);
    RUN_TEST(test_long_reply_past_64_bytes);
    RUN_TEST(test_multi_frame_request_waits_for_flow_control);
    RUN_TEST(test_block_size_asks_again);
    RUN_TEST(test_pending_then_negative);
    RUN_TEST(test_timeout_and_its_clamp);
    RUN_TEST(test_functional_takes_the_first_ecu);
    RUN_TEST(test_bad_sequence_and_send_failure);
    RUN_TEST(test_reply_over_the_room_is_bad);
    RUN_TEST(test_pin_a_7f_to_our_first_frame_ends_the_request);
    RUN_TEST(test_pin_an_ecu_flow_control_outside_a_long_request_is_ignored);
    RUN_TEST(test_pin_flow_control_overflow_and_short_are_bad);
    RUN_TEST(test_pin_a_full_controller_queue_retries_the_consecutive_frame);
    RUN_TEST(test_pin_functional_locks_on_the_first_responder_whichever);
    RUN_TEST(test_pin_pending_then_a_long_reply);
    RUN_TEST(test_pin_one_request_at_a_time);
    RUN_TEST(test_the_fogs_stop_always_goes);
    return UNITY_END();
}
