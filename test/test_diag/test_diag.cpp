#include <unity.h>
#include <string.h>
#include <vector>
#include "diag/ClimDiag.h"
#include "diag/S3000.h"
#include "diag/Scheduler.h"
#include <stdlib.h>
#include <string>

// The one transmit on the car bus (src/diag/ClimDiag.h): what goes out, what
// a reply must look like, and that nothing else ever leaves.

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
    const uint8_t REQ[] = {0x21, 0xC1};

    // CAN architecture step 4: Diag::Exchange is gone; a read holds a Port on
    // the scheduler (src/diag/Scheduler.h). This keeps Exchange's call shape,
    // so every assertion below reads as it did: a scheduler of its own with a
    // live bus, the port's request sent at once, the reply's frames routed.
    bool txOk(bool, uint32_t, void*) { return true; }
    class Exchange {
    public:
        using Status = Port::Status;
        Exchange(SendFn send, void* ctx, uint32_t req = CLIM_REQ, uint32_t resp = CLIM_RESP)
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

    void rx(Exchange& e, std::initializer_list<uint8_t> b, uint32_t now, uint32_t id = CLIM_RESP)
    {
        std::vector<uint8_t> v(b);
        e.onFrame(id, v.data(), (uint8_t)v.size(), now);
    }
}

void setUp() { g_sent.clear(); g_sendOk = true; }
void tearDown() {}

void test_only_the_sweeps_four_requests_are_allowed_and_nothing_else_leaves()
{
    Exchange e(fakeSend, nullptr);
    const uint8_t clear[] = {0x14, 0xFF, 0x00}, other[] = {0x21, 0xC3}, prog[] = {0x10, 0x85},
                  write[] = {0x3B, 0x01}, reset[] = {0x11, 0x01}, tp00[] = {0x3E, 0x00};
    TEST_ASSERT_FALSE(e.start(clear, 3, 0));
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Refused);
    TEST_ASSERT_FALSE(e.start(other, 2, 0));
    TEST_ASSERT_FALSE(e.start(prog, 2, 0));
    TEST_ASSERT_FALSE(e.start(write, 2, 0));
    TEST_ASSERT_FALSE(e.start(reset, 2, 0));
    TEST_ASSERT_FALSE(e.start(tp00, 2, 0));
    TEST_ASSERT_FALSE(e.start(nullptr, 0, 0));
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    const uint8_t ok[][2] = {{0x21, 0xC1}, {0x21, 0x80}, {0x21, 0xC0}, {0x21, 0xC2}, {0x21, 0x90},
                             {0x21, 0xA0}, {0x10, 0xC0}, {0x3E, 0x01}, {0x10, 0x81}};
    for (const auto& r : ok) TEST_ASSERT_TRUE(Diag::allowed(r, 2));
    const uint8_t no[][2] = {{0x3B, 0x90}, {0x30, 0x01}, {0x31, 0x01}, {0x21, 0x81}, {0x10, 0x00}};
    for (const auto& r : no) TEST_ASSERT_FALSE(Diag::allowed(r, 2));
}

void test_decode_2190_setpoint_blower_distribution()
{
    // byte 3: recirc 1 (0b001), setpoint x=14 -> 22.0 C; byte 4: dist 5, blower 4 (= 3);
    // byte 5: voir clair on, AC on.
    const uint8_t r[] = {0x61, 0x90, (uint8_t)(1 << 5 | 14), 0x54, 0x12, 0, 0};
    Clim2190 v;
    TEST_ASSERT_TRUE(decode2190(r, sizeof(r), v));
    TEST_ASSERT_EQUAL(1, v.recirc);
    TEST_ASSERT_EQUAL(220, v.setX10);
    TEST_ASSERT_EQUAL(5, v.dist);
    TEST_ASSERT_EQUAL(4, v.blower);
    TEST_ASSERT_EQUAL(2, v.ac);
    TEST_ASSERT_EQUAL(1, v.clear);
    // The car's own reply (2026-10-28, in the 10 C0 session): AUTO, 20.0 C.
    const uint8_t car[] = {0x61, 0x90, 0x0A, 0x00, 0x00, 0x00, 0xF0, 0x00, 0x00, 0x38, 0x33, 0x2B};
    TEST_ASSERT_TRUE(decode2190(car, sizeof(car), v));
    TEST_ASSERT_EQUAL(200, v.setX10);
    TEST_ASSERT_EQUAL(0, v.blower);
    TEST_ASSERT_EQUAL(0, v.dist);
    TEST_ASSERT_EQUAL(0, v.recirc);
    TEST_ASSERT_EQUAL(0, v.ac);
    TEST_ASSERT_EQUAL(0, v.clear);
    const uint8_t c1[] = {0x61, 0xC1, 0, 0, 0};
    TEST_ASSERT_FALSE(decode2190(c1, sizeof(c1), v));
}

