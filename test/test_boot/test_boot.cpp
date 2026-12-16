#include <unity.h>
#include "boot/CrashTally.h"
#include <stdio.h>
#include <string.h>
#include <vector>
#include "boot/BootLogic.h"
#include "boot/OtaSession.h"
#include "boot/RecoveryGuard.h"
#include "boot/RecoveryProto.h"
#include "link/LinkFrame.h"

// The 2.0 boot decisions (docs/design/megaopen-2.0.md §14, decisions 1-3) and
// the recovery image's MO side (docs/design/mo-protocol-2.0.md §4-§6).

void setUp() {}
void tearDown() {}

using namespace Boot;
using Link::Result;
static constexpr OtaSession::Who L = OtaSession::Who::Link;

// ---- the crash counter -----------------------------------------------------------

static CrashMem fresh() { CrashMem m; memset(&m, 0xA7, sizeof(m)); return m; }   // RTC garbage

void test_garbage_starts_clean_and_runs()
{
    CrashMem m = fresh();
    const CrashVerdict v = onMainBoot(m, Reset::PowerOn, 42);
    TEST_ASSERT_TRUE(v.act == Act::Run);
    TEST_ASSERT_EQUAL(0, v.count);
    TEST_ASSERT_TRUE(valid(m));
}

void test_three_fast_crashes_go_to_recovery()
{
    CrashMem m = fresh();
    onMainBoot(m, Reset::PowerOn, 42);
    TEST_ASSERT_TRUE(onMainBoot(m, Reset::Crash, 42).act == Act::Run);
    TEST_ASSERT_TRUE(onMainBoot(m, Reset::Crash, 42).act == Act::Run);
    const CrashVerdict v = onMainBoot(m, Reset::Crash, 42);
    TEST_ASSERT_TRUE(v.act == Act::Recovery);
    TEST_ASSERT_EQUAL(3, v.count);
}

void test_power_on_and_brownout_neither_count_nor_clear()
{
    CrashMem m = fresh();
    onMainBoot(m, Reset::PowerOn, 42);
    onMainBoot(m, Reset::Crash, 42);
    onMainBoot(m, Reset::Crash, 42);
    // Cranking: the supply dips, twice.
    TEST_ASSERT_EQUAL(2, onMainBoot(m, Reset::BrownOut, 42).count);
    TEST_ASSERT_EQUAL(2, onMainBoot(m, Reset::BrownOut, 42).count);
    TEST_ASSERT_EQUAL(2, onMainBoot(m, Reset::PowerOn, 42).count);   // RTC kept over a short cut
    TEST_ASSERT_TRUE(onMainBoot(m, Reset::Crash, 42).act == Act::Recovery);
}

void test_a_minute_up_clears_and_a_later_crash_does_not_count()
{
    CrashMem m = fresh();
    onMainBoot(m, Reset::PowerOn, 42);
    onMainBoot(m, Reset::Crash, 42);
    onMainBoot(m, Reset::Crash, 42);
    onStable(m);
    TEST_ASSERT_EQUAL(0, onMainBoot(m, Reset::Crash, 42).count);   // crashed after 60 s
    TEST_ASSERT_EQUAL(1, onMainBoot(m, Reset::Crash, 42).count);   // this one was fast
}

void test_a_soft_restart_clears()
{
    CrashMem m = fresh();
    onMainBoot(m, Reset::PowerOn, 42);
    onMainBoot(m, Reset::Crash, 42);
    onMainBoot(m, Reset::Crash, 42);
    onMainBoot(m, Reset::Crash, 42);   // -> recovery, which starts main again by esp_restart
    onLeave(m);
    TEST_ASSERT_EQUAL(0, onMainBoot(m, Reset::Soft, 42).count);
}

void test_a_new_image_starts_at_zero()
{
    CrashMem m = fresh();
    onMainBoot(m, Reset::PowerOn, 42);
    onMainBoot(m, Reset::Crash, 42);
    onMainBoot(m, Reset::Crash, 42);
    TEST_ASSERT_EQUAL(0, onMainBoot(m, Reset::Crash, 43).count);
}

void test_reset_reasons_sort()
{
    TEST_ASSERT_TRUE(sortReset(4) == Reset::Crash);       // panic
    TEST_ASSERT_TRUE(sortReset(5) == Reset::Crash);       // int wdt
    TEST_ASSERT_TRUE(sortReset(6) == Reset::Crash);       // task wdt
    TEST_ASSERT_TRUE(sortReset(1) == Reset::PowerOn);
    TEST_ASSERT_TRUE(sortReset(9) == Reset::BrownOut);
    TEST_ASSERT_TRUE(sortReset(3) == Reset::Soft);
    TEST_ASSERT_EQUAL_STRING("task_wdt", resetName(6));
    TEST_ASSERT_EQUAL_STRING("brownout", resetName(9));
    TEST_ASSERT_EQUAL_STRING("other", resetName(0));
}

// ---- why recovery runs -------------------------------------------------------------

void test_manual_returns_to_main_at_the_next_power_on()
{
    RecoveryStart s = onRecoveryStart(Why::Manual, Reset::Soft, true);   // just entered
    TEST_ASSERT_FALSE(s.toMain);
    TEST_ASSERT_EQUAL_STRING("manual", whyName(s.why));
    TEST_ASSERT_TRUE(onRecoveryStart(Why::Manual, Reset::PowerOn, true).toMain);
    TEST_ASSERT_TRUE(onRecoveryStart(Why::Manual, Reset::BrownOut, true).toMain);
    TEST_ASSERT_FALSE(onRecoveryStart(Why::Manual, Reset::PowerOn, false).toMain);   // no main
}

void test_crashes_and_no_mark_stay()
{
    TEST_ASSERT_FALSE(onRecoveryStart(Why::Crashes, Reset::PowerOn, true).toMain);
    TEST_ASSERT_FALSE(onRecoveryStart(Why::Crashes, Reset::Soft, true).toMain);
    TEST_ASSERT_FALSE(onRecoveryStart(Why::None, Reset::PowerOn, true).toMain);
    TEST_ASSERT_EQUAL_STRING("crashes", whyName(Why::Crashes));
    TEST_ASSERT_TRUE(whyOf(2) == Why::Crashes);
    TEST_ASSERT_TRUE(whyOf(7) == Why::None);
}

// ---- the OTA session -----------------------------------------------------------------

struct FakeSink : OtaSink {
    uint32_t slot = 4096;
    std::vector<uint8_t> data;
    bool opened = false, aborted = false, active = false;
    int failWrite = 0, failFinish = 0;
    uint32_t slotSize() const override { return slot; }
    int open(uint32_t) override { opened = true; data.clear(); return 0; }
    int write(const uint8_t* d, size_t n) override { if (failWrite) return failWrite; data.insert(data.end(), d, d + n); return 0; }
    // Not SHA-256: the sum of the bytes in every word is enough to tell two files apart here.
    void digest(uint8_t out[32]) override { memset(out, 0, 32); for (size_t i = 0; i < data.size(); ++i) out[i % 32] += data[i]; }
    int finish() override { opened = false; return failFinish; }
    int activate() override { active = true; return 0; }
    void abort() override { aborted = true; opened = false; }
};

