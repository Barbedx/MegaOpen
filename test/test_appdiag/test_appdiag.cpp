#include <unity.h>
#include <string.h>
#include <string>
#include <vector>
#include "diag/ReqSlot.h"
#include "diag/Scheduler.h"
#include "diag/EngStop.h"
#include "link/MoData.h"
#include "link/LinkFrame.h"

// The app's diagnostic requests on the board (mo-protocol-2.0.md §10, §11;
// megaopen-2.0.md §14 decision 9): one in flight (Diag::ReqSlot), served on
// the scheduler's app port through the firewall (Diag::AppServe), DIAG_REQ /
// DIAG_RESP, the ELM channel's lines.

using namespace Diag;
using Who = ReqSlot::Who;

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
    bool fakeTx(bool, uint32_t, void*) { return true; }

    uint8_t g_req[Obd::MSG_MAX], g_rep[Obd::MSG_MAX], g_eroom[REPLY_MAX];

    // The car task's side as CarDiag runs it: slot, serve, scheduler, the stop-frame's port.
    struct Board {
        Scheduler s{fakeSend, fakeTx, nullptr};
        Port      app;
        Port      eng{ENG_REQ, ENG_RESP, g_eroom, sizeof(g_eroom), REPLY_TIMEOUT_MS};
        ReqSlot   slot;
        AppServe  serve;
        bool      on = true, armed = false, standing = false, tx = false, keyOff = false;
        uint32_t  refusedN = 0;
        Board() { slot.begin(g_req, g_rep, Obd::MSG_MAX); s.add(app); s.add(eng); }
        void alive(uint32_t now) { const uint8_t z[2] = {0, 0}; s.frame(0x354, z, 2, now); }
        void rx(uint32_t id, std::initializer_list<uint8_t> b, uint32_t now)
        {
            std::vector<uint8_t> v(b);
            s.frame(id, v.data(), (uint8_t)v.size(), now);
        }
        // As CarDiag::loop: the scheduler, the app's slot, the scheduler again.
        void tick(uint32_t now) { s.tick(now, false, false, tx); tx = s.transmitting(); }
        void loop(uint32_t now)
        {
            DiagResult r;
            ReqSlot::Job j;
            tick(now);
            serve.finish(slot, app, now, r);
            if (serve.next(slot, app, now, on, armed, standing, r, j, keyOff) == AppServe::Step::Refused) ++refusedN;
            tick(now);
        }
        Refusal submit(std::initializer_list<uint8_t> b, uint32_t tx_ = 0x7E0, uint32_t rx_ = 0, Who w = Who::Link,
                       uint32_t t = 0)
        {
            std::vector<uint8_t> v(b);
            return slot.submit(w, tx_, rx_, v.data(), (uint16_t)v.size(), t);
        }
    };
}

void setUp() { g_sent.clear(); g_sendOk = true; }
void tearDown() {}

// ---- the queue: one in flight -------------------------------------------------------

void test_one_request_in_flight_shared_by_diag_and_elm()
{
    Board b;
    b.alive(0);
    TEST_ASSERT_EQUAL(Refusal::None, b.submit({0x21, 0xA0}));
    TEST_ASSERT_EQUAL(Refusal::Busy, b.submit({0x21, 0xA2}, 0x7E0, 0, Who::Elm));   // the ELM waits for it
    TEST_ASSERT_EQUAL(Refusal::Busy, b.submit({0x21, 0xA2}));                       // and so does a second DIAG
    b.loop(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    const uint8_t sf[] = {0x02, 0x21, 0xA0};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(sf, g_sent[0].d.data(), 3);
    TEST_ASSERT_FALSE(b.slot.done(Who::Link));
    b.rx(0x7E8, {0x04, 0x61, 0xA0, 0x12, 0x34}, 5);
    b.loop(6);
    TEST_ASSERT_TRUE(b.slot.done(Who::Link));
    TEST_ASSERT_FALSE(b.slot.done(Who::Elm));
    TEST_ASSERT_EQUAL(Refusal::Busy, b.submit({0x21, 0xA2}, 0x7E0, 0, Who::Elm));   // done, not yet taken
    const DiagResult& r = b.slot.result();
    TEST_ASSERT_EQUAL(DiagSt::Ok, r.st);
    TEST_ASSERT_EQUAL(4, r.len);
    TEST_ASSERT_EQUAL_HEX32(0x7E8, r.respId);
    TEST_ASSERT_EQUAL(5, (int)r.ms);
    const uint8_t want[] = {0x61, 0xA0, 0x12, 0x34};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, b.slot.reply(), 4);
    b.slot.release(Who::Link);
    TEST_ASSERT_EQUAL(Refusal::None, b.submit({0x21, 0xA2}, 0x7E0, 0, Who::Elm));   // now free
}