void test_a_session_reply_50_c0_is_ok()
{
    Exchange e(fakeSend, nullptr);
    const uint8_t s[] = {0x10, 0xC0};
    TEST_ASSERT_TRUE(e.start(s, 2, 0));
    rx(e, {0x02, 0x50, 0xC0}, 10);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
}

void test_the_request_is_02_21_c1_to_0x744_unpadded()
{
    Exchange e(fakeSend, nullptr);
    TEST_ASSERT_TRUE(e.start(REQ, 2, 100));
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[0].id);
    const uint8_t want[] = {0x02, 0x21, 0xC1};
    TEST_ASSERT_EQUAL(3, (int)g_sent[0].d.size());
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, g_sent[0].d.data(), 3);
    TEST_ASSERT_FALSE(e.start(REQ, 2, 101));              // one at a time
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
}

void test_a_multi_frame_reply_gets_one_flow_control_and_decodes()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    // 61 C1, id 01, outside 49 (9 C), UCH 02, water 130 (90 C), ECM 03,
    // evap 100 (10.0 C), cabin 84 (2.0 C), sun 20 (60 W/m2), 00, batt 176.
    rx(e, {0x10, 0x0C, 0x61, 0xC1, 0x01, 49, 0x02, 130}, 10);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    const uint8_t fc[] = {0x30, 0x00, 0x00};
    TEST_ASSERT_EQUAL_HEX32(0x744, g_sent[1].id);
    TEST_ASSERT_EQUAL(3, (int)g_sent[1].d.size());
    TEST_ASSERT_EQUAL_HEX8_ARRAY(fc, g_sent[1].d.data(), 3);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x21, 0x03, 100, 84, 20, 0x00, 176, 0xAA}, 20);   // past the length: ignored
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
    TEST_ASSERT_EQUAL(12, e.replyLen());
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());               // no second flow control
    ClimValues v;
    TEST_ASSERT_TRUE(decode21C1(e.reply(), e.replyLen(), v));
    TEST_ASSERT_EQUAL_INT16(20, v.cabinX10);
    TEST_ASSERT_EQUAL_INT16(100, v.evapX10);
    TEST_ASSERT_EQUAL_INT16(9, v.outsideC);
    TEST_ASSERT_EQUAL_INT16(90, v.coolantC);
    TEST_ASSERT_EQUAL_UINT16(60, v.sunWm2);
    TEST_ASSERT_EQUAL_UINT16(1373, v.battX100);              // 176 x 0.078 = 13.73 V
}

void test_other_ids_and_frames_before_the_request_are_ignored()
{
    Exchange e(fakeSend, nullptr);
    rx(e, {0x03, 0x61, 0xC1, 0x00}, 0);                      // nothing asked
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Idle);
    e.start(REQ, 2, 0);
    rx(e, {0x10, 0x0C, 0x61, 0xC1, 1, 2, 3, 4}, 5, 0x763);   // another ECU
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());                // no flow control for it
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
}

void test_a_negative_reply_and_response_pending()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    rx(e, {0x03, 0x7F, 0x21, 0x78}, 500);                    // pending: wait on, longer
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    e.tick(500 + REPLY_TIMEOUT_MS + 100);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x03, 0x7F, 0x21, 0x12}, 2000);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x12, e.nrc());
}

