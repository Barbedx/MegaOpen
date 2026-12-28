// The MO link's shared vectors (test/fixtures/mo/vectors.txt, mo-protocol-2.0.md
// §18): the board's encoders build each board-to-app frame byte for byte, its
// parsers read each app-to-board frame. The app's MoVectorsTest reads the
// same file the other way round, so the two sides cannot drift apart.
#include <unity.h>
#include <stdio.h>
#include <string.h>
#include <map>
#include <string>
#include <vector>
#include "link/LinkFrame.h"
#include "link/MoData.h"
#include "vehicle/Signals.h"
#include "knobs/KnobEvents.h"
#include "knobs/LedOverride.h"

using namespace Link;
using Bytes = std::vector<uint8_t>;

static std::map<std::string, Bytes> g_vec;

static void load()
{
    FILE* f = fopen("test/fixtures/mo/vectors.txt", "rb");
    TEST_ASSERT_NOT_NULL_MESSAGE(f, "test/fixtures/mo/vectors.txt");
    char line[1024];
    while (fgets(line, sizeof(line), f)) {
        if (line[0] == '#' || line[0] == '\n') continue;
        char* hash = strchr(line, '#');
        if (hash) *hash = 0;
        char* tok = strtok(line, " \r\n");
        if (!tok) continue;
        const std::string name = tok;
        Bytes b;
        while ((tok = strtok(nullptr, " \r\n"))) b.push_back((uint8_t)strtoul(tok, nullptr, 16));
        g_vec[name] = b;
    }
    fclose(f);
}

static const Bytes& vec(const char* name)
{
    auto it = g_vec.find(name);
    if (it == g_vec.end()) TEST_FAIL_MESSAGE(name);
    return it->second;
}

// ---- app -> board: parse the vector ---------------------------------------------

struct Got { bool seen = false; uint8_t type = 0, flags = 0; uint16_t chan = 0; Bytes p; };

static void onFrame(const Frame& f, void* ctx)
{
    Got& g = *(Got*)ctx;
    TEST_ASSERT_FALSE_MESSAGE(g.seen, "one frame per vector");
    g.seen = true;
    g.type = f.type;
    g.flags = f.flags;
    g.chan = f.chan;
    g.p.assign(f.payload, f.payload + f.len);
}

static Got parse(const char* name, uint8_t type, uint16_t chan)
{
    const Bytes& b = vec(name);
    Got g;
    Parser p;
    p.feed(b.data(), b.size(), onFrame, &g);
    TEST_ASSERT_TRUE_MESSAGE(g.seen, name);
    TEST_ASSERT_EQUAL_UINT32(0, p.bad());
    TEST_ASSERT_EQUAL_HEX8(type, g.type);
    TEST_ASSERT_EQUAL_HEX8(FIN, g.flags);
    TEST_ASSERT_EQUAL_UINT16(chan, g.chan);
    return g;
}

void test_reboot()
{
    Got g = parse("reboot_recovery", REBOOT, 1);
    TEST_ASSERT_EQUAL_UINT32(1, g.p.size());
    TEST_ASSERT_EQUAL_UINT8((uint8_t)RebootTo::Recovery, g.p[0]);
}

void test_ota()
{
    // As RecoveryProto reads them: u32 size, sha256[32]; u32 offset, data.
    Got g = parse("ota_begin", OTA_BEGIN, 2);
    TEST_ASSERT_EQUAL_UINT32(36, g.p.size());
    TEST_ASSERT_EQUAL_HEX32(0x123456, u32le(g.p.data()));
    for (int i = 0; i < 32; ++i) TEST_ASSERT_EQUAL_UINT8(i, g.p[4 + i]);
    g = parse("ota_chunk", OTA_CHUNK, 3);
    TEST_ASSERT_EQUAL_UINT32(8, g.p.size());
    TEST_ASSERT_EQUAL_HEX32(0x1000, u32le(g.p.data()));
    const uint8_t data[] = {0xde, 0xad, 0xbe, 0xef};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(data, g.p.data() + 4, 4);
}

void test_can_start_stop()
{
    Got g = parse("can_start", CAN_START, 4);
    LiveCfg c;
    TEST_ASSERT_TRUE(parseCanStart(g.p.data(), g.p.size(), c));
    TEST_ASSERT_EQUAL_UINT8(3, c.buses);
    TEST_ASSERT_EQUAL_UINT8(LIVE_TX, c.flags);
    TEST_ASSERT_EQUAL_UINT16(20, c.batchMs);
    g = parse("can_stop", CAN_STOP, 5);
    TEST_ASSERT_EQUAL_UINT32(0, g.p.size());
}

