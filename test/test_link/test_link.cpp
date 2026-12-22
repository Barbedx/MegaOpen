#include "../../src/link/UsbStd.h"
#include <unity.h>
#include <stdio.h>
#include <string.h>
#include <string>
#include <vector>
#include "link/LinkFrame.h"
#include "link/UsbFifo.h"
#include "utils/FlashGate.h"
#include "app/Blackbox.h"

// The USB link's frames (docs/design/usb-link.md): what the app and the board
// both have to agree on byte for byte.

using namespace Link;

namespace
{
    struct Got { uint8_t type, flags; uint16_t chan; std::string payload; };
    std::vector<Got> g_got;
    void onFrame(const Frame& f, void*)
    {
        g_got.push_back(Got{f.type, f.flags, f.chan, std::string((const char*)f.payload, f.len)});
    }
    std::vector<uint8_t> frame(uint8_t type, uint8_t flags, uint16_t chan, const std::string& p)
    {
        std::vector<uint8_t> out(MAX_FRAME);
        out.resize(encode(type, flags, chan, (const uint8_t*)p.data(), p.size(), out.data()));
        return out;
    }
}

void setUp() { g_got.clear(); }
void tearDown() {}

void test_crc_check_value()
{
    // CRC-16/CCITT-FALSE's check value: "123456789" -> 0x29B1.
    TEST_ASSERT_EQUAL_HEX16(0x29B1, crc16((const uint8_t*)"123456789", 9));
}

void test_encode_layout()
{
    const std::vector<uint8_t> f = frame(HTTP_REQ, FIN, 0x0102, "GET");
    TEST_ASSERT_EQUAL(HEAD + 3 + 2, f.size());
    const uint8_t head[] = {0x4D, 0x4F, 0x10, 0x01, 0x02, 0x01, 0x03, 0x00, 'G', 'E', 'T'};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(head, f.data(), sizeof(head));
    const uint16_t c = crc16(f.data() + 2, HEAD - 2 + 3);
    TEST_ASSERT_EQUAL_HEX8((uint8_t)c, f[11]);
    TEST_ASSERT_EQUAL_HEX8((uint8_t)(c >> 8), f[12]);
}

void test_too_long_is_refused()
{
    std::vector<uint8_t> out(MAX_FRAME + 10);
    std::vector<uint8_t> p(MAX_PAYLOAD + 1, 'x');
    TEST_ASSERT_EQUAL(0, encode(EVENT, 0, 0, p.data(), p.size(), out.data()));
    TEST_ASSERT_EQUAL(MAX_FRAME, encode(EVENT, 0, 0, p.data(), MAX_PAYLOAD, out.data()));
}

void test_round_trip_byte_by_byte()
{
    Parser p;
    std::vector<uint8_t> s = frame(HELLO, 0, 0, "{\"app\":\"1.6.0\"}");
    const std::vector<uint8_t> b = frame(PING, 0, 7, "");
    s.insert(s.end(), b.begin(), b.end());
    for (uint8_t c : s) p.feed(&c, 1, onFrame, nullptr);
    TEST_ASSERT_EQUAL(2, g_got.size());
    TEST_ASSERT_EQUAL_HEX8(HELLO, g_got[0].type);
    TEST_ASSERT_EQUAL_STRING("{\"app\":\"1.6.0\"}", g_got[0].payload.c_str());
    TEST_ASSERT_EQUAL_HEX8(PING, g_got[1].type);
    TEST_ASSERT_EQUAL(7, g_got[1].chan);
    TEST_ASSERT_EQUAL(0, g_got[1].payload.size());
    TEST_ASSERT_EQUAL(0, p.bad());
}