void test_timeout_bad_sequence_and_a_refusing_controller()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    e.tick(REPLY_TIMEOUT_MS - 1);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    e.tick(REPLY_TIMEOUT_MS);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Timeout);

    e.clear();
    e.start(REQ, 2, 0);
    rx(e, {0x10, 0x0C, 0x61, 0xC1, 1, 2, 3, 4}, 1);
    rx(e, {0x22, 5, 6, 7, 8, 9, 10, 11}, 2);                 // seq 2, wanted 1
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);

    g_sendOk = false;
    e.clear();
    TEST_ASSERT_FALSE(e.start(REQ, 2, 0));
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::SendFailed);
}

void test_decode_wants_61_c1()
{
    ClimValues v;
    const uint8_t wrong[] = {0x61, 0xC2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    const uint8_t shortr[] = {0x61, 0xC1, 0, 0};
    TEST_ASSERT_FALSE(decode21C1(wrong, sizeof(wrong), v));
    TEST_ASSERT_FALSE(decode21C1(shortr, sizeof(shortr), v));
}

void test_uch_allowlist_reads_only_and_nothing_crosses_ecus()
{
    const uint8_t ok[][2] = {{0x10, 0xC0}, {0x21, 0x14}, {0x21, 0x15}, {0x10, 0x81}};
    for (const auto& r : ok) TEST_ASSERT_TRUE(Diag::allowed(UCH_REQ, r, 2));
    // no clear (14 FF 00), no write, no IO control, no other read, no climate read on the UCH
    const uint8_t no[][2] = {{0x14, 0xFF}, {0x3B, 0x14}, {0x30, 0x01}, {0x21, 0x10}, {0x21, 0xC1}, {0x3E, 0x01}};
    for (const auto& r : no) TEST_ASSERT_FALSE(Diag::allowed(UCH_REQ, r, 2));
    TEST_ASSERT_FALSE(Diag::allowed(0x7DF, ok[1], 2));
    TEST_ASSERT_FALSE(Diag::allowed(CLIM_REQ, ok[1], 2));   // 21 14 is not the climate's
    const uint8_t clear[] = {0x14, 0xFF, 0x00};
    TEST_ASSERT_FALSE(Diag::allowed(UCH_REQ, clear, 3));
}

void test_uch_21_14_goes_to_0x745_reads_0x765_and_decodes_the_indicators()
{
    Exchange e(fakeSend, nullptr, UCH_REQ, UCH_RESP);
    const uint8_t req[] = {0x21, 0x14};
    TEST_ASSERT_TRUE(e.start(req, 2, 0));
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[0].id);
    const uint8_t sf[] = {0x02, 0x21, 0x14};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(sf, g_sent[0].d.data(), 3);
    // 24 bytes: byte 6 (r[5]) = 0x50 (right open 0x40 + left lamp 0x10), byte 22 (r[21]) = 0x08 (left stored)
    rx(e, {0x10, 24, 0x61, 0x14, 0, 0, 0, 0x50}, 10, CLIM_RESP);   // the climate's id: not ours
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x10, 24, 0x61, 0x14, 0, 0, 0, 0x50}, 10, UCH_RESP);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x745, g_sent[1].id);              // flow control to the UCH
    rx(e, {0x21, 0, 0, 0, 0, 0, 0, 0}, 20, UCH_RESP);          // bytes 7..13
    rx(e, {0x22, 0, 0, 0, 0, 0, 0, 0}, 30, UCH_RESP);          // 14..20
    rx(e, {0x23, 0, 0x08, 0, 0, 0, 0, 0}, 40, UCH_RESP);       // 21..24
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
    TEST_ASSERT_EQUAL(24, e.replyLen());
    Indicators v;
    TEST_ASSERT_TRUE(decode2114(e.reply(), e.replyLen(), v));
    TEST_ASSERT_TRUE(v.rightOpen);
    TEST_ASSERT_FALSE(v.rightLamp);
    TEST_ASSERT_FALSE(v.leftOpen);
    TEST_ASSERT_TRUE(v.leftLamp);
    TEST_ASSERT_TRUE(v.leftOpenStored);
    TEST_ASSERT_FALSE(v.rightOpenStored);
    TEST_ASSERT_EQUAL_HEX8(0x50, v.b6);
    TEST_ASSERT_EQUAL_HEX8(0x08, v.b22);
}

