#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/EngStop.h"
#include "diag/Scheduler.h"

// The board's own transmit on the car bus in 2.0 (src/diag/EngStop.h): the
// engine stop-frame `17 FF 00` and its trigger; what goes out, what a reply
// must look like, and that nothing else ever leaves by the board's own will.

using namespace Diag;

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
    const uint8_t REQ[] = {0x17, 0xFF, 0x00};

    // The stop-frame's Port on a scheduler of its own (src/diag/Scheduler.h),
    // in Exchange's call shape: a live bus, the request sent at once, the
    // reply's frames routed.
    bool txOk(bool, uint32_t, void*) { return true; }
    class Exchange {
    public:
        using Status = Port::Status;
        Exchange(SendFn send, void* ctx, uint32_t req = ENG_REQ, uint32_t resp = ENG_RESP)
            : _s(send, txOk, ctx), _p(req, resp, _room, REPLY_MAX, REPLY_TIMEOUT_MS) { _s.add(_p); }
        bool start(const uint8_t* r, uint8_t n, uint32_t now)
        {
            alive(now);
            if (!_p.start(r, n, now)) return false;
            run(now);
            return _p.status() != Status::SendFailed;
        }
        void onFrame(uint32_t id, const uint8_t* d, uint8_t len, uint32_t now) { _s.frame(id, d, len, now); run(now); }
        void tick(uint32_t now) { alive(now); run(now); }
        void clear() { _p.clear(); }
        Status         status() const { return _p.status(); }
        uint8_t        nrc() const { return _p.nrc(); }
        const uint8_t* reply() const { return _p.reply(); }
        uint8_t        replyLen() const { return (uint8_t)_p.replyLen(); }
    private:
        void alive(uint32_t now) { static const uint8_t z[2] = {0, 0}; _s.frame(0x354, z, 2, now); }
        void run(uint32_t now) { _s.tick(now, false, false, _tx); _tx = _s.transmitting(); }
        Scheduler _s;
        uint8_t   _room[REPLY_MAX] = {};
        Port      _p;
        bool      _tx = false;
    };

    void rx(Exchange& e, std::initializer_list<uint8_t> b, uint32_t now, uint32_t id = ENG_RESP)
    {
        std::vector<uint8_t> v(b);
        e.onFrame(id, v.data(), (uint8_t)v.size(), now);
    }
}

void setUp() { g_sent.clear(); g_sendOk = true; }
void tearDown() {}

void test_the_board_asks_only_10_c0_and_17_ff_00_of_the_engine()
{
    const uint8_t dtc[] = {0x17, 0xFF, 0x00};
    TEST_ASSERT_TRUE(Diag::allowed(ENG_REQ, dtc, 3));
    // its session (owner, form #412: boot 2155's S3000 answers 7F 17 80 without it)
    const uint8_t ses[] = {0x10, 0xC0};
    TEST_ASSERT_TRUE(Diag::allowed(ENG_REQ, ses, 2));
    // the 1.x reads are the app's now: no 21 xx, no other session, no tester, nothing that writes
    for (int p = 0; p < 256; ++p) { const uint8_t r[] = {0x21, (uint8_t)p}; TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, r, 2)); }
    for (int p = 0; p < 256; ++p) {
        const uint8_t r[] = {0x10, (uint8_t)p};
        TEST_ASSERT_EQUAL(p == 0xC0, Diag::allowed(ENG_REQ, r, 2));
    }
    const uint8_t no[][2] = {{0x10, 0x81}, {0x10, 0x01}, {0x10, 0x85}, {0x3E, 0x01}, {0x22, 0xA0}, {0x14, 0xFF}, {0x3B, 0x01},
                             {0x31, 0x01}, {0x11, 0x01}, {0x30, 0x01}, {0x17, 0xFF}, {0x1A, 0x80}, {0x27, 0x01}};
    for (const auto& r : no) TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, r, 2));
    const uint8_t clear[] = {0x14, 0xFF, 0x00}, dtcOther[] = {0x17, 0xFF, 0x01}, dtc4[] = {0x17, 0xFF, 0x00, 0x00};
    TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, clear, 3));
    TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, dtcOther, 3));
    TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, dtc4, 4));
    TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, nullptr, 3));
    // no other ECU, not the functional address
    for (uint32_t id : {0x744u, 0x745u, 0x740u, 0x7E1u, 0x7DFu, 0x7E8u}) {
        TEST_ASSERT_FALSE(Diag::allowed(id, dtc, 3));
        TEST_ASSERT_FALSE(Diag::allowed(id, ses, 2));
    }
}