void test_full_payload_in_one_feed()
{
    Parser p;
    const std::string big(MAX_PAYLOAD, 'z');
    std::vector<uint8_t> s = frame(HTTP_RESP, FIN, 1, big);
    const std::vector<uint8_t> b = frame(HTTP_RESP, 0, 2, "tail");
    s.insert(s.end(), b.begin(), b.end());
    p.feed(s.data(), s.size(), onFrame, nullptr);
    TEST_ASSERT_EQUAL(2, g_got.size());
    TEST_ASSERT_EQUAL(MAX_PAYLOAD, g_got[0].payload.size());
    TEST_ASSERT_EQUAL(FIN, g_got[0].flags);
    TEST_ASSERT_EQUAL_STRING("tail", g_got[1].payload.c_str());
}

void test_garbage_and_bad_crc_resync()
{
    Parser p;
    std::vector<uint8_t> s = {0x00, 0x4D, 0x11, 0x4D};          // noise, a lone 'M'
    std::vector<uint8_t> bad = frame(EVENT, 0, 0, "lost");
    bad[HEAD] ^= 0xFF;                                         // payload hit: CRC fails
    s.insert(s.end(), bad.begin(), bad.end());
    const std::vector<uint8_t> good = frame(EVENT, 0, 0, "kept");
    s.insert(s.end(), good.begin(), good.end());
    p.feed(s.data(), s.size(), onFrame, nullptr);
    TEST_ASSERT_EQUAL(1, g_got.size());
    TEST_ASSERT_EQUAL_STRING("kept", g_got[0].payload.c_str());
    TEST_ASSERT_TRUE(p.bad() > 0);
}

void test_cut_frame_then_new_one()
{
    // A replug: half a frame, then a whole one. Only the half is lost.
    Parser p;
    const std::vector<uint8_t> a = frame(HTTP_RESP, 0, 1, std::string(300, 'a'));
    std::vector<uint8_t> s(a.begin(), a.begin() + 100);
    const std::vector<uint8_t> b = frame(PONG, 0, 0, "ok");
    s.insert(s.end(), b.begin(), b.end());
    p.feed(s.data(), s.size(), onFrame, nullptr);
    // At once: the half frame's length (300) does not hold the PONG behind it
    // until 300 bytes have come (on a quiet link, a minute of pings).
    TEST_ASSERT_EQUAL(1, g_got.size());
    TEST_ASSERT_EQUAL_HEX8(PONG, g_got[0].type);
    TEST_ASSERT_TRUE(p.bad() > 0);
    // And the stream goes on normally after it.
    const std::vector<uint8_t> c = frame(EVENT, 0, 0, "next");
    p.feed(c.data(), c.size(), onFrame, nullptr);
    TEST_ASSERT_EQUAL(2, g_got.size());
    TEST_ASSERT_EQUAL_STRING("next", g_got[1].payload.c_str());
}

void test_long_frame_in_pieces_is_not_cut()
{
    // A whole frame's own payload arriving in pieces must not be mistaken for
    // a cut one: nothing valid follows it yet.
    Parser p;
    const std::vector<uint8_t> a = frame(HTTP_RESP, 0, 1, std::string(1000, 'q'));
    for (size_t i = 0; i < a.size(); i += 64) {
        const size_t n = a.size() - i < 64 ? a.size() - i : 64;
        p.feed(a.data() + i, n, onFrame, nullptr);
    }
    TEST_ASSERT_EQUAL(1, g_got.size());
    TEST_ASSERT_EQUAL(1000, g_got[0].payload.size());
    TEST_ASSERT_EQUAL(0, p.bad());
}

void test_oversize_length_is_garbage()
{
    Parser p;
    std::vector<uint8_t> s = {0x4D, 0x4F, 0x90, 0x00, 0x01, 0x00, 0xFF, 0xFF};   // len 65535
    const std::vector<uint8_t> good = frame(PONG, 0, 0, "");
    s.insert(s.end(), good.begin(), good.end());
    p.feed(s.data(), s.size(), onFrame, nullptr);
    TEST_ASSERT_EQUAL(1, g_got.size());
}

