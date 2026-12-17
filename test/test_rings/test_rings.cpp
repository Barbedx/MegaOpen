#include <unity.h>
#include <stdio.h>
#include <string.h>
#include <vector>
#include "rings/SegRing.h"
#include "rings/CanLog.h"
#include "rings/LastWords.h"
#include "rings/Blackbox.h"
#include "rings/SecretMask.h"
#include "rings/BodyMarks.h"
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
    while (r.newest() < 3) {
        c.frame(frame(t, 0x100 + (t % 3), (uint8_t)t));
        ++t;
    }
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


// ---- the blackbox (mo-protocol-2.0.md §9) ------------------------------------------
static constexpr uint32_t BB_SLOT = 4 * Bb::SECTOR;   // 4 sectors a slot for the tests

static Bb::Header bbHead(uint32_t seq, uint8_t ev)
{
    Bb::Header h;
    h.seq = seq; h.event = ev; h.slot = 1; h.boot = 77; h.wall = 1700000000; h.upMs = 123456;
    h.dataLen = 5000; h.crc32 = 0xDEADBEEF; h.stopLen = 9;
    return h;
}

void test_bb_header_roundtrip_and_kinds()
{
    uint8_t b[Bb::HDR];
    Bb::Header h = bbHead(42, 3), o;
    Bb::encodeHead(h, b);
    TEST_ASSERT_EQUAL_MEMORY("MOBB1\0\0\0", b, 8);
    TEST_ASSERT_EQUAL_UINT8(64, b[14]);
    TEST_ASSERT_EQUAL_UINT32(0xFFFFFFFFu, (uint32_t)b[60] | b[61] << 8 | b[62] << 16 | (uint32_t)b[63] << 24);
    TEST_ASSERT_EQUAL(Bb::Head::Valid, Bb::parseHead(b, o));
    TEST_ASSERT_EQUAL_UINT32(42, o.seq);
    TEST_ASSERT_EQUAL_UINT8(3, o.event);
    TEST_ASSERT_EQUAL_UINT32(77, o.boot);
    TEST_ASSERT_EQUAL_UINT32(1700000000, o.wall);
    TEST_ASSERT_EQUAL_UINT32(123456, o.upMs);
    TEST_ASSERT_EQUAL_UINT32(5000, o.dataLen);
    TEST_ASSERT_EQUAL_UINT32(0xDEADBEEF, o.crc32);
    TEST_ASSERT_EQUAL_UINT16(9, o.stopLen);
    TEST_ASSERT_FALSE(o.taken);

    // The ack mark programmed to 0: taken.
    memset(b + Bb::ACK_OFF, 0, 4);
    TEST_ASSERT_EQUAL(Bb::Head::Valid, Bb::parseHead(b, o));
    TEST_ASSERT_TRUE(o.taken);

    // Erased: blank. Only the first part (the event's start): partial.
    uint8_t e[Bb::HDR];
    memset(e, 0xFF, sizeof(e));
    TEST_ASSERT_EQUAL(Bb::Head::Blank, Bb::parseHead(e, o));
    Bb::encodeHead(h, b);
    memcpy(e, b, Bb::HEAD_START);
    TEST_ASSERT_EQUAL(Bb::Head::Partial, Bb::parseHead(e, o));
    TEST_ASSERT_EQUAL_UINT32(42, o.seq);

    // Anything else: garbage (old littlefs bytes, a bad mark, zeros).
    uint8_t g[Bb::HDR];
    memset(g, 0, sizeof(g));
    TEST_ASSERT_EQUAL(Bb::Head::Garbage, Bb::parseHead(g, o));
    Bb::encodeHead(h, b);
    b[60] = 0x12;
    TEST_ASSERT_EQUAL(Bb::Head::Garbage, Bb::parseHead(b, o));
    Bb::encodeHead(h, b);
    b[14] = 80;
    TEST_ASSERT_EQUAL(Bb::Head::Garbage, Bb::parseHead(b, o));
}