// The stop-frame's steps: 10 C0, then 17 FF 00, then nothing; each one the allowlist takes.
void test_the_stop_frame_opens_the_session_then_reads_the_codes()
{
    uint8_t n = 0;
    const uint8_t* q0 = Diag::Eng::stepRequest(0, n);
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL_HEX8(0x10, q0[0]); TEST_ASSERT_EQUAL_HEX8(0xC0, q0[1]);
    TEST_ASSERT_TRUE(Diag::allowed(ENG_REQ, q0, n));
    const uint8_t* q1 = Diag::Eng::stepRequest(1, n);
    TEST_ASSERT_EQUAL(3, n);
    TEST_ASSERT_EQUAL_HEX8(0x17, q1[0]); TEST_ASSERT_EQUAL_HEX8(0xFF, q1[1]); TEST_ASSERT_EQUAL_HEX8(0x00, q1[2]);
    TEST_ASSERT_TRUE(Diag::allowed(ENG_REQ, q1, n));
    TEST_ASSERT_NULL(Diag::Eng::stepRequest(Diag::Eng::STEPS, n));
    TEST_ASSERT_EQUAL(0, n);
    TEST_ASSERT_EQUAL(2, Diag::Eng::STEPS);
}

void test_engine_17_ff_00_is_one_frame_to_0x7e0_and_the_codes_decode()
{
    Exchange e(fakeSend, nullptr, ENG_REQ, ENG_RESP);
    const uint8_t req[] = {0x17, 0xFF, 0x00};
    TEST_ASSERT_TRUE(e.start(req, 3, 0));
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[0].id);
    const uint8_t sf[] = {0x03, 0x17, 0xFF, 0x00, 0, 0, 0, 0};   // padded to 8 (Diag::IsoTp)
    TEST_ASSERT_EQUAL(8, (int)g_sent[0].d.size());
    TEST_ASSERT_EQUAL_HEX8_ARRAY(sf, g_sent[0].d.data(), 8);
    // two codes: P0638 present+stored (0x61), P0335 stored (0x40) -> 8 bytes, multi-frame
    rx(e, {0x10, 8, 0x57, 0x02, 0x06, 0x38, 0x61, 0x03}, 10, 0x765);      // not the engine's id
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x10, 8, 0x57, 0x02, 0x06, 0x38, 0x61, 0x03}, 10, ENG_RESP);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[1].id);                         // flow control to the engine
    const uint8_t fc[] = {0x30, 0x00, 0x00};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(fc, g_sent[1].d.data(), 3);
    rx(e, {0x21, 0x35, 0x40}, 20, ENG_RESP);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
    EngDtc d[ENG_DTC_MAX];
    uint8_t k = 0;
    TEST_ASSERT_TRUE(decodeEngDtc(e.reply(), e.replyLen(), d, ENG_DTC_MAX, k));
    TEST_ASSERT_EQUAL(2, k);
    TEST_ASSERT_EQUAL_HEX16(0x0638, d[0].code);
    TEST_ASSERT_EQUAL_HEX8(0x61, d[0].status);
    TEST_ASSERT_EQUAL_HEX16(0x0335, d[1].code);
    TEST_ASSERT_EQUAL_STRING("throttle actuator control", engDtcName(0x0638));
    TEST_ASSERT_EQUAL_STRING("crankshaft (tooth) sensor", engDtcName(0x0335));
    TEST_ASSERT_EQUAL_STRING("alternator", engDtcName(0x2502));
    TEST_ASSERT_EQUAL_STRING("", engDtcName(0x9999));
    // none; one cut short; not a 57
    const uint8_t none[] = {0x57, 0x00};
    TEST_ASSERT_TRUE(decodeEngDtc(none, 2, d, ENG_DTC_MAX, k));
    TEST_ASSERT_EQUAL(0, k);
    const uint8_t cut[] = {0x57, 0x02, 0x01, 0x05, 0x20, 0x01};
    TEST_ASSERT_FALSE(decodeEngDtc(cut, sizeof(cut), d, ENG_DTC_MAX, k));
    TEST_ASSERT_EQUAL(1, k);
    TEST_ASSERT_EQUAL_HEX16(0x0105, d[0].code);
    const uint8_t neg[] = {0x7F, 0x17, 0x12};
    TEST_ASSERT_FALSE(decodeEngDtc(neg, sizeof(neg), d, ENG_DTC_MAX, k));
}

