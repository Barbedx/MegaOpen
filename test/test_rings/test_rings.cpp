#include <unity.h>
#include <stdio.h>
#include <string.h>
#include <vector>
#include "rings/SegRing.h"
#include "rings/CanLog.h"
#include "rings/LastWords.h"
#include "link/MoData.h"
#include "link/LinkFrame.h"
#include "capture/CapFormat.h"

// The PSRAM rings (megaopen-2.0.md §13) and their link messages
// (mo-protocol-2.0.md §7, §8): oldest overwritten, the loss counted, acks,
// pull ranges, the live batches, the RTC tail.

using namespace Rings;

void setUp() {}
void tearDown() {}

static constexpr uint32_t SEG = 256, SLOTS = 4;
static uint8_t g_buf[SEG * SLOTS];
static SegRing::Slot g_meta[SLOTS];

static void fill(SegRing& r, uint8_t v, uint32_t len, uint32_t recs)
{
    memset(r.cur(), v, len);
    r.grow(len, recs);
}

void test_empty_ring()
{
    SegRing r;
    r.begin(g_buf, g_meta, SLOTS, SEG);
    TEST_ASSERT_EQUAL_UINT32(0, r.oldest());
    TEST_ASSERT_EQUAL_UINT32(0, r.newest());
    TEST_ASSERT_EQUAL_UINT32(0, r.newestLen());
    uint8_t out[8];
    uint32_t n = 9;
    bool closed = true;
    TEST_ASSERT_EQUAL(Res::Ok, r.read(0, 0, out, sizeof(out), n, closed));
    TEST_ASSERT_EQUAL_UINT32(0, n);
    TEST_ASSERT_FALSE(closed);
    TEST_ASSERT_EQUAL(Res::Range, r.read(1, 0, out, sizeof(out), n, closed));
    TEST_ASSERT_EQUAL(Res::Range, r.read(0, 1, out, sizeof(out), n, closed));
    TEST_ASSERT_EQUAL(Res::Range, r.ack(1));
    TEST_ASSERT_EQUAL_UINT32(0, r.ackedUpTo());
}

void test_overwrite_counts_unacked_only()
{
    SegRing r;
    r.begin(g_buf, g_meta, SLOTS, SEG);
    for (uint32_t s = 0; s < SLOTS; ++s) {
        fill(r, (uint8_t)s, 100, 10 + s);
        if (s + 1 < SLOTS) TEST_ASSERT_EQUAL_UINT32(0, r.next());
    }
    TEST_ASSERT_EQUAL_UINT32(0, r.oldest());
    TEST_ASSERT_EQUAL_UINT32(3, r.newest());
    TEST_ASSERT_EQUAL(Res::Ok, r.ack(0));
    TEST_ASSERT_EQUAL_UINT32(1, r.ackedUpTo());
    // Segment 4 takes 0's slot: acked, no loss.
    TEST_ASSERT_EQUAL_UINT32(0, r.next());
    TEST_ASSERT_EQUAL_UINT32(1, r.oldest());
    TEST_ASSERT_EQUAL_UINT32(0, r.lost());
    // Segment 5 takes 1's: never acked, its 11 records lost.
    TEST_ASSERT_EQUAL_UINT32(11, r.next());
    TEST_ASSERT_EQUAL_UINT32(2, r.oldest());
    TEST_ASSERT_EQUAL_UINT32(1, r.lost());
    TEST_ASSERT_EQUAL_UINT32(11, r.lostFrames());
    uint8_t out[8];
    uint32_t n;
    bool closed;
    TEST_ASSERT_EQUAL(Res::Gone, r.read(1, 0, out, sizeof(out), n, closed));
    TEST_ASSERT_EQUAL(Res::Ok, r.read(2, 0, out, sizeof(out), n, closed));
    TEST_ASSERT_TRUE(closed);
    TEST_ASSERT_EQUAL_UINT8(2, out[0]);
    // The new segment starts empty.
    TEST_ASSERT_EQUAL_UINT32(0, r.newestLen());
}