void test_bb_crc_and_pages()
{
    TEST_ASSERT_EQUAL_HEX32(0xCBF43926, Bb::crc32((const uint8_t*)"123456789", 9));
    TEST_ASSERT_EQUAL_HEX32(0xCBF43926, Bb::crc32((const uint8_t*)"6789", 4, Bb::crc32((const uint8_t*)"12345", 5)));

    // The first page leaves the header's 64 bytes as 0xFF; the CRC is the data's.
    Bb::PageBuf pb;
    pb.begin(0x1000, Bb::HDR);
    uint8_t d[300];
    for (int i = 0; i < 300; ++i) d[i] = (uint8_t)i;
    size_t k = pb.put(d, sizeof(d));
    TEST_ASSERT_EQUAL(192, k);
    TEST_ASSERT_TRUE(pb.full());
    TEST_ASSERT_EQUAL_UINT8(0xFF, pb.page()[0]);
    TEST_ASSERT_EQUAL_UINT8(0xFF, pb.page()[63]);
    TEST_ASSERT_EQUAL_UINT8(0, pb.page()[64]);
    TEST_ASSERT_EQUAL_UINT32(0x1000, pb.at());
    pb.programmed();
    TEST_ASSERT_EQUAL_UINT32(0x1100, pb.at());
    TEST_ASSERT_TRUE(pb.empty());
    k += pb.put(d + k, sizeof(d) - k);
    TEST_ASSERT_EQUAL(300, k);
    TEST_ASSERT_FALSE(pb.full());
    pb.flush();
    TEST_ASSERT_TRUE(pb.full());
    TEST_ASSERT_EQUAL_UINT8(299 & 0xFF, pb.page()[107]);
    TEST_ASSERT_EQUAL_UINT8(0xFF, pb.page()[108]);
    TEST_ASSERT_EQUAL_UINT32(300, pb.total());
    TEST_ASSERT_EQUAL_HEX32(Bb::crc32(d, sizeof(d)), pb.crc());
}

void test_bb_start_reads_headers_only()
{
    Bb::Slots s;
    s.begin(2, BB_SLOT);
    Bb::Header h = bbHead(9, 1);
    s.load(0, Bb::Head::Valid, h);           // dumped, not acked
    Bb::Header p = bbHead(12, 4);
    s.load(1, Bb::Head::Partial, p);          // a power cut in a dump: erased again
    TEST_ASSERT_EQUAL(Bb::State::Dumped, s.state(0));
    TEST_ASSERT_EQUAL(Bb::State::Erasing, s.state(1));
    TEST_ASSERT_EQUAL_UINT32(13, s.nextSeq());   // never reused: past the partial one too
    s.seqFloor(20);
    TEST_ASSERT_EQUAL_UINT32(20, s.nextSeq());
    s.seqFloor(5);
    TEST_ASSERT_EQUAL_UINT32(20, s.nextSeq());

    // Taken on flash (acked, the erase cut by a power-off): erased again, no new mark.
    Bb::Slots t;
    t.begin(2, BB_SLOT);
    h.taken = true;
    t.load(0, Bb::Head::Valid, h);
    t.load(1, Bb::Head::Blank, Bb::Header());
    TEST_ASSERT_EQUAL(Bb::State::Taken, t.state(0));
    TEST_ASSERT_EQUAL(Bb::State::Empty, t.state(1));
    TEST_ASSERT_EQUAL(-1, t.markDue());
    uint8_t slot; uint32_t off;
    TEST_ASSERT_TRUE(t.eraseDue(slot, off));
    TEST_ASSERT_EQUAL_UINT8(0, slot);

    // A header that says more data than the slot holds: garbage.
    Bb::Slots u;
    u.begin(1, BB_SLOT);
    Bb::Header big = bbHead(3, 1);
    big.dataLen = BB_SLOT;
    u.load(0, Bb::Head::Valid, big);
    TEST_ASSERT_EQUAL(Bb::State::Erasing, u.state(0));
}