namespace
{
    using Diag::Eng::Event;
    using Diag::Eng::Trigger;
    void f551(Trigger& t, uint8_t run, uint8_t b3, uint32_t now)
    {
        const uint8_t d[8] = {0x80, 0, 0, b3, 0, run, 0, 0};
        t.frame(0x551, d, 8, now);
    }
    Trigger::Change f181(Trigger& t, uint16_t rpm, bool flag, uint32_t now)
    {
        const uint16_t r = (uint16_t)(rpm * 8);
        const uint8_t d[8] = {(uint8_t)(r >> 8), (uint8_t)r, 0, 0, 0, (uint8_t)(flag ? 0x80 : 0), 0, 0};
        return t.frame(0x181, d, 8, now);
    }
}

void test_trigger_reads_on_a_rising_flag_with_the_engine_running()
{
    Trigger t;
    f551(t, 0, 0, 0);                                         // off
    TEST_ASSERT_TRUE(f181(t, 0, true, 10).rose181);           // a flag with the engine off: no read
    TEST_ASSERT_TRUE(t.due(10) == Event::None);
    f181(t, 0, false, 20);
    f551(t, 3, 0, 30);                                        // cranking
    f551(t, 2, 0, 40);                                        // running
    TEST_ASSERT_EQUAL(2, t.run());
    TEST_ASSERT_TRUE(t.due(40) == Event::None);
    f181(t, 800, true, 50);
    TEST_ASSERT_TRUE(t.due(50) == Event::Flag181);
    f181(t, 800, true, 60);                                   // still on: one event
    t.taken(60);
    TEST_ASSERT_TRUE(t.due(61) == Event::None);
    TEST_ASSERT_EQUAL(1, t.reads());
    // 0x551 b3 bit 2 counts only running; it waits out the gap after the last read.
    f551(t, 2, 0x04, 70);
    TEST_ASSERT_TRUE(t.flag551());
    TEST_ASSERT_TRUE(t.due(70) == Event::None);
    TEST_ASSERT_TRUE(t.due(60 + Diag::Eng::GAP_MS) == Event::Flag551);
    t.taken(60 + Diag::Eng::GAP_MS);
    TEST_ASSERT_EQUAL(2, t.reads());
    TEST_ASSERT_EQUAL_STRING("flag 551", Diag::Eng::eventName(Event::Flag551));
    TEST_ASSERT_EQUAL_STRING("flag 181", Diag::Eng::eventName(Event::Flag181));
}

// Check Injection raises both flags: 0x181 is read at once; 0x551's read
// waits out the gap and is dropped when its flag goes off first.
void test_trigger_a_waiting_read_whose_flag_went_off_is_dropped()
{
    Trigger t;
    f551(t, 2, 0, 0);
    f181(t, 800, true, 10);
    TEST_ASSERT_TRUE(t.due(10) == Event::Flag181);
    t.taken(10);
    f551(t, 2, 0x04, 100);                                    // the second flag, inside the gap
    TEST_ASSERT_TRUE(t.due(100) == Event::None);
    f181(t, 800, false, 2000);
    f551(t, 2, 0x00, 2000);                                   // both off
    TEST_ASSERT_TRUE(t.due(10 + Diag::Eng::GAP_MS) == Event::None);   // no late 57 00
    TEST_ASSERT_EQUAL(1, t.reads());
    // a fall of the other flag leaves a waiting read alone
    f551(t, 2, 0x04, 3000);
    f181(t, 800, true, 3001);
    TEST_ASSERT_FALSE(f181(t, 800, false, 3002).gone);
    TEST_ASSERT_TRUE(t.due(10 + Diag::Eng::GAP_MS) == Event::Flag551);
}

void test_trigger_551_bit_with_the_engine_off_is_no_flag_and_rpm_stands_in()
{
    Trigger t;
    f551(t, 0, 0x04, 0);                                      // the bit, engine off: not the flag
    TEST_ASSERT_FALSE(t.flag551());
    TEST_ASSERT_TRUE(t.due(0) == Event::None);
    Trigger u;                                                // 0x551 not heard yet: the rpm says running
    f181(u, 750, true, 0);
    TEST_ASSERT_TRUE(u.due(0) == Event::Flag181);
    Trigger w;
    f181(w, 0, true, 0);
    TEST_ASSERT_TRUE(w.due(0) == Event::None);
}

void test_trigger_at_most_max_reads_a_boot_and_drop()
{
    Trigger t;
    f551(t, 2, 0, 0);
    uint32_t now = 1;
    for (uint8_t i = 0; i < Diag::Eng::MAX; ++i) {
        f181(t, 800, true, now);
        TEST_ASSERT_TRUE(t.due(now) == Event::Flag181);
        t.taken(now);
        f181(t, 800, false, now + 1);
        now += Diag::Eng::GAP_MS;
    }
    TEST_ASSERT_TRUE(f181(t, 800, true, now).dropped);
    TEST_ASSERT_TRUE(t.due(now) == Event::None);
    // drop(): a waiting event goes unread (switched off, a quiet bus).
    Trigger d;
    f551(d, 2, 0, 0);
    f181(d, 800, true, 1);
    d.drop();
    TEST_ASSERT_TRUE(d.due(1) == Event::None);
    TEST_ASSERT_EQUAL(0, d.reads());
}

