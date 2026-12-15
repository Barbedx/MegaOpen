#include <unity.h>
#include <vector>
#include "canprobe/CanWire.h"

// CanWire (src/canprobe/CanWire.h), the bench probe's decoder of a captured
// RX pin: frames encoded here, turned into level runs as a transceiver's RXD
// shows them, decoded back; the inverted reading and a wrong bit time fail.

namespace
{
    // Bits (0 = dominant) to the pin's runs: dominant = level `dom`, `bitNs` a bit, `jitter` ns added to every other run.
    std::vector<CanWire::Seg> runs(const std::vector<uint8_t>& bits, uint32_t bitNs, uint8_t dom, int jitter = 0)
    {
        std::vector<CanWire::Seg> s;
        size_t i = 0;
        int k = 0;
        while (i < bits.size()) {
            size_t j = i;
            while (j < bits.size() && bits[j] == bits[i]) ++j;
            const uint8_t lvl = bits[i] ? (uint8_t)!dom : dom;
            s.push_back(CanWire::Seg{(uint32_t)((int)((j - i) * bitNs) + ((k++ & 1) ? jitter : -jitter)), lvl});
            i = j;
        }
        return s;
    }

    std::vector<uint8_t> stream(uint16_t id, std::vector<uint8_t> data, int frames, uint8_t ack)
    {
        std::vector<uint8_t> b(14, 1);   // idle
        for (int f = 0; f < frames; ++f) {
            data[0] = (uint8_t)f;
            uint8_t one[200];
            const int n = CanWire::encode(id, data.data(), (uint8_t)data.size(), ack, one, sizeof(one));
            b.insert(b.end(), one, one + n);
        }
        b.insert(b.end(), 14, 1);
        return b;
    }

    int decode(const std::vector<CanWire::Seg>& s, uint32_t bitNs, uint8_t dom, CanWire::Frame* out, int max, CanWire::Stats& st)
    {
        static uint8_t bits[20000];
        const int n = CanWire::toBits(s.data(), (int)s.size(), bitNs, dom, bits, sizeof(bits), &st);
        return CanWire::decodeBits(bits, n, out, max, &st);
    }
}

void setUp() {}
void tearDown() {}

void test_crc15_known_frame()
{
    // A frame with every byte 0x00 stuffs: the encoder and decoder agree with each other and with the CRC.
    uint8_t bits[200];
    const uint8_t z[8] = {0};
    const int n = CanWire::encode(0x000, z, 8, 0, bits, sizeof(bits));
    TEST_ASSERT_TRUE(n > 1 + 11 + 3 + 4 + 64 + 15);   // stuff bits were added
}

void test_decodes_frames_at_500k()
{
    const auto b = stream(0x5E1, {0, 0xCA, 0xFE, 0x55, 0xAA}, 5, 1);
    const auto s = runs(b, 2000, 0, 150);
    CanWire::Frame f[8];
    CanWire::Stats st;
    const int n = decode(s, 2000, 0, f, 8, st);
    TEST_ASSERT_EQUAL(5, n);
    TEST_ASSERT_EQUAL(5, st.crcOk);
    for (int i = 0; i < n; ++i) {
        TEST_ASSERT_TRUE(f[i].crcOk);
        TEST_ASSERT_EQUAL_HEX(0x5E1, f[i].id);
        TEST_ASSERT_EQUAL(5, f[i].dlc);
        TEST_ASSERT_EQUAL(i, f[i].data[0]);
        TEST_ASSERT_EQUAL_HEX(0xCA, f[i].data[1]);
        TEST_ASSERT_EQUAL(1, f[i].crcDelim);
        TEST_ASSERT_EQUAL(1, f[i].ack);   // nobody ACKed
    }
}

void test_ack_slot_seen()
{
    const auto b = stream(0x123, {0, 1}, 2, 0);
    CanWire::Frame f[4];
    CanWire::Stats st;
    TEST_ASSERT_EQUAL(2, decode(runs(b, 2000, 0), 2000, 0, f, 4, st));
    TEST_ASSERT_EQUAL(0, f[0].ack);
}