void test_bb_event_ack_erase_cycle()
{
    Bb::Slots s;
    s.begin(2, BB_SLOT);
    s.load(0, Bb::Head::Blank, Bb::Header());
    s.load(1, Bb::Head::Blank, Bb::Header());
    uint8_t slot = 9, es; uint32_t seq = 0, off;
    TEST_ASSERT_FALSE(s.eraseDue(es, off));

    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::Menu, 5, 0, 1000, slot, seq));
    TEST_ASSERT_EQUAL_UINT8(0, slot);
    TEST_ASSERT_EQUAL_UINT32(1, seq);
    TEST_ASSERT_EQUAL(Bb::State::Writing, s.state(0));
    TEST_ASSERT_TRUE(s.writing());
    // One dump at a time.
    uint8_t s2; uint32_t q2;
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Busy, s.start(Bb::Event::App, 5, 0, 1001, s2, q2));
    TEST_ASSERT_FALSE(s.pullable(0, 1));          // not written yet
    s.written(0, 3 * Bb::SECTOR, 0xABCD, 0);      // header + data span all 4 sectors
    TEST_ASSERT_EQUAL(Bb::State::Dumped, s.state(0));
    TEST_ASSERT_EQUAL_UINT32(3 * Bb::SECTOR, s.header(0).dataLen);
    TEST_ASSERT_TRUE(s.pullable(0, 1));
    TEST_ASSERT_FALSE(s.pullable(0, 2));          // not that seq

    // The second slot, then none: counted, nothing overwritten.
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::Eng181, 5, 0, 2000, slot, seq));
    TEST_ASSERT_EQUAL_UINT8(1, slot);
    TEST_ASSERT_EQUAL_UINT32(2, seq);
    s.written(1, 100, 1, 9);
    TEST_ASSERT_EQUAL(Bb::Slots::Start::NoSlot, s.start(Bb::Event::App, 5, 0, 3000, s2, q2));
    TEST_ASSERT_EQUAL_UINT32(1, s.noSlot());
    TEST_ASSERT_EQUAL(Bb::State::Dumped, s.state(0));
    TEST_ASSERT_FALSE(s.eraseDue(es, off));       // nothing erased the app has not taken

    // Ack: a wrong seq is gone; the right one is Taken, the mark first.
    TEST_ASSERT_FALSE(s.ack(0, 7));
    TEST_ASSERT_TRUE(s.ack(0, 1));
    TEST_ASSERT_TRUE(s.ack(0, 1));                // again: fine
    TEST_ASSERT_EQUAL(Bb::State::Taken, s.state(0));
    TEST_ASSERT_TRUE(s.pullable(0, 1));           // still readable until the erase starts
    TEST_ASSERT_EQUAL(0, s.markDue());
    TEST_ASSERT_FALSE(s.eraseDue(es, off));       // not before the mark is on flash
    s.marked(0);
    TEST_ASSERT_EQUAL(-1, s.markDue());

    // The erase-ahead: last sector first, the header's sector last.
    const uint32_t expect[] = {3 * Bb::SECTOR, 2 * Bb::SECTOR, 1 * Bb::SECTOR, 0};
    for (uint32_t i = 0; i < 4; ++i) {
        TEST_ASSERT_TRUE(s.eraseDue(es, off));
        TEST_ASSERT_EQUAL_UINT8(0, es);
        TEST_ASSERT_EQUAL_UINT32(expect[i], off);
        s.erased(0);
        if (i < 3) {
            TEST_ASSERT_EQUAL(Bb::State::Erasing, s.state(0));
            TEST_ASSERT_FALSE(s.pullable(0, 1));  // gone once the erase began
            TEST_ASSERT_FALSE(s.ack(0, 1));
        }
    }
    TEST_ASSERT_EQUAL(Bb::State::Empty, s.state(0));
    TEST_ASSERT_FALSE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT32(4, s.erasedSectors());

    // The next event takes the erased slot, with a new seq.
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::App, 5, 0, 4000, slot, seq));
    TEST_ASSERT_EQUAL_UINT8(0, slot);
    TEST_ASSERT_EQUAL_UINT32(3, seq);
    // A failed dump is erased again (no ack needed).
    s.failed(0);
    TEST_ASSERT_EQUAL(Bb::State::Erasing, s.state(0));
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT32(3 * Bb::SECTOR, off);
}