// ---- the stop-frame's ISO-TP, as the one IsoTp gives it (pinned 2026-12-14
// for the 1.x reads, kept for the one read the board still makes).

void test_pin_a_reply_over_the_room_is_bad_and_gets_no_flow_control()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 3, 0);
    rx(e, {0x10, (uint8_t)(REPLY_MAX + 1), 0x57, 0x2A, 0, 0, 0, 0}, 1);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    e.clear();
    e.start(REQ, 3, 2);
    rx(e, {0x10, REPLY_MAX, 0x57, 0x2A, 0, 0, 0, 0}, 3);     // the room exactly: taken
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    TEST_ASSERT_EQUAL(3, (int)g_sent.size());
}

void test_pin_wrong_sid_and_foreign_negative_are_bad()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 3, 0);
    rx(e, {0x03, 0x58, 0x00, 0x00}, 1);                      // not 57
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 3, 2);
    rx(e, {0x03, 0x7F, 0x10, 0x12}, 3);                      // a 7F to another service
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 3, 4);
    rx(e, {0x02, 0x7F, 0x17}, 5);                            // a 7F too short for an NRC
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
}

void test_pin_single_frame_lengths_and_an_ecu_flow_control()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 3, 0);
    rx(e, {0x30, 0x00, 0x00}, 1);                            // an FC from the ECU: not ours to read
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x00, 0x57}, 2);                                  // SF of length 0
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 3, 3);
    rx(e, {0x05, 0x57, 0x00}, 4);                            // says 5, carries 2
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 3, 5);
    rx(e, {0x02, 0x57, 0x00, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA}, 6);   // padded: the length rules
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
    TEST_ASSERT_EQUAL(2, e.replyLen());
}

void test_pin_pending_waits_5_s_from_its_frame_then_times_out()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 3, 0);
    rx(e, {0x03, 0x7F, 0x17, 0x78}, 100);
    e.tick(100 + IsoTp::PENDING_MS - 1);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    e.tick(100 + IsoTp::PENDING_MS);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Timeout);
    // After the timeout the next request has the 1 s limit again.
    e.clear();
    e.start(REQ, 3, 10000);
    e.tick(10000 + REPLY_TIMEOUT_MS);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Timeout);
}

void test_pin_refused_sends_nothing_and_a_result_needs_no_clear()
{
    Exchange e(fakeSend, nullptr);
    const uint8_t w[] = {0x14, 0xFF, 0x00};                  // a clear: never the board's
    TEST_ASSERT_FALSE(e.start(w, 3, 0));
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Refused);
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    TEST_ASSERT_TRUE(e.start(REQ, 3, 1));                    // a result is not Waiting: start again
    rx(e, {0x02, 0x57, 0x00}, 2);
    TEST_ASSERT_TRUE(e.start(REQ, 3, 3));
    TEST_ASSERT_EQUAL(0, e.replyLen());                      // the old reply is gone
    e.tick(3);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
}

void test_pin_it_reads_only_its_reply_id_and_flows_to_its_own()
{
    Exchange g(fakeSend, nullptr);
    TEST_ASSERT_TRUE(g.start(REQ, 3, 0));
    rx(g, {0x10, 0x0B, 0x57, 0x03, 0, 0, 0, 0}, 1, 0x765);   // the UCH's id
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    rx(g, {0x10, 0x0B, 0x57, 0x03, 0, 0, 0, 0}, 1, ENG_RESP);
    TEST_ASSERT_EQUAL_HEX32(ENG_REQ, g_sent.back().id);
    TEST_ASSERT_EQUAL(8, (int)g_sent.back().d.size());   // 30 00 00, padded to 8
    TEST_ASSERT_EQUAL_HEX8(0x30, g_sent.back().d[0]);
}