// After locking, the polls kept the car's network awake. Key off: refused, nothing on the bus.
void test_the_key_off_refuses_every_request_and_sends_nothing()
{
    Board b;
    b.alive(0);
    b.keyOff = true;
    TEST_ASSERT_EQUAL(Refusal::None, b.submit({0x21, 0xA0}));
    b.loop(1);
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    TEST_ASSERT_TRUE(b.slot.done(Who::Link));
    TEST_ASSERT_EQUAL(DiagSt::Refused, b.slot.result().st);
    TEST_ASSERT_EQUAL((int)Refusal::KeyOff, (int)b.slot.result().code);
    TEST_ASSERT_EQUAL_STRING("obd_key_off", refusalName(Refusal::KeyOff));
    b.slot.release(Who::Link);
    b.submit({0x21, 0xA0}, 0x7E0, 0, Who::Elm);              // an ELM session too
    b.loop(2);
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    b.slot.release(Who::Elm);
    b.keyOff = false;                                        // acc or ignition back: it goes
    b.submit({0x21, 0xA0});
    b.loop(3);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
}

void test_a_submitter_that_goes_drops_its_request_and_its_result()
{
    Board b;
    b.alive(0);
    b.submit({0x21, 0xA0});
    b.slot.release(Who::Elm);                                // not the owner: nothing
    TEST_ASSERT_TRUE(b.slot.state() == ReqSlot::State::Queued);
    b.slot.release(Who::Link);                               // queued: dropped, nothing sent
    TEST_ASSERT_TRUE(b.slot.state() == ReqSlot::State::Free);
    b.loop(1);
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    // Running: it finishes on the bus, its result is thrown away.
    b.submit({0x21, 0xA0});
    b.loop(2);
    TEST_ASSERT_TRUE(b.slot.state() == ReqSlot::State::Running);
    b.slot.release(Who::Link);
    TEST_ASSERT_TRUE(b.slot.abandoned());
    TEST_ASSERT_EQUAL(Refusal::Busy, b.submit({0x21, 0xA2}, 0x7E0, 0, Who::Elm));
    b.rx(0x7E8, {0x02, 0x61, 0xA0}, 3);
    b.loop(4);
    TEST_ASSERT_TRUE(b.slot.state() == ReqSlot::State::Free);
    TEST_ASSERT_FALSE(b.slot.done(Who::Link));
}