void test_decode_2114_masks_and_2115_currents()
{
    uint8_t r[34] = {0x61, 0x14};
    Indicators v;
    r[5] = 0x80 | 0x08; r[21] = 0x40;                          // right lamp, left open; right stored
    TEST_ASSERT_TRUE(decode2114(r, sizeof(r), v));
    TEST_ASSERT_TRUE(v.rightLamp && v.leftOpen && v.rightOpenStored);
    TEST_ASSERT_FALSE(v.rightOpen || v.leftLamp || v.leftOpenStored);
    r[5] = 0x27; r[21] = 0xB7;                                 // every other bit: nothing of ours
    TEST_ASSERT_TRUE(decode2114(r, sizeof(r), v));
    TEST_ASSERT_FALSE(v.rightOpen || v.rightLamp || v.leftOpen || v.leftLamp || v.rightOpenStored || v.leftOpenStored);
    TEST_ASSERT_FALSE(decode2114(r, 21, v));                   // stops before byte 22
    r[1] = 0x15;
    TEST_ASSERT_FALSE(decode2114(r, sizeof(r), v));
    const uint8_t c[] = {0x61, 0x15, 0x01, 0x2C, 0x00, 0x0A};
    uint16_t l = 0, rr = 0;
    TEST_ASSERT_TRUE(decode2115(c, sizeof(c), l, rr));
    TEST_ASSERT_EQUAL_UINT16(300, l);
    TEST_ASSERT_EQUAL_UINT16(10, rr);
    TEST_ASSERT_FALSE(decode2115(c, 5, l, rr));
}

void test_engine_allowlist_every_ddt_read_no_session_no_clear()
{
    const uint8_t dtc[] = {0x17, 0xFF, 0x00};
    TEST_ASSERT_TRUE(Diag::allowed(ENG_REQ, dtc, 3));
    // every read DDT lists for the S3000, and only those
    const uint8_t want[] = {0x80, 0x81, 0x82, 0xA0, 0xA1, 0xA2, 0xA3, 0xA4, 0xA5, 0xA6, 0xA7, 0xA8, 0xA9,
                            0xAA, 0xAF, 0xC1, 0xC7, 0xD1};
    TEST_ASSERT_EQUAL(sizeof(want), (int)S3k::reqCount());
    for (uint8_t p : want) { const uint8_t r[] = {0x21, p}; TEST_ASSERT_TRUE(Diag::allowed(ENG_REQ, r, 2)); }
    for (int p = 0; p < 256; ++p) {
        const uint8_t r[] = {0x21, (uint8_t)p};
        TEST_ASSERT_EQUAL(S3k::find((uint8_t)p) != nullptr, Diag::allowed(ENG_REQ, r, 2));
    }
    const uint8_t ok[][2] = {{0x21, 0xA0}, {0x21, 0xA2}, {0x21, 0xA6}};
    // no session, no tester present, no other read, no clear / write / routine / reset / IO
    const uint8_t no[][2] = {{0x10, 0xC0}, {0x10, 0x81}, {0x3E, 0x01}, {0x21, 0xAB}, {0x21, 0x90},
                             {0x21, 0xC0}, {0x22, 0xA0}, {0x14, 0xFF}, {0x3B, 0x01}, {0x31, 0x01},
                             {0x11, 0x01}, {0x30, 0x01}, {0x17, 0xFF}, {0x1A, 0x80}};
    for (const auto& r : no) TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, r, 2));
    const uint8_t clear[] = {0x14, 0xFF, 0x00}, dtcOther[] = {0x17, 0xFF, 0x01}, dtc4[] = {0x17, 0xFF, 0x00, 0x00};
    TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, clear, 3));
    TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, dtcOther, 3));
    TEST_ASSERT_FALSE(Diag::allowed(ENG_REQ, dtc4, 4));
    // the engine's reads go nowhere else, the functional address takes nothing
    TEST_ASSERT_FALSE(Diag::allowed(CLIM_REQ, dtc, 3));
    TEST_ASSERT_FALSE(Diag::allowed(UCH_REQ, ok[1], 2));
    TEST_ASSERT_FALSE(Diag::allowed(0x7DF, dtc, 3));
    TEST_ASSERT_FALSE(Diag::allowed(0x7DF, ok[0], 2));
}