// The car, 2026-12-15, boot 2151 (blackbox dump 8, CAN A): the ignition at
// 656.6 s, cranking at 656.8, running at 657.4 with 0x551 byte 3 = 0x64 (the
// lamp bit 0x04 already up from the key); it stayed up the whole 7-min run.
// The one read went at the crank -> run frame and timed out; nothing read the
// codes again. Now a failed read waits GAP_MS and goes again while the flag stays.
void test_trigger_retries_a_failed_read_while_the_flag_stays_car_2151()
{
    struct F { uint32_t t; uint16_t id; uint8_t d[8]; };
    static const F car[] = {
        {656645, 0x551, {0xFF, 0x00, 0xFF, 0x01, 0xFE, 0x00, 0x00}},
        {656650, 0x181, {0x00, 0x00, 0x00, 0x10, 0x00, 0x01, 0x00, 0x00}},
        {656669, 0x181, {0x00, 0x00, 0x32, 0x19, 0x32, 0x21, 0x32, 0x00}},
        {656745, 0x551, {0xFF, 0x00, 0x68, 0x64, 0xFE, 0x00, 0x00}},
        {656845, 0x551, {0xFF, 0x00, 0x68, 0x64, 0xFE, 0x03, 0x00}},
        {657345, 0x551, {0x58, 0x03, 0x68, 0x64, 0xFE, 0x03, 0x00}},
        {657445, 0x551, {0x58, 0x04, 0x68, 0x64, 0xFE, 0x02, 0x00}},
        {657944, 0x551, {0x58, 0x0B, 0x68, 0xE4, 0xFE, 0x02, 0x00}},
        {659643, 0x551, {0x58, 0x18, 0x66, 0x84, 0xFE, 0x02, 0x00}},
    };
    Trigger t;
    uint32_t readAt = 0;
    for (const F& f : car) {
        const uint8_t len = f.id == 0x551 ? 7 : 8;
        t.frame(f.id, f.d, len, f.t);
        if (f.t < 657445) TEST_ASSERT_TRUE(t.due(f.t) == Event::None);   // the lamp at key-on, engine not running: no read
        if (f.t == 657445) {
            TEST_ASSERT_TRUE(t.due(f.t) == Event::Flag551);
            t.taken(f.t);
            readAt = f.t;
        }
    }
    TEST_ASSERT_TRUE(t.flag551());
    // The read timed out: again RETRY_MS after it (the engine runs by then), not before.
    TEST_ASSERT_TRUE(t.retry(Event::Flag551));
    TEST_ASSERT_TRUE(t.due(readAt + Diag::Eng::RETRY_MS - 1) == Event::None);
    TEST_ASSERT_TRUE(t.due(readAt + Diag::Eng::RETRY_MS) == Event::Flag551);
    t.taken(readAt + Diag::Eng::RETRY_MS);
    TEST_ASSERT_EQUAL_UINT8(2, t.reads());
    // That one failed too: the next waits GAP_MS, while the flag stays.
    const uint32_t second = readAt + Diag::Eng::RETRY_MS;
    TEST_ASSERT_TRUE(t.retry(Event::Flag551));
    TEST_ASSERT_TRUE(t.due(second + Diag::Eng::RETRY_MS) == Event::None);
    const uint8_t on[7] = {0x58, 0x30, 0x66, 0x84, 0xFE, 0x02, 0x00};
    t.frame(0x551, on, 7, second + 30000);                          // still up half a minute later
    TEST_ASSERT_TRUE(t.due(second + Diag::Eng::GAP_MS) == Event::Flag551);
    t.taken(second + Diag::Eng::GAP_MS);
    TEST_ASSERT_EQUAL_UINT8(3, t.reads());

    // A flag that went down before the retry's turn: no read (as a rise would).
    TEST_ASSERT_TRUE(t.retry(Event::Flag551));
    const uint8_t off[7] = {0x58, 0x40, 0x66, 0x80, 0xFE, 0x02, 0x00};   // 0x04 gone
    t.frame(0x551, off, 7, readAt + 90000);
    TEST_ASSERT_TRUE(t.due(readAt + 3 * Diag::Eng::GAP_MS) == Event::None);
    TEST_ASSERT_FALSE(t.retry(Event::Flag551));                    // down: nothing to retry
}

void test_trigger_retry_respects_max_reads()
{
    Trigger t;
    f551(t, Diag::Eng::RUN_RUNNING, 0x04, 0);
    uint32_t now = 0;
    for (uint8_t i = 0; i < Diag::Eng::MAX; ++i) {
        TEST_ASSERT_TRUE_MESSAGE(t.due(now) == Event::Flag551, "a read due");
        t.taken(now);
        now += Diag::Eng::GAP_MS;
        if (i + 1 < Diag::Eng::MAX) TEST_ASSERT_TRUE(t.retry(Event::Flag551));
    }
    TEST_ASSERT_FALSE(t.retry(Event::Flag551));                    // MAX done
    TEST_ASSERT_TRUE(t.due(now) == Event::None);
}