void test_ring_requests()
{
    Got g = parse("ring_stat", RING_STAT, 6);
    TEST_ASSERT_EQUAL_UINT32(1, g.p.size());
    TEST_ASSERT_EQUAL_UINT8(1, g.p[0]);
    g = parse("ring_pull", RING_PULL, 7);
    RingPull rp;
    TEST_ASSERT_TRUE(parseRingPull(g.p.data(), g.p.size(), rp));
    TEST_ASSERT_EQUAL_UINT8(0, rp.ring);
    TEST_ASSERT_EQUAL_UINT32(7, rp.seg);
    TEST_ASSERT_EQUAL_UINT32(0x2000, rp.offset);
    TEST_ASSERT_EQUAL_UINT32(0, rp.maxBytes);
    g = parse("ring_ack", RING_ACK, 8);
    uint8_t ring = 0;
    uint32_t seg = 0;
    TEST_ASSERT_TRUE(parseRingAck(g.p.data(), g.p.size(), ring, seg));
    TEST_ASSERT_EQUAL_UINT8(1, ring);
    TEST_ASSERT_EQUAL_UINT32(9, seg);
}

void test_bb_requests()
{
    Got g = parse("bb_list", BB_LIST, 9);
    TEST_ASSERT_EQUAL_UINT32(0, g.p.size());
    g = parse("bb_pull", BB_PULL, 10);
    BbPull bp;
    TEST_ASSERT_TRUE(parseBbPull(g.p.data(), g.p.size(), bp));
    TEST_ASSERT_EQUAL_UINT8(1, bp.slot);
    TEST_ASSERT_EQUAL_UINT32(42, bp.seq);
    TEST_ASSERT_EQUAL_UINT32(64, bp.offset);
    TEST_ASSERT_EQUAL_UINT32(1016, bp.maxBytes);
    g = parse("bb_ack", BB_ACK, 11);
    uint8_t slot = 0;
    uint32_t seq = 0;
    TEST_ASSERT_TRUE(parseBbAck(g.p.data(), g.p.size(), slot, seq));
    TEST_ASSERT_EQUAL_UINT8(1, slot);
    TEST_ASSERT_EQUAL_UINT32(42, seq);
    g = parse("bb_save", BB_SAVE, 12);
    TEST_ASSERT_EQUAL_UINT32(0, g.p.size());
}

void test_diag_req()
{
    Got g = parse("diag_req", DIAG_REQ, 13);
    DiagReq r;
    TEST_ASSERT_TRUE(parseDiagReq(g.p.data(), g.p.size(), r));
    TEST_ASSERT_EQUAL_HEX32(0x7E0, r.tx);
    TEST_ASSERT_EQUAL_HEX32(0, r.rx);
    TEST_ASSERT_EQUAL_UINT16(0, r.timeoutMs);
    TEST_ASSERT_EQUAL_UINT16(2, r.n);
    TEST_ASSERT_EQUAL_HEX8(0x21, r.req[0]);
    TEST_ASSERT_EQUAL_HEX8(0x81, r.req[1]);
    g = parse("diag_req_func", DIAG_REQ, 14);
    TEST_ASSERT_TRUE(parseDiagReq(g.p.data(), g.p.size(), r));
    TEST_ASSERT_EQUAL_HEX32(0x7DF, r.tx);
    TEST_ASSERT_EQUAL_HEX32(0x7E8, r.rx);
    TEST_ASSERT_EQUAL_UINT16(2500, r.timeoutMs);
    TEST_ASSERT_EQUAL_UINT16(2, r.n);
    TEST_ASSERT_EQUAL_HEX8(0x01, r.req[0]);
    TEST_ASSERT_EQUAL_HEX8(0x0C, r.req[1]);
}

void test_elm()
{
    TEST_ASSERT_EQUAL_UINT32(0, parse("elm_open", ELM_OPEN, 15).p.size());
    Got g = parse("elm_in", ELM_IN, 16);
    TEST_ASSERT_EQUAL_UINT32(4, g.p.size());
    TEST_ASSERT_EQUAL_MEMORY("ATZ\r", g.p.data(), 4);
    TEST_ASSERT_EQUAL_UINT32(0, parse("elm_close", ELM_CLOSE, 17).p.size());
}

void test_sig_set()
{
    SigEntry e[SIG_SET_MAX];
    Got g = parse("sig_set", SIG_SET, 7);
    SigSetParse r = parseSigSet(g.p.data(), g.p.size(), e);
    TEST_ASSERT_EQUAL_UINT8((uint8_t)Result::Ok, (uint8_t)r.code);
    TEST_ASSERT_EQUAL_UINT8(1, r.n);
    TEST_ASSERT_EQUAL_UINT8(Vehicle::sigByName("cabin_temp"), e[0].sig);
    TEST_ASSERT_FALSE(e[0].clear);
    TEST_ASSERT_EQUAL_INT32(215, e[0].value);
    g = parse("sig_set_two", SIG_SET, 18);
    r = parseSigSet(g.p.data(), g.p.size(), e);
    TEST_ASSERT_EQUAL_UINT8((uint8_t)Result::Ok, (uint8_t)r.code);
    TEST_ASSERT_EQUAL_UINT8(2, r.n);
    TEST_ASSERT_EQUAL_INT32(-55, e[0].value);
    TEST_ASSERT_EQUAL_UINT8(Vehicle::sigByName("eng_dtc_n"), e[1].sig);
    TEST_ASSERT_TRUE(e[1].clear);
}