void test_engine_17_ff_00_is_one_frame_to_0x7e0_and_the_codes_decode()
{
    Exchange e(fakeSend, nullptr, ENG_REQ, ENG_RESP);
    const uint8_t req[] = {0x17, 0xFF, 0x00};
    TEST_ASSERT_TRUE(e.start(req, 3, 0));
    TEST_ASSERT_EQUAL_HEX32(0x7E0, g_sent[0].id);
    const uint8_t sf[] = {0x03, 0x17, 0xFF, 0x00};
    TEST_ASSERT_EQUAL(4, (int)g_sent[0].d.size());
    TEST_ASSERT_EQUAL_HEX8_ARRAY(sf, g_sent[0].d.data(), 4);
    // two codes: P0638 present+stored (0x61), P0335 stored (0x40) -> 8 bytes, multi-frame
    rx(e, {0x10, 8, 0x57, 0x02, 0x06, 0x38, 0x61, 0x03}, 10, UCH_RESP);   // not the engine's id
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
    std::string g_lines;
    void collect(const char* t, void*) { g_lines += t; g_lines += "\n"; }
    const S3k::Field* byName(const S3k::Req& q, const char* name)
    {
        for (uint16_t i = 0; i < q.count; ++i)
            if (!strcmp(S3k::str(S3k::field(q.first + i).name), name)) return &S3k::field(q.first + i);
        return nullptr;
    }
}

void test_s3000_table_scales_and_names_as_ddt()
{
    const S3k::Req* a0 = S3k::find(0xA0);
    TEST_ASSERT_NOT_NULL(a0);
    TEST_ASSERT_EQUAL_STRING("Trame 01 : Parametres generaux", S3k::str(a0->name));
    TEST_ASSERT_EQUAL(14, a0->count);
    uint8_t r[21] = {0x61, 0xA0};
    r[2] = 140;                  // battery: 140 x 0.03215 + 8 = 12.50 V
    r[3] = 128;                  // coolant: 128 x 0.625 - 40 = 40.0 C
    r[8] = 0x03; r[9] = 0x7A;    // rpm 890
    char v[48];
    const S3k::Field* f = byName(*a0, "Tension batterie mesuree");
    TEST_ASSERT_NOT_NULL(f);
    TEST_ASSERT_TRUE(S3k::value(r, sizeof(r), *f, v, sizeof(v)));
    TEST_ASSERT_EQUAL_FLOAT(12.50f, strtof(v, nullptr));
    TEST_ASSERT_EQUAL_STRING("V", S3k::str(f->unit));
    f = byName(*a0, "Temperature eau mesuree");
    TEST_ASSERT_TRUE(S3k::value(r, sizeof(r), *f, v, sizeof(v)));
    TEST_ASSERT_EQUAL_FLOAT(40.0f, strtof(v, nullptr));
    TEST_ASSERT_EQUAL_STRING("C", S3k::str(f->unit));
    f = byName(*a0, "Regime moteur");
    TEST_ASSERT_TRUE(S3k::value(r, sizeof(r), *f, v, sizeof(v)));
    TEST_ASSERT_EQUAL_STRING("890", v);
    TEST_ASSERT_FALSE(S3k::value(r, 9, *f, v, sizeof(v)));     // the reply stops before it
    TEST_ASSERT_EQUAL_STRING("-", v);

    // single bits, counted from the MSB: 21 A6 byte 4, misfire cylinder 2 = 0x40
    const S3k::Req* a6 = S3k::find(0xA6);
    uint8_t m[39] = {0x61, 0xA6};
    m[3] = 0x40;
    TEST_ASSERT_TRUE(S3k::value(m, sizeof(m), *byName(*a6, "Detection Misfire cylindre 2"), v, sizeof(v)));
    TEST_ASSERT_EQUAL_STRING("1", v);
    TEST_ASSERT_TRUE(S3k::value(m, sizeof(m), *byName(*a6, "Detection Misfire cylindre 1"), v, sizeof(v)));
    TEST_ASSERT_EQUAL_STRING("0", v);

    // the VIN as text
    const S3k::Req* vin = S3k::find(0x81);
    uint8_t w[21] = {0x61, 0x81, 0x01};
    memcpy(w + 2, "VF1BM0B0H12345678", 17);
    TEST_ASSERT_TRUE(S3k::value(w, sizeof(w), *byName(*vin, "VINr"), v, sizeof(v)));
    TEST_ASSERT_EQUAL_STRING("VF1BM0B0H12345678", v);

    // every field of every request decodes from a zero reply of DDT's length, and
    // describe() writes them all in lines no longer than asked
    size_t total = 0;
    for (size_t i = 0; i < S3k::reqCount(); ++i) {
        const S3k::Req& q = S3k::req(i);
        uint8_t z[64] = {0x61, q.pid};
        g_lines.clear();
        const uint16_t k = S3k::describe(q, z, 64, 280, collect, nullptr);
        TEST_ASSERT_EQUAL(q.count, k);
        size_t at = 0;
        while (at < g_lines.size()) {
            const size_t e = g_lines.find('\n', at);
            TEST_ASSERT_TRUE(e - at <= 280);
            at = e + 1;
        }
        total += k;
    }
    TEST_ASSERT_EQUAL(442, (int)total);
}