// 2.0.0 bench: an ack erased the whole 4 MB slot, one sector a second (~17
// min), though a dump writes only its header + data (~200 kB); an event in
// that time found no slot and was lost. Only the dump's sectors are erased.
void test_bb_ack_erases_only_the_dumps_sectors()
{
    constexpr uint32_t BIG = 64 * Bb::SECTOR;
    Bb::Slots s;
    s.begin(2, BIG);
    s.load(0, Bb::Head::Blank, Bb::Header());
    s.load(1, Bb::Head::Blank, Bb::Header());
    uint8_t slot, es; uint32_t seq, off;
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::Eng181, 1, 0, 0, slot, seq));
    s.written(0, 2 * Bb::SECTOR - Bb::HDR + 1, 1, 0);   // header + data: 2 sectors and 1 byte
    TEST_ASSERT_TRUE(s.ack(0, seq));
    s.marked(0);
    const uint32_t expect[] = {2 * Bb::SECTOR, 1 * Bb::SECTOR, 0};
    for (uint32_t want : expect) {
        TEST_ASSERT_TRUE(s.eraseDue(es, off));
        TEST_ASSERT_EQUAL_UINT8(0, es);
        TEST_ASSERT_EQUAL_UINT32(want, off);
        s.eraseBegins(0);
        s.erased(0);
    }
    TEST_ASSERT_EQUAL(Bb::State::Empty, s.state(0));
    TEST_ASSERT_EQUAL_UINT32(3, s.erasedSectors());

    // A taken header read at start (a reboot before its erase ended): the same.
    Bb::Header h;
    h.seq = 9; h.dataLen = 100; h.taken = true;
    s.load(1, Bb::Head::Valid, h);
    TEST_ASSERT_EQUAL(Bb::State::Taken, s.state(1));
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT8(1, es);
    TEST_ASSERT_EQUAL_UINT32(0, off);             // one sector holds it all
    s.eraseBegins(1);
    s.erased(1);
    TEST_ASSERT_EQUAL(Bb::State::Empty, s.state(1));

    // A failed dump (unknown bytes written) is still erased whole.
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::App, 1, 0, 0, slot, seq));
    s.failed(slot);
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT32(63 * Bb::SECTOR, off);
}

void test_bb_erase_one_slot_at_a_time()
{
    Bb::Slots s;
    s.begin(2, BB_SLOT);                          // no load: both unknown, both erased
    TEST_ASSERT_EQUAL(Bb::State::Erasing, s.state(0));
    TEST_ASSERT_EQUAL(Bb::State::Erasing, s.state(1));
    uint8_t es; uint32_t off;
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT8(0, es);
    s.erased(0);
    // Slot 0 under way stays first until it is done.
    for (int i = 0; i < 3; ++i) {
        TEST_ASSERT_TRUE(s.eraseDue(es, off));
        TEST_ASSERT_EQUAL_UINT8(0, es);
        s.erased(0);
    }
    TEST_ASSERT_EQUAL(Bb::State::Empty, s.state(0));
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT8(1, es);
    // An event meanwhile takes the empty slot 0.
    uint8_t slot; uint32_t seq;
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::Menu, 1, 0, 0, slot, seq));
    TEST_ASSERT_EQUAL_UINT8(0, slot);
}

void test_bb_blank_is_trusted_only_after_our_erase()
{
    // A blank header on content from before 2.0 (littlefs lay there), or after
    // a power cut in the header sector's erase: erased like garbage.
    TEST_ASSERT_EQUAL(Bb::Head::Garbage, Bb::blankTrust(Bb::Head::Blank, false, true));
    TEST_ASSERT_EQUAL(Bb::Head::Garbage, Bb::blankTrust(Bb::Head::Blank, true, false));
    TEST_ASSERT_EQUAL(Bb::Head::Blank, Bb::blankTrust(Bb::Head::Blank, true, true));
    TEST_ASSERT_EQUAL(Bb::Head::Valid, Bb::blankTrust(Bb::Head::Valid, false, false));
    Bb::Slots s;
    s.begin(1, BB_SLOT);
    s.load(0, Bb::blankTrust(Bb::Head::Blank, false, true), Bb::Header());
    TEST_ASSERT_EQUAL(Bb::State::Erasing, s.state(0));
    uint8_t es; uint32_t off;
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT32(3 * Bb::SECTOR, off);   // the whole slot, from its end
}