void test_leds()
{
    Knobs::LedCmd c;
    Got g = parse("leds_blink", LEDS, 19);
    TEST_ASSERT_TRUE(Knobs::parseLeds(g.p.data(), g.p.size(), c));
    TEST_ASSERT_EQUAL_UINT8(1, c.knobs);
    TEST_ASSERT_EQUAL_UINT8(Knobs::LedCmd::Blink, c.mode);
    TEST_ASSERT_EQUAL_UINT16(4000, c.durationMs);
    TEST_ASSERT_EQUAL_UINT8(1, c.n);
    TEST_ASSERT_EQUAL_HEX8(0xff, c.c[0].r);
    TEST_ASSERT_EQUAL_HEX8(0x80, c.c[0].g);
    TEST_ASSERT_EQUAL_HEX8(0x00, c.c[0].b);
    g = parse("leds_per_led", LEDS, 20);
    TEST_ASSERT_TRUE(Knobs::parseLeds(g.p.data(), g.p.size(), c));
    TEST_ASSERT_EQUAL_UINT8(2, c.knobs);
    TEST_ASSERT_EQUAL_UINT8(Knobs::LedCmd::PerLed, c.mode);
    TEST_ASSERT_EQUAL_UINT16(1000, c.durationMs);
    TEST_ASSERT_EQUAL_UINT8(2, c.n);
    TEST_ASSERT_EQUAL_HEX8(0x01, c.c[0].r);
    TEST_ASSERT_EQUAL_HEX8(0x06, c.c[1].b);
    g = parse("leds_hand_back", LEDS, 21);
    TEST_ASSERT_TRUE(Knobs::parseLeds(g.p.data(), g.p.size(), c));
    TEST_ASSERT_EQUAL_UINT8(3, c.knobs);
    TEST_ASSERT_EQUAL_UINT8(Knobs::LedCmd::Off, c.mode);
    TEST_ASSERT_EQUAL_UINT8(0, c.n);
}

void test_fog_start()
{
    Got g = parse("fog_start", FOG_TEST, 22);
    TEST_ASSERT_EQUAL_UINT32(1, g.p.size());
    TEST_ASSERT_EQUAL_UINT8(1, g.p[0]);
}

// ---- board -> app: build the vector ----------------------------------------------

static void same(const char* name, uint8_t type, uint16_t chan, const uint8_t* p, size_t n)
{
    uint8_t out[MAX_FRAME];
    const size_t len = encode(type, FIN, chan, p, n, out);
    const Bytes& want = vec(name);
    TEST_ASSERT_EQUAL_UINT32_MESSAGE(want.size(), len, name);
    TEST_ASSERT_EQUAL_HEX8_ARRAY_MESSAGE(want.data(), out, len, name);
}

void test_fog_stat()
{
    FogStat s;
    s.state = 1;
    s.period = 10;
    s.rec = 3;
    s.leftMs = 12345;
    s.sent = 765;
    s.uch = 77;
    s.upc = 76;
    s.upcOn = 75;
    s.changes = 1;
    uint8_t p[FOG_STAT_LEN];
    fogStatPayload(s, p);
    same("fog_stat", FOG_STAT, 22, p, sizeof(p));
}

void test_results()
{
    uint8_t p[RESULT_LEN];
    resultPayload(REBOOT, Result::Ok, 0, p);
    same("result_reboot_ok", RESULT, 1, p, sizeof(p));
    resultPayload(OTA_CHUNK, Result::OtaOffset, 4096, p);
    same("result_ota_offset", RESULT, 3, p, sizeof(p));
    resultPayload(SIG_SET, Result::SigUnknown, 2, p);
    same("result_sig_unknown", RESULT, 18, p, sizeof(p));
}