static void digestOf(const std::vector<uint8_t>& d, uint8_t out[32])
{
    memset(out, 0, 32);
    for (size_t i = 0; i < d.size(); ++i) out[i % 32] += d[i];
}

static std::vector<uint8_t> image(size_t n)
{
    std::vector<uint8_t> v(n);
    for (size_t i = 0; i < n; ++i) v[i] = (uint8_t)(i * 7 + 3);
    // A 2.0 main image carries its mark (src/boot/ImageMark.h).
    if (n >= ImageMark::OFFSET + ImageMark::LEN) memcpy(v.data() + ImageMark::OFFSET, ImageMark::TEXT, ImageMark::LEN);
    return v;
}

void test_ota_whole_transfer()
{
    FakeSink s;
    OtaSession o(s);
    const auto img = image(2500);
    uint8_t sha[32];
    digestOf(img, sha);
    OtaReply r = o.begin(L, (uint32_t)img.size(), sha, 0);
    TEST_ASSERT_TRUE(r.ok());
    TEST_ASSERT_EQUAL_UINT32(4096, r.arg);
    for (size_t off = 0; off < img.size(); off += 1000) {
        const size_t n = img.size() - off < 1000 ? img.size() - off : 1000;
        r = o.chunk(L, (uint32_t)off, img.data() + off, n, 1);
        TEST_ASSERT_TRUE(r.ok());
        TEST_ASSERT_EQUAL_UINT32(off + n, r.arg);
    }
    TEST_ASSERT_TRUE(o.end(L, 2).ok());
    TEST_ASSERT_TRUE(s.active);
    TEST_ASSERT_FALSE(o.open());
}

void test_ota_refusals()
{
    FakeSink s;
    OtaSession o(s);
    uint8_t sha[32] = {};
    TEST_ASSERT_TRUE(o.begin(L, 0, sha, 0).code == Result::OtaSize);
    OtaReply r = o.begin(L, 5000, sha, 0);
    TEST_ASSERT_TRUE(r.code == Result::OtaSize);
    TEST_ASSERT_EQUAL_UINT32(4096, r.arg);
    TEST_ASSERT_TRUE(o.chunk(L, 0, sha, 4, 0).code == Result::State);
    TEST_ASSERT_TRUE(o.end(L, 0).code == Result::State);
    TEST_ASSERT_TRUE(o.begin(L, 100, sha, 0).ok());
    // The same image again goes on (open, nothing reset).
    TEST_ASSERT_TRUE(o.begin(L, 100, sha, 0).ok());
    TEST_ASSERT_TRUE(o.open());
    // Out of order: the expected offset, nothing written, still open.
    r = o.chunk(L, 8, sha, 4, 0);
    TEST_ASSERT_TRUE(r.code == Result::OtaOffset);
    TEST_ASSERT_EQUAL_UINT32(0, r.arg);
    TEST_ASSERT_TRUE(o.open());
    TEST_ASSERT_EQUAL(0, (int)s.data.size());
    // Past the size.
    uint8_t big[200] = {};
    TEST_ASSERT_TRUE(o.chunk(L, 0, big, 101, 0).code == Result::OtaSize);
    // Short at the end: closed.
    TEST_ASSERT_TRUE(o.chunk(L, 0, big, 50, 0).ok());
    r = o.end(L, 0);
    TEST_ASSERT_TRUE(r.code == Result::OtaShort);
    TEST_ASSERT_EQUAL_UINT32(50, r.arg);
    TEST_ASSERT_FALSE(o.open());
    TEST_ASSERT_TRUE(s.aborted);
}

void test_ota_sha_mismatch_and_bad_image_do_not_activate()
{
    FakeSink s;
    OtaSession o(s);
    const auto img = image(64);
    uint8_t sha[32] = {};
    TEST_ASSERT_TRUE(o.begin(L, 64, sha, 0).ok());
    TEST_ASSERT_TRUE(o.chunk(L, 0, img.data(), 64, 0).ok());
    TEST_ASSERT_TRUE(o.end(L, 0).code == Result::OtaSha);
    TEST_ASSERT_FALSE(s.active);
    digestOf(img, sha);
    s.failFinish = 0x1503;
    TEST_ASSERT_TRUE(o.begin(L, 64, sha, 0).ok());
    TEST_ASSERT_TRUE(o.chunk(L, 0, img.data(), 64, 0).ok());
    TEST_ASSERT_TRUE(o.end(L, 0).code == Result::OtaImage);
    TEST_ASSERT_FALSE(s.active);
    TEST_ASSERT_FALSE(o.open());
}


// The image in chunks of at most CHUNK_MAX, the first one `first` bytes.
static void sendCut(OtaSession& o, const std::vector<uint8_t>& img, size_t first)
{
    for (size_t off = 0; off < img.size();) {
        size_t n = off ? OtaSession::CHUNK_MAX : first;
        if (n > img.size() - off) n = img.size() - off;
        TEST_ASSERT_TRUE(o.chunk(L, (uint32_t)off, img.data() + off, n, 0).ok());
        off += n;
    }
}

void test_ota_refuses_an_image_without_the_main_mark()
{
    // A 1.x asset or the recovery image's own .bin: the SHA is right, the
    // image is not a 2.0 main image. Refused, ota_0 not set to boot.
    FakeSink s;
    OtaSession o(s);
    auto img = image(2500);
    img[ImageMark::OFFSET + 3] ^= 0x20;
    uint8_t sha[32];
    digestOf(img, sha);
    TEST_ASSERT_TRUE(o.begin(L, (uint32_t)img.size(), sha, 0).ok());
    // Chunk edges inside the mark.
    sendCut(o, img, ImageMark::OFFSET + 5);
    TEST_ASSERT_TRUE(o.end(L, 0).code == Result::OtaImage);
    TEST_ASSERT_FALSE(s.active);
    TEST_ASSERT_FALSE(o.open());
    // The same with its mark whole, cut the same way: taken.
    img[ImageMark::OFFSET + 3] ^= 0x20;
    digestOf(img, sha);
    TEST_ASSERT_TRUE(o.begin(L, (uint32_t)img.size(), sha, 0).ok());
    sendCut(o, img, ImageMark::OFFSET + 5);
    TEST_ASSERT_TRUE(o.end(L, 0).ok());
    TEST_ASSERT_TRUE(s.active);
}

