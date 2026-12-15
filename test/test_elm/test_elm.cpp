#include <unity.h>
#include <string.h>
#include <string>
#include <vector>
#include "diag/ElmEngine.h"

// The ELM327 emulation (src/diag/ElmEngine.h): the text the apps read, for
// the command sequences RenScan / pyren (CAF0) and Car Scanner (CAF1) send.

using namespace Diag::Elm;

namespace
{
    std::string g_out;
    struct Call { uint32_t tx; std::vector<uint8_t> req; uint32_t timeoutMs; };
    std::vector<Call> g_calls;
    St g_st = St::Ok;
    std::vector<uint8_t> g_reply;
    uint32_t g_rid = 0;

    void wr(const char* s, size_t n, void*) { g_out.append(s, n); }
    St ex(uint32_t tx, const uint8_t* req, uint16_t n, uint32_t timeoutMs, uint8_t* reply, uint16_t cap,
          uint16_t& len, uint32_t& rid, void*)
    {
        g_calls.push_back(Call{tx, std::vector<uint8_t>(req, req + n), timeoutMs});
        len = (uint16_t)(g_reply.size() < cap ? g_reply.size() : cap);
        memcpy(reply, g_reply.data(), len);
        rid = g_rid;
        return g_st;
    }
    uint16_t volts(void*) { return 1386; }

    uint8_t g_rb[4095], g_pb[4095];

    std::string run(Engine& e, const char* cmd)
    {
        g_out.clear();
        e.command(cmd);
        return g_out;
    }
    // RenScan's setup: echo off and the rest, as link.ts sends it.
    void renscan(Engine& e)
    {
        for (const char* c : {"ATWS", "ATE0", "ATS0", "ATH0", "ATL0", "ATAL", "ATCAF0", "ATCFC1"}) run(e, c);
    }
}

void setUp()
{
    g_out.clear();
    g_calls.clear();
    g_st = St::Ok;
    g_reply.clear();
    g_rid = 0;
}
void tearDown() {}

void test_reset_and_identity()
{
    Engine e(ex, wr, volts, nullptr, g_rb, g_pb, sizeof(g_rb));
    TEST_ASSERT_EQUAL_STRING("ATZ\r\rELM327 v1.5\r\r>", run(e, "ATZ").c_str());
    TEST_ASSERT_EQUAL_STRING("ATE0\rOK\r\r>", run(e, "ATE0").c_str());   // the echo of ATE0 itself
    TEST_ASSERT_EQUAL_STRING("ELM327 v1.5\r\r>", run(e, "ATI").c_str());
    TEST_ASSERT_EQUAL_STRING("13.8V\r\r>", run(e, "AT RV").c_str());
    TEST_ASSERT_EQUAL_STRING("OK\r\n\r\n>", run(e, "atl1").c_str());   // the new line ends at once
    TEST_ASSERT_EQUAL_STRING("OK\r\n\r\n>", run(e, "ATS0").c_str());
    TEST_ASSERT_EQUAL_STRING("?\r\n\r\n>", run(e, "STDI").c_str());
    TEST_ASSERT_EQUAL_STRING("?\r\n\r\n>", run(e, "ATMA").c_str());     // no monitor for apps
    TEST_ASSERT_EQUAL_STRING("OK\r\r>", run(e, "ATD").c_str());
    TEST_ASSERT_TRUE(e.caf());
    TEST_ASSERT_EQUAL_HEX32(0x7DF, e.header());
}