void test_bb_taken_is_gone_once_its_erase_begins()
{
    Bb::Slots s;
    s.begin(1, BB_SLOT);
    s.load(0, Bb::Head::Blank, Bb::Header());
    uint8_t slot, es; uint32_t seq, off;
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::Menu, 1, 0, 0, slot, seq));
    s.written(0, 3 * Bb::SECTOR, 1, 0);           // all 4 sectors
    TEST_ASSERT_TRUE(s.ack(0, seq));
    s.marked(0);
    TEST_ASSERT_TRUE(s.pullable(0, seq));
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    // Before the flash erase, not after it: a read racing it sees Gone.
    s.eraseBegins(0);
    TEST_ASSERT_FALSE(s.pullable(0, seq));
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT32(3 * Bb::SECTOR, off);    // the same sector, still due
    s.erased(0);
    TEST_ASSERT_TRUE(s.eraseDue(es, off));
    TEST_ASSERT_EQUAL_UINT32(2 * Bb::SECTOR, off);
}

void test_bb_erase_waits_for_a_quiet_bus_while_a_slot_is_empty()
{
    Bb::Slots s;
    s.begin(2, BB_SLOT);
    s.load(0, Bb::Head::Blank, Bb::Header());
    s.load(1, Bb::Head::Garbage, Bb::Header());
    TEST_ASSERT_FALSE(s.eraseNow(true));          // slot 0 is ready: no stall while driving
    TEST_ASSERT_TRUE(s.eraseNow(false));
    uint8_t slot; uint32_t seq;
    TEST_ASSERT_EQUAL(Bb::Slots::Start::Ok, s.start(Bb::Event::Menu, 1, 0, 0, slot, seq));
    TEST_ASSERT_TRUE(s.eraseNow(true));           // none empty: erase even under traffic
}

void test_bb_payloads()
{
    uint8_t p[16] = {1, 0, 0, 0, 7, 0, 0, 0, 0x10, 0, 0, 0, 0, 4, 0, 0};
    Link::BbPull bp;
    TEST_ASSERT_TRUE(Link::parseBbPull(p, 16, bp));
    TEST_ASSERT_EQUAL_UINT8(1, bp.slot);
    TEST_ASSERT_EQUAL_UINT32(7, bp.seq);
    TEST_ASSERT_EQUAL_UINT32(16, bp.offset);
    TEST_ASSERT_EQUAL_UINT32(1024, bp.maxBytes);
    TEST_ASSERT_FALSE(Link::parseBbPull(p, 15, bp));
    uint8_t slot; uint32_t seq;
    TEST_ASSERT_TRUE(Link::parseBbAck(p, 8, slot, seq));
    TEST_ASSERT_EQUAL_UINT8(1, slot);
    TEST_ASSERT_EQUAL_UINT32(7, seq);
    TEST_ASSERT_FALSE(Link::parseBbAck(p, 7, slot, seq));

    Link::BbEntry e;
    e.slot = 1; e.state = 3; e.event = 4; e.seq = 0x01020304; e.boot = 5; e.wall = 6; e.upMs = 7;
    e.dataLen = 8; e.crc32 = 0xA1B2C3D4;
    uint8_t out[Link::BB_ENTRY_LEN];
    Link::bbEntryPayload(e, out);
    const uint8_t want[28] = {1, 3, 4, 0, 4, 3, 2, 1, 5, 0, 0, 0, 6, 0, 0, 0, 7, 0, 0, 0, 8, 0, 0, 0, 0xD4, 0xC3, 0xB2, 0xA1};
    TEST_ASSERT_EQUAL_MEMORY(want, out, 28);
    uint8_t h[Link::BB_INFO_HEAD];
    Link::bbInfoHead(2, h);
    const uint8_t wh[4] = {2, 0, 0, 0};
    TEST_ASSERT_EQUAL_MEMORY(wh, h, 4);
    uint8_t d[Link::BB_DATA_HEAD];
    Link::bbDataHead(1, 0x00010203, d);
    const uint8_t wd[8] = {1, 0, 0, 0, 3, 2, 1, 0};
    TEST_ASSERT_EQUAL_MEMORY(wd, d, 8);
    TEST_ASSERT_EQUAL(1016, Link::BB_DATA_MAX);
    TEST_ASSERT_EQUAL(Link::MAX_PAYLOAD, Link::BB_DATA_HEAD + Link::BB_DATA_MAX);
}


// ---- SIG_SET (§13) ---------------------------------------------------------------
static size_t sigEntry(uint8_t* b, const char* name, uint8_t op, int32_t v)
{
    const size_t n = strlen(name);
    b[0] = (uint8_t)n; memcpy(b + 1, name, n); b[1 + n] = op;
    for (int i = 0; i < 4; ++i) b[2 + n + i] = (uint8_t)((uint32_t)v >> (8 * i));
    return n + 6;
}