void test_ota_write_error_closes_and_timeout_closes()
{
    FakeSink s;
    OtaSession o(s);
    uint8_t sha[32] = {}, d[4] = {1, 2, 3, 4};
    TEST_ASSERT_TRUE(o.begin(L, 100, sha, 0).ok());
    s.failWrite = 0x105;
    OtaReply r = o.chunk(L, 0, d, 4, 0);
    TEST_ASSERT_TRUE(r.code == Result::Flash);
    TEST_ASSERT_EQUAL_UINT32(0x105, r.arg);
    TEST_ASSERT_FALSE(o.open());
    s.failWrite = 0;
    TEST_ASSERT_TRUE(o.begin(L, 100, sha, 1000).ok());
    TEST_ASSERT_FALSE(o.tick(1000 + OtaSession::TIMEOUT_MS - 1));
    TEST_ASSERT_TRUE(o.tick(1000 + OtaSession::TIMEOUT_MS));
    TEST_ASSERT_FALSE(o.open());
    // The recovery link samples its pass's `now` before it waits for a packet,
    // and the frame handler stamps OTA_BEGIN with millis() after it: the pass's
    // tick then sees a `now` a few ms before the last frame. That is not 30 s
    // of silence (mo-4580, 2026-12-14: every OTA over USB closed at once, the
    // first chunk answered `state`).
    TEST_ASSERT_TRUE(o.begin(L, 100, sha, 5000).ok());
    TEST_ASSERT_FALSE(o.tick(4998));
    TEST_ASSERT_TRUE(o.open());
    TEST_ASSERT_TRUE(o.chunk(L, 0, d, 4, 5001).ok());
}

// ---- the recovery image's MO side --------------------------------------------------------

struct Sent { uint8_t type, flags; uint16_t chan; std::vector<uint8_t> p; };

struct FakeEnv : RecoveryProto::Env {
    std::vector<Sent> out;
    bool main = true;
    void send(uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* p, size_t n) override
    {
        out.push_back(Sent{type, flags, chan, std::vector<uint8_t>(p, p + n)});
    }
    size_t helloAck(char* o, size_t cap) override { return (size_t)snprintf(o, cap, "{\"image\":\"recovery\"}"); }
    bool mainValid() override { return main; }
};

// Parses one encoded frame as the app would and hands it to the session.
static void feed(RecoveryProto& rp, const uint8_t* bytes, size_t n, uint32_t now = 0)
{
    struct Ctx { RecoveryProto* rp; uint32_t now; } c{&rp, now};
    Link::Parser p;
    p.feed(bytes, n, [](const Link::Frame& f, void* x) {
        Ctx* c = (Ctx*)x;
        c->rp->onFrame(f, c->now);
    }, &c);
}

static void frame(RecoveryProto& rp, uint8_t type, uint16_t chan, const std::vector<uint8_t>& p, uint32_t now = 0)
{
    uint8_t buf[Link::MAX_FRAME];
    const size_t n = Link::encode(type, Link::FIN, chan, p.data(), p.size(), buf);
    feed(rp, buf, n, now);
}

static Result lastCode(const FakeEnv& e) { return (Result)e.out.back().p[1]; }

void test_vector_reboot_recovery_is_state_in_recovery()
{
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    // mo-protocol-2.0.md §18: REBOOT recovery, chan 1.
    const uint8_t v[] = {0x4d, 0x4f, 0x03, 0x01, 0x01, 0x00, 0x01, 0x00, 0x01, 0xac, 0xe1};
    feed(rp, v, sizeof(v));
    TEST_ASSERT_EQUAL(1, (int)e.out.size());
    TEST_ASSERT_EQUAL_HEX8(Link::RESULT, e.out[0].type);
    TEST_ASSERT_EQUAL(1, e.out[0].chan);
    TEST_ASSERT_EQUAL_HEX8(0x03, e.out[0].p[0]);
    TEST_ASSERT_TRUE(lastCode(e) == Result::State);
    TEST_ASSERT_TRUE(rp.restart() == RecoveryProto::Restart::None);
}

void test_vector_result_ok_for_reboot_encodes()
{
    uint8_t p[Link::RESULT_LEN], buf[Link::MAX_FRAME];
    Link::resultPayload(0x03, Result::Ok, 0, p);
    const size_t n = Link::encode(Link::RESULT, Link::FIN, 1, p, sizeof(p), buf);
    const uint8_t want[] = {0x4d, 0x4f, 0x8f, 0x01, 0x01, 0x00, 0x08, 0x00, 0x03, 0x00,
                            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x51, 0xa1};
    TEST_ASSERT_EQUAL(sizeof(want), n);
    TEST_ASSERT_EQUAL_HEX8_ARRAY(want, buf, n);
}

void test_start_main_needs_a_main()
{
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    e.main = false;
    frame(rp, Link::REBOOT, 5, {2});
    TEST_ASSERT_TRUE(lastCode(e) == Result::NoMain);
    e.main = true;
    frame(rp, Link::REBOOT, 6, {2}, 1000);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    TEST_ASSERT_TRUE(rp.restart() == RecoveryProto::Restart::Main);
    TEST_ASSERT_EQUAL_UINT32(1000 + RecoveryProto::RESTART_AFTER_MS, rp.restartAt());
}

void test_reboot_normal_and_bad()
{
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    frame(rp, Link::REBOOT, 1, {});
    TEST_ASSERT_TRUE(lastCode(e) == Result::Bad);
    frame(rp, Link::REBOOT, 2, {9});
    TEST_ASSERT_TRUE(lastCode(e) == Result::Bad);
    frame(rp, Link::REBOOT, 3, {0});
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    TEST_ASSERT_TRUE(rp.restart() == RecoveryProto::Restart::Same);
}

void test_hello_ping_and_what_recovery_does_not_serve()
{
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    frame(rp, Link::HELLO, 0, {'{', '}'});
    TEST_ASSERT_EQUAL_HEX8(Link::HELLO_ACK, e.out.back().type);
    frame(rp, Link::PING, 9, {1, 2});
    TEST_ASSERT_EQUAL_HEX8(Link::PONG, e.out.back().type);
    TEST_ASSERT_EQUAL(9, e.out.back().chan);
    frame(rp, 0x60, 4, {});   // CAN_START
    TEST_ASSERT_TRUE(lastCode(e) == Result::NoCap);
    TEST_ASSERT_EQUAL_HEX8(0x60, e.out.back().p[0]);
    frame(rp, Link::HTTP_REQ, 2, {'G'});
    TEST_ASSERT_EQUAL_HEX8(Link::HTTP_FAIL, e.out.back().type);
    TEST_ASSERT_EQUAL(6, (int)e.out.back().p.size());
    const size_t before = e.out.size();
    frame(rp, Link::BEAT, 0, {1});
    TEST_ASSERT_EQUAL(before, e.out.size());
}