void test_ack_is_monotonic_and_bounded()
{
    SegRing r;
    r.begin(g_buf, g_meta, SLOTS, SEG);
    r.next(); r.next();
    TEST_ASSERT_EQUAL(Res::Ok, r.ack(2));
    TEST_ASSERT_EQUAL_UINT32(3, r.ackedUpTo());
    TEST_ASSERT_EQUAL(Res::Ok, r.ack(0));      // a late, older ack changes nothing
    TEST_ASSERT_EQUAL_UINT32(3, r.ackedUpTo());
    TEST_ASSERT_EQUAL(Res::Range, r.ack(3));
    // Acked segments stay until overwritten: a re-pull works.
    uint8_t out[4];
    uint32_t n;
    bool closed;
    TEST_ASSERT_EQUAL(Res::Ok, r.read(0, 0, out, 4, n, closed));
}

void test_pull_ranges()
{
    SegRing r;
    r.begin(g_buf, g_meta, SLOTS, SEG);
    for (uint32_t i = 0; i < 100; ++i) r.cur()[i] = (uint8_t)i;
    r.grow(100, 1);
    uint8_t out[64];
    uint32_t n;
    bool closed;
    TEST_ASSERT_EQUAL(Res::Ok, r.read(0, 40, out, 64, n, closed));
    TEST_ASSERT_EQUAL_UINT32(60, n);              // to the current end
    TEST_ASSERT_EQUAL_UINT8(40, out[0]);
    TEST_ASSERT_FALSE(closed);
    TEST_ASSERT_EQUAL(Res::Ok, r.read(0, 0, out, 64, n, closed));
    TEST_ASSERT_EQUAL_UINT32(64, n);              // maxBytes
    TEST_ASSERT_EQUAL(Res::Ok, r.read(0, 100, out, 64, n, closed));
    TEST_ASSERT_EQUAL_UINT32(0, n);               // at the end of a growing one
    TEST_ASSERT_EQUAL(Res::Range, r.read(0, 101, out, 64, n, closed));
    r.next();
    TEST_ASSERT_EQUAL(Res::Ok, r.read(0, 90, out, 64, n, closed));
    TEST_ASSERT_TRUE(closed);
    TEST_ASSERT_EQUAL_UINT32(10, n);
}

// ---- the CAN ring: v2 segments that decode on their own, GAP on loss ---------
static CanLog::Mem g_mem;
static uint8_t g_cbuf[CapFormat::SEG_HEAD_MAX + 600];
static uint8_t g_cbuf2[(CapFormat::SEG_HEAD_MAX + 600) * 3];
static SegRing::Slot g_cmeta[3];

struct Got { std::vector<CapFormat::Rec> recs; };
static void collect(const CapFormat::Rec& r, void* ctx) { static_cast<Got*>(ctx)->recs.push_back(r); }

static CapFormat::Rec frame(uint32_t t, uint32_t id, uint8_t b0)
{
    CapFormat::Rec r;
    r.t = t;
    r.w = CapFormat::idWord(id, false, 0);
    r.len = 8;
    r.kind = CapFormat::FRAME;
    r.data[0] = b0;
    return r;
}

void test_can_change_only_and_decode()
{
    SegRing r;
    static SegRing::Slot meta[2];
    static uint8_t buf[2 * (CapFormat::SEG_HEAD_MAX + 600)];
    r.begin(buf, meta, 2, CapFormat::SEG_HEAD_MAX + 600);
    CanLog c;
    CapFormat::Header base;
    base.boot = 7;
    c.begin(r, g_mem, base, 0);
    c.frame(frame(1, 0x181, 1));
    c.frame(frame(2, 0x181, 1));   // unchanged: skipped
    c.frame(frame(3, 0x181, 2));   // changed
    TEST_ASSERT_EQUAL_UINT32(3, c.frames());
    TEST_ASSERT_EQUAL_UINT32(2, c.written());
    CapFormat::SegDecoder d;
    CapFormat::Header h;
    Got g;
    const size_t span = d.segment(r.cur(), r.newestLen(), h, collect, &g);
    TEST_ASSERT_EQUAL_size_t(r.newestLen(), span);
    TEST_ASSERT_EQUAL_UINT32(7, h.boot);
    TEST_ASSERT_EQUAL_UINT32(0, h.seq);
    TEST_ASSERT_EQUAL(2, (int)g.recs.size());
    TEST_ASSERT_EQUAL_UINT8(2, g.recs[1].data[0]);
    // Stats a second on.
    c.tick(1000);
    g.recs.clear();
    d.segment(r.cur(), r.newestLen(), h, collect, &g);
    TEST_ASSERT_EQUAL(3, (int)g.recs.size());
    TEST_ASSERT_EQUAL_UINT8(CapFormat::STATS, g.recs[2].kind);
}