// The stop-frame's result (CarDiag::stopResult): codes only from the read step's own 57 reply.
// A read that never went out (not queued after 10 C0) leaves the port holding the session's
// 50 C0: no codes, one failed read (Trigger::retry), and the two steps are one read for MAX /
// GAP_MS (taken() at the first step only, as CarDiag::engLoop does).
void test_a_stop_frame_is_one_read_and_codes_come_only_from_its_read_step()
{
    using Diag::Eng::isCodes;
    const uint8_t codes[] = {0x57, 0x04, 0x03, 0x00, 0xFF, 0x03, 0x00, 0xDB, 0x03, 0x01, 0xFF, 0x03, 0x01, 0xDB};   // boot 2155, 16:27:05
    const uint8_t none[] = {0x57, 0x00};
    const uint8_t ses[] = {0x50, 0xC0};
    TEST_ASSERT_TRUE(isCodes(1, true, true, codes, sizeof(codes)));
    TEST_ASSERT_TRUE(isCodes(1, true, true, none, sizeof(none)));     // "no codes" is a result too
    TEST_ASSERT_FALSE(isCodes(0, true, true, ses, sizeof(ses)));      // the session's reply
    TEST_ASSERT_FALSE(isCodes(1, false, true, ses, sizeof(ses)));     // read not sent: the port's 50 C0
    TEST_ASSERT_FALSE(isCodes(1, false, true, codes, sizeof(codes))); // read not sent, whatever the port holds
    TEST_ASSERT_FALSE(isCodes(1, true, false, codes, sizeof(codes))); // a timeout / a negative
    TEST_ASSERT_FALSE(isCodes(1, true, true, nullptr, 0));
    TEST_ASSERT_FALSE(isCodes(1, true, true, codes, 1));
    TEST_ASSERT_FALSE(isCodes(1, true, true, ses, sizeof(ses)));      // positive, but not 57

    Trigger t;
    f551(t, Diag::Eng::RUN_RUNNING, 0x04, 0);
    TEST_ASSERT_TRUE(t.due(0) == Event::Flag551);
    t.taken(0);                                                       // step 0 (10 C0): the read counted here
    // 50 C0, then 17 FF 00 not queued: no codes -> retry, still one read
    TEST_ASSERT_FALSE(isCodes(1, false, true, ses, sizeof(ses)));
    TEST_ASSERT_TRUE(t.retry(Event::Flag551));
    TEST_ASSERT_EQUAL_UINT8(1, t.reads());
    TEST_ASSERT_TRUE(t.due(Diag::Eng::RETRY_MS - 1) == Event::None);
    TEST_ASSERT_TRUE(t.due(Diag::Eng::RETRY_MS) == Event::Flag551);
    t.taken(Diag::Eng::RETRY_MS);
    TEST_ASSERT_EQUAL_UINT8(2, t.reads());
    // this one read its codes: nothing waits
    TEST_ASSERT_TRUE(isCodes(1, true, true, codes, sizeof(codes)));
    TEST_ASSERT_TRUE(t.due(Diag::Eng::RETRY_MS + Diag::Eng::GAP_MS) == Event::None);
}

// CarDiag::engLoop's walk of one stop-frame, step by step, with its Trigger: whatever the
// session's step ends with (a timeout too), the read goes; the stop-frame is over once, its
// result read once, and a failure is exactly one Trigger::retry (one read for MAX / GAP_MS).
namespace
{
    enum class End : uint8_t { Ok, Timeout, NotQueued };
    struct Walk { int requests = 0; int results = 0; int retries = 0; bool codes = false; std::vector<uint8_t> first; };

    // `ses`: how 10 C0 ends; `read`: how 17 FF 00 ends (NotQueued: it never went out).
    Walk walk(Trigger& t, uint32_t now, End ses, End read, const uint8_t* reply, uint16_t replyN)
    {
        Walk w;
        Diag::Eng::Steps s;
        uint8_t n = 0;
        const uint8_t* q = s.begin(n);
        t.taken(now);                                                  // engLoop: at the first step only
        ++w.requests;
        w.first.assign(q, q + n);
        (void)ses;                                                     // its reply is only logged
        q = s.next(n);                                                 // the session's step ended
        TEST_ASSERT_NOT_NULL(q);                                       // the read goes, whatever 10 C0 did
        const bool queued = read != End::NotQueued;
        s.queued(queued);
        if (queued) {
            ++w.requests;
            TEST_ASSERT_EQUAL_HEX8(0x17, q[0]);
            TEST_ASSERT_NULL(s.next(n));                               // the read ended: over
        }
        TEST_ASSERT_TRUE(s.over());
        TEST_ASSERT_NULL(s.next(n));                                   // over stays over: no third request
        // stopResult, once: the port holds the read's reply, or still the session's 50 C0
        static const uint8_t SES[] = {0x50, 0xC0};
        const bool ok = queued ? read == End::Ok : ses == End::Ok;
        const uint8_t* r = queued ? reply : (ses == End::Ok ? SES : nullptr);
        const uint16_t rn = queued ? replyN : (ses == End::Ok ? 2 : 0);
        ++w.results;
        w.codes = s.result(ok, r, rn);
        if (!w.codes && t.retry(Event::Flag551)) ++w.retries;
        return w;
    }
}