// ---- Exchange as CarDiag's own reads use it: pinned before the OBD adapter
// moved onto it (2026-12-14). Each case is what the climate / UCH / engine
// reads rely on; none may change.

void test_pin_a_reply_over_64_bytes_is_bad_and_gets_no_flow_control()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    rx(e, {0x10, 65, 0x61, 0xC1, 0, 0, 0, 0}, 1);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    e.clear();
    e.start(REQ, 2, 2);
    rx(e, {0x10, 64, 0x61, 0xC1, 0, 0, 0, 0}, 3);            // 64 exactly: taken
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    TEST_ASSERT_EQUAL(3, (int)g_sent.size());
}

void test_pin_wrong_sid_and_foreign_negative_are_bad()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    rx(e, {0x03, 0x62, 0xC1, 0x00}, 1);                      // not 61
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 2, 2);
    rx(e, {0x03, 0x7F, 0x10, 0x12}, 3);                      // a 7F to another service
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 2, 4);
    rx(e, {0x02, 0x7F, 0x21}, 5);                            // a 7F too short for an NRC
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
}

void test_pin_single_frame_lengths_and_an_ecu_flow_control()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    rx(e, {0x30, 0x00, 0x00}, 1);                            // an FC from the ECU: not ours to read
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    rx(e, {0x00, 0x61}, 2);                                  // SF of length 0
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 2, 3);
    rx(e, {0x05, 0x61, 0xC1}, 4);                            // says 5, carries 2
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Bad);
    e.clear();
    e.start(REQ, 2, 5);
    rx(e, {0x02, 0x61, 0xC1, 0xAA, 0xAA, 0xAA, 0xAA, 0xAA}, 6);   // padded: the length rules
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Ok);
    TEST_ASSERT_EQUAL(2, e.replyLen());
}

void test_pin_pending_waits_5_s_from_its_frame_then_times_out()
{
    Exchange e(fakeSend, nullptr);
    e.start(REQ, 2, 0);
    rx(e, {0x03, 0x7F, 0x21, 0x78}, 100);
    e.tick(100 + PENDING_TIMEOUT_MS - 1);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
    e.tick(100 + PENDING_TIMEOUT_MS);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Timeout);
    // After the timeout the next request has the 1 s limit again.
    e.clear();
    e.start(REQ, 2, 10000);
    e.tick(10000 + REPLY_TIMEOUT_MS);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Timeout);
}