void test_usb_filler_on_packet_boundaries()
{
    // Frames of 64/128/192 B end on a full packet: one filler byte each.
    for (size_t n : {size_t(64), size_t(128), size_t(192), size_t(1024)}) {
        TEST_ASSERT_EQUAL(1, usbFiller(n));
        TEST_ASSERT_TRUE((n + usbFiller(n)) % USB_PACKET != 0);
    }
    // Every other length is untouched.
    for (size_t n = 1; n <= MAX_FRAME; ++n)
        if (n % USB_PACKET) TEST_ASSERT_EQUAL(0, usbFiller(n));
    TEST_ASSERT_EQUAL(0, usbFiller(0));
}

void test_hello_ack_never_ends_on_a_packet()
{
    // The car's HELLO_ACK (boot 291): 8 + 118 + 2 = 128 B with a 5-digit
    // upMs, every name length up to a packet: never a full last packet.
    bool sawBoundary = false;
    std::string up = "1";
    for (int digits = 1; digits <= 10; ++digits, up += "0") {
        for (size_t k = 0; k <= USB_PACKET; ++k) {
            const std::string p = std::string("{\"proto\":1,\"fw\":\"1.11.0\",\"build\":\"38249bd\",\"name\":\"")
                                  + std::string(k, 'X') + "\",\"chans\":2,\"upMs\":" + up + ",\"via\":\"usb\"}";
            const size_t n = frame(HELLO_ACK, FIN, 0, p).size();
            if (n % USB_PACKET == 0) sawBoundary = true;
            TEST_ASSERT_TRUE((n + usbFiller(n)) % USB_PACKET != 0);
        }
    }
    TEST_ASSERT_TRUE(sawBoundary);   // the case the filler is for did come up
}

void test_board_name_is_a_copy()
{
    // setup() builds the name in a stack buffer and returns: the session's
    // HELLO_ACK name must not follow what later reuses that stack.
    BoardName n;
    {
        char buf[40];
        snprintf(buf, sizeof(buf), "%s-%04X", "MegaOpen", 0x4580);
        n.set(buf);
        memset(buf, 0xA5, sizeof(buf));   // the stack reused
    }
    TEST_ASSERT_EQUAL_STRING("MegaOpen-4580", n.c_str());
    // Too long: cut, terminated; null: empty.
    const std::string longName(100, 'Q');
    n.set(longName.c_str());
    TEST_ASSERT_EQUAL_UINT32(BoardName::CAP - 1, strlen(n.c_str()));
    n.set(nullptr);
    TEST_ASSERT_EQUAL_STRING("", n.c_str());
}

// mo-4580, 2.0.0 main, read at mount (the `[usb] IN FIFOs` line): GRXFSIZ 52
// words; DIEPTXF1 set by the driver, DIEPTXF2 (the CDC console's EP 0x84
// sends from FIFO 2) left at its power-on 0x01000300: 256 words from word
// 0x300, past the 256-word RAM; while the console was read the link's IN
// died and OUT/SETUP broke.
void test_usb_in_fifos_as_the_board_had_them_overlap()
{
    const uint32_t rx = 0x44 - UsbFifo::EP0_WORDS;   // FIFO 1 starts right after FIFO 0
    const uint32_t board[4] = {0x002F0044, 0x01000300, 0x01000400, 0x002F0073};
    TEST_ASSERT_FALSE(UsbFifo::clear(board, rx, 2));   // outside the FIFO RAM
    TEST_ASSERT_FALSE(UsbFifo::clear(board, rx, 3));
    uint32_t fixed[4];
    for (uint8_t f = 1; f <= 4; ++f) fixed[f - 1] = UsbFifo::want(rx, f);
    const uint32_t after[4] = {0x002F0044, 0x002F0073, 0x002F00A2, 0x002F00D1};   // the board's line after the fix
    TEST_ASSERT_EQUAL_HEX32_ARRAY(after, fixed, 4);
    for (uint8_t f = 1; f <= 4; ++f) TEST_ASSERT_TRUE(UsbFifo::clear(fixed, rx, f));
    TEST_ASSERT_EQUAL_HEX32(board[0], fixed[0]);   // FIFO 1 was right: kept
    TEST_ASSERT_EQUAL_HEX32(0u, UsbFifo::want(250, 1));   // no room: nothing written
}