void test_ota_over_the_link_then_main()
{
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    const auto img = image(1500);
    std::vector<uint8_t> b = {(uint8_t)(img.size() & 0xFF), (uint8_t)(img.size() >> 8), 0, 0};
    uint8_t sha[32];
    digestOf(img, sha);
    b.insert(b.end(), sha, sha + 32);
    frame(rp, Link::OTA_BEGIN, 1, b);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    for (uint32_t off = 0; off < img.size(); off += 1020) {
        const uint32_t n = (uint32_t)img.size() - off < 1020 ? (uint32_t)img.size() - off : 1020;
        std::vector<uint8_t> c = {(uint8_t)off, (uint8_t)(off >> 8), 0, 0};
        c.insert(c.end(), img.begin() + off, img.begin() + off + n);
        frame(rp, Link::OTA_CHUNK, 2, c);
        TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    }
    // A new HELLO in the middle would close it; END now.
    frame(rp, Link::OTA_END, 3, {}, 50);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    TEST_ASSERT_TRUE(rp.restart() == RecoveryProto::Restart::Main);
    TEST_ASSERT_TRUE(s.active);
}

// finish() broke half way (the chip: ota_0 half written, never set to boot):
// OTA_END answers ota_image, nothing restarts, the transfer is closed; the
// same image sent again goes through. (A 64-byte image never got this far:
// the image mark refuses it first.)
void test_a_finish_that_broke_is_mended_by_the_next_transfer()
{
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    const auto img = image(1500);
    uint8_t sha[32];
    digestOf(img, sha);
    std::vector<uint8_t> b = {(uint8_t)(img.size() & 0xFF), (uint8_t)(img.size() >> 8), 0, 0};
    b.insert(b.end(), sha, sha + 32);
    auto send = [&]() {
        frame(rp, Link::OTA_BEGIN, 1, b);
        TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
        for (uint32_t off = 0; off < img.size(); off += 1020) {
            const uint32_t n = (uint32_t)img.size() - off < 1020 ? (uint32_t)img.size() - off : 1020;
            std::vector<uint8_t> c = {(uint8_t)off, (uint8_t)(off >> 8), 0, 0};
            c.insert(c.end(), img.begin() + off, img.begin() + off + n);
            frame(rp, Link::OTA_CHUNK, 2, c);
            TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
        }
        frame(rp, Link::OTA_END, 3, {});
    };
    s.failFinish = 0x1503;
    send();
    TEST_ASSERT_TRUE(lastCode(e) == Result::OtaImage);
    TEST_ASSERT_EQUAL_HEX8(0, e.out.back().p[4]);   // arg 0: the image check, not the mark
    TEST_ASSERT_FALSE(s.active);
    TEST_ASSERT_FALSE(o.open());
    TEST_ASSERT_TRUE(rp.restart() == RecoveryProto::Restart::None);
    s.failFinish = 0;
    send();
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    TEST_ASSERT_TRUE(s.active);
    TEST_ASSERT_TRUE(s.data == img);
    TEST_ASSERT_TRUE(rp.restart() == RecoveryProto::Restart::Main);
}

// #428: the link broke in the middle of an OTA (Windows halted the pipes, the
// board left the bus to free them); the app reconnects, says HELLO, begins
// the same image and is told where to go on. Another image starts over.
void test_a_transfer_goes_on_after_a_new_hello()
{
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    const auto img = image(3000);
    uint8_t sha[32];
    digestOf(img, sha);
    std::vector<uint8_t> b = {(uint8_t)(img.size() & 0xFF), (uint8_t)(img.size() >> 8), 0, 0};
    b.insert(b.end(), sha, sha + 32);
    frame(rp, Link::OTA_BEGIN, 1, b);
    auto chunk = [&](uint32_t off, uint32_t n) {
        std::vector<uint8_t> c = {(uint8_t)off, (uint8_t)(off >> 8), 0, 0};
        c.insert(c.end(), img.begin() + off, img.begin() + off + n);
        frame(rp, Link::OTA_CHUNK, 2, c);
    };
    chunk(0, 1020);
    chunk(1020, 1020);
    frame(rp, Link::HELLO, 0, {});
    TEST_ASSERT_TRUE(o.open());
    frame(rp, Link::OTA_BEGIN, 3, b);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    chunk(0, 1020);
    TEST_ASSERT_TRUE(lastCode(e) == Result::OtaOffset);
    const auto& r = e.out.back().p;
    TEST_ASSERT_EQUAL_UINT32(2040, (uint32_t)r[4] | (uint32_t)r[5] << 8);
    chunk(2040, 960);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    frame(rp, Link::OTA_END, 4, {});
    TEST_ASSERT_TRUE(lastCode(e) == Result::Ok);
    TEST_ASSERT_TRUE(s.active);
    TEST_ASSERT_TRUE(s.data == img);
    // Another image while one is open: that one is dropped, this one starts at 0.
    FakeSink s2;
    OtaSession o2(s2);
    FakeEnv e2;
    RecoveryProto rp2(e2, o2);
    frame(rp2, Link::OTA_BEGIN, 1, b);
    std::vector<uint8_t> c = {0, 0, 0, 0};
    c.insert(c.end(), img.begin(), img.begin() + 1020);
    frame(rp2, Link::OTA_CHUNK, 2, c);
    std::vector<uint8_t> b2 = b;
    b2[4] ^= 1;
    frame(rp2, Link::OTA_BEGIN, 3, b2);
    TEST_ASSERT_TRUE(lastCode(e2) == Result::Ok);
    TEST_ASSERT_EQUAL_UINT32(0, o2.written());
    frame(rp2, Link::OTA_BEGIN, 1, {1, 2});
    TEST_ASSERT_TRUE(lastCode(e2) == Result::Bad);
}