void test_protocols()
{
    Engine e(ex, wr, nullptr, nullptr, g_rb, g_pb, sizeof(g_rb));
    run(e, "ATE0");
    TEST_ASSERT_EQUAL_STRING("OK\r\r>", run(e, "ATSP6").c_str());
    TEST_ASSERT_EQUAL_STRING("6\r\r>", run(e, "ATDPN").c_str());
    TEST_ASSERT_EQUAL_STRING("OK\r\r>", run(e, "ATSP A6").c_str());
    TEST_ASSERT_EQUAL_STRING("A6\r\r>", run(e, "ATDPN").c_str());
    TEST_ASSERT_EQUAL_STRING("?\r\r>", run(e, "ATSP4").c_str());       // K-line: no
    TEST_ASSERT_EQUAL_STRING("?\r\r>", run(e, "ATSP7").c_str());       // 29-bit: no
    TEST_ASSERT_EQUAL_STRING("?\r\r>", run(e, "ATSH18DAF110").c_str());
    TEST_ASSERT_EQUAL_STRING("?\r\r>", run(e, "ATSI").c_str());
    // 250k: accepted, and its requests answer CAN ERROR (RenScan falls back).
    TEST_ASSERT_EQUAL_STRING("OK\r\r>", run(e, "ATSP8").c_str());
    TEST_ASSERT_EQUAL_STRING("CAN ERROR\r\r>", run(e, "0210C0").c_str());
    TEST_ASSERT_EQUAL(0, g_calls.size());
    run(e, "ATSP6");
    TEST_ASSERT_EQUAL_STRING("OK\r\r>", run(e, "ATST FF").c_str());
    TEST_ASSERT_EQUAL_UINT32(1020, e.timeoutMs());
}

void test_renscan_caf0_single_frames()
{
    Engine e(ex, wr, nullptr, nullptr, g_rb, g_pb, sizeof(g_rb));
    renscan(e);
    for (const char* c : {"ATSH745", "ATFCSH745", "ATFCSD300000", "ATFCSM1", "ATSTFF", "ATAT0", "ATSP6", "ATAT1", "ATCRA765"})
        TEST_ASSERT_EQUAL_STRING("OK\r\r>", run(e, c).c_str());
    g_reply = {0x50, 0xC0};
    g_rid = 0x765;
    TEST_ASSERT_EQUAL_STRING("0250C0\r\r>", run(e, "0210C0").c_str());
    TEST_ASSERT_EQUAL(1, g_calls.size());
    TEST_ASSERT_EQUAL_HEX32(0x745, g_calls[0].tx);
    TEST_ASSERT_EQUAL(2, g_calls[0].req.size());          // the PCI is the engine's business
    TEST_ASSERT_EQUAL_HEX8(0x10, g_calls[0].req[0]);
    TEST_ASSERT_EQUAL_UINT32(1020, g_calls[0].timeoutMs);
    // A 20-byte reply: first frame + 2 consecutive, as the ECU sent them.
    g_reply.clear();
    g_reply.push_back(0x61);
    g_reply.push_back(0x14);
    for (uint8_t i = 0; i < 18; ++i) g_reply.push_back(i);
    TEST_ASSERT_EQUAL_STRING("1014611400010203\r210405060708090A\r220B0C0D0E0F1011\r\r>", run(e, "022114").c_str());
}

void test_renscan_caf0_multi_frame_request_goes_whole()
{
    Engine e(ex, wr, nullptr, nullptr, g_rb, g_pb, sizeof(g_rb));
    renscan(e);
    run(e, "ATSH7E0");
    // 2E F1 90 + 17 VIN bytes = 20: FF + 2 CFs from the app.
    TEST_ASSERT_EQUAL_STRING("300000\r\r>", run(e, "10142EF190565346").c_str());
    TEST_ASSERT_EQUAL(0, g_calls.size());
    TEST_ASSERT_EQUAL_STRING("NO DATA\r\r>", run(e, "214D303030303030").c_str());
    TEST_ASSERT_EQUAL(0, g_calls.size());
    g_reply = {0x6E, 0xF1, 0x90};
    g_rid = 0x7E8;
    TEST_ASSERT_EQUAL_STRING("036EF190\r\r>", run(e, "2231323334353637").c_str());
    TEST_ASSERT_EQUAL(1, g_calls.size());
    TEST_ASSERT_EQUAL(20, g_calls[0].req.size());
    TEST_ASSERT_EQUAL_HEX8(0x2E, g_calls[0].req[0]);
    TEST_ASSERT_EQUAL_HEX8(0x37, g_calls[0].req[19]);
    // A consecutive frame out of order drops the request.
    run(e, "10142EF190565346");
    TEST_ASSERT_EQUAL_STRING("NO DATA\r\r>", run(e, "224D303030303030").c_str());
    TEST_ASSERT_EQUAL_STRING("NO DATA\r\r>", run(e, "214D303030303030").c_str());
    TEST_ASSERT_EQUAL(1, g_calls.size());
}