void test_sig_set_entries_judged_on_their_own()
{
    uint8_t b[200]; size_t at = 0;
    at += sigEntry(b + at, "cabin_temp", 0, 215);          // ok
    at += sigEntry(b + at, "no_such_signal", 0, 1);        // unknown
    at += sigEntry(b + at, "cabin_temp", 0, 999999);       // range
    at += sigEntry(b + at, "cabin_temp", 1, 0);            // clear: the value is ignored
    Link::SigEntry e[Link::SIG_SET_MAX];
    const Link::SigSetParse r = Link::parseSigSet(b, at, e);
    TEST_ASSERT_TRUE(r.code == Link::Result::SigUnknown);  // unknown wins over range
    TEST_ASSERT_EQUAL_UINT8(4, r.n);
    TEST_ASSERT_EQUAL_HEX32(0x6, r.mask);
    TEST_ASSERT_TRUE(e[0].taken);
    TEST_ASSERT_EQUAL_INT32(215, e[0].value);
    TEST_ASSERT_FALSE(e[1].taken);
    TEST_ASSERT_FALSE(e[2].taken);
    TEST_ASSERT_TRUE(e[3].taken && e[3].clear);
    // Only a range fault: Range; none: Ok.
    at = sigEntry(b, "cabin_temp", 0, 999999);
    TEST_ASSERT_TRUE(Link::parseSigSet(b, at, e).code == Link::Result::Range);
    at = sigEntry(b, "cabin_temp", 0, 215);
    TEST_ASSERT_TRUE(Link::parseSigSet(b, at, e).code == Link::Result::Ok);
}

void test_sig_set_malformed_is_bad()
{
    uint8_t b[600]; Link::SigEntry e[Link::SIG_SET_MAX];
    size_t at = sigEntry(b, "cabin_temp", 0, 215);
    TEST_ASSERT_TRUE(Link::parseSigSet(b, 0, e).code == Link::Result::Bad);
    TEST_ASSERT_TRUE(Link::parseSigSet(b, at - 1, e).code == Link::Result::Bad);   // cut
    b[0] = 0;
    TEST_ASSERT_TRUE(Link::parseSigSet(b, at, e).code == Link::Result::Bad);       // nameLen 0
    sigEntry(b, "cabin_temp", 2, 215);
    TEST_ASSERT_TRUE(Link::parseSigSet(b, at, e).code == Link::Result::Bad);       // op 2
    size_t k = 0;
    for (int i = 0; i < 33; ++i) k += sigEntry(b + k, "cabin_temp", 0, 1);
    TEST_ASSERT_TRUE(k < sizeof(b) + 1);
    TEST_ASSERT_TRUE(Link::parseSigSet(b, k, e).code == Link::Result::Bad);       // 33 entries
}