void test_pin_refused_sends_nothing_and_a_result_needs_no_clear()
{
    Exchange e(fakeSend, nullptr);
    const uint8_t w[] = {0x3B, 0x01};
    TEST_ASSERT_FALSE(e.start(w, 2, 0));
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Refused);
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    TEST_ASSERT_TRUE(e.start(REQ, 2, 1));                    // a result is not Waiting: start again
    rx(e, {0x02, 0x61, 0xC1}, 2);
    TEST_ASSERT_TRUE(e.start(REQ, 2, 3));
    TEST_ASSERT_EQUAL(0, e.replyLen());                      // the old reply is gone
    e.tick(3);
    TEST_ASSERT_TRUE(e.status() == Exchange::Status::Waiting);
}

void test_pin_each_ecu_reads_only_its_reply_id_and_flows_to_its_own()
{
    Exchange u(fakeSend, nullptr, UCH_REQ, UCH_RESP);
    const uint8_t r[] = {0x21, 0x14};
    TEST_ASSERT_TRUE(u.start(r, 2, 0));
    rx(u, {0x10, 0x20, 0x61, 0x14, 0, 0, 0, 0}, 1, CLIM_RESP);   // the climate's id
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    rx(u, {0x10, 0x20, 0x61, 0x14, 0, 0, 0, 0}, 2, UCH_RESP);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(UCH_REQ, g_sent[1].id);
    Exchange g(fakeSend, nullptr, ENG_REQ, ENG_RESP);
    const uint8_t d[] = {0x17, 0xFF, 0x00};
    TEST_ASSERT_TRUE(g.start(d, 3, 0));
    rx(g, {0x10, 0x0B, 0x57, 0x03, 0, 0, 0, 0}, 1, ENG_RESP);
    TEST_ASSERT_EQUAL_HEX32(ENG_REQ, g_sent.back().id);
    TEST_ASSERT_EQUAL(3, (int)g_sent.back().d.size());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_only_the_sweeps_four_requests_are_allowed_and_nothing_else_leaves);
    RUN_TEST(test_pin_a_reply_over_64_bytes_is_bad_and_gets_no_flow_control);
    RUN_TEST(test_pin_wrong_sid_and_foreign_negative_are_bad);
    RUN_TEST(test_pin_single_frame_lengths_and_an_ecu_flow_control);
    RUN_TEST(test_pin_pending_waits_5_s_from_its_frame_then_times_out);
    RUN_TEST(test_pin_refused_sends_nothing_and_a_result_needs_no_clear);
    RUN_TEST(test_pin_each_ecu_reads_only_its_reply_id_and_flows_to_its_own);
    RUN_TEST(test_a_session_reply_50_c0_is_ok);
    RUN_TEST(test_decode_2190_setpoint_blower_distribution);
    RUN_TEST(test_the_request_is_02_21_c1_to_0x744_unpadded);
    RUN_TEST(test_a_multi_frame_reply_gets_one_flow_control_and_decodes);
    RUN_TEST(test_other_ids_and_frames_before_the_request_are_ignored);
    RUN_TEST(test_a_negative_reply_and_response_pending);
    RUN_TEST(test_timeout_bad_sequence_and_a_refusing_controller);
    RUN_TEST(test_decode_wants_61_c1);
    RUN_TEST(test_uch_allowlist_reads_only_and_nothing_crosses_ecus);
    RUN_TEST(test_uch_21_14_goes_to_0x745_reads_0x765_and_decodes_the_indicators);
    RUN_TEST(test_decode_2114_masks_and_2115_currents);
    RUN_TEST(test_engine_allowlist_every_ddt_read_no_session_no_clear);
    RUN_TEST(test_engine_17_ff_00_is_one_frame_to_0x7e0_and_the_codes_decode);
    RUN_TEST(test_s3000_table_scales_and_names_as_ddt);
    return UNITY_END();
}