void test_the_link_leaves_the_pages_upload_alone()
{
    // The page (POST /ota) opened the transfer: the app's HELLO, a USB link
    // drop, OTA_ABORT, OTA_CHUNK / OTA_END and a reboot do not touch it.
    FakeSink s;
    OtaSession o(s);
    FakeEnv e;
    RecoveryProto rp(e, o);
    const auto img = image(1500);
    uint8_t sha[32];
    digestOf(img, sha);
    const OtaSession::Who P = OtaSession::Who::Page;
    TEST_ASSERT_TRUE(o.begin(P, (uint32_t)img.size(), sha, 0).ok());
    TEST_ASSERT_TRUE(o.chunk(P, 0, img.data(), 1000, 0).ok());
    frame(rp, Link::HELLO, 0, {});
    frame(rp, Link::OTA_ABORT, 1, {});
    TEST_ASSERT_TRUE(o.openBy(P));
    std::vector<uint8_t> c = {0xE8, 0x03, 0, 0, 1, 2, 3};
    frame(rp, Link::OTA_CHUNK, 2, c);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Busy);
    frame(rp, Link::OTA_END, 3, {});
    TEST_ASSERT_TRUE(lastCode(e) == Result::Busy);
    std::vector<uint8_t> b = {100, 0, 0, 0};
    b.resize(36, 0);
    frame(rp, Link::OTA_BEGIN, 4, b);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Busy);
    // Not even the very image the page is sending: the link never goes on
    // with a transfer it did not open.
    std::vector<uint8_t> same = {(uint8_t)(img.size() & 0xFF), (uint8_t)(img.size() >> 8), 0, 0};
    same.insert(same.end(), sha, sha + 32);
    frame(rp, Link::OTA_BEGIN, 6, same);
    TEST_ASSERT_TRUE(lastCode(e) == Result::Busy);
    TEST_ASSERT_EQUAL_UINT32(1000, o.written());
    frame(rp, Link::REBOOT, 5, {0});
    TEST_ASSERT_TRUE(lastCode(e) == Result::Busy);
    TEST_ASSERT_TRUE(rp.restart() == RecoveryProto::Restart::None);
    // The page's own abort is not the link's: the link cannot close it, the page can.
    o.abort(L);
    TEST_ASSERT_TRUE(o.openBy(P));
    TEST_ASSERT_TRUE(o.chunk(P, 1000, img.data() + 1000, 500, 0).ok());
    TEST_ASSERT_TRUE(o.end(P, 0).ok());
    TEST_ASSERT_TRUE(s.active);
}

// ---- the recovery image's own watchdogs (§14, 1b) ---------------------------------

// Every way the recovery image itself goes down (its task WDT, a panic, the
// interrupt WDT, a liveness restart, the app's REBOOT 0) starts it again, with
// the why it had: only a Manual entry at a power-on or brown-out goes to main.
void test_recovery_resets_keep_recovery_and_why()
{
    const int own[] = {3 /*sw*/, 4 /*panic*/, 5 /*int_wdt*/, 6 /*task_wdt*/, 7 /*wdt*/, 12, 13, 14 /*usb, jtag...*/};
    const Why whys[] = {Why::Manual, Why::Crashes, Why::None};
    for (Why w : whys) {
        for (int r : own) {
            const RecoveryStart s = onRecoveryStart(w, sortReset(r), true);
            TEST_ASSERT_FALSE_MESSAGE(s.toMain, resetName(r));
            TEST_ASSERT_TRUE(s.why == w);
        }
    }
    TEST_ASSERT_TRUE(sortReset(6) == Reset::Crash);
    TEST_ASSERT_TRUE(sortReset(3) == Reset::Soft);
}

// Main's crash counter never sees recovery's resets: main's way back from
// recovery is esp_restart() (Soft), which clears a count it may have kept.
void test_a_recovery_hang_does_not_count_in_main()
{
    CrashMem m = fresh();
    onMainBoot(m, Reset::PowerOn, 42);
    onMainBoot(m, Reset::Crash, 42);
    TEST_ASSERT_EQUAL(2, onMainBoot(m, Reset::Crash, 42).count);
    onLeave(m);                                   // main leaves for recovery
    // ... recovery hangs, its WDT resets it (recovery runs again) ...
    const CrashVerdict v = onMainBoot(m, Reset::Soft, 42);   // "start main"
    TEST_ASSERT_TRUE(v.act == Act::Run);
    TEST_ASSERT_EQUAL(0, v.count);
}

void test_liveness_probes_and_goes_stale()
{
    using namespace RecoveryGuard;
    using Do = Liveness::Do;
    Liveness l(USB_STALE_MS, 0);
    l.begin(1000, 7);
    TEST_ASSERT_TRUE(l.pass(1000 + PROBE_MS - 1, 7, false) == Do::Nothing);
    TEST_ASSERT_TRUE(l.pass(1000 + PROBE_MS, 7, false) == Do::Probe);
    // Outstanding and no resend: nothing until it answers or goes stale.
    TEST_ASSERT_TRUE(l.pass(2400, 7, false) == Do::Nothing);
    TEST_ASSERT_TRUE(l.pass(2500, 8, false) == Do::Nothing);           // answered at 2500
    TEST_ASSERT_TRUE(l.pass(2000 + PROBE_MS, 8, false) == Do::Probe);  // PROBE_MS after the last
    TEST_ASSERT_TRUE(l.pass(2500 + USB_STALE_MS - 1, 8, false) == Do::Nothing);
    TEST_ASSERT_TRUE(l.pass(2500 + USB_STALE_MS, 8, false) == Do::Stale);
    TEST_ASSERT_EQUAL_UINT32(USB_STALE_MS, l.silentMs(2500 + USB_STALE_MS));
    // Signed: a `now` taken before the answer's stamp is not 49 days of silence.
    Liveness k(USB_STALE_MS, 0);
    k.begin(5000, 0);
    TEST_ASSERT_TRUE(k.pass(4990, 0, false) == Do::Nothing);
}

// Boot 301 (mo-8428, 2026-12-15): the host's frames went in, nothing came
// out, for 8 minutes, and no watchdog fired.
void test_a_deaf_link_is_seen_both_ways()
{
    using namespace RecoveryGuard;
    LinkWatch w;
    w.begin(0);
    TEST_ASSERT_FALSE(w.pass(0, true, 10, 100, false, 50));
    TEST_ASSERT_FALSE(w.pass(1000, true, 10, 100, false, 50));
    // A HELLO came in and was read; its answer waits, nothing leaves.
    TEST_ASSERT_FALSE(w.pass(1000, true, 11, 180, true, 50));
    TEST_ASSERT_FALSE(w.pass(1000 + LINK_DEAF_MS - 1, true, 14, 400, true, 50));
    TEST_ASSERT_TRUE(w.pass(1000 + LINK_DEAF_MS, true, 15, 480, true, 50));
    TEST_ASSERT_EQUAL_STRING("out", w.side(1000 + LINK_DEAF_MS));

    // Packets taken by TinyUSB that never reach the reader.
    LinkWatch r;
    r.begin(0);
    r.pass(0, true, 10, 100, false, 0);
    TEST_ASSERT_FALSE(r.pass(500, true, 10, 100, false, 0));   // the loop passes every few ms
    TEST_ASSERT_FALSE(r.pass(500, true, 12, 100, false, 0));
    TEST_ASSERT_FALSE(r.pass(500 + LINK_DEAF_MS - 1, true, 13, 100, false, 0));
    TEST_ASSERT_TRUE(r.pass(500 + LINK_DEAF_MS, true, 13, 100, false, 0));
    TEST_ASSERT_EQUAL_STRING("in", r.side(500 + LINK_DEAF_MS));
}