void test_refusals_read_as_the_ecu()
{
    Engine e(ex, wr, nullptr, nullptr, g_rb, g_pb, sizeof(g_rb));
    renscan(e);
    run(e, "ATSH7E0");
    g_st = St::Refused;
    TEST_ASSERT_EQUAL_STRING("037F1422\r\r>", run(e, "0314FF00").c_str());
    g_st = St::NoEcu;
    TEST_ASSERT_EQUAL_STRING("NO DATA\r\r>", run(e, "022180").c_str());
    g_st = St::Timeout;
    TEST_ASSERT_EQUAL_STRING("NO DATA\r\r>", run(e, "022180").c_str());
    g_st = St::BusError;
    TEST_ASSERT_EQUAL_STRING("CAN ERROR\r\r>", run(e, "022180").c_str());
    g_st = St::Busy;
    TEST_ASSERT_EQUAL_STRING("BUS BUSY\r\r>", run(e, "022180").c_str());
    g_st = St::Negative;
    g_reply = {0x7F, 0x21, 0x12};
    TEST_ASSERT_EQUAL_STRING("037F2112\r\r>", run(e, "022180").c_str());
}

void test_car_scanner_caf1()
{
    Engine e(ex, wr, nullptr, nullptr, g_rb, g_pb, sizeof(g_rb));
    for (const char* c : {"ATZ", "ATE0", "ATL0", "ATS1", "ATH0", "ATSP0"}) run(e, c);
    g_reply = {0x41, 0x00, 0xBE, 0x1F, 0xB8, 0x10};
    g_rid = 0x7E8;
    TEST_ASSERT_EQUAL_STRING("41 00 BE 1F B8 10\r\r>", run(e, "0100").c_str());
    TEST_ASSERT_EQUAL_HEX32(0x7DF, g_calls[0].tx);
    TEST_ASSERT_EQUAL(2, g_calls[0].req.size());
    // "responses expected" digit: dropped.
    run(e, "01001");
    TEST_ASSERT_EQUAL(2, g_calls[1].req.size());
    // The VIN: ELM's multi-line form.
    g_reply = {0x49, 0x02, 0x01, 'V', 'F', '1', 'B', 'M', '0', 'C', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9'};
    TEST_ASSERT_EQUAL_STRING("014\r0: 49 02 01 56 46 31\r1: 42 4D 30 43 30 31 32\r2: 33 34 35 36 37 38 39\r\r>",
                             run(e, "0902").c_str());
    // Headers on: raw frames with the id.
    run(e, "ATH1");
    g_reply = {0x41, 0x0C, 0x0B, 0xB8};
    TEST_ASSERT_EQUAL_STRING("7E8 04 41 0C 0B B8\r\r>", run(e, "010C").c_str());
    // Over 7 bytes is no CAF1 request for an ELM.
    TEST_ASSERT_EQUAL_STRING("?\r\r>", run(e, "2E F1 90 01 02 03 04 05").c_str());
    TEST_ASSERT_EQUAL_STRING("?\r\r>", run(e, "HELLO").c_str());
}

void test_empty_line_repeats()
{
    Engine e(ex, wr, nullptr, nullptr, g_rb, g_pb, sizeof(g_rb));
    run(e, "ATE0");
    g_reply = {0x41, 0x0D, 0x00};
    run(e, "010D");
    TEST_ASSERT_EQUAL_STRING("41 0D 00\r\r>", run(e, "").c_str());
    TEST_ASSERT_EQUAL(2, g_calls.size());
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_reset_and_identity);
    RUN_TEST(test_protocols);
    RUN_TEST(test_renscan_caf0_single_frames);
    RUN_TEST(test_renscan_caf0_multi_frame_request_goes_whole);
    RUN_TEST(test_refusals_read_as_the_ecu);
    RUN_TEST(test_car_scanner_caf1);
    RUN_TEST(test_empty_line_repeats);
    return UNITY_END();
}