void test_can_overwrite_leaves_a_gap()
{
    SegRing r;
    const uint32_t seg = CapFormat::SEG_HEAD_MAX + 600;
    r.begin(g_cbuf2, g_cmeta, 3, seg);
    CanLog c;
    c.begin(r, g_mem, CapFormat::Header(), 0);
    c.setMode(CapFormat::MODE_FULL, 0);
    uint32_t t = 1;
    while (r.newest() < 3) c.frame(frame(t++, 0x100 + (t % 3), (uint8_t)t));
    TEST_ASSERT_EQUAL_UINT32(1, r.lost());
    TEST_ASSERT_TRUE(r.lostFrames() > 0);
    // The newest segment starts with a GAP (F_FULL: w 1) of those records.
    CapFormat::SegDecoder d;
    CapFormat::Header h;
    Got g;
    uint32_t n;
    bool closed;
    static uint8_t out[CapFormat::SEG_HEAD_MAX + 600];
    TEST_ASSERT_EQUAL(Res::Ok, r.read(3, 0, out, sizeof(out), n, closed));
    d.segment(out, n, h, collect, &g);
    TEST_ASSERT_EQUAL_UINT32(3, h.seq);
    TEST_ASSERT_TRUE(g.recs.size() >= 1);
    TEST_ASSERT_EQUAL_UINT8(CapFormat::GAP, g.recs[0].kind);
    TEST_ASSERT_EQUAL_UINT32(1, g.recs[0].w);
    const uint32_t cnt = (uint32_t)g.recs[0].data[0] | (uint32_t)g.recs[0].data[1] << 8;
    TEST_ASSERT_EQUAL_UINT32(r.lostFrames(), cnt);
    (void)g_cbuf;
}

void test_text_log_segments()
{
    SegRing r;
    static uint8_t buf[4 * 64];
    static SegRing::Slot meta[4];
    r.begin(buf, meta, 4, 64);
    TextLog t;
    t.begin(r, 9);
    t.line("I [a] hello", 11, 1234);
    TEST_ASSERT_EQUAL_UINT32(TextLog::HEAD + 17, r.newestLen());
    TEST_ASSERT_EQUAL_MEMORY("MOLG", r.cur(), 4);
    TEST_ASSERT_EQUAL_UINT8(9, r.cur()[8]);
    TEST_ASSERT_EQUAL_MEMORY("1234 I [a] hello\n", r.cur() + TextLog::HEAD, 17);
    // A line that does not fit closes the segment; the next starts with a header.
    t.line("0123456789012345678901234567890123", 34, 1300);
    TEST_ASSERT_EQUAL_UINT32(1, r.newest());
    TEST_ASSERT_EQUAL_UINT8(1, r.cur()[4]);
    TEST_ASSERT_EQUAL_UINT32(0, r.lostFrames());
    t.setBoot(10);
    TEST_ASSERT_EQUAL_UINT8(10, r.cur()[8]);
}

// ---- LAST_WORDS ------------------------------------------------------------------
void test_last_words_wrap_keeps_whole_lines()
{
    static LastWords lw;
    memset(&lw, 0xA5, sizeof(lw));         // power-up garbage
    TEST_ASSERT_FALSE(lw.valid());
    static char out[LastWords::CAP];
    TEST_ASSERT_EQUAL_size_t(0, lw.copy(out, sizeof(out)));
    lw.line("first", 5);
    TEST_ASSERT_TRUE(lw.valid());
    TEST_ASSERT_EQUAL_size_t(6, lw.copy(out, sizeof(out)));
    TEST_ASSERT_EQUAL_MEMORY("first\n", out, 6);
    char l[100];
    int k = 0;
    for (; k < 200; ++k) {
        const int n = snprintf(l, sizeof(l), "line %03d %s", k, "................................");
        lw.line(l, (size_t)n);
    }
    const size_t n = lw.copy(out, sizeof(out));
    TEST_ASSERT_TRUE(n > 3000 && n <= LastWords::CAP);
    TEST_ASSERT_EQUAL_MEMORY("line ", out, 5);       // starts on a whole line
    TEST_ASSERT_EQUAL_CHAR('\n', out[n - 1]);
    TEST_ASSERT_NOT_NULL(strstr(out, "line 199"));
}