// Main restarted 200 ms after REBOOT's RESULT was queued, sent or not: the
// tool saw no RESULT in 5 s (bench 2026-12-15, mo-8428, main up 42 s).
// The link's wrap of tud_vendor_control_xfer_cb takes only the standard
// requests to an endpoint; ClearFeature(HALT) to the link's endpoint resets
// its toggle. Vendor requests (WebUSB 0xC0/1, MS OS 2.0 0xC0/2) and the
// standard requests to the interface (Get/SetInterface, 0x81/0x01) go on to
// the core: usbd answers SetInterface itself only when the class says no.
void test_the_wrap_takes_only_endpoint_requests()
{
    TEST_ASSERT_TRUE(UsbStd::endpointStd(0x02));          // OUT, standard, endpoint
    TEST_ASSERT_TRUE(UsbStd::endpointStd(0x82));          // GET_STATUS(endpoint)
    TEST_ASSERT_FALSE(UsbStd::endpointStd(0xC0));         // vendor, device: WebUSB / MS OS 2.0
    TEST_ASSERT_FALSE(UsbStd::endpointStd(0xC1));         // vendor, interface
    TEST_ASSERT_FALSE(UsbStd::endpointStd(0x01));         // standard, interface (SetInterface)
    TEST_ASSERT_FALSE(UsbStd::endpointStd(0x81));         // GetInterface
    TEST_ASSERT_FALSE(UsbStd::endpointStd(0x00));         // standard, device
    TEST_ASSERT_TRUE(UsbStd::clearHalt(0x02, 1, 0, 0x01, 1));
    TEST_ASSERT_TRUE(UsbStd::clearHalt(0x02, 1, 0, 0x81, 1));
    TEST_ASSERT_FALSE(UsbStd::clearHalt(0x02, 1, 0, 0x02, 1));   // another endpoint
    TEST_ASSERT_FALSE(UsbStd::clearHalt(0x02, 3, 0, 0x01, 1));   // SetFeature(HALT)
    TEST_ASSERT_FALSE(UsbStd::clearHalt(0x02, 1, 1, 0x01, 1));   // another feature
    TEST_ASSERT_FALSE(UsbStd::clearHalt(0xC0, 1, 0, 0x01, 1));   // WebUSB's bRequest 1
    TEST_ASSERT_FALSE(UsbStd::clearHalt(0x02, 1, 0, 0x00, 0));   // EP0 is not ours
}

void test_a_restart_waits_for_its_result()
{
    using namespace Link;
    const uint32_t at = 5000;
    TEST_ASSERT_FALSE(rebootDue(at + REBOOT_MIN_MS - 1, at, true));
    TEST_ASSERT_TRUE(rebootDue(at + REBOOT_MIN_MS, at, true));
    // Not out yet: waits past the old 200 ms, up to REBOOT_MAX_MS.
    TEST_ASSERT_FALSE(rebootDue(at + 200, at, false));
    TEST_ASSERT_FALSE(rebootDue(at + REBOOT_MAX_MS - 1, at, false));
    TEST_ASSERT_TRUE(rebootDue(at + REBOOT_MAX_MS, at, false));
    // Over the millis() wrap.
    TEST_ASSERT_TRUE(rebootDue(100, 0xFFFFFF00u, true));
    TEST_ASSERT_FALSE(rebootDue(100, 0xFFFFFF00u, false));
    // A pass's `now` a millisecond older than the answer it stamped: not due
    // (it read as 4294967295 ms and restarted before the RESULT left).
    TEST_ASSERT_FALSE(rebootDue(at - 1, at, false));
    TEST_ASSERT_FALSE(rebootDue(at - 1, at, true));
}