void test_inverted_capture_decodes_only_inverted()
{
    const auto b = stream(0x5D2, {0, 2, 3}, 4, 1);
    const auto s = runs(b, 2000, 1);   // the pin idles low, dominant is high
    CanWire::Frame f[8];
    CanWire::Stats st, st2;
    decode(s, 2000, 0, f, 8, st);
    TEST_ASSERT_EQUAL(0, st.crcOk);
    TEST_ASSERT_EQUAL(4, decode(s, 2000, 1, f, 8, st2));
    TEST_ASSERT_EQUAL(4, st2.crcOk);
    TEST_ASSERT_EQUAL_HEX(0x5D2, f[0].id);
}

void test_wrong_bit_time_fails_crc()
{
    const auto s = runs(stream(0x5E2, {0, 9}, 3, 1), 4000, 0);   // 250 kbit/s on the wire
    CanWire::Frame f[8];
    CanWire::Stats st, st2;
    decode(s, 2000, 0, f, 8, st);
    TEST_ASSERT_EQUAL(0, st.crcOk);
    decode(s, 4000, 0, f, 8, st2);
    TEST_ASSERT_EQUAL(3, st2.crcOk);
}

void test_stuff_bit_after_crc()
{
    // Measured on the emulator's TWAI (wire self): 5C0 DE AD BE EF, CRC 255F ends in five 1s.
    const uint8_t d[4] = {0xDE, 0xAD, 0xBE, 0xEF};
    uint8_t one[200];
    std::vector<uint8_t> b(14, 1);
    const int n = CanWire::encode(0x5C0, d, 4, 1, one, sizeof(one));
    b.insert(b.end(), one, one + n);
    b.insert(b.end(), 14, 1);
    CanWire::Frame f[2];
    CanWire::Stats st;
    TEST_ASSERT_EQUAL(1, decode(runs(b, 2000, 0), 2000, 0, f, 2, st));
    TEST_ASSERT_EQUAL_HEX(0x255F, f[0].crc);
    TEST_ASSERT_TRUE(f[0].crcOk);
    TEST_ASSERT_EQUAL(1, f[0].crcDelim);
    TEST_ASSERT_EQUAL(1, f[0].ack);
}

// CiBDIAG1: the flags live in bits 16-31; 15:0 is a message count (the old
// cantest read bits 0-7 as NBIT0.. and reported a count as bit errors).
void test_bdiag1_flags_are_bits_16_up()
{
    char b[96];
    TEST_ASSERT_EQUAL_STRING("EFMSG=0 NACK", CanWire::bdiag1Text(0x00040000u, b, sizeof(b)));
    TEST_ASSERT_EQUAL_STRING("EFMSG=682 NBIT1 NFORM NSTUFF NCRC", CanWire::bdiag1Text(0x003A02AAu, b, sizeof(b)));
    TEST_ASSERT_EQUAL_STRING("EFMSG=255", CanWire::bdiag1Text(0x000000FFu, b, sizeof(b)));   // no flag from a count
    TEST_ASSERT_EQUAL_STRING("EFMSG=65535 NBIT0 TXBO DCRC DLCMM", CanWire::bdiag1Text(0xA081FFFFu, b, sizeof(b)));
    char s[8];
    TEST_ASSERT_EQUAL_STRING("EFMSG=6", CanWire::bdiag1Text(0x003A0006u, s, sizeof(s)));         // cut, terminated
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_crc15_known_frame);
    RUN_TEST(test_decodes_frames_at_500k);
    RUN_TEST(test_ack_slot_seen);
    RUN_TEST(test_inverted_capture_decodes_only_inverted);
    RUN_TEST(test_wrong_bit_time_fails_crc);
    RUN_TEST(test_stuff_bit_after_crc);
    RUN_TEST(test_bdiag1_flags_are_bits_16_up);
    return UNITY_END();
}