// ---- the link's payloads --------------------------------------------------------
void test_can_start_parse()
{
    Link::LiveCfg c;
    const uint8_t ok[] = {0x03, 0x01, 0x00, 0x00};
    TEST_ASSERT_TRUE(Link::parseCanStart(ok, 4, c));
    TEST_ASSERT_EQUAL_UINT16(20, c.batchMs);
    const uint8_t none[] = {0x00, 0x00, 10, 0};
    TEST_ASSERT_FALSE(Link::parseCanStart(none, 4, c));
    const uint8_t fast[] = {0x01, 0x00, 4, 0};
    TEST_ASSERT_FALSE(Link::parseCanStart(fast, 4, c));
    const uint8_t slow[] = {0x01, 0x00, 101, 0};
    TEST_ASSERT_FALSE(Link::parseCanStart(slow, 4, c));
    TEST_ASSERT_FALSE(Link::parseCanStart(ok, 3, c));
}

void test_live_batch_framing()
{
    static Link::LiveRec mem[80];
    Link::LiveQueue q;
    q.begin(mem, 80);
    for (uint32_t i = 0; i < 60; ++i) {
        Link::LiveRec r{};
        r.us = 1000000ull * 5000 + i * 100;    // past 2^32 µs
        r.w = CapFormat::idWord(0x181 + i, false, i & 1) | (1u << 30);
        r.len = 3;
        r.flags = i == 0 ? Link::LIVE_TX : 0;
        r.data[0] = (uint8_t)i; r.data[5] = 0xEE;   // past len: not sent
        q.push(r);
    }
    TEST_ASSERT_TRUE(Link::liveDue(q.size(), q.front().us, 0, q.front().us, 20));
    uint8_t out[Link::LIVE_HEAD + Link::LIVE_MAX * Link::LIVE_REC];
    const size_t n = Link::liveBatch(q, 0, 3, out);
    TEST_ASSERT_EQUAL_size_t(16 + 56 * 18, n);
    TEST_ASSERT_EQUAL_UINT32(4, q.size());
    const uint64_t base = (uint64_t)Link::u32le(out) | (uint64_t)Link::u32le(out + 4) << 32;
    TEST_ASSERT_EQUAL_UINT64(1000000ull * 5000, base);
    TEST_ASSERT_EQUAL_UINT32(3, Link::u32le(out + 8));
    TEST_ASSERT_EQUAL_UINT8(56, out[12]);
    const uint8_t* r1 = out + 16 + 18;
    TEST_ASSERT_EQUAL_UINT32(100, Link::u32le(r1));
    TEST_ASSERT_EQUAL_HEX32(CapFormat::idWord(0x182, false, 1), Link::u32le(r1 + 4));   // bit 30 cleared
    TEST_ASSERT_EQUAL_UINT8(3, r1[8]);
    TEST_ASSERT_EQUAL_UINT8(0, r1[9]);
    TEST_ASSERT_EQUAL_UINT8(1, r1[10]);
    TEST_ASSERT_EQUAL_UINT8(0, r1[15]);
    TEST_ASSERT_EQUAL_UINT8(Link::LIVE_TX, out[16 + 9]);
    // Fewer than 56: due after batchMs; empty: once a second.
    TEST_ASSERT_FALSE(Link::liveDue(q.size(), q.front().us, 0, q.front().us + 19999, 20));
    TEST_ASSERT_TRUE(Link::liveDue(q.size(), q.front().us, 0, q.front().us + 20000, 20));
    TEST_ASSERT_FALSE(Link::liveDue(0, 0, 5000000, 5999999, 20));
    TEST_ASSERT_TRUE(Link::liveDue(0, 0, 5000000, 6000000, 20));
    Link::LiveQueue e;
    e.begin(mem, 80);
    TEST_ASSERT_EQUAL_size_t(16, Link::liveBatch(e, 42, 0, out));
    TEST_ASSERT_EQUAL_UINT32(42, Link::u32le(out));
}