// #428: a transfer open and no OUT packet for WEDGE_MS: leave the bus; again
// only after another WEDGE_MS; never with no transfer, never while packets come.
void test_a_wedged_link_under_a_transfer_leaves_the_bus()
{
    using namespace RecoveryGuard;
    WedgeWatch w;
    TEST_ASSERT_FALSE(w.pass(0, false, 5));
    TEST_ASSERT_FALSE(w.pass(10000, false, 5));         // no transfer: never
    TEST_ASSERT_FALSE(w.pass(10000, true, 5));          // opened now
    TEST_ASSERT_FALSE(w.pass(11000, true, 9));          // packets come
    TEST_ASSERT_FALSE(w.pass(11000 + WEDGE_MS - 1, true, 9));
    TEST_ASSERT_TRUE(w.pass(11000 + WEDGE_MS, true, 9));
    TEST_ASSERT_FALSE(w.pass(11000 + WEDGE_MS + 100, true, 9));
    TEST_ASSERT_TRUE(w.pass(11000 + 2 * WEDGE_MS, true, 9));
    TEST_ASSERT_FALSE(w.pass(11000 + 2 * WEDGE_MS + 10, true, 10));
    TEST_ASSERT_FALSE(w.pass(20000, false, 10));        // closed
    TEST_ASSERT_FALSE(w.pass(20000 + 5 * WEDGE_MS, true, 10));   // opened again: fresh

    // A slow app (a loaded PC: a packet every WEDGE_MS - 100 ms) never trips it.
    WedgeWatch slow;
    uint32_t t = 100000, pk = 0;
    slow.pass(t, true, pk);
    for (int i = 0; i < 50; ++i) {
        t += WEDGE_MS - 100;
        TEST_ASSERT_FALSE(slow.pass(t, true, ++pk));
        TEST_ASSERT_FALSE(slow.pass(t + WEDGE_MS - 101, true, pk));
    }
    // One quiet a moment past the limit trips it once: a reconnect, and the
    // transfer goes on (test_a_transfer_goes_on_after_a_new_hello).
    TEST_ASSERT_TRUE(slow.pass(t + WEDGE_MS, true, pk));
}

void test_a_quiet_or_slow_link_is_not_deaf()
{
    using namespace RecoveryGuard;
    LinkWatch w;
    w.begin(0);
    w.pass(0, true, 0, 0, false, 0);
    // Nobody talks: nothing pending, no packets. Never deaf.
    for (uint32_t t = 0; t < 10 * LINK_DEAF_MS; t += 1000) TEST_ASSERT_FALSE(w.pass(t, true, 0, 0, false, 0));
    // A slow host: an answer always pending, but bytes keep leaving.
    uint32_t tx = 0, t = 10 * LINK_DEAF_MS;
    for (int i = 0; i < 100; ++i, t += LINK_DEAF_MS / 2, tx += 64) TEST_ASSERT_FALSE(w.pass(t, true, 5, 320, true, tx));
    // The link down (unplugged, a bus reset): the clocks start again when it is back.
    TEST_ASSERT_FALSE(w.pass(t, false, 9, 320, true, tx));
    TEST_ASSERT_FALSE(w.pass(t + 3 * LINK_DEAF_MS, false, 9, 320, true, tx));
    TEST_ASSERT_FALSE(w.pass(t + 3 * LINK_DEAF_MS + 1, true, 9, 320, true, tx));
    TEST_ASSERT_FALSE(w.pass(t + 4 * LINK_DEAF_MS - 1, true, 9, 320, true, tx));
    TEST_ASSERT_TRUE(w.pass(t + 4 * LINK_DEAF_MS, true, 9, 320, true, tx));
}

void test_liveness_resends_a_lost_probe_and_excuses_a_busy_task()
{
    using namespace RecoveryGuard;
    using Do = Liveness::Do;
    Liveness w(WEB_STALE_MS, WEB_RESEND_MS);
    w.begin(0, 0);
    TEST_ASSERT_TRUE(w.pass(PROBE_MS, 0, false) == Do::Probe);
    TEST_ASSERT_TRUE(w.pass(PROBE_MS + WEB_RESEND_MS - 1, 0, false) == Do::Nothing);
    TEST_ASSERT_TRUE(w.pass(PROBE_MS + WEB_RESEND_MS, 0, false) == Do::Probe);   // lost: again
    // A page upload holds httpd for longer than WEB_STALE_MS: excused while open.
    uint32_t t = 0;
    for (; t < 3 * WEB_STALE_MS; t += 1000) TEST_ASSERT_TRUE(w.pass(t, 0, true) != Do::Stale);
    // Closed (the session's timeout, or the upload's end): the clock starts there.
    TEST_ASSERT_TRUE(w.pass(t + WEB_STALE_MS - 1001, 0, false) != Do::Stale);
    TEST_ASSERT_TRUE(w.pass(t - 1000 + WEB_STALE_MS, 0, false) == Do::Stale);
}

void test_a_liveness_restart_waits_for_an_open_transfer()
{
    using namespace RecoveryGuard;
    TEST_ASSERT_TRUE(restartNow(true, false));
    TEST_ASSERT_FALSE(restartNow(true, true));
    TEST_ASSERT_FALSE(restartNow(false, false));
}

void test_the_ap_watch()
{
    using namespace RecoveryGuard;
    ApWatch a;
    a.begin(false);                           // never came up: never restarts
    for (int i = 0; i < 10; ++i) TEST_ASSERT_FALSE(a.check(false));
    a.begin(true);
    TEST_ASSERT_FALSE(a.check(false));
    TEST_ASSERT_FALSE(a.check(true));         // a blip clears
    TEST_ASSERT_FALSE(a.check(false));
    TEST_ASSERT_TRUE(a.check(false));         // AP_LOST_LIMIT in a row
    static_assert(AP_LOST_LIMIT == 2, "the steps above");
}

// The session's idle timeout counts from the last chunk, not the begin: a
// transfer that keeps sending is never closed, one that stops is, once, and
// the sink is aborted (on the chip: the slot's first sector erased).
void test_ota_timeout_counts_from_the_last_chunk()
{
    FakeSink s;
    OtaSession o(s);
    uint8_t sha[32] = {}, d[4] = {1, 2, 3, 4};
    TEST_ASSERT_TRUE(o.begin(L, 100, sha, 0).ok());
    uint32_t t = 0, off = 0;
    for (int i = 0; i < 20; ++i) {
        t += OtaSession::TIMEOUT_MS - 1;
        TEST_ASSERT_FALSE(o.tick(t));
        TEST_ASSERT_TRUE(o.chunk(L, off, d, 4, t).ok());
        off += 4;
    }
    TEST_ASSERT_FALSE(o.tick(t + OtaSession::TIMEOUT_MS - 1));
    TEST_ASSERT_TRUE(o.tick(t + OtaSession::TIMEOUT_MS));
    TEST_ASSERT_FALSE(o.open());
    TEST_ASSERT_TRUE(s.aborted);
    TEST_ASSERT_FALSE(s.active);
    TEST_ASSERT_FALSE(o.tick(t + 2 * OtaSession::TIMEOUT_MS));   // said once
}