void test_can_frames()
{
    LiveRec buf[4];
    LiveQueue q;
    q.begin(buf, 4);
    const uint64_t base = 1000000000123ull;
    LiveRec r{};
    r.us = base; r.w = 0x181; r.len = 8; r.flags = 0;
    for (int i = 0; i < 8; ++i) r.data[i] = (uint8_t)(i + 1);
    TEST_ASSERT_TRUE(q.push(r));
    r = LiveRec{};
    r.us = base + 1500; r.w = 0x18DAF110u | (1u << 31); r.len = 3; r.flags = LIVE_TX;
    r.data[0] = 0xaa; r.data[1] = 0xbb; r.data[2] = 0xcc;
    TEST_ASSERT_TRUE(q.push(r));
    r = LiveRec{};
    r.us = base + 70000; r.w = 0x3CF | (1u << 29); r.len = 0; r.flags = LIVE_RTR;
    TEST_ASSERT_TRUE(q.push(r));
    uint8_t out[LIVE_HEAD + LIVE_MAX * LIVE_REC];
    size_t n = liveBatch(q, base + 80000, 2, out);
    same("can_frames", CAN_FRAMES, 5, out, n);
    n = liveBatch(q, 5000000, 0, out);
    same("can_frames_empty", CAN_FRAMES, 6, out, n);
}

void test_ring_replies()
{
    RingInfo i{};
    i.ring = 0; i.flags = 1; i.oldest = 3; i.newest = 10; i.newestLen = 1234;
    i.lost = 2; i.lostFrames = 500; i.ackedUpTo = 5;
    uint8_t p[RING_INFO_LEN];
    ringInfoPayload(i, p);
    same("ring_info", RING_INFO, 6, p, sizeof(p));
    uint8_t d[RING_DATA_HEAD + 4];
    ringDataHead(1, RING_CLOSED, 7, 0x2000, d);
    memcpy(d + RING_DATA_HEAD, "MOLG", 4);
    same("ring_data", RING_DATA, 7, d, sizeof(d));
}

void test_bb_replies()
{
    uint8_t p[BB_INFO_HEAD + 2 * BB_ENTRY_LEN];
    bbInfoHead(2, p);
    BbEntry e;
    e.slot = 0; e.state = 3; e.event = 1; e.seq = 42; e.boot = 17; e.wall = 1765700000u;
    e.upMs = 123456; e.dataLen = 4194304; e.crc32 = 0xDEADBEEFu;
    bbEntryPayload(e, p + BB_INFO_HEAD);
    BbEntry empty;
    empty.slot = 1;
    bbEntryPayload(empty, p + BB_INFO_HEAD + BB_ENTRY_LEN);
    same("bb_info", BB_INFO, 9, p, sizeof(p));
    uint8_t d[BB_DATA_HEAD + 3];
    bbDataHead(1, 64, d);
    d[BB_DATA_HEAD] = 1; d[BB_DATA_HEAD + 1] = 2; d[BB_DATA_HEAD + 2] = 3;
    same("bb_data", BB_DATA, 10, d, sizeof(d));
}

void test_diag_resp()
{
    uint8_t out[DIAG_RESP_HEAD + DIAG_RESP_MAX];
    const uint8_t reply[] = {0x61, 0x81, 0xaa, 0xbb};
    bool last = false;
    size_t n = diagRespFrame(0, 0, 4, 0, 0x7E8, reply, out, last);
    TEST_ASSERT_TRUE(last);
    same("diag_resp_ok", DIAG_RESP, 13, out, n);
    n = diagRespFrame(3, 11, 0, 0, 0, nullptr, out, last);
    TEST_ASSERT_TRUE(last);
    same("diag_resp_refused", DIAG_RESP, 14, out, n);
}

void test_knob()
{
    uint8_t p[2 * Knobs::KNOB_REC_LEN];
    Knobs::KnobRec r;
    r.knob = 0; r.kind = Knobs::KnobRec::Turn; r.detents = -3; r.action = 5; r.tMs = 100000;
    Knobs::knobRecPayload(r, p);
    r = Knobs::KnobRec{};
    r.knob = 1; r.kind = Knobs::KnobRec::Hold; r.tMs = 0x01020304u;
    Knobs::knobRecPayload(r, p + Knobs::KNOB_REC_LEN);
    same("knob", KNOB, 0, p, sizeof(p));
}

void setUp() {}
void tearDown() {}

int main(int, char**)
{
    UNITY_BEGIN();
    load();
    RUN_TEST(test_reboot);
    RUN_TEST(test_ota);
    RUN_TEST(test_can_start_stop);
    RUN_TEST(test_ring_requests);
    RUN_TEST(test_bb_requests);
    RUN_TEST(test_diag_req);
    RUN_TEST(test_elm);
    RUN_TEST(test_sig_set);
    RUN_TEST(test_leds);
    RUN_TEST(test_fog_start);
    RUN_TEST(test_fog_stat);
    RUN_TEST(test_results);
    RUN_TEST(test_can_frames);
    RUN_TEST(test_ring_replies);
    RUN_TEST(test_bb_replies);
    RUN_TEST(test_diag_resp);
    RUN_TEST(test_knob);
    return UNITY_END();
}