void test_live_queue_drops_when_full()
{
    static Link::LiveRec mem[2];
    Link::LiveQueue q;
    q.begin(mem, 2);
    Link::LiveRec r{};
    TEST_ASSERT_TRUE(q.push(r));
    TEST_ASSERT_TRUE(q.push(r));
    TEST_ASSERT_FALSE(q.push(r));
    TEST_ASSERT_EQUAL_UINT32(1, q.dropped());
    q.pop();
    TEST_ASSERT_TRUE(q.push(r));
}

void test_ring_payloads()
{
    const uint8_t pull[] = {1, 0, 0, 0, 5, 0, 0, 0, 0x10, 0, 0, 0, 0, 4, 0, 0};
    Link::RingPull p;
    TEST_ASSERT_TRUE(Link::parseRingPull(pull, sizeof(pull), p));
    TEST_ASSERT_EQUAL_UINT8(1, p.ring);
    TEST_ASSERT_EQUAL_UINT32(5, p.seg);
    TEST_ASSERT_EQUAL_UINT32(16, p.offset);
    TEST_ASSERT_EQUAL_UINT32(1024, p.maxBytes);
    TEST_ASSERT_FALSE(Link::parseRingPull(pull, 15, p));
    const uint8_t bad[] = {2, 0, 0, 0, 5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    TEST_ASSERT_FALSE(Link::parseRingPull(bad, sizeof(bad), p));
    uint8_t ring;
    uint32_t seg;
    TEST_ASSERT_TRUE(Link::parseRingAck(pull, 8, ring, seg));
    TEST_ASSERT_EQUAL_UINT32(5, seg);
    TEST_ASSERT_FALSE(Link::parseRingAck(pull, 7, ring, seg));

    Link::RingInfo i{0, 1, 3, 9, 100, 2, 50, 4};
    uint8_t info[Link::RING_INFO_LEN];
    Link::ringInfoPayload(i, info);
    const uint8_t want[] = {0, 1, 0, 0, 3, 0, 0, 0, 9, 0, 0, 0, 100, 0, 0, 0, 2, 0, 0, 0, 50, 0, 0, 0, 4, 0, 0, 0};
    TEST_ASSERT_EQUAL_MEMORY(want, info, sizeof(want));
    uint8_t h[Link::RING_DATA_HEAD];
    Link::ringDataHead(1, Link::RING_CLOSED, 0x01020304, 0x10, h);
    const uint8_t wantH[] = {1, 1, 0, 0, 4, 3, 2, 1, 0x10, 0, 0, 0};
    TEST_ASSERT_EQUAL_MEMORY(wantH, h, sizeof(wantH));
    // A whole RING_DATA frame fits the link.
    TEST_ASSERT_TRUE(Link::RING_DATA_HEAD + Link::RING_DATA_MAX <= Link::MAX_PAYLOAD);
    TEST_ASSERT_TRUE(Link::LIVE_HEAD + Link::LIVE_MAX * Link::LIVE_REC <= Link::MAX_PAYLOAD);
}

void test_pacer_200k()
{
    Link::Pacer p(200000);
    uint32_t sent = 0;
    for (uint32_t ms = 0; ms < 1000; ++ms)
        while (p.may(ms)) { p.spent(ms, 1024); sent += 1024; }
    TEST_ASSERT_TRUE(sent >= 190000 && sent <= 215000);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_empty_ring);
    RUN_TEST(test_overwrite_counts_unacked_only);
    RUN_TEST(test_ack_is_monotonic_and_bounded);
    RUN_TEST(test_pull_ranges);
    RUN_TEST(test_can_change_only_and_decode);
    RUN_TEST(test_can_overwrite_leaves_a_gap);
    RUN_TEST(test_text_log_segments);
    RUN_TEST(test_last_words_wrap_keeps_whole_lines);
    RUN_TEST(test_can_start_parse);
    RUN_TEST(test_live_batch_framing);
    RUN_TEST(test_live_queue_drops_when_full);
    RUN_TEST(test_ring_payloads);
    RUN_TEST(test_pacer_200k);
    return UNITY_END();
}