void test_submit_checks_length_timeout_and_the_pair()
{
    ReqSlot s;
    const uint8_t r[] = {0x21, 0xA0};
    TEST_ASSERT_EQUAL(Refusal::Mem, s.submit(Who::Link, 0x7E0, 0, r, 2, 0));       // no room given
    s.begin(g_req, g_rep, Obd::MSG_MAX);
    TEST_ASSERT_EQUAL(Refusal::Param, s.submit(Who::Link, 0x7E0, 0, r, 0, 0));
    TEST_ASSERT_EQUAL(Refusal::Param, s.submit(Who::Link, 0x7E0, 0, g_req, Obd::MSG_MAX + 1, 0));
    TEST_ASSERT_EQUAL(Refusal::Param, s.submit(Who::Link, 0x7E0, 0, r, 2, 99));
    TEST_ASSERT_EQUAL(Refusal::Param, s.submit(Who::Link, 0x7E0, 0, r, 2, 5001));
    TEST_ASSERT_EQUAL(Refusal::Addr, s.submit(Who::Link, 0x7E0, 0x765, r, 2, 0));  // not 0x7E0's pair
    TEST_ASSERT_EQUAL(Refusal::Addr, s.submit(Who::Link, 0x7DF, 0x7F0, r, 2, 0));
    TEST_ASSERT_EQUAL(Refusal::None, s.submit(Who::Link, 0x7E0, 0x7E8, r, 2, 0));
    ReqSlot::Job j;
    TEST_ASSERT_TRUE(s.take(j));
    TEST_ASSERT_EQUAL_UINT32(Obd::TIMEOUT_DEFAULT_MS, j.timeoutMs);               // 0 = 1000
    TEST_ASSERT_TRUE(j.req != r);                                                   // copied
    TEST_ASSERT_FALSE(s.take(j));
    ReqSlot f;
    f.begin(g_req, g_rep, Obd::MSG_MAX);
    TEST_ASSERT_EQUAL(Refusal::None, f.submit(Who::Link, 0x7DF, 0x7EA, r, 2, 5000));
}

// ---- the firewall at the send -----------------------------------------------------------