// ---- quick power cycles (owner, form #379) -------------------------------------------

void test_three_quick_power_ons_go_to_recovery()
{
    uint8_t n = 0;                                  // NVS empty
    QuickVerdict v = onPowerUp(n, Reset::PowerOn);
    TEST_ASSERT_TRUE(v.write); TEST_ASSERT_FALSE(v.recovery); TEST_ASSERT_EQUAL_UINT8(1, v.store); n = v.store;
    v = onPowerUp(n, Reset::PowerOn);               // cut again under QUICK_MS
    TEST_ASSERT_FALSE(v.recovery); TEST_ASSERT_EQUAL_UINT8(2, v.store); n = v.store;
    v = onPowerUp(n, Reset::PowerOn);
    TEST_ASSERT_TRUE(v.recovery);
    TEST_ASSERT_TRUE(v.write); TEST_ASSERT_EQUAL_UINT8(0, v.store);   // cleared before it leaves
    // Entered as "Recovery mode": the restart into it is soft (it stays, the AP
    // up); the next power-on is the main image again.
    TEST_ASSERT_FALSE(onRecoveryStart(Why::Manual, Reset::Soft, true).toMain);
    TEST_ASSERT_TRUE(onRecoveryStart(Why::Manual, Reset::PowerOn, true).toMain);
}

void test_only_a_power_on_counts_toward_quick()
{
    // Cranking (brown-out), a crash (the crash counter's), a soft restart, the
    // rest: neither count nor clear.
    const Reset others[] = {Reset::BrownOut, Reset::Crash, Reset::Soft, Reset::Other};
    for (Reset r : others) {
        QuickVerdict v = onPowerUp(2, r);
        TEST_ASSERT_FALSE(v.recovery);
        TEST_ASSERT_FALSE(v.write);
        TEST_ASSERT_EQUAL_UINT8(2, v.store);
    }
}

void test_ten_seconds_up_clears_quick()
{
    TEST_ASSERT_FALSE(quickClear(2, QUICK_MS - 1));
    TEST_ASSERT_TRUE(quickClear(2, QUICK_MS));
    TEST_ASSERT_FALSE(quickClear(0, QUICK_MS));     // nothing to write
    // Cleared after a long run: the next two quick power-ons do not reach it.
    QuickVerdict v = onPowerUp(0, Reset::PowerOn);
    v = onPowerUp(v.store, Reset::PowerOn);
    TEST_ASSERT_FALSE(v.recovery);
    // A count NVS holds past the limit (written by hand) still ends in one step.
    TEST_ASSERT_TRUE(onPowerUp(200, Reset::PowerOn).recovery);
}

// ---- the two counters together, as the board runs them -------------------------------
// A board on the host: RTC (CrashMem: garbage after a power cut), NVS (the
// quick byte, the mark; a write may fail), which image starts, and the main
// image's run as CrashGuard does it (planBoot at start, then tick: quickClear
// at QUICK_MS, onStable at STABLE_MS). Each event ends the current run.
namespace
{
    struct Board {
        CrashMem rtc;
        uint8_t  nvsQuick = 0;
        Why      mark = Why::None;
        bool     nvsFails = false;
        bool     inRecovery = false;
        uint8_t  runQuick = 0;      // this run's QuickVerdict.store
        uint32_t recoveries = 0;
        static constexpr uint32_t IMAGE = 0x1234;

        Board() { memset(&rtc, 0xA5, sizeof(rtc)); }   // first power-up: garbage

        void writeQuick(uint8_t n) { if (!nvsFails) nvsQuick = n; }

        // The chip starts after reset r: the bootloader's image, then its start.
        void start(Reset r)
        {
            if (r == Reset::PowerOn) memset(&rtc, 0x5A, sizeof(rtc));   // RTC lost
            if (inRecovery) {
                const RecoveryStart rs = onRecoveryStart(mark, r, true);
                if (!rs.toMain) return;              // stays in recovery
                mark = Why::None;                    // toMain: back to ota_0, a soft restart
                inRecovery = false;
                r = Reset::Soft;
            }
            const BootPlan p = planBoot(rtc, r, IMAGE, nvsQuick);
            runQuick = p.quick.store;
            if (p.quick.write) writeQuick(p.quick.store);
            if (p.leave) {
                mark = p.why;
                onLeave(rtc);
                inRecovery = true;
                ++recoveries;
                start(Reset::Soft);                  // the restart into recovery
            }
        }
        // The main image has been up `ms` when this run ends.
        void up(uint32_t ms)
        {
            if (inRecovery) return;
            if (quickClear(runQuick, ms)) { writeQuick(0); runQuick = 0; }
            if (ms >= STABLE_MS) onStable(rtc);
        }
        void powerCycle(uint32_t upMs) { up(upMs); start(Reset::PowerOn); }
        void crash(uint32_t upMs) { up(upMs); start(Reset::Crash); }
        void crank(uint32_t upMs) { up(upMs); start(Reset::BrownOut); }
    };
}

void test_boot_counters_together_quick_power_cycles()
{
    Board b;
    b.start(Reset::PowerOn);                        // 1
    b.powerCycle(3000);                             // 2
    TEST_ASSERT_FALSE(b.inRecovery);
    TEST_ASSERT_EQUAL_UINT8(2, b.nvsQuick);
    b.powerCycle(4000);                             // 3: recovery, as Recovery mode
    TEST_ASSERT_TRUE(b.inRecovery);
    TEST_ASSERT_TRUE(b.mark == Why::Manual);
    TEST_ASSERT_EQUAL_UINT8(0, b.nvsQuick);         // cleared before it left
    b.start(Reset::Soft);                           // a restart in recovery: stays
    TEST_ASSERT_TRUE(b.inRecovery);
    b.start(Reset::PowerOn);                        // the next power-on: main again
    TEST_ASSERT_FALSE(b.inRecovery);
    TEST_ASSERT_EQUAL_UINT8(0, b.nvsQuick);         // reached main by a soft restart: not counted
    TEST_ASSERT_EQUAL_UINT32(1, b.recoveries);
}

void test_boot_counters_together_ten_seconds_and_cranking()
{
    Board b;
    b.start(Reset::PowerOn);
    b.powerCycle(2000);                             // 2
    b.powerCycle(QUICK_MS);                         // the 2nd run lasted 10 s: cleared, this is 1
    TEST_ASSERT_EQUAL_UINT8(1, b.nvsQuick);
    b.crank(1000);                                  // brown-outs: neither count nor clear
    b.crank(1000);
    b.crank(1000);
    TEST_ASSERT_EQUAL_UINT8(1, b.nvsQuick);
    TEST_ASSERT_FALSE(b.inRecovery);
    b.powerCycle(2000);                             // 2
    TEST_ASSERT_FALSE(b.inRecovery);
    b.up(QUICK_MS);                                 // a long run clears it
    TEST_ASSERT_EQUAL_UINT8(0, b.nvsQuick);
}