void test_the_stop_frame_reads_even_when_its_session_timed_out_and_retries_once()
{
    const uint8_t codes[] = {0x57, 0x02, 0x03, 0x00, 0xFF, 0x03, 0x01, 0xFF};
    // 10 C0 timed out, 17 FF 00 answered: the codes are read, no retry
    {
        Trigger t; f551(t, Diag::Eng::RUN_RUNNING, 0x04, 0);
        TEST_ASSERT_TRUE(t.due(0) == Event::Flag551);
        const Walk w = walk(t, 0, End::Timeout, End::Ok, codes, sizeof(codes));
        TEST_ASSERT_EQUAL(2, w.requests);
        TEST_ASSERT_EQUAL_HEX8(0x10, w.first[0]);
        TEST_ASSERT_TRUE(w.codes);
        TEST_ASSERT_EQUAL(0, w.retries);
        TEST_ASSERT_EQUAL_UINT8(1, t.reads());
        TEST_ASSERT_TRUE(t.due(Diag::Eng::GAP_MS) == Event::None);     // nothing waits
    }
    // 10 C0 timed out, 17 FF 00 timed out: one result, no codes, exactly one retry
    {
        Trigger t; f551(t, Diag::Eng::RUN_RUNNING, 0x04, 0);
        const Walk w = walk(t, 0, End::Timeout, End::Timeout, nullptr, 0);
        TEST_ASSERT_EQUAL(2, w.requests);
        TEST_ASSERT_EQUAL(1, w.results);
        TEST_ASSERT_FALSE(w.codes);
        TEST_ASSERT_EQUAL(1, w.retries);
        TEST_ASSERT_EQUAL_UINT8(1, t.reads());
        TEST_ASSERT_TRUE(t.due(Diag::Eng::RETRY_MS - 1) == Event::None);
        TEST_ASSERT_TRUE(t.due(Diag::Eng::RETRY_MS) == Event::Flag551);
    }
    // 10 C0 answered, 17 FF 00 not queued: the port's 50 C0 is no codes, exactly one retry
    {
        Trigger t; f551(t, Diag::Eng::RUN_RUNNING, 0x04, 0);
        const Walk w = walk(t, 0, End::Ok, End::NotQueued, nullptr, 0);
        TEST_ASSERT_EQUAL(1, w.requests);
        TEST_ASSERT_FALSE(w.codes);
        TEST_ASSERT_EQUAL(1, w.retries);
        TEST_ASSERT_EQUAL_UINT8(1, t.reads());
    }
}

// Every 2-byte request to the engine: only 10 C0 passes (10 81, 10 01, 3E 01, 11 01, 14 FF,
// 27 01, 21 xx ... all refused); the same 10 C0 to any other id is refused too.
void test_of_every_2_byte_request_to_the_engine_only_10_c0_passes()
{
    int passed = 0;
    for (int a = 0; a < 256; ++a)
        for (int b = 0; b < 256; ++b) {
            const uint8_t r[] = {(uint8_t)a, (uint8_t)b};
            if (Diag::allowed(ENG_REQ, r, 2)) {
                ++passed;
                TEST_ASSERT_EQUAL_HEX8(0x10, a);
                TEST_ASSERT_EQUAL_HEX8(0xC0, b);
            }
        }
    TEST_ASSERT_EQUAL(1, passed);
    const uint8_t named[][2] = {{0x10, 0x81}, {0x10, 0x01}, {0x10, 0x03}, {0x10, 0x85}, {0x3E, 0x01}, {0x3E, 0x00},
                                {0x11, 0x01}, {0x14, 0xFF}, {0x27, 0x01}, {0x21, 0xA0}, {0x28, 0x01}, {0x85, 0x01}};
    for (const auto& r : named) TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, r, 2));
    const uint8_t ses[] = {0x10, 0xC0};
    for (uint32_t id = 0x700; id <= 0x7FF; ++id) TEST_ASSERT_EQUAL(id == ENG_REQ, Diag::allowed(id, ses, 2));
}