// The fogs' stop passes with the adapter off, not armed, moving and the key off; a read does not with the key off.
void test_the_fogs_stop_passes_every_gate()
{
    Board b;
    b.alive(0);
    b.on = b.armed = b.standing = false;
    b.keyOff = true;
    TEST_ASSERT_EQUAL(Refusal::None, b.submit({0x30, 0x83, 0x11}, 0x74D));
    b.loop(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX32(0x74D, g_sent[0].id);
    TEST_ASSERT_EQUAL_HEX8(0x11, g_sent[0].d[3]);
}

void test_firewall_refusals_send_nothing()
{
    struct Case { std::vector<uint8_t> req; uint32_t tx; bool on, armed, standing; Refusal want; Who who = Who::Link; };
    const Case cases[] = {
        // The adapter off (decision 9b): the app's reads on a pair go (below);
        // the rest needs the adapter, and an ELM session always does.
        {{0x21, 0xA0}, 0x7E0, false, false, false, Refusal::Off, Who::Elm},
        {{0x01, 0x0C}, 0x7DF, false, false, false, Refusal::Off},           // functional: the adapter's
        {{0x14, 0xFF, 0x00}, 0x7E0, false, true, true, Refusal::Off},       // modify: the adapter's, armed
        {{0x34, 0x00, 0x00}, 0x7E0, false, false, false, Refusal::Never},   // never stays never
        {{0x21, 0xA0}, 0x7E3, false, false, false, Refusal::Addr},          // not a pair: no switch helps
        {{0x34, 0x00, 0x00}, 0x7E0, true, true, true, Refusal::Never},      // download: never, even armed
        {{0x10, 0x02}, 0x7E0, true, true, true, Refusal::Never},            // programming session
        {{0x11, 0x40}, 0x7E0, true, true, true, Refusal::Never},
        {{0x28, 0x01}, 0x7E0, true, true, true, Refusal::Never},
        {{0x85, 0x02}, 0x7E0, true, true, true, Refusal::Never},
        {{0x21, 0xA0}, 0x7DF, true, false, false, Refusal::Never},          // 0x7DF: modes 01/03/07/09 only
        {{0x14, 0xFF, 0x00}, 0x7E0, true, false, true, Refusal::Arm},       // a clear: armed
        {{0x2E, 0xF1, 0x90, 0x00}, 0x745, true, true, false, Refusal::Moving},
        {{0x21, 0xA0}, 0x7E3, true, false, false, Refusal::Addr},           // not in the pair table
        {{0x21, 0xA0}, 0x60B, true, false, false, Refusal::Addr},
    };
    for (const Case& c : cases) {
        Board b;
        b.alive(0);
        b.on = c.on;
        b.armed = c.armed;
        b.standing = c.standing;
        TEST_ASSERT_EQUAL(Refusal::None, b.slot.submit(c.who, c.tx, 0, c.req.data(), (uint16_t)c.req.size(), 0));
        b.loop(1);
        TEST_ASSERT_EQUAL(0, (int)g_sent.size());
        TEST_ASSERT_TRUE(b.slot.done(c.who));
        TEST_ASSERT_EQUAL(DiagSt::Refused, b.slot.result().st);
        TEST_ASSERT_EQUAL_MESSAGE((int)c.want, b.slot.result().code, refusalName(c.want));
        TEST_ASSERT_EQUAL(1, (int)b.refusedN);
    }
    // Armed and standing: the clear goes.
    Board b;
    b.alive(0);
    b.armed = b.standing = true;
    b.submit({0x14, 0xFF, 0x00});
    b.loop(1);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
}

// Decision 9b: the app's polls (climate, UCH, the engine, the blocks, the
// DDT watch) are DIAG_REQs of the read tier; the adapter switch is not theirs.
void test_the_apps_reads_go_with_the_adapter_off()
{
    struct Case { std::vector<uint8_t> req; uint32_t tx; };
    const Case cases[] = {
        {{0x21, 0xC1}, 0x744},          // climate
        {{0x10, 0xC0}, 0x744},          // its session
        {{0x3E, 0x01}, 0x744},          // tester present
        {{0x21, 0x14}, 0x745},          // UCH
        {{0x17, 0xFF, 0x00}, 0x7E0},    // engine
        {{0x22, 0xF1, 0x90}, 0x7E0},
        {{0x10, 0x81}, 0x745},
    };
    for (const Case& c : cases) {
        g_sent.clear();
        Board b;
        b.alive(0);
        b.on = false;
        TEST_ASSERT_EQUAL(Refusal::None, b.slot.submit(Who::Link, c.tx, 0, c.req.data(), (uint16_t)c.req.size(), 0));
        b.loop(1);
        TEST_ASSERT_EQUAL(0, (int)b.refusedN);
        TEST_ASSERT_EQUAL(1, (int)g_sent.size());
        TEST_ASSERT_EQUAL_HEX32(c.tx, g_sent[0].id);
    }
    // The pure rule.
    const uint8_t rd[] = {0x21, 0xC1}, clr[] = {0x14, 0xFF, 0x00}, mode1[] = {0x01, 0x0C};
    TEST_ASSERT_TRUE(Obd::appRead(0x744, rd, 2));
    TEST_ASSERT_FALSE(Obd::appRead(0x744, clr, 3));
    TEST_ASSERT_FALSE(Obd::appRead(Obd::FUNCTIONAL, mode1, 2));
    TEST_ASSERT_FALSE(Obd::appRead(0x7E3, rd, 2));
    TEST_ASSERT_FALSE(Obd::appRead(0x744, rd, 0));
}

void test_the_bus_gates_refuse_quiet_and_tx()
{
    Board b;                                                  // no frame ever: a quiet bus
    b.submit({0x21, 0xA0});
    b.loop(1);
    TEST_ASSERT_EQUAL(0, (int)g_sent.size());
    b.loop(2);
    TEST_ASSERT_TRUE(b.slot.done(Who::Link));
    TEST_ASSERT_EQUAL(DiagSt::Refused, b.slot.result().st);
    TEST_ASSERT_EQUAL((int)Refusal::Quiet, b.slot.result().code);
    b.slot.release(Who::Link);
    b.alive(10);
    g_sendOk = false;                                         // the controller does not take it
    b.submit({0x21, 0xA0});
    b.loop(11);
    b.loop(12);
    TEST_ASSERT_TRUE(b.slot.done(Who::Link));
    TEST_ASSERT_EQUAL((int)Refusal::Tx, b.slot.result().code);
}

void test_negative_timeout_and_functional_replies()
{
    Board b;
    b.alive(0);
    b.submit({0x21, 0xA0});
    b.loop(1);
    b.rx(0x7E8, {0x03, 0x7F, 0x21, 0x12}, 2);
    b.loop(3);
    TEST_ASSERT_EQUAL(DiagSt::Negative, b.slot.result().st);
    TEST_ASSERT_EQUAL_HEX8(0x12, b.slot.result().code);
    TEST_ASSERT_EQUAL(3, b.slot.result().len);
    const uint8_t neg[] = {0x7F, 0x21, 0x12};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(neg, b.slot.reply(), 3);
    b.slot.release(Who::Link);
    b.submit({0x21, 0xA0}, 0x7E0, 0, Who::Link, 100);
    b.loop(10);
    b.alive(110);
    b.loop(110);
    TEST_ASSERT_EQUAL(DiagSt::Timeout, b.slot.result().st);
    TEST_ASSERT_EQUAL_UINT32(0, b.slot.result().respId);
    b.slot.release(Who::Link);
    // 0x7DF: the first of 0x7E8..0x7EF that answers.
    b.submit({0x01, 0x0C}, Obd::FUNCTIONAL);
    b.loop(200);
    TEST_ASSERT_EQUAL_HEX32(0x7DF, g_sent.back().id);
    b.rx(0x7E9, {0x04, 0x41, 0x0C, 0x0B, 0xB8}, 201);
    b.loop(202);
    TEST_ASSERT_EQUAL(DiagSt::Ok, b.slot.result().st);
    TEST_ASSERT_EQUAL_HEX32(0x7E9, b.slot.result().respId);
}

void test_the_stop_frame_delays_the_app_never_refuses_it()
{
    Board b;
    b.alive(0);
    const uint8_t dtc[] = {0x17, 0xFF, 0x00};
    TEST_ASSERT_TRUE(b.eng.start(dtc, 3, 0));
    b.loop(1);                                                 // ours out first (nothing of the app's yet)
    TEST_ASSERT_EQUAL_HEX8(0x17, g_sent[0].d[1]);
    TEST_ASSERT_EQUAL(Refusal::None, b.submit({0x21, 0xA0}));  // taken, waits
    b.loop(2);
    TEST_ASSERT_EQUAL(1, (int)g_sent.size());
    b.rx(0x7E8, {0x02, 0x57, 0x00}, 3);
    b.loop(4);
    TEST_ASSERT_EQUAL(2, (int)g_sent.size());
    TEST_ASSERT_EQUAL_HEX8(0x21, g_sent[1].d[1]);
}

void test_refusal_names_and_result_mapping()
{
    TEST_ASSERT_EQUAL_STRING("obd_busy", refusalName(Refusal::Busy));
    TEST_ASSERT_EQUAL_STRING("obd_quiet", refusalName(Refusal::Quiet));
    TEST_ASSERT_EQUAL_STRING("obd_trial", refusalName(Refusal::Trial));
    TEST_ASSERT_EQUAL_STRING("obd_off", refusalName(Refusal::Off));
    TEST_ASSERT_EQUAL_STRING("obd_mem", refusalName(Refusal::Mem));
    TEST_ASSERT_EQUAL_STRING("", refusalName(Refusal::None));
    TEST_ASSERT_EQUAL_STRING("obd_key_off", refusalName((Refusal)13));
    TEST_ASSERT_EQUAL_STRING("", refusalName((Refusal)14));
    // The doc's numbers (mo-protocol-2.0.md §10).
    TEST_ASSERT_EQUAL(7, (int)Refusal::Addr);
    TEST_ASSERT_EQUAL(12, (int)Refusal::Mem);
    TEST_ASSERT_EQUAL(Refusal::Never, refusalOf(Obd::Verdict::Never));
    TEST_ASSERT_EQUAL(Refusal::Arm, refusalOf(Obd::Verdict::Arm));
    TEST_ASSERT_EQUAL(Refusal::Moving, refusalOf(Obd::Verdict::Moving));
    TEST_ASSERT_EQUAL(Refusal::Param, refusalOf(Obd::Verdict::Param));
    TEST_ASSERT_EQUAL(Refusal::None, refusalOf(Obd::Verdict::Ok));
    TEST_ASSERT_EQUAL(Refusal::Fault, refusalOfGate("fault"));
    TEST_ASSERT_EQUAL(Refusal::Quiet, refusalOfGate("quiet"));
    TEST_ASSERT_EQUAL(Refusal::Tx, refusalOfGate("tx"));
    TEST_ASSERT_EQUAL(Refusal::Tx, refusalOfGate(nullptr));
    // And each obd_* name is ObdGate's for its verdict.
    TEST_ASSERT_EQUAL_STRING(Obd::code(Obd::Verdict::Arm), refusalName(refusalOf(Obd::Verdict::Arm)));
    TEST_ASSERT_EQUAL_STRING(Obd::code(Obd::Verdict::Addr), refusalName(refusalOf(Obd::Verdict::Addr)));
}

// ---- DIAG_REQ / DIAG_RESP -------------------------------------------------------------

void test_diag_req_parse()
{
    const uint8_t p[] = {0xE0, 0x07, 0, 0, 0xE8, 0x07, 0, 0, 0xF4, 0x01, 0x02, 0x00, 0x21, 0xA0};
    Link::DiagReq q;
    TEST_ASSERT_TRUE(Link::parseDiagReq(p, sizeof(p), q));
    TEST_ASSERT_EQUAL_HEX32(0x7E0, q.tx);
    TEST_ASSERT_EQUAL_HEX32(0x7E8, q.rx);
    TEST_ASSERT_EQUAL(500, q.timeoutMs);
    TEST_ASSERT_EQUAL(2, q.n);
    TEST_ASSERT_EQUAL_HEX8(0x21, q.req[0]);
    TEST_ASSERT_FALSE(Link::parseDiagReq(p, sizeof(p) - 1, q));   // n says 2, 1 came
    TEST_ASSERT_FALSE(Link::parseDiagReq(p, 11, q));              // shorter than the head
    const uint8_t z[] = {0xE0, 0x07, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    TEST_ASSERT_TRUE(Link::parseDiagReq(z, sizeof(z), q));         // n 0: parsed, the slot says obd_param
    TEST_ASSERT_EQUAL(0, q.n);
}

void test_diag_resp_frames_split_at_1012()
{
    static uint8_t rep[3000], out[Link::MAX_PAYLOAD];
    for (size_t i = 0; i < sizeof(rep); ++i) rep[i] = (uint8_t)i;
    bool last = false;
    size_t n = Link::diagRespFrame(0, 0, 3000, 0, 0x7E8, rep, out, last);
    TEST_ASSERT_EQUAL(Link::MAX_PAYLOAD, (int)n);
    TEST_ASSERT_FALSE(last);
    const uint8_t head[] = {0x00, 0x00, 0xB8, 0x0B, 0x00, 0x00, 0x00, 0x00, 0xE8, 0x07, 0x00, 0x00};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(head, out, 12);
    TEST_ASSERT_EQUAL_HEX8(0, out[12]);
    n = Link::diagRespFrame(0, 0, 3000, 2024, 0x7E8, rep, out, last);
    TEST_ASSERT_EQUAL(12 + 976, (int)n);
    TEST_ASSERT_TRUE(last);
    TEST_ASSERT_EQUAL_HEX8((uint8_t)2024, out[12]);
    TEST_ASSERT_EQUAL_HEX8(0xE8, out[4]);                       // offset 2024 = 0x07E8
    TEST_ASSERT_EQUAL_HEX8(0x07, out[5]);
    // A refusal: one frame, no bytes.
    n = Link::diagRespFrame(3, (uint8_t)Refusal::Arm, 0, 0, 0, nullptr, out, last);
    TEST_ASSERT_EQUAL(12, (int)n);
    TEST_ASSERT_TRUE(last);
    TEST_ASSERT_EQUAL(3, out[0]);
    TEST_ASSERT_EQUAL(9, out[1]);
    // The whole frame, a negative reply: 7F 21 12.
    const uint8_t neg[] = {0x7F, 0x21, 0x12};
    n = Link::diagRespFrame(1, 0x12, 3, 0, 0x7E8, neg, out, last);
    uint8_t f[Link::MAX_FRAME];
    const size_t fl = Link::encode(Link::DIAG_RESP, Link::FIN, 7, out, n, f);
    TEST_ASSERT_EQUAL(8 + 15 + 2, (int)fl);
    TEST_ASSERT_EQUAL_HEX8(0xF0, f[2]);
    TEST_ASSERT_EQUAL_HEX8(0x7F, f[8 + 12]);
}

// ---- the ELM channel's lines -------------------------------------------------------------

namespace
{
    std::vector<std::string> g_lines;
    std::vector<bool> g_long;
    void onLine(const char* l, bool tooLong, void*) { g_lines.push_back(l); g_long.push_back(tooLong); }
}

void test_elm_lines_at_cr_any_split_lf_ignored_long_dropped()
{
    g_lines.clear();
    g_long.clear();
    Link::ElmLines e;
    const char* a = "AT";
    const char* b = "Z\r\nATE0\r01";
    const char* c = "0C\r";
    e.feed((const uint8_t*)a, strlen(a), onLine, nullptr);
    TEST_ASSERT_EQUAL(0, (int)g_lines.size());
    e.feed((const uint8_t*)b, strlen(b), onLine, nullptr);
    e.feed((const uint8_t*)c, strlen(c), onLine, nullptr);
    TEST_ASSERT_EQUAL(3, (int)g_lines.size());
    TEST_ASSERT_EQUAL_STRING("ATZ", g_lines[0].c_str());
    TEST_ASSERT_EQUAL_STRING("ATE0", g_lines[1].c_str());
    TEST_ASSERT_EQUAL_STRING("010C", g_lines[2].c_str());
    std::string big(Link::ELM_LINE_MAX + 1, 'A');
    big += "\r0100\r";
    e.feed((const uint8_t*)big.data(), big.size(), onLine, nullptr);
    TEST_ASSERT_EQUAL(5, (int)g_lines.size());
    TEST_ASSERT_TRUE(g_long[3]);
    TEST_ASSERT_EQUAL_STRING("0100", g_lines[4].c_str());
    TEST_ASSERT_FALSE(g_long[4]);
    std::string max(Link::ELM_LINE_MAX, 'B');                  // 128 exactly: a line
    max += "\r";
    e.feed((const uint8_t*)max.data(), max.size(), onLine, nullptr);
    TEST_ASSERT_FALSE(g_long[5]);
    TEST_ASSERT_EQUAL(Link::ELM_LINE_MAX, g_lines[5].size());
    e.feed((const uint8_t*)"\r", 1, onLine, nullptr);          // an empty line repeats (the engine's)
    TEST_ASSERT_EQUAL_STRING("", g_lines[6].c_str());
    TEST_ASSERT_TRUE(Link::elmPrompt((const uint8_t*)"OK\r\r>", 5));
    TEST_ASSERT_FALSE(Link::elmPrompt((const uint8_t*)"41 0C", 5));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_one_request_in_flight_shared_by_diag_and_elm);
    RUN_TEST(test_a_submitter_that_goes_drops_its_request_and_its_result);
    RUN_TEST(test_submit_checks_length_timeout_and_the_pair);
    RUN_TEST(test_firewall_refusals_send_nothing);
    RUN_TEST(test_the_fogs_stop_passes_every_gate);
    RUN_TEST(test_the_apps_reads_go_with_the_adapter_off);
    RUN_TEST(test_the_bus_gates_refuse_quiet_and_tx);
    RUN_TEST(test_negative_timeout_and_functional_replies);
    RUN_TEST(test_the_stop_frame_delays_the_app_never_refuses_it);
    RUN_TEST(test_refusal_names_and_result_mapping);
    RUN_TEST(test_the_key_off_refuses_every_request_and_sends_nothing);
    RUN_TEST(test_diag_req_parse);
    RUN_TEST(test_diag_resp_frames_split_at_1012);
    RUN_TEST(test_elm_lines_at_cr_any_split_lf_ignored_long_dropped);
    return UNITY_END();
}