void test_boot_counters_together_with_crashes()
{
    Board b;
    b.start(Reset::PowerOn);                        // quick 1
    b.crash(2000);                                  // crash 1: quick not counted
    b.crash(2000);                                  // crash 2
    TEST_ASSERT_EQUAL_UINT8(1, b.nvsQuick);
    TEST_ASSERT_FALSE(b.inRecovery);
    b.crash(2000);                                  // crash 3: the crash counter's recovery
    TEST_ASSERT_TRUE(b.inRecovery);
    TEST_ASSERT_TRUE(b.mark == Why::Crashes);       // stays, even after a power-on
    b.start(Reset::PowerOn);
    TEST_ASSERT_TRUE(b.inRecovery);
    TEST_ASSERT_EQUAL_UINT8(1, b.nvsQuick);         // untouched by the crash loop

    // A crash after the quick ones does not reach three either way: a power-on
    // wipes RTC (crash count 0), a crash is not a power-on.
    Board c;
    c.start(Reset::PowerOn);                        // quick 1
    c.powerCycle(1000);                             // quick 2
    c.crash(1000);                                  // crash 1, quick stays 2
    TEST_ASSERT_EQUAL_UINT8(2, c.nvsQuick);
    TEST_ASSERT_FALSE(c.inRecovery);
    c.powerCycle(1000);                             // quick 3: recovery (manual)
    TEST_ASSERT_TRUE(c.inRecovery);
    TEST_ASSERT_TRUE(c.mark == Why::Manual);
}

void test_boot_counters_together_nvs_write_fails()
{
    Board b;
    b.nvsFails = true;                              // NVS full or broken: never counts up
    for (int i = 0; i < 5; ++i) b.powerCycle(1000);
    TEST_ASSERT_FALSE(b.inRecovery);
    TEST_ASSERT_EQUAL_UINT8(0, b.nvsQuick);
    // The crash counter does not need NVS: three fast crashes still go.
    b.crash(1000); b.crash(1000); b.crash(1000);
    TEST_ASSERT_TRUE(b.inRecovery);
}

// The car, 2026-12-15: `crashes=1630` on a healthy 2.0.1 was the lifetime count.
// The boot line now says the crashes since this image; the lifetime stays as `all`.
void test_crash_tally_counts_since_the_image()
{
    using namespace Boot::CrashTally;
    Tally t;
    t.image = 0x1111; t.crashes = 5; t.brownouts = 9; t.all = 1630;   // the board as it came from 1.23.x
    onBoot(t, 0x2222, Kind::Clean);                                 // the new image's first boot
    TEST_ASSERT_EQUAL_UINT32(0, t.crashes);
    TEST_ASSERT_EQUAL_UINT32(0, t.brownouts);
    TEST_ASSERT_EQUAL_UINT32(1630, t.all);
    onBoot(t, 0x2222, Kind::BrownOut);                              // cranking
    onBoot(t, 0x2222, Kind::Crash);
    onBoot(t, 0x2222, Kind::Clean);
    TEST_ASSERT_EQUAL_UINT32(1, t.crashes);
    TEST_ASSERT_EQUAL_UINT32(1, t.brownouts);
    TEST_ASSERT_EQUAL_UINT32(1632, t.all);
    onBoot(t, 0x3333, Kind::Crash);                                 // an update, and it crashed at once
    TEST_ASSERT_EQUAL_UINT32(1, t.crashes);
    TEST_ASSERT_EQUAL_UINT32(0, t.brownouts);
    TEST_ASSERT_EQUAL_UINT32(1633, t.all);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_garbage_starts_clean_and_runs);
    RUN_TEST(test_three_fast_crashes_go_to_recovery);
    RUN_TEST(test_power_on_and_brownout_neither_count_nor_clear);
    RUN_TEST(test_a_minute_up_clears_and_a_later_crash_does_not_count);
    RUN_TEST(test_a_soft_restart_clears);
    RUN_TEST(test_a_new_image_starts_at_zero);
    RUN_TEST(test_reset_reasons_sort);
    RUN_TEST(test_manual_returns_to_main_at_the_next_power_on);
    RUN_TEST(test_three_quick_power_ons_go_to_recovery);
    RUN_TEST(test_only_a_power_on_counts_toward_quick);
    RUN_TEST(test_ten_seconds_up_clears_quick);
    RUN_TEST(test_boot_counters_together_quick_power_cycles);
    RUN_TEST(test_boot_counters_together_ten_seconds_and_cranking);
    RUN_TEST(test_boot_counters_together_with_crashes);
    RUN_TEST(test_boot_counters_together_nvs_write_fails);
    RUN_TEST(test_crash_tally_counts_since_the_image);
    RUN_TEST(test_crashes_and_no_mark_stay);
    RUN_TEST(test_ota_whole_transfer);
    RUN_TEST(test_ota_refusals);
    RUN_TEST(test_ota_sha_mismatch_and_bad_image_do_not_activate);
    RUN_TEST(test_ota_refuses_an_image_without_the_main_mark);
    RUN_TEST(test_ota_write_error_closes_and_timeout_closes);
    RUN_TEST(test_vector_reboot_recovery_is_state_in_recovery);
    RUN_TEST(test_vector_result_ok_for_reboot_encodes);
    RUN_TEST(test_start_main_needs_a_main);
    RUN_TEST(test_reboot_normal_and_bad);
    RUN_TEST(test_hello_ping_and_what_recovery_does_not_serve);
    RUN_TEST(test_ota_over_the_link_then_main);
    RUN_TEST(test_a_transfer_goes_on_after_a_new_hello);
    RUN_TEST(test_a_finish_that_broke_is_mended_by_the_next_transfer);
    RUN_TEST(test_a_wedged_link_under_a_transfer_leaves_the_bus);
    RUN_TEST(test_the_link_leaves_the_pages_upload_alone);
    RUN_TEST(test_recovery_resets_keep_recovery_and_why);
    RUN_TEST(test_a_recovery_hang_does_not_count_in_main);
    RUN_TEST(test_liveness_probes_and_goes_stale);
    RUN_TEST(test_liveness_resends_a_lost_probe_and_excuses_a_busy_task);
    RUN_TEST(test_a_liveness_restart_waits_for_an_open_transfer);
    RUN_TEST(test_the_ap_watch);
    RUN_TEST(test_a_deaf_link_is_seen_both_ways);
    RUN_TEST(test_a_quiet_or_slow_link_is_not_deaf);
    RUN_TEST(test_ota_timeout_counts_from_the_last_chunk);
    return UNITY_END();
}