// The ECU's MIL in 0x551 byte 4 bits 6-5 (X84 matrix), as mo-4580 sent it on 2026-12-16
// (boot 2155): the lamp test 2 s after the start at 16:24:08, off, blinking 16:25:16-16:25:32,
// off, blinking 16:26:29-16:26:45, off. Two blinks, 31 s; the lamp test is no blink.
void test_the_ecus_mil_blinking_is_counted_from_0x551()
{
    Trigger t;
    auto f = [&](uint8_t b4, uint8_t coolant, uint32_t ms) {
        const uint8_t d[7] = {(uint8_t)(coolant + 40), 0x00, 0x00, b4, 0xFE, 0x02, 0x00};
        return t.frame(0x551, d, 7, ms);
    };
    using namespace Diag::Eng;
    TEST_ASSERT_FALSE(f(0x80, 76, 0).mil);                            // the first: no change to say
    TEST_ASSERT_EQUAL_UINT8(MIL_OFF, t.mil());
    Trigger::Change c = f(0x60, 76, 1000);                            // 16:24:08.767 the lamp test
    TEST_ASSERT_TRUE(c.mil);
    TEST_ASSERT_EQUAL_UINT8(MIL_TEST, c.milTo);
    TEST_ASSERT_TRUE(f(0x80, 76, 3200).mil);                          // 16:24:10.965 off
    c = f(0xC0, 78, 69100);                                           // 16:25:16.866 blinking
    TEST_ASSERT_EQUAL_UINT8(MIL_OFF, c.milFrom);
    TEST_ASSERT_EQUAL_UINT8(MIL_BLINK, c.milTo);
    TEST_ASSERT_EQUAL_STRING("blinking", milName(c.milTo));
    TEST_ASSERT_FALSE(f(0xC0, 78, 70000).mil);                        // the same state: nothing new
    TEST_ASSERT_EQUAL_UINT32(10900, t.milBlinkMs(80000));             // one going on, counted to now
    f(0x80, 79, 85100);                                               // 16:25:32.889 off: 16 s
    f(0xC0, 80, 142200);                                              // 16:26:29.944
    f(0x80, 80, 157700);                                              // 16:26:45.499 off: 15.5 s
    TEST_ASSERT_EQUAL_UINT16(2, t.milBlinks());
    TEST_ASSERT_EQUAL_UINT32(16000 + 15500, t.milBlinkMs(200000));
    TEST_ASSERT_EQUAL_INT16(80, t.coolant());
    TEST_ASSERT_EQUAL_STRING("lamp test", milName(MIL_TEST));
    TEST_ASSERT_EQUAL_STRING("?", milName(MIL_UNKNOWN));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_the_board_asks_only_10_c0_and_17_ff_00_of_the_engine);
    RUN_TEST(test_the_stop_frame_opens_the_session_then_reads_the_codes);
    RUN_TEST(test_a_stop_frame_is_one_read_and_codes_come_only_from_its_read_step);
    RUN_TEST(test_the_stop_frame_reads_even_when_its_session_timed_out_and_retries_once);
    RUN_TEST(test_of_every_2_byte_request_to_the_engine_only_10_c0_passes);
    RUN_TEST(test_the_ecus_mil_blinking_is_counted_from_0x551);
    RUN_TEST(test_engine_17_ff_00_is_one_frame_to_0x7e0_and_the_codes_decode);
    RUN_TEST(test_trigger_reads_on_a_rising_flag_with_the_engine_running);
    RUN_TEST(test_trigger_a_waiting_read_whose_flag_went_off_is_dropped);
    RUN_TEST(test_trigger_551_bit_with_the_engine_off_is_no_flag_and_rpm_stands_in);
    RUN_TEST(test_trigger_at_most_max_reads_a_boot_and_drop);
    RUN_TEST(test_pin_a_reply_over_the_room_is_bad_and_gets_no_flow_control);
    RUN_TEST(test_pin_wrong_sid_and_foreign_negative_are_bad);
    RUN_TEST(test_pin_single_frame_lengths_and_an_ecu_flow_control);
    RUN_TEST(test_pin_pending_waits_5_s_from_its_frame_then_times_out);
    RUN_TEST(test_pin_refused_sends_nothing_and_a_result_needs_no_clear);
    RUN_TEST(test_pin_it_reads_only_its_reply_id_and_flows_to_its_own);
    RUN_TEST(test_trigger_retries_a_failed_read_while_the_flag_stays_car_2151);
    RUN_TEST(test_trigger_retry_respects_max_reads);
    return UNITY_END();
}