void test_the_flash_waits_for_a_quiet_link()
{
    FlashGate::Quiet q;
    TEST_ASSERT_TRUE(q.open(0));                       // no app yet
    q.moved(1000);
    TEST_ASSERT_FALSE(q.open(999));                    // stamped after the caller read its clock
    TEST_ASSERT_FALSE(q.open(1000 + q.QUIET_MS - 1));
    TEST_ASSERT_TRUE(q.open(1000 + q.QUIET_MS));
    // The link never quiet: a writer whose limit ran out writes, and its next ones follow.
    q.moved(2000);
    q.forced(2000);
    q.moved(2100);
    TEST_ASSERT_TRUE(q.open(2100));
    q.moved(2000 + q.GRACE_MS);
    TEST_ASSERT_FALSE(q.open(2000 + q.GRACE_MS));
    // Over the millis() wrap.
    FlashGate::Quiet w;
    w.moved(0xFFFFFFF8u);
    TEST_ASSERT_FALSE(w.open(4));
    TEST_ASSERT_TRUE(w.open(q.QUIET_MS));
}

// Gate::wait() against a link that moves bytes every g_every ms (0: silent)
// until g_until, on the test's own clock.
namespace
{
    uint32_t g_now, g_every, g_until;
    FlashGate::Gate* g_gate;
    uint32_t gateClock() { return g_now; }
    void gateNap(uint32_t ms)
    {
        while (ms--) {
            ++g_now;
            if (g_every && g_now < g_until && g_now % g_every == 0) g_gate->moved();
        }
    }
    void traffic(FlashGate::Gate& g, uint32_t every, uint32_t until)
    {
        g_gate = &g; g_now = 1000; g_every = every; g_until = until;
        if (every) g.moved();
    }
}

void test_a_flash_wait_ends_with_the_traffic_or_at_its_limit()
{
    using namespace FlashGate;
    {   // Nothing on the link: at once, not counted.
        Gate g(gateClock, gateNap);
        traffic(g, 0, 0);
        uint32_t took = 99;
        TEST_ASSERT_TRUE(g.wait(SAVE_MS, &took));
        TEST_ASSERT_EQUAL_UINT32(0, took);
        TEST_ASSERT_EQUAL_UINT32(1000, g_now);
        TEST_ASSERT_EQUAL_UINT32(0, g.stats().waited);
    }
    {   // Traffic for 300 ms: QUIET_MS after its last byte, no force.
        Gate g(gateClock, gateNap);
        traffic(g, 10, 1300);
        uint32_t took = 0;
        TEST_ASSERT_TRUE(g.wait(SAVE_MS, &took));
        TEST_ASSERT_UINT32_WITHIN(Gate::STEP_MS, 290 + Quiet::QUIET_MS, took);
        TEST_ASSERT_EQUAL_UINT32(1, g.stats().waited);
        TEST_ASSERT_EQUAL_UINT32(0, g.stats().forced);
        TEST_ASSERT_EQUAL_UINT32(took, g.stats().maxMs);
    }
    {   // Traffic with no end: the limit, and the next write follows at once.
        Gate g(gateClock, gateNap);
        traffic(g, 10, 0xFFFFFFFF);
        TEST_ASSERT_FALSE(g.wait(SAVE_MS));
        TEST_ASSERT_EQUAL_UINT32(1000 + SAVE_MS, g_now);
        TEST_ASSERT_TRUE(g.wait(SAVE_MS));
        TEST_ASSERT_EQUAL_UINT32(1000 + SAVE_MS, g_now);
        TEST_ASSERT_EQUAL_UINT32(1, g.stats().forced);
        TEST_ASSERT_EQUAL_UINT32(SAVE_MS, g.stats().maxMs);
        // The grace is short: a later write waits again.
        gateNap(Quiet::GRACE_MS);
        TEST_ASSERT_FALSE(g.wait(PAGE_MS));
        TEST_ASSERT_EQUAL_UINT32(2, g.stats().forced);
    }
    {   // Across the millis() wrap.
        Gate g(gateClock, gateNap);
        traffic(g, 10, 0xFFFFFFFF);
        g_now = 0xFFFFFF00u;
        g.moved();
        TEST_ASSERT_FALSE(g.wait(SAVE_MS));
        TEST_ASSERT_EQUAL_UINT32(0xFFFFFF00u + SAVE_MS, g_now);
    }
}