// The UCH's key-secret replies reach the rings blanked: PCI and `61 xx` kept,
// the data zero; the other replies and other ids untouched.
static void test_secret_mask_blanks_the_uchs_key_reads()
{
    SecretMask m;
    // 21 AA as a single frame
    uint8_t sf[8] = {0x07, 0x61, 0xAA, 0x12, 0x34, 0x56, 0x78, 0x9A};
    TEST_ASSERT_TRUE(m.apply(0x765, false, sf, 8));
    const uint8_t sfWant[8] = {0x07, 0x61, 0xAA, 0, 0, 0, 0, 0};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(sfWant, sf, 8);
    // 21 08 over ISO-TP: first frame, the UCH's flow control untouched, then every CF
    uint8_t ff[8] = {0x10, 0x20, 0x61, 0x08, 0xDE, 0xAD, 0xBE, 0xEF};
    TEST_ASSERT_TRUE(m.apply(0x765, false, ff, 8));
    const uint8_t ffWant[8] = {0x10, 0x20, 0x61, 0x08, 0, 0, 0, 0};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(ffWant, ff, 8);
    uint8_t fc[3] = {0x30, 0x00, 0x00};               // ours, on 0x745: another id
    TEST_ASSERT_FALSE(m.apply(0x745, false, fc, 3));
    for (uint8_t i = 1; i <= 4; i++) {
        uint8_t cf[8] = {(uint8_t)(0x20 | i), 1, 2, 3, 4, 5, 6, 7};
        TEST_ASSERT_TRUE(m.apply(0x765, false, cf, 8));
        const uint8_t cfWant[8] = {(uint8_t)(0x20 | i), 0, 0, 0, 0, 0, 0, 0};
        TEST_ASSERT_EQUAL_HEX8_ARRAY(cfWant, cf, 8);
    }
    // 21 14 (the indicators) as ISO-TP: kept, and its CFs too
    uint8_t ok[8] = {0x10, 0x0A, 0x61, 0x14, 1, 2, 3, 4};
    TEST_ASSERT_FALSE(m.apply(0x765, false, ok, 8));
    TEST_ASSERT_EQUAL_HEX8(1, ok[4]);
    uint8_t okCf[8] = {0x21, 5, 6, 7, 8, 0, 0, 0};
    TEST_ASSERT_FALSE(m.apply(0x765, false, okCf, 8));
    TEST_ASSERT_EQUAL_HEX8(5, okCf[1]);
    // a negative reply, other ECUs' same bytes, a 29-bit id: untouched
    uint8_t neg[8] = {0x03, 0x7F, 0x21, 0x12, 0, 0, 0, 0};
    TEST_ASSERT_FALSE(m.apply(0x765, false, neg, 8));
    uint8_t eng[8] = {0x07, 0x61, 0xAA, 9, 9, 9, 9, 9};   // the engine's throttle curve
    TEST_ASSERT_FALSE(m.apply(0x7E8, false, eng, 8));
    TEST_ASSERT_EQUAL_HEX8(9, eng[3]);
    TEST_ASSERT_FALSE(m.apply(0x765, true, sf, 8));
    // a tester's request carrying the APV code (0x745): 3B 08 as a first frame and its CF, 31 33 single
    uint8_t rq[8] = {0x10, 0x0A, 0x3B, 0x08, 0x11, 0x22, 0x33, 0x44};
    TEST_ASSERT_TRUE(m.apply(0x745, false, rq, 8));
    const uint8_t rqWant[8] = {0x10, 0x0A, 0x3B, 0x08, 0, 0, 0, 0};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(rqWant, rq, 8);
    uint8_t rqCf[8] = {0x21, 0x55, 0x66, 0, 0, 0, 0, 0};
    TEST_ASSERT_TRUE(m.apply(0x745, false, rqCf, 8));
    TEST_ASSERT_EQUAL_HEX8(0, rqCf[1]);
    uint8_t lr[8] = {0x06, 0x31, 0x33, 0x01, 0x02, 0x03, 0x04, 0};
    TEST_ASSERT_TRUE(m.apply(0x745, false, lr, 8));
    TEST_ASSERT_EQUAL_HEX8(0, lr[3]);
    uint8_t rd[8] = {0x02, 0x21, 0x14, 0, 0, 0, 0, 0};          // a read request: as it is
    TEST_ASSERT_FALSE(m.apply(0x745, false, rd, 8));
    // view(): no copy for any other id, a blanked copy for the UCH's
    uint8_t buf[8];
    const uint8_t other[8] = {0x07, 0x61, 0xAA, 1, 2, 3, 4, 5};
    TEST_ASSERT_TRUE(m.view(0x7E8, false, other, 8, buf) == other);
    const uint8_t* v = m.view(0x765, false, other, 8, buf);
    TEST_ASSERT_TRUE(v == buf);
    TEST_ASSERT_EQUAL_HEX8(0, v[3]);
    TEST_ASSERT_EQUAL_HEX8(1, other[3]);                        // the caller's frame untouched
    // every secret read by its byte
    for (uint8_t r : {0x08, 0x0A, 0x0B, 0x0C, 0x6F, 0xAA}) TEST_ASSERT_TRUE(SecretMask::secretRead(r));
    for (uint8_t r : {0x06, 0x14, 0x15, 0xA9, 0x80}) TEST_ASSERT_FALSE(SecretMask::secretRead(r));
}