// The blackbox's own limits (src/app/Blackbox.h), page after page as its task writes.
void test_a_dump_waits_its_total_and_then_goes_on()
{
    using namespace FlashGate;
    using namespace App::Blackbox;
    Gate g(gateClock, gateNap);
    traffic(g, 10, 0xFFFFFFFF);
    Hold h;
    h.begin();
    for (int page = 0; page < 5000; ++page) {
        h.wait(g, PAGE_MS, DUMP_HOLD_MS);
        gateNap(PAGE_GAP_MS);
    }
    TEST_ASSERT_EQUAL_UINT32(DUMP_HOLD_MS, h.heldMs());
    // All the time it took: the pages' gaps and the hold, nothing else.
    TEST_ASSERT_EQUAL_UINT32(1000 + 5000 * PAGE_GAP_MS + DUMP_HOLD_MS, g_now);
    // The next dump has its own total; a silent link costs it nothing.
    g_every = 0;
    gateNap(Quiet::QUIET_MS);
    h.begin();
    h.wait(g, PAGE_MS, DUMP_HOLD_MS);
    TEST_ASSERT_EQUAL_UINT32(0, h.heldMs());
}

void test_an_erase_is_put_off_a_few_times_only()
{
    using namespace FlashGate;
    using namespace App::Blackbox;
    Gate g(gateClock, gateNap);
    traffic(g, 10, 0xFFFFFFFF);
    PutOff p;
    for (int sector = 0; sector < 3; ++sector) {
        for (int i = 1; i < ERASE_PUT_OFF; ++i) {
            TEST_ASSERT_FALSE(p.go(g, PAGE_MS, ERASE_PUT_OFF));
            gateNap(ERASE_GAP_MS);
        }
        TEST_ASSERT_TRUE(p.go(g, PAGE_MS, ERASE_PUT_OFF));
        gateNap(ERASE_GAP_MS);
    }
    // Quiet: at once.
    g_every = 0;
    gateNap(Quiet::QUIET_MS);
    const uint32_t t0 = g_now;
    TEST_ASSERT_TRUE(p.go(g, PAGE_MS, ERASE_PUT_OFF));
    TEST_ASSERT_EQUAL_UINT32(t0, g_now);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_crc_check_value);
    RUN_TEST(test_encode_layout);
    RUN_TEST(test_too_long_is_refused);
    RUN_TEST(test_round_trip_byte_by_byte);
    RUN_TEST(test_full_payload_in_one_feed);
    RUN_TEST(test_garbage_and_bad_crc_resync);
    RUN_TEST(test_cut_frame_then_new_one);
    RUN_TEST(test_oversize_length_is_garbage);
    RUN_TEST(test_long_frame_in_pieces_is_not_cut);
    RUN_TEST(test_usb_filler_on_packet_boundaries);
    RUN_TEST(test_hello_ack_never_ends_on_a_packet);
    RUN_TEST(test_board_name_is_a_copy);
    RUN_TEST(test_usb_in_fifos_as_the_board_had_them_overlap);
    RUN_TEST(test_a_restart_waits_for_its_result);
    RUN_TEST(test_the_flash_waits_for_a_quiet_link);
    RUN_TEST(test_a_flash_wait_ends_with_the_traffic_or_at_its_limit);
    RUN_TEST(test_a_dump_waits_its_total_and_then_goes_on);
    RUN_TEST(test_an_erase_is_put_off_a_few_times_only);
    RUN_TEST(test_the_wrap_takes_only_endpoint_requests);
    return UNITY_END();
}