// #470: the 17.12 evening as 0x60D said it: ignition off, door, lock, the bus quiet.
void test_body_marks_say_each_change_and_the_sleep_once()
{
    using BM = Rings::BodyMarks;
    BM m;
    char out[BM::MAX][BM::TEXT];
    BM::Body b;
    b.acc = 1; b.on = 1; b.lock = 0;
    for (auto& d : b.door) d = 0;
    uint8_t n = m.step(b, 0, out);                         // first known: each says itself
    TEST_ASSERT_EQUAL(8, n);
    TEST_ASSERT_EQUAL_STRING("acc 1", out[0]);
    TEST_ASSERT_EQUAL_STRING("ign 1", out[1]);
    TEST_ASSERT_EQUAL_STRING("lock 0", out[2]);
    TEST_ASSERT_EQUAL_STRING("boot 0", out[7]);
    TEST_ASSERT_EQUAL(0, m.step(b, 10, out));               // nothing changed
    b.on = 0; b.acc = 0;                                    // 12:44:50 ignition off
    n = m.step(b, 10, out);
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL_STRING("acc 0", out[0]);
    TEST_ASSERT_EQUAL_STRING("ign 0", out[1]);
    TEST_ASSERT_FALSE(m.takeSleep());                       // the bus still talks (the ECUs answer)
    b.door[0] = 1;                                          // 12:44:55 the door
    n = m.step(b, 10, out);
    TEST_ASSERT_EQUAL(1, n);
    TEST_ASSERT_EQUAL_STRING("door fl 1", out[0]);
    b.door[0] = 0; b.lock = 3;                              // 12:45:02 locked
    n = m.step(b, 10, out);
    TEST_ASSERT_EQUAL(2, n);
    TEST_ASSERT_EQUAL_STRING("lock 3", out[0]);
    TEST_ASSERT_EQUAL_STRING("door fl 0", out[1]);
    BM::Body lost;                                          // the silent bus dropped every value
    n = m.step(lost, BM::QUIET_MS, out);
    TEST_ASSERT_EQUAL(1, n);
    TEST_ASSERT_EQUAL_STRING("bus quiet", out[0]);
    TEST_ASSERT_TRUE(m.takeSleep());                        // the key was off before: asleep
    TEST_ASSERT_FALSE(m.takeSleep());                       // once
    TEST_ASSERT_EQUAL(0, m.step(lost, BM::QUIET_MS + 5000, out));
    TEST_ASSERT_FALSE(m.takeSleep());
    n = m.step(b, 0, out);                                  // the bus back, the same values: only that
    TEST_ASSERT_EQUAL(1, n);
    TEST_ASSERT_EQUAL_STRING("bus alive", out[0]);
    m.step(lost, BM::QUIET_MS, out);                        // quiet again, the key never on: no second sleep
    TEST_ASSERT_FALSE(m.takeSleep());
    b.acc = 1;                                              // unlocked, accessories: armed again
    m.step(b, 0, out);
    b.acc = 0;
    m.step(b, 0, out);
    m.step(lost, BM::QUIET_MS, out);
    TEST_ASSERT_TRUE(m.takeSleep());
    TEST_ASSERT_EQUAL_STRING("sleep", Rings::Bb::eventName(Rings::Bb::Event::Sleep));
    BM fresh;                                               // a boot into a silent bus: no key known, no sleep
    fresh.step(BM::Body(), 100000, out);
    TEST_ASSERT_FALSE(fresh.takeSleep());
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
    RUN_TEST(test_bb_header_roundtrip_and_kinds);
    RUN_TEST(test_bb_crc_and_pages);
    RUN_TEST(test_bb_start_reads_headers_only);
    RUN_TEST(test_bb_event_ack_erase_cycle);
    RUN_TEST(test_bb_ack_erases_only_the_dumps_sectors);
    RUN_TEST(test_bb_erase_one_slot_at_a_time);
    RUN_TEST(test_bb_blank_is_trusted_only_after_our_erase);
    RUN_TEST(test_bb_taken_is_gone_once_its_erase_begins);
    RUN_TEST(test_bb_erase_waits_for_a_quiet_bus_while_a_slot_is_empty);
    RUN_TEST(test_bb_payloads);
    RUN_TEST(test_sig_set_entries_judged_on_their_own);
    RUN_TEST(test_sig_set_malformed_is_bad);
    RUN_TEST(test_secret_mask_blanks_the_uchs_key_reads);
    RUN_TEST(test_body_marks_say_each_change_and_the_sleep_once);
    return UNITY_END();
}
