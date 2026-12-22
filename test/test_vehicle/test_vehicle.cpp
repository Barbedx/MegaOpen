#include <unity.h>
#include <string.h>
#include "vehicle/VehicleState.h"
#include "proto/canbox/Rav4Emitter.h"
#include "proto/canbox/RaiseFramer.h"
#include "proto/canbox/RaiseTargets.h"
#include "proto/canbox/Raise112.h"
#include "proto/canbox/Protocol.h"
#include <initializer_list>
#include "utils/Fixed.h"

using namespace Vehicle;
using E = Canbox::Rav4Emitter;
using Canbox::FieldMap;
using Canbox::FieldRule;
using Canbox::FK_SIGNAL;
using Canbox::FK_CONST;
using Canbox::FK_OFF;

// Field-map rules for the emitter tests.
static FieldRule from(uint8_t field, uint8_t src, int16_t mul = 1, int16_t div = 1)
{
    FieldRule r; r.field = field; r.kind = FK_SIGNAL; r.src = src; r.mul = mul; r.div = div;
    return r;
}
static FieldRule own(uint8_t field) { return from(field, field); }
[[maybe_unused]] static FieldRule konst(uint8_t field, int32_t v)
{
    FieldRule r; r.field = field; r.kind = FK_CONST; r.add = v;
    return r;
}
static FieldMap fields(std::initializer_list<FieldRule> rules)
{
    FieldMap m;
    for (const FieldRule& r : rules) m.set(r);
    return m;
}

void setUp() {}
void tearDown() {}

static uint8_t g_last[64]; static uint8_t g_len; static int g_writes;
static int g_byCmd[256];
// Per-command, because tick() emits several messages in one call and looking at
// g_last afterwards silently tests whichever one happened to be last in the
// table — which is the version string, every time.
static uint8_t g_lenByCmd[256];
static void capture(const uint8_t* f, uint8_t n, void*)
{
    memcpy(g_last, f, n); g_len = n; g_writes++;
    g_byCmd[f[1]]++;                    // f[1] is the command byte
    g_lenByCmd[f[1]] = f[2];            // f[2] is the declared payload length
}
static void resetCapture()
{
    g_writes = 0; g_len = 0;
    memset(g_byCmd, 0, sizeof(g_byCmd));
    memset(g_lenByCmd, 0, sizeof(g_lenByCmd));
}

// The checksum rule, recomputed independently of the framer. Two of the vendor
// document's eleven worked examples print a checksum that does not verify
// against their own payload (speed and odometer — its stated sum for speed,
// 0x1CB, is not the sum of the bytes it lists either). The other nine do, and
// this project reproduces all nine, so those two digits are transcription
// errors in the document rather than a different rule. Where a test below uses
// one of the two, it asserts the DOCUMENT'S PAYLOAD and this computed checksum,
// and says so — silently "fixing" the expectation is how a real disagreement
// would get buried the next time.
static uint8_t expectedChecksum(const uint8_t* frame, uint8_t n)
{
    uint8_t sum = 0;
    for (uint8_t i = 1; i + 1 < n; ++i) sum = (uint8_t)(sum + frame[i]);
    return (uint8_t)(sum ^ 0xFF);
}

// ---- state ------------------------------------------------------------------
void test_pin_beats_can_and_never_goes_stale()
{
    State s;
    s.set(SIG_OUT_TEMP, 5, 1000);
    TEST_ASSERT_EQUAL_INT32(5, s.get(SIG_OUT_TEMP));

    s.pin(SIG_OUT_TEMP, -23);
    TEST_ASSERT_EQUAL_INT32(-23, s.get(SIG_OUT_TEMP));
    TEST_ASSERT_EQUAL_INT32(5, s.decoded(SIG_OUT_TEMP));   // CAN value still visible
    TEST_ASSERT_TRUE(s.fresh(SIG_OUT_TEMP, 9999999, 1000));

    s.unpin(SIG_OUT_TEMP);
    TEST_ASSERT_EQUAL_INT32(5, s.get(SIG_OUT_TEMP));
    TEST_ASSERT_FALSE(s.fresh(SIG_OUT_TEMP, 9999999, 1000));
}

// A reader takes `now`, then the car task stamps a value: not stale.
void test_a_value_stamped_after_the_readers_now_is_fresh()
{
    State s;
    s.set(SIG_SPEED, 50, 10005);
    TEST_ASSERT_EQUAL_UINT32(0, s.ageMs(SIG_SPEED, 10000));
    TEST_ASSERT_TRUE(s.fresh(SIG_SPEED, 10000, 1000));
    TEST_ASSERT_EQUAL_UINT32(5, s.ageMs(SIG_SPEED, 10010));
    TEST_ASSERT_FALSE(s.fresh(SIG_SPEED, 12006, 1000));
    // Across millis()'s wrap a later now is still a positive age.
    s.set(SIG_SPEED, 51, 0xFFFFFFF0u);
    TEST_ASSERT_EQUAL_UINT32(0x20, s.ageMs(SIG_SPEED, 0x10));
}

void test_pin_makes_an_unknown_signal_sendable()
{
    State s;
    TEST_ASSERT_FALSE(s.has(SIG_SPEED));
    s.pin(SIG_SPEED, 6000);
    TEST_ASSERT_TRUE(s.has(SIG_SPEED));
}

void test_pin_is_clamped_to_the_signal_range()
{
    State s;
    s.pin(SIG_OUT_TEMP, 500);
    TEST_ASSERT_EQUAL_INT32(87, s.get(SIG_OUT_TEMP));
    s.pin(SIG_OUT_TEMP, -500);
    TEST_ASSERT_EQUAL_INT32(-40, s.get(SIG_OUT_TEMP));
}

// Every signal must have a metadata row, because meta() is INDEXED by the enum:
// a missing row does not fail to compile, it shifts every signal after it and
// the web UI then edits a different one than the label says.
void test_every_signal_has_metadata()
{
    for (uint8_t i = 0; i < SIG_USER_0; ++i) {
        if (i >= SIG_DDT_0 && i <= SIG_DDT_LAST) continue;   // the DDT watch's slots: below
        const Meta& m = meta(i);
        TEST_ASSERT_NOT_NULL(m.name);
        TEST_ASSERT_TRUE(m.name[0] != '?' && m.name[0]);
        TEST_ASSERT_TRUE(m.group < GRP_COUNT);
        TEST_ASSERT_TRUE(exists(i));
        TEST_ASSERT_EQUAL_UINT8(i, sigByName(m.name));   // names are unique
    }
    // The DDT watch's slots (step 9): free until a watch row names one.
    for (uint8_t i = SIG_DDT_0; i <= SIG_DDT_LAST; ++i) TEST_ASSERT_FALSE(exists(i));
    setDdtSignal(1, "ddt_boost", "mbar", 0);
    TEST_ASSERT_TRUE(exists(SIG_DDT_0 + 1));
    TEST_ASSERT_EQUAL_UINT8(SIG_DDT_0 + 1, sigByName("ddt_boost"));
    TEST_ASSERT_EQUAL_STRING("mbar", meta(SIG_DDT_0 + 1).unit);
    setDdtSignal(1, "", "", 0);
    TEST_ASSERT_FALSE(exists(SIG_DDT_0 + 1));
    // The user slots: free until a formula names one, and then like any other.
    for (uint8_t i = SIG_USER_0; i < SIG_COUNT; ++i) {
        TEST_ASSERT_EQUAL_STRING("", meta(i).name);
        TEST_ASSERT_FALSE(exists(i));
        TEST_ASSERT_EQUAL_UINT8(GRP_USER, meta(i).group);
    }
    TEST_ASSERT_EQUAL_UINT8(SIG_COUNT, sigByName(""));
    UserDef d[USER_SIGNALS] = {};
    d[2].name = "my_pct"; d[2].unit = "%"; d[2].decimals = 1;
    d[5].name = "parked"; d[5].boolean = true;
    setUserSignals(d);
    TEST_ASSERT_EQUAL_UINT8(SIG_USER_0 + 2, sigByName("my_pct"));
    TEST_ASSERT_EQUAL_STRING("%", meta(SIG_USER_0 + 2).unit);
    TEST_ASSERT_EQUAL_UINT8(1, meta(SIG_USER_0 + 2).decimals);
    TEST_ASSERT_TRUE(meta(SIG_USER_0 + 5).boolean);
    TEST_ASSERT_EQUAL_INT32(1, meta(SIG_USER_0 + 5).max);
    TEST_ASSERT_TRUE(exists(SIG_USER_0 + 5));
    TEST_ASSERT_FALSE(exists(SIG_USER_0 + 3));
    const UserDef none[USER_SIGNALS] = {};
    setUserSignals(none);
    TEST_ASSERT_EQUAL_UINT8(SIG_COUNT, sigByName("my_pct"));
}

// ---- emitter ----------------------------------------------------------------
void test_silent_about_data_it_does_not_have()
{
    resetCapture();
    State s;
    E e;
    e.begin(capture, nullptr);
    e.tick(s, 1000);

    // No data is not the same as zero data: not one telemetry message goes out.
    TEST_ASSERT_EQUAL_INT(0, g_byCmd[0x24]);
    TEST_ASSERT_EQUAL_INT(0, g_byCmd[0x28]);
    TEST_ASSERT_EQUAL_INT(0, g_byCmd[0x7D]);
    TEST_ASSERT_EQUAL_INT(0, g_byCmd[0x21]);
    // Nor do the messages the protocol notes say never to emit blind.
    TEST_ASSERT_EQUAL_INT(0, g_byCmd[0x1F]);   // hybrid widget on a Megane
    TEST_ASSERT_EQUAL_INT(0, g_byCmd[0x25]);   // TPMS with no sensors
    // The version string is the exception and is meant to be: it carries no
    // vehicle data and is the only proof-of-life visible on the head unit.
    TEST_ASSERT_EQUAL_INT(1, g_byCmd[0x30]);
}

void test_pinned_temperature_is_emitted_with_the_documented_encoding()
{
    resetCapture();
    State s;
    s.pin(SIG_OUT_TEMP, -23);
    E e;
    e.begin(capture, nullptr);

    TEST_ASSERT_TRUE(e.sendNow(E::MSG_CLIMATE, s));
    // 2E 28 0C ... payload[5] = (t + 40) * 2 = 34
    TEST_ASSERT_EQUAL_UINT8(0x2E, g_last[0]);
    TEST_ASSERT_EQUAL_UINT8(0x28, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(12,   g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(34,   g_last[3 + 5]);
}

void test_send_now_refuses_a_message_with_no_data()
{
    State s;
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_FALSE(e.sendNow(E::MSG_SPEED, s));
}

void test_on_change_message_beats_its_interval()
{
    resetCapture();
    State s;
    s.pin(SIG_DOOR_FL, 0);
    E e;
    e.begin(capture, nullptr);

    e.tick(s, 1000);
    TEST_ASSERT_EQUAL_INT(1, g_byCmd[0x24]);
    e.tick(s, 1050);                              // inside the 250 ms interval
    TEST_ASSERT_EQUAL_INT(1, g_byCmd[0x24]);

    s.pin(SIG_DOOR_FL, 1);                        // a door opens
    e.tick(s, 1060);
    TEST_ASSERT_EQUAL_INT(2, g_byCmd[0x24]);
    TEST_ASSERT_EQUAL_UINT8(0x40, g_last[3]);     // left front = b6 on a LHD car
}

void test_on_change_sees_the_fifth_payload_byte()
{
    // 0x1E carries the radar master enable in byte 4; flipping it alone must
    // go out at once, not on the 200 ms timer.
    resetCapture();
    State s;
    s.pin(SIG_RADAR_RL, 100);
    s.pin(SIG_RADAR_ENABLE, 0);
    E e;
    e.begin(capture, nullptr);

    e.tick(s, 1000);
    const int first = g_byCmd[0x1E];
    TEST_ASSERT_EQUAL_INT(1, first);
    e.tick(s, 1050);
    TEST_ASSERT_EQUAL_INT(1, g_byCmd[0x1E]);

    s.pin(SIG_RADAR_ENABLE, 1);
    e.tick(s, 1060);
    TEST_ASSERT_EQUAL_INT(2, g_byCmd[0x1E]);
    TEST_ASSERT_EQUAL_UINT8(0x20, g_last[3 + 4] & 0x20);
}

void test_disabled_emitter_is_silent_but_send_now_still_works()
{
    resetCapture();
    State s;
    s.pin(SIG_RPM, 2500);
    E e;
    e.begin(capture, nullptr);
    e.setEnabled(false);

    e.tick(s, 1000);
    TEST_ASSERT_EQUAL_INT(0, g_writes);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_RPM, s));   // the UI's explicit button
    TEST_ASSERT_EQUAL_INT(1, g_writes);
}

void test_speed_is_little_endian_hundredths()
{
    resetCapture();
    State s;
    s.pin(SIG_SPEED, 6000);                       // 60.00 km/h
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_SPEED, s));
    TEST_ASSERT_EQUAL_UINT8(0x7D, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(0x03, g_last[3]);
    TEST_ASSERT_EQUAL_UINT8(6000 & 0xFF, g_last[4]);
    TEST_ASSERT_EQUAL_UINT8(6000 >> 8,   g_last[5]);
}

// ---- corrections that came out of the protocol research ---------------------
void test_rpm_goes_on_the_wire_times_four()
{
    resetCapture();
    State s;
    s.pin(SIG_RPM, 2500);
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_RPM, s));
    // 2500 -> 10000 -> 0x2710 LE
    TEST_ASSERT_EQUAL_UINT8(0x10, g_last[4]);
    TEST_ASSERT_EQUAL_UINT8(0x27, g_last[5]);
}

void test_doors_are_keyed_by_side_not_by_role()
{
    State s;
    s.pin(SIG_DOOR_FL, 1);
    // Left front is b6. The common "driver = 0x80" reading is RHD and mirrors
    // every icon in this car.
    TEST_ASSERT_EQUAL_UINT8(0x40, E::doorsMask(s));
    State r;
    r.pin(SIG_DOOR_FR, 1);
    TEST_ASSERT_EQUAL_UINT8(0x80, E::doorsMask(r));
}

// The DEFAULT is len 2 with D1 = 0: the head unit's decoder reads D1 whatever
// the length (b7 = bonnet), so len 1 puts the checksum there and the app shows
// the bonnet open (docs/hu-decoder.md §2a).
void test_doors_defaults_to_length_two()
{
    resetCapture();
    State s;
    s.pin(SIG_DOOR_FL, 1);
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.doorsWithIgnition());
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_DOORS, s));
    TEST_ASSERT_EQUAL_UINT8(2, g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(0x00, g_last[4]);     // D1: no bonnet bit
    TEST_ASSERT_EQUAL_UINT8(6, g_len);            // 2E 24 02 <mask> <D1> <cs>
}

// The bonnet alone sends the doors frame, in D1 b7 next to the ignition bit;
// len 1 has no D1, so there it is dropped, never put in the checksum's place.
void test_doors_message_carries_the_bonnet()
{
    resetCapture();
    State s;
    s.pin(SIG_BONNET, 1);
    s.pin(SIG_KEY_ON, 1);
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_DOORS, s));
    TEST_ASSERT_EQUAL_UINT8(0x00, g_last[3]);     // D0: no door
    TEST_ASSERT_EQUAL_UINT8(0x82, g_last[4]);     // D1: bonnet b7 + ignition b1
    s.pin(SIG_BONNET, 0);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_DOORS, s));
    TEST_ASSERT_EQUAL_UINT8(0x02, g_last[4]);
}

void test_doors_message_carries_the_ignition_bit()
{
    resetCapture();
    State s;
    s.pin(SIG_KEY_ON, 1);
    E e;
    e.begin(capture, nullptr);
    e.setDoorsWithIgnition(true);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_DOORS, s));
    TEST_ASSERT_EQUAL_UINT8(2, g_last[2]);        // len 2, not 1
    TEST_ASSERT_EQUAL_UINT8(0x02, g_last[4]);     // D1 bit1 = IG
}

// The head unit guards on exact length, so the two readings of 0x24 are not a
// degraded frame and a good one — they are a frame and a DROPPED frame. Which one
// is live has to be switchable at runtime, because the document our working door
// icons came from sends len 1 and the spec that gates the info panels sends len 2.
void test_doors_length_is_switchable()
{
    resetCapture();
    State s;
    s.pin(SIG_DOOR_FL, 1);
    s.pin(SIG_KEY_ON, 1);
    E e;
    e.begin(capture, nullptr);

    e.setDoorsWithIgnition(false);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_DOORS, s));
    TEST_ASSERT_EQUAL_UINT8(1, g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(5, g_len);            // 2E 24 01 <mask> <cs>
    // 2E 24 01 40 -> sum 0x65, ^0xFF = 0x9A
    TEST_ASSERT_EQUAL_UINT8(0x9A, g_last[4]);

    e.setDoorsWithIgnition(true);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_DOORS, s));
    TEST_ASSERT_EQUAL_UINT8(2, g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(6, g_len);
}

void test_speed_carries_average_in_the_trailing_pair()
{
    resetCapture();
    State s;
    s.pin(SIG_SPEED, 12345);
    s.pin(SIG_AVG_SPEED, 20000);
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_SPEED, s));
    TEST_ASSERT_EQUAL_UINT8(0x39, g_last[4]);     // 12345 LE
    TEST_ASSERT_EQUAL_UINT8(0x30, g_last[5]);
    TEST_ASSERT_EQUAL_UINT8(0x20, g_last[6]);     // 20000 LE, was padding before
    TEST_ASSERT_EQUAL_UINT8(0x4E, g_last[7]);
    // The vendor document's worked example for this message is the one that does
    // NOT hold together: it says avg = 200.00 km/h, then writes 10 27 (= 10000,
    // i.e. 100.00) into the average field, and prints a checksum for a sum it
    // also states wrongly. Its speed bytes and its layout are corroborated
    // everywhere else, so only the arithmetic is discarded — the checksum is
    // recomputed here rather than copied.
    TEST_ASSERT_EQUAL_UINT8(expectedChecksum(g_last, g_len), g_last[8]);
    TEST_ASSERT_EQUAL_UINT8(0xA3, g_last[8]);
}

// THE ONE PLACE THE TWO READINGS PRODUCE DIFFERENT BYTES, and the reason this
// test changed. The vendor spec describes a 12-bit field whose D1 high nibble is
// "ignored"; the document that actually drove this head unit gives the worked
// example  -26 deg -> 2E 29 02 E6 FF EF,  whose checksum verifies — a full,
// sign-extended int16 in whole degrees.
//
// Sign-extending satisfies both decoders (a 12-bit reader sees 0xFE6, whose bit
// 11 is the sign, and still reads -26). Zero-extending, which is what this test
// used to assert, satisfies only the 12-bit one and turns every left-hand angle
// into a large positive one for the other.
void test_steering_is_signed_int16_lsb_first()
{
    resetCapture();
    State s;
    s.pin(SIG_STEERING, -260);                    // -26.0 deg
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_STEER, s));

    TEST_ASSERT_EQUAL_UINT8(0x2E, g_last[0]);
    TEST_ASSERT_EQUAL_UINT8(0x29, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(0x02, g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(0xE6, g_last[3]);
    TEST_ASSERT_EQUAL_UINT8(0xFF, g_last[4]);
    TEST_ASSERT_EQUAL_UINT8(0xEF, g_last[5]);     // the document's own checksum

    // Still true after sign extension: the low 12 bits are the 12-bit form.
    const uint16_t raw = (uint16_t)(g_last[3] | (g_last[4] << 8));
    TEST_ASSERT_EQUAL_UINT16(0x0FE6, raw & 0x0FFF);
}

void test_steering_clamps_and_inverts()
{
    resetCapture();
    State s;
    s.pin(SIG_STEERING, -5400);                   // -540.0 deg, the range limit
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_STEER, s));
    TEST_ASSERT_EQUAL_INT16(-540, (int16_t)(g_last[3] | (g_last[4] << 8)));

    // The head unit's own code negates before clamping; the vendor spec does not.
    // One flag, so the bench answers it instead of the documentation.
    e.setSteeringInverted(true);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_STEER, s));
    TEST_ASSERT_EQUAL_INT16(540, (int16_t)(g_last[3] | (g_last[4] << 8)));
}

void test_trip_is_big_endian_and_history_is_thirteen_bytes()
{
    resetCapture();
    State s;
    s.pin(SIG_TRIP_ELAPSED, 90);                  // minutes, not seconds
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_TRIP, s));
    TEST_ASSERT_EQUAL_UINT8(0x21, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(7, g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(0x00, g_last[5]);     // BE high byte of 90
    TEST_ASSERT_EQUAL_UINT8(90,   g_last[6]);

    // The range field and the trailing 0x02 are the part BOTH sources attest.
    s.pin(SIG_RANGE, 540);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_TRIP, s));
    TEST_ASSERT_EQUAL_UINT8(0x02, g_last[7]);     // 540 = 0x021C, BE
    TEST_ASSERT_EQUAL_UINT8(0x1C, g_last[8]);
    TEST_ASSERT_EQUAL_UINT8(0x02, g_last[9]);     // unit: km

    s.pin(SIG_FUEL_AVG, 65);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_FUEL_HIST, s));
    TEST_ASSERT_EQUAL_UINT8(0x23, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(13, g_last[2]);       // the len-3 form is dropped by the HU
    TEST_ASSERT_EQUAL_UINT8(0xFF, g_last[6]);     // unused slots are 0xFFFF
}

void test_instant_fuel_matches_the_worked_example()
{
    resetCapture();
    State s;
    s.pin(SIG_FUEL_INST, 65);                     // 6.5 L/100km, x10
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_FUEL_INST, s));
    // 2e 22 03 02 00 41 97
    const uint8_t want[] = {0x2E, 0x22, 0x03, 0x02, 0x00, 0x41, 0x97};
    TEST_ASSERT_EQUAL_UINT8(sizeof(want), g_len);
    TEST_ASSERT_EQUAL_UINT8_ARRAY(want, g_last, sizeof(want));
}

// ---- the new half of the protocol -------------------------------------------

// One 0x28 per tick, 12 bytes: the outside temperature in D5 and, when a
// panel field is trusted, the panel in D0-D4. The unit's decoder reads both
// from one frame (docs/hu-decoder.md §2d); the vendor's 5-byte form is never
// sent. g_lenByCmd, not g_last: tick() emits the whole table.
void test_one_0x28_carries_the_panel_and_the_outside_temperature()
{
    resetCapture();
    State s;
    s.pin(SIG_OUT_TEMP, 21);
    s.pin(SIG_AC_ON, 1);
    E e;
    e.begin(capture, nullptr);
    e.tick(s, 1000);
    TEST_ASSERT_EQUAL_INT(1, g_byCmd[0x28]);
    TEST_ASSERT_EQUAL_UINT8(12, g_lenByCmd[0x28]);
    uint8_t f[64], n = 0;
    TEST_ASSERT_TRUE(e.preview(E::MSG_CLIMATE, s, f, n));
    TEST_ASSERT_EQUAL_UINT8(12, f[2]);
    TEST_ASSERT_EQUAL_HEX8(0x80, f[3 + 0]);              // the panel: A/C on
    TEST_ASSERT_EQUAL_HEX8((21 + 40) * 2, f[3 + 5]);     // the outside temperature
    // The temperature alone: the panel bytes stay 0 (the unit reads "A/C off").
    State t;
    t.pin(SIG_OUT_TEMP, 21);
    TEST_ASSERT_TRUE(e.preview(E::MSG_CLIMATE, t, f, n));
    TEST_ASSERT_EQUAL_UINT8(12, f[2]);
    TEST_ASSERT_EQUAL_HEX8(0x00, f[3 + 0]);
    TEST_ASSERT_EQUAL_HEX8(0x00, f[3 + 2]);
    TEST_ASSERT_EQUAL_HEX8((21 + 40) * 2, f[3 + 5]);
    // The heated rear window rides along, panel or not: D4 b6 and nothing else.
    t.pin(SIG_REAR_DEFROST, 1);
    TEST_ASSERT_TRUE(e.preview(E::MSG_CLIMATE, t, f, n));
    TEST_ASSERT_EQUAL_HEX8(0x40, f[3 + 4]);
    TEST_ASSERT_EQUAL_HEX8(0x00, f[3 + 2]);
    State r;
    r.pin(SIG_REAR_DEFROST, 0);                          // alone, and off: still a frame
    TEST_ASSERT_TRUE(e.preview(E::MSG_CLIMATE, r, f, n));
    TEST_ASSERT_EQUAL_HEX8(0x00, f[3 + 4]);
}

// D0-D4 as the head unit's own decoder reads them (docs/hu-decoder.md §2d):
// the setpoints in °C through its table, D4 with the heated rear window at b6.
void test_the_panel_packs_the_units_bits()
{
    resetCapture();
    State s;
    s.pin(SIG_AC_ON, 1);            // D0 b7
    s.pin(SIG_AC_RECIRC, 1);        // D0 b5
    s.pin(SIG_AC_VENT_FACE, 1);     // D1 b6
    s.pin(SIG_AC_FAN, 5);           // D1 b3-0
    s.pin(SIG_AC_TEMP_DRV, 325);    // 32.5 C: HI
    s.pin(SIG_REAR_DEFROST, 1);     // D4 b6
    s.pin(SIG_AC_UNIT_F, 1);        // D4 b0
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_CLIMATE, s));

    TEST_ASSERT_EQUAL_UINT8(0x28, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(12,   g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(0xA0, g_last[3]);   // b7 | b5
    TEST_ASSERT_EQUAL_UINT8(0x45, g_last[4]);   // b6 | fan 5
    TEST_ASSERT_EQUAL_UINT8(0x1F, g_last[5]);   // HI
    TEST_ASSERT_EQUAL_UINT8(0xFF, g_last[6]);   // passenger setpoint unknown: "NO", not LO
    TEST_ASSERT_EQUAL_UINT8(0x41, g_last[7]);   // rear window | °F
    TEST_ASSERT_EQUAL_UINT8(0x00, g_last[8]);   // no outside temperature
    // The setpoint byte: the unit's table, to the nearest half degree.
    TEST_ASSERT_EQUAL_HEX8(0x00, E::setpointByte(140));   // LO
    TEST_ASSERT_EQUAL_HEX8(0x24, E::setpointByte(150));
    TEST_ASSERT_EQUAL_HEX8(0x25, E::setpointByte(155));
    TEST_ASSERT_EQUAL_HEX8(0x20, E::setpointByte(160));
    TEST_ASSERT_EQUAL_HEX8(0x23, E::setpointByte(175));
    TEST_ASSERT_EQUAL_HEX8(0x01, E::setpointByte(180));
    TEST_ASSERT_EQUAL_HEX8(0x05, E::setpointByte(200));   // the car's AUTO 20.0
    TEST_ASSERT_EQUAL_HEX8(0x06, E::setpointByte(203));
    TEST_ASSERT_EQUAL_HEX8(0x1D, E::setpointByte(320));
    TEST_ASSERT_EQUAL_HEX8(0x1F, E::setpointByte(330));   // HI
}

// Front radar is ordered right-to-left and rear left-to-right. The asymmetry is
// documented, and mirroring it is a bug nobody notices from a code review.
void test_radar_front_is_mirrored_relative_to_rear()
{
    resetCapture();
    State s;
    s.pin(SIG_RADAR_FL, 1); s.pin(SIG_RADAR_FLM, 2);
    s.pin(SIG_RADAR_FRM, 3); s.pin(SIG_RADAR_FR, 4);
    s.pin(SIG_RADAR_RL, 1); s.pin(SIG_RADAR_RLM, 2);
    s.pin(SIG_RADAR_RRM, 3); s.pin(SIG_RADAR_RR, 4);
    s.pin(SIG_RADAR_ENABLE, 1);
    s.pin(SIG_RADAR_VOLUME, 3);
    E e;
    e.begin(capture, nullptr);

    TEST_ASSERT_TRUE(e.sendNow(E::MSG_RADAR_FRONT, s));
    TEST_ASSERT_EQUAL_UINT8(0x1D, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(4, g_last[3]);      // FR first
    TEST_ASSERT_EQUAL_UINT8(1, g_last[6]);      // FL last

    TEST_ASSERT_TRUE(e.sendNow(E::MSG_RADAR_REAR, s));
    TEST_ASSERT_EQUAL_UINT8(0x1E, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(1, g_last[3]);      // RL first
    TEST_ASSERT_EQUAL_UINT8(4, g_last[6]);      // RR last
    // b5 is the master enable, and every 0x1D is discarded while it is clear.
    TEST_ASSERT_EQUAL_UINT8(0x23, g_last[7]);   // enable | volume 3
}

// The rear message has to reach the head unit BEFORE the front one, because the
// unit latches the master-enable bit out of it and drops 0x1D until it is set.
// The schedule order is the only thing that guarantees it.
void test_rear_radar_is_scheduled_before_front()
{
    TEST_ASSERT_TRUE(E::MSG_RADAR_REAR < E::MSG_RADAR_FRONT);
}

void test_tpms_unknown_wheels_are_no_data_not_zero()
{
    resetCapture();
    State s;
    s.pin(SIG_TPMS_PRESENT, 1);
    s.pin(SIG_TPMS_SHOW_SPARE, 1);
    s.pin(SIG_TPMS_DIAGRAM, 1);
    s.pin(SIG_TPMS_UNIT, 1);           // PSI
    s.pin(SIG_TPMS_FL, 33); s.pin(SIG_TPMS_FR, 33);
    s.pin(SIG_TPMS_RL, 35); s.pin(SIG_TPMS_RR, 35);
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_TPMS, s));

    // The document's worked example: 2E 25 06 A5 21 21 23 23 FF A8
    const uint8_t want[] = {0x2E, 0x25, 0x06, 0xA5, 0x21, 0x21, 0x23, 0x23, 0xFF, 0xA8};
    TEST_ASSERT_EQUAL_UINT8(sizeof(want), g_len);
    TEST_ASSERT_EQUAL_UINT8_ARRAY(want, g_last, sizeof(want));
}

void test_hybrid_stays_silent_until_explicitly_asked_for()
{
    resetCapture();
    State s;
    s.pin(SIG_HYBRID_BATT, 6);
    s.pin(SIG_HYBRID_FLOW, 0x0D);
    E e;
    e.begin(capture, nullptr);
    // Battery and flow alone are not consent: a Megane is not a hybrid, and the
    // frame that draws the widget is the one with hybrid_present in it.
    TEST_ASSERT_FALSE(e.sendNow(E::MSG_HYBRID, s));

    s.pin(SIG_HYBRID_PRESENT, 1);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_HYBRID, s));
    // The document's worked example: 2E 1F 02 86 0D 4B
    const uint8_t want[] = {0x2E, 0x1F, 0x02, 0x86, 0x0D, 0x4B};
    TEST_ASSERT_EQUAL_UINT8(sizeof(want), g_len);
    TEST_ASSERT_EQUAL_UINT8_ARRAY(want, g_last, sizeof(want));
}

void test_lights_match_the_worked_example()
{
    resetCapture();
    State s;
    s.pin(SIG_LIGHT_DIPPED, 1);   // 0x40
    s.pin(SIG_LIGHT_POS, 1);      // 0x80
    s.pin(SIG_IND_LEFT, 1);       // 0x10
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_LIGHTS, s));
    // 2E 7D 02 01 D0 AF
    const uint8_t want[] = {0x2E, 0x7D, 0x02, 0x01, 0xD0, 0xAF};
    TEST_ASSERT_EQUAL_UINT8(sizeof(want), g_len);
    TEST_ASSERT_EQUAL_UINT8_ARRAY(want, g_last, sizeof(want));
}

void test_odometer_matches_the_worked_example()
{
    resetCapture();
    State s;
    s.pin(SIG_ODOMETER, 123456);
    s.pin(SIG_TRIP1, 340);        // 34.0 km, in 0.1 km
    s.pin(SIG_TRIP2, 2310);       // 231.0 km
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_ODO, s));
    // The document's payload, verbatim — odo 123456, the constant F2 08, then
    // trip1 34.0 and trip2 231.0 as LE u24 in 0.1 km:
    //   2E 7D 0C 04 40 E2 01 F2 08 54 01 00 06 09 00 <cs>
    // Its printed checksum (0x5D) is the second of the two that do not verify
    // against its own bytes; every field before it is corroborated.
    const uint8_t want[] = {0x2E, 0x7D, 0x0C, 0x04, 0x40, 0xE2, 0x01, 0xF2,
                            0x08, 0x54, 0x01, 0x00, 0x06, 0x09, 0x00};
    TEST_ASSERT_EQUAL_UINT8(sizeof(want) + 1, g_len);
    TEST_ASSERT_EQUAL_UINT8_ARRAY(want, g_last, sizeof(want));
    TEST_ASSERT_EQUAL_UINT8(expectedChecksum(g_last, g_len), g_last[15]);
    TEST_ASSERT_EQUAL_UINT8(0xF1, g_last[15]);
}

// The 0x90 responder: the head unit names a command byte and we answer with that
// message. This is how the unit tells us which messages its profile wants.
void test_send_by_cmd_answers_a_request()
{
    resetCapture();
    State s;
    s.pin(SIG_RPM, 2500);
    E e;
    e.begin(capture, nullptr);

    TEST_ASSERT_FALSE(e.sendByCmd(0x1E, s));      // asked for radar, nothing pinned
    TEST_ASSERT_TRUE(e.sendByCmd(0x7D, s));       // rpm is the only 0x7D we can build
    TEST_ASSERT_EQUAL_UINT8(0x7D, g_last[1]);
    TEST_ASSERT_FALSE(e.sendByCmd(0x99, s));      // no builder for this command
}

// The head unit's 0x90 asks for 0x28 by command: the one 12-byte frame.
void test_send_by_cmd_0x28_is_the_one_frame()
{
    resetCapture();
    State s;
    s.pin(SIG_OUT_TEMP, 21);
    s.pin(SIG_AC_ON, 1);
    E e;
    e.begin(capture, nullptr);
    TEST_ASSERT_TRUE(e.sendByCmd(0x28, s));
    TEST_ASSERT_EQUAL_UINT8(12, g_last[2]);
    TEST_ASSERT_EQUAL_HEX8(0x80, g_last[3]);
    TEST_ASSERT_EQUAL_HEX8((21 + 40) * 2, g_last[3 + 5]);
}

void test_a_disabled_message_leaves_the_schedule_but_not_the_button()
{
    resetCapture();
    State s;
    s.pin(SIG_RPM, 2500);
    E e;
    e.begin(capture, nullptr);
    e.setMsgEnabled(E::MSG_RPM, false);
    e.setMsgEnabled(E::MSG_VERSION, false);

    e.tick(s, 1000);
    TEST_ASSERT_EQUAL_INT(0, g_writes);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_RPM, s));   // explicit is still explicit
}

// preview() must produce exactly what sendNow() transmits, or the page shows one
// thing and the wire carries another — which is worse than showing nothing.
void test_preview_matches_what_is_sent()
{
    resetCapture();
    State s;
    s.pin(SIG_SPEED, 12345);
    s.pin(SIG_AVG_SPEED, 20000);
    E e;
    e.begin(capture, nullptr);

    uint8_t frame[Canbox::MAX_FRAME];
    uint8_t flen = 0;
    TEST_ASSERT_TRUE(e.preview(E::MSG_SPEED, s, frame, flen));
    TEST_ASSERT_EQUAL_INT(0, g_writes);           // a preview transmits nothing

    TEST_ASSERT_TRUE(e.sendNow(E::MSG_SPEED, s));
    TEST_ASSERT_EQUAL_UINT8(flen, g_len);
    TEST_ASSERT_EQUAL_UINT8_ARRAY(frame, g_last, flen);
}

void test_every_message_has_a_name_and_a_command()
{
    TEST_ASSERT_EQUAL_UINT8(E::MSG_COUNT, E::messageCount());
    for (uint8_t i = 0; i < E::messageCount(); ++i) {
        TEST_ASSERT_NOT_NULL(E::messageName(i));
        TEST_ASSERT_TRUE(E::messageName(i)[0] != '?');
        TEST_ASSERT_TRUE(E::messageCmd(i) != 0);
        TEST_ASSERT_TRUE(E::messageInterval(i) > 0);
    }
}


// ---- the uncertain-value block ----------------------------------------------
// Everything the sources disagree about has to be reachable at runtime, because
// it gets resolved in a car and reflashing there means a laptop on the seat.
// These tests are the contract: each knob must actually change the wire bytes.

void test_tuning_survives_a_blob_round_trip()
{
    Canbox::Tuning a;
    a.doorsLen = 2; a.steerInvert = 1; a.steerDiv = 1;
    a.steerClamp = 380; a.fuelUnit = 1;
    a.tripUnit = 1; a.tripFields = 0; a.histLen = 3; a.radarInvert = 1;
    for (int i = 0; i < 16; ++i) a.version[i] = "ABCDEFGHIJKLMNOP"[i];
    a.version[16] = '\0';

    uint8_t blob[Canbox::Tuning::BLOB_SIZE];
    a.toBlob(blob);

    Canbox::Tuning b;
    TEST_ASSERT_TRUE(b.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_EQUAL_UINT8(2, b.doorsLen);
    TEST_ASSERT_EQUAL_UINT8(1, b.steerInvert);
    TEST_ASSERT_EQUAL_UINT8(1, b.steerDiv);
    TEST_ASSERT_EQUAL_INT16(380, b.steerClamp);
    TEST_ASSERT_EQUAL_UINT8(1, b.fuelUnit);
    TEST_ASSERT_EQUAL_UINT8(1, b.tripUnit);
    TEST_ASSERT_EQUAL_UINT8(0, b.tripFields);
    TEST_ASSERT_EQUAL_UINT8(3, b.histLen);
    TEST_ASSERT_EQUAL_UINT8(1, b.radarInvert);
    TEST_ASSERT_EQUAL_STRING("ABCDEFGHIJKLMNOP", b.version);
}

// len 1 was the default until 2026-10-17 and shows the bonnet open: a blob
// written before then holding it becomes 2, once. A blob written since keeps
// a 1 the owner chose.
void test_an_old_doors_length_one_is_migrated_once()
{
    Canbox::Tuning a;
    a.doorsLen = 1;
    uint8_t blob[Canbox::Tuning::BLOB_SIZE];
    a.toBlob(blob);
    Canbox::Tuning b;
    TEST_ASSERT_TRUE(b.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_EQUAL_UINT8(1, b.doorsLen);                      // chosen since: kept

    blob[7] = 4; blob[8] = 0; blob[9] = 1; blob[10] = 0;         // the old rpm x4 / 1
    // (the marker was bytes 7..10; a blob from before has the rpm scale there)
    TEST_ASSERT_TRUE(b.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_EQUAL_UINT8(2, b.doorsLen);                      // old default: migrated
    b.toBlob(blob);                                              // and saved as such
    Canbox::Tuning c;
    TEST_ASSERT_TRUE(c.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_EQUAL_UINT8(2, c.doorsLen);
}

// An OTA rollback reads the kept blob with the OLD layout: bytes 7..10 were
// rpmMul (LE16) and rpmDiv (LE16). The migration marker must still be x4 there,
// or the old build sends rpm 0.
void test_the_migration_marker_reads_as_rpm_times_four_in_the_old_layout()
{
    Canbox::Tuning a;
    uint8_t blob[Canbox::Tuning::BLOB_SIZE];
    a.toBlob(blob);
    const int16_t mul = (int16_t)(blob[7] | (blob[8] << 8));
    const int16_t div = (int16_t)(blob[9] | (blob[10] << 8));
    TEST_ASSERT_TRUE(div != 0);
    TEST_ASSERT_EQUAL_INT32(4, mul / div);
    TEST_ASSERT_EQUAL_INT32(0, mul % div);
    TEST_ASSERT_EQUAL_INT32(10000, (int32_t)((int64_t)2500 * mul / div));   // 2500 rpm on the wire
}

// A stored block from a firmware with a different layout must be REJECTED, not
// reinterpreted. These are protocol bytes: reading someone else's layout would
// put invented values on the wire and look exactly like a head-unit fault.
void test_a_blob_from_another_layout_is_rejected()
{
    Canbox::Tuning a;
    uint8_t blob[Canbox::Tuning::BLOB_SIZE];
    a.toBlob(blob);
    blob[0] = 99;                                   // a layout version we do not know
    Canbox::Tuning b;
    TEST_ASSERT_FALSE(b.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_FALSE(b.fromBlob(blob, sizeof(blob) - 1));
}

// A length that would build a frame the head unit silently drops must not come
// back out of NVS. Falling back to the spec value is visible; a dropped frame is
// a blank screen with no explanation.
void test_an_absurd_history_length_falls_back_to_the_spec_value()
{
    Canbox::Tuning a;
    uint8_t blob[Canbox::Tuning::BLOB_SIZE];
    a.toBlob(blob);
    blob[14] = 200;
    Canbox::Tuning b;
    TEST_ASSERT_TRUE(b.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_EQUAL_UINT8(13, b.histLen);
}

void test_the_steering_knobs_each_change_the_wire()
{
    resetCapture();
    State s;
    s.pin(SIG_STEERING, -4500);                     // -450.0 deg
    E e;
    e.begin(capture, nullptr);
    auto wire = [&]() -> int16_t {
        TEST_ASSERT_TRUE(e.sendNow(E::MSG_STEER, s));
        return (int16_t)(g_last[3] | (g_last[4] << 8));
    };

    Canbox::Tuning t;                               // defaults: div 10, clamp 540
    e.setTuning(t);
    TEST_ASSERT_EQUAL_INT16(-450, wire());

    t.steerClamp = 380; e.setTuning(t);             // the vendor spec's range
    TEST_ASSERT_EQUAL_INT16(-380, wire());

    t.steerClamp = 540; t.steerInvert = 1; e.setTuning(t);
    TEST_ASSERT_EQUAL_INT16(450, wire());

    // divisor 1 is the document's PROSE reading (0.1 deg units). The clamp is
    // what stops it reaching the +/-5400 the same document warns against.
    t.steerInvert = 0; t.steerDiv = 1; e.setTuning(t);
    TEST_ASSERT_EQUAL_INT16(-540, wire());
}

void test_the_unit_bytes_are_settable()
{
    resetCapture();
    State s;
    s.pin(SIG_FUEL_INST, 65);
    s.pin(SIG_RANGE, 540);
    E e;
    e.begin(capture, nullptr);

    Canbox::Tuning t;
    t.fuelUnit = 1;                                 // km/L instead of L/100km
    t.tripUnit = 1;                                 // miles instead of km
    e.setTuning(t);

    TEST_ASSERT_TRUE(e.sendNow(E::MSG_FUEL_INST, s));
    TEST_ASSERT_EQUAL_UINT8(0x01, g_last[3]);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_TRIP, s));
    TEST_ASSERT_EQUAL_UINT8(0x01, g_last[9]);
}

// The one source that drove this head unit reads 0x21's first four bytes as
// padding that is always zero; the vendor spec reads them as average speed and
// elapsed minutes. Both have to be reachable.
void test_trip_fields_can_be_blanked()
{
    resetCapture();
    State s;
    s.pin(SIG_AVG_SPEED, 20000);
    s.pin(SIG_TRIP_ELAPSED, 90);
    s.pin(SIG_RANGE, 540);
    E e;
    e.begin(capture, nullptr);

    Canbox::Tuning t;
    e.setTuning(t);                                 // tripFields = 1
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_TRIP, s));
    TEST_ASSERT_EQUAL_UINT8(0x07, g_last[3]);       // 2000 BE = 0x07D0
    TEST_ASSERT_EQUAL_UINT8(90,   g_last[6]);

    t.tripFields = 0; e.setTuning(t);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_TRIP, s));
    for (uint8_t i = 3; i <= 6; ++i) TEST_ASSERT_EQUAL_UINT8(0x00, g_last[i]);
    TEST_ASSERT_EQUAL_UINT8(0x02, g_last[7]);       // range still there: 540 = 0x021C
    TEST_ASSERT_EQUAL_UINT8(0x1C, g_last[8]);
}

void test_radar_polarity_inverts_but_leaves_no_display_alone()
{
    resetCapture();
    State s;
    s.pin(SIG_RADAR_RL, 0);      // 0 = nothing there, in BOTH readings
    s.pin(SIG_RADAR_RLM, 1);     // nearest, per the spec
    s.pin(SIG_RADAR_RRM, 4);     // farthest
    s.pin(SIG_RADAR_RR, 2);
    E e;
    e.begin(capture, nullptr);

    Canbox::Tuning t;
    t.radarInvert = 1;
    e.setTuning(t);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_RADAR_REAR, s));
    // 0 stays 0 — inverting it would turn "nothing there" into "touching the
    // bumper", which is the one error worth being careful about here.
    TEST_ASSERT_EQUAL_UINT8(0, g_last[3]);
    TEST_ASSERT_EQUAL_UINT8(4, g_last[4]);
    TEST_ASSERT_EQUAL_UINT8(1, g_last[5]);
    TEST_ASSERT_EQUAL_UINT8(3, g_last[6]);
}

void test_the_version_string_is_settable_and_always_sixteen_bytes()
{
    resetCapture();
    State s;
    E e;
    e.begin(capture, nullptr);

    Canbox::Tuning t;
    for (int i = 0; i < 16; ++i) t.version[i] = (i < 4) ? "ABCD"[i] : ' ';
    t.version[16] = '\0';
    e.setTuning(t);

    TEST_ASSERT_TRUE(e.sendNow(E::MSG_VERSION, s));
    TEST_ASSERT_EQUAL_UINT8(0x30, g_last[1]);
    TEST_ASSERT_EQUAL_UINT8(16,   g_last[2]);
    TEST_ASSERT_EQUAL_UINT8(20,   g_len);           // 2E + cmd + len + 16 + cs
    TEST_ASSERT_EQUAL_UINT8('A',  g_last[3]);
    TEST_ASSERT_EQUAL_UINT8('D',  g_last[6]);
    // Padding is spaces, never whatever was left in the buffer.
    for (uint8_t i = 7; i < 19; ++i) TEST_ASSERT_EQUAL_UINT8(' ', g_last[i]);
}

// Empty: the firmware's own version goes out, so the string the head unit
// shows follows every update. A 1.7.0 blob holds that build's default
// ("MegaOpen 1.7.0  "): it reads back empty. The owner's own text stays.
void test_the_version_string_follows_the_firmware_unless_the_owner_wrote_one()
{
    resetCapture();
    State s;
    E e;
    e.begin(capture, nullptr);
    Canbox::Tuning t;
    TEST_ASSERT_FALSE(t.ownVersion());
    e.setTuning(t);
    TEST_ASSERT_TRUE(e.sendNow(E::MSG_VERSION, s));
    TEST_ASSERT_EQUAL_UINT8_ARRAY((const uint8_t*)MEGAOPEN_VERSION_WIRE, g_last + 3, 16);
    uint8_t blob[Canbox::Tuning::BLOB_SIZE];
    strcpy(t.version, "MegaOpen 1.7.0  ");
    t.toBlob(blob);
    Canbox::Tuning u;
    TEST_ASSERT_TRUE(u.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_FALSE(u.ownVersion());
    strcpy(t.version, "my box          ");
    t.toBlob(blob);
    TEST_ASSERT_TRUE(u.fromBlob(blob, sizeof(blob)));
    TEST_ASSERT_TRUE(u.ownVersion());
    TEST_ASSERT_EQUAL_STRING("my box          ", u.version);
}


// ---- RaiseTargets: the page's rows -------------------------------------------
// The page, /api/map and /api/map/test all address a field by its row: an id
// twice, a row naming no signal, or a "sent" row whose message ignores it would
// each be a button that silently does nothing.

void test_raise_targets_ids_are_unique_and_name_real_signals()
{
    namespace RT = Canbox::RaiseTargets;
    TEST_ASSERT_TRUE(RT::count() > 90);
    for (uint8_t i = 0; i < RT::count(); ++i) {
        const Canbox::TargetView t = RT::at(i);
        TEST_ASSERT_NOT_NULL(t.id);
        TEST_ASSERT_TRUE_MESSAGE(t.min <= t.max, t.id);
        // The name is the page's (k.raise.<id>); a row keeps one only when it is
        // the protocol's own word (AUTO, ECO).
        TEST_ASSERT_TRUE_MESSAGE(t.group && *t.group && t.cmd && *t.cmd, t.id);
        TEST_ASSERT_EQUAL_INT_MESSAGE(i, Canbox::raise112().findField(t.id), t.id);          // unique
        if (t.sig < SIG_COUNT) TEST_ASSERT_EQUAL_STRING(meta(t.sig).name, t.id);
        // Every row is a field the firmware sends, with a signal to hold its value.
        TEST_ASSERT_TRUE_MESSAGE(t.sig < SIG_COUNT && t.msg < E::MSG_COUNT, t.id);
    }
    TEST_ASSERT_EQUAL_INT(-1, Canbox::raise112().findField("nope"));
    // The bonnet goes out in 0x24 D1 b7. A car value the protocol has no field
    // for (the battery's volts: the head unit measures its own) is not a row
    // here but a signal on «Сигнали».
    TEST_ASSERT_TRUE(Canbox::raise112().findField("bonnet") >= 0);
    TEST_ASSERT_EQUAL_INT(-1, Canbox::raise112().findField("batt_v"));
}

// Every group has an id for the catalog and a tag for the panel menu, each
// unique. The side of «Сигнали» is computed from the source: the car's for a
// CAN row, Derived or a formula; the head unit's alone for a constant, a pin
// or nothing.
void test_a_silent_bus_zeroes_speed_and_rpm_and_drops_the_rest()
{
    State s;
    s.set(SIG_SPEED, 8700, 100);
    s.set(SIG_RPM, 2500, 100);
    s.set(SIG_FUEL_LOW, 1, 100);
    s.pin(SIG_BATT_V, 1250);
    s.set(SIG_BOARD_HEAP, 64, 100);
    Expr::SigSet ch;
    s.takeChanged(ch);
    s.busSilent(6000);
    TEST_ASSERT_EQUAL_INT32(64, s.get(SIG_BOARD_HEAP));    // the board's own number is not the bus's
    TEST_ASSERT_TRUE(s.has(SIG_SPEED));
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_SPEED));
    TEST_ASSERT_EQUAL_INT32(0, s.get(SIG_RPM));
    TEST_ASSERT_FALSE(s.has(SIG_FUEL_LOW));
    TEST_ASSERT_EQUAL_INT32(1250, s.get(SIG_BATT_V));      // a pin is not the bus's
    TEST_ASSERT_FALSE(s.has(SIG_ODOMETER));                // never decoded: still nothing
    s.takeChanged(ch);
    TEST_ASSERT_TRUE(ch.has(SIG_SPEED) && ch.has(SIG_FUEL_LOW));   // the rules see it
}

void test_signal_groups_have_ids_and_the_side_is_computed()
{
    for (uint8_t g = 0; g < GRP_COUNT; ++g) {
        TEST_ASSERT_TRUE_MESSAGE(groupId(g)[0] && groupTag(g)[0], groupId(g));
        for (uint8_t h = 0; h < g; ++h) TEST_ASSERT_TRUE_MESSAGE(strcmp(groupId(g), groupId(h)) != 0, groupId(g));
    }
    TEST_ASSERT_EQUAL_STRING("", groupId(GRP_COUNT));
    for (char c : {'c', 'd', 'f', 'r', 'h'}) TEST_ASSERT_TRUE(fromCar(c));
    // The board's own signals: a group of their own, found by name like any other.
    for (const char* n : {"board_heap", "board_heap_min", "board_psram", "board_uptime", "hu_quiet"}) {
        const uint8_t sg = sigByName(n);
        TEST_ASSERT_TRUE_MESSAGE(sg < SIG_USER_0 && fromBoard(sg), n);
        TEST_ASSERT_EQUAL_UINT8(GRP_BOARD, meta(sg).group);
    }
    TEST_ASSERT_FALSE(fromBoard(SIG_SPEED));
    TEST_ASSERT_FALSE(fromBoard(SIG_USER_0));
    for (char c : {'k', 'p', 'o', '?'}) TEST_ASSERT_FALSE(fromCar(c));
}

void test_every_sent_raise_target_changes_its_message()
{
    // Min and max of the field must give two different frames from its
    // message's builder: the row is wired to the bytes it claims.
    namespace RT = Canbox::RaiseTargets;
    E e;
    e.setFieldMap(fields({own(SIG_PRND), own(SIG_ENG_TEMP), own(SIG_FUEL_PCT)}));   // the fields that start off
    for (uint8_t i = 0; i < RT::count(); ++i) {
        const Canbox::TargetView t = RT::at(i);
        State s;
        // The fields that gate a message (trips ride on the odometer's 0x7D 04):
        // /api/map/test answers 409 until the gate has a value.
        s.pin(SIG_ODOMETER, 1);
        s.pin(SIG_TPMS_PRESENT, 1);
        s.pin(SIG_HYBRID_PRESENT, 1);
        s.pin(SIG_RADAR_ENABLE, 1);
        uint8_t a[64], b[64], la = 0, lb = 0;
        s.pin(t.sig, t.min);
        TEST_ASSERT_TRUE_MESSAGE(e.preview(t.msg, s, a, la), t.id);
        s.pin(t.sig, t.max);
        TEST_ASSERT_TRUE_MESSAGE(e.preview(t.msg, s, b, lb), t.id);
        TEST_ASSERT_TRUE_MESSAGE(la != lb || memcmp(a, b, la) != 0, t.id);
    }
    // And every signal the emitter reads has a row (only the 8 it does not
    // send are missing). The Mégane broadcast signals from SIG_FUEL_LEVEL on
    // have no Raise field, except the selector probe, SIG_PRND, the bonnet,
    // the tank in per cent and the heated rear window (0x28 D4 b6); the
    // battery's volts have no field: not a row.
    bool listed[SIG_COUNT] = {};
    uint8_t n = 0;
    for (uint8_t i = 0; i < RT::count(); ++i) {
        const uint8_t sg = RT::at(i).sig;
        if (sg < SIG_COUNT && !listed[sg]) { listed[sg] = true; ++n; }
    }
    TEST_ASSERT_EQUAL_UINT8(SIG_FUEL_LEVEL - 7 + 4, n);
    TEST_ASSERT_TRUE(listed[SIG_REAR_DEFROST]);
    TEST_ASSERT_TRUE(listed[SIG_FUEL_PCT]);
    TEST_ASSERT_TRUE(listed[SIG_PRND]);
    TEST_ASSERT_TRUE(listed[SIG_BONNET]);
    TEST_ASSERT_FALSE(listed[SIG_BATT_V]);   // no field: not a row since 1.7.1
}

void test_raise_values_place_the_decimal_point()
{
    namespace RT = Canbox::RaiseTargets;
    char b[16];
    TEST_ASSERT_EQUAL_STRING("47.00", Fixed::text(b, sizeof(b), 4700, 2));
    TEST_ASSERT_EQUAL_STRING("-0.5", Fixed::text(b, sizeof(b), -5, 1));
    TEST_ASSERT_EQUAL_STRING("-40", Fixed::text(b, sizeof(b), -40, 0));
    TEST_ASSERT_EQUAL_STRING("655.35", Fixed::text(b, sizeof(b), 65535, 2));
    TEST_ASSERT_EQUAL_STRING("52.5", Fixed::text(b, sizeof(b), 52500, 3, true));
    TEST_ASSERT_EQUAL_STRING("47", Fixed::text(b, sizeof(b), 4700, 2, true));
    TEST_ASSERT_EQUAL_STRING("-2147483.648", Fixed::text(b, sizeof(b), INT32_MIN, 3));
    int32_t v = 0;
    TEST_ASSERT_TRUE(Canbox::toFixed(47.004, 2, v));
    TEST_ASSERT_EQUAL_INT32(4700, v);
    TEST_ASSERT_TRUE(Canbox::toFixed(-12.3, 1, v));
    TEST_ASSERT_EQUAL_INT32(-123, v);
    TEST_ASSERT_FALSE(Canbox::toFixed(1e12, 0, v));
}

// ---- head-unit fields that start off, and the old experiment switches ---------------

static int g_sub09, g_cmd21, g_cmd22, g_cmd23;
static uint8_t g_odo[16];
static void expCapture(const uint8_t* f, uint8_t n, void*)
{
    if (f[1] == 0x7D && f[3] == 0x09) ++g_sub09;
    if (f[1] == 0x7D && f[3] == 0x04 && n <= sizeof(g_odo)) memcpy(g_odo, f, n);
    g_cmd21 += f[1] == 0x21;
    g_cmd22 += f[1] == 0x22;
    g_cmd23 += f[1] == 0x23;
}

// Field rules on the RAV4 frames: each fills its field from its source,
// nothing else (the coolant, the tank % in 7D 04, range and consumption from
// the board).
void test_field_rules_fill_their_frames()
{
    State s;
    auto car = [&](uint32_t now) {                  // the car keeps sending them (FieldView ages them)
        s.set(SIG_ENG_TEMP, 90, now);
        s.set(SIG_FUEL_PCT, 516, now);              // 31 L of 60 (Derived)
        s.set(SIG_ODO_CLUSTER, 123456, now);
        s.set(SIG_CONS_INST, 72, now);
        s.set(SIG_CONS_AVG, 65, now);
        s.set(SIG_RANGE_CALC, 477, now);
    };
    car(1);
    E e;
    e.begin(expCapture, nullptr);
    TEST_ASSERT_EQUAL_UINT8(0, e.fieldMap().count());
    uint32_t base = 0;
    auto run = [&](const FieldMap& m) {
        g_sub09 = g_cmd21 = g_cmd22 = g_cmd23 = 0;
        memset(g_odo, 0, sizeof(g_odo));
        e.setFieldMap(m);
        base += 100000;
        for (uint32_t t = 0; t < 12000; t += 100) { car(base + t); e.tick(s, base + t); }
    };
    const FieldMap none, coolant = fields({own(SIG_ENG_TEMP)}), tank = fields({own(SIG_FUEL_PCT)});
    const FieldMap board = fields({from(SIG_RANGE, SIG_RANGE_CALC), from(SIG_FUEL_INST, SIG_CONS_INST),
                                   from(SIG_FUEL_AVG, SIG_CONS_AVG)});
    run(none);                                      // nothing new reaches the head unit
    TEST_ASSERT_EQUAL_INT(0, g_sub09);
    TEST_ASSERT_EQUAL_INT(0, g_cmd21 + g_cmd22 + g_cmd23);
    // No 0x5FD: the cluster's odometer (0x5C5) still goes in 7D 04, F2 08 in D4-D5.
    const uint8_t plain[] = {0x2E, 0x7D, 0x0C, 0x04, 0x40, 0xE2, 0x01, 0xF2, 0x08};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(plain, g_odo, sizeof(plain));
    run(coolant);
    TEST_ASSERT_TRUE(g_sub09 > 0);
    TEST_ASSERT_EQUAL_INT(0, g_cmd22);
    run(tank);                                      // 51.6 % in D4-D5
    TEST_ASSERT_EQUAL_INT(0, g_sub09);
    const uint8_t odo[] = {0x2E, 0x7D, 0x0C, 0x04, 0x40, 0xE2, 0x01, 0x04, 0x02};   // 516 = 51.6 % x10
    TEST_ASSERT_EQUAL_HEX8_ARRAY(odo, g_odo, sizeof(odo));
    run(board);
    TEST_ASSERT_TRUE(g_cmd21 > 0 && g_cmd22 > 0 && g_cmd23 > 0);
    // A rule is the field's source: a value of the field's own signal is not read.
    uint8_t frame[64], len = 0;
    TEST_ASSERT_TRUE(e.preview(E::MSG_FUEL_INST, s, frame, len));
    TEST_ASSERT_EQUAL_HEX8(72, frame[5]);
    s.pin(SIG_FUEL_INST, 99);
    TEST_ASSERT_TRUE(e.preview(E::MSG_FUEL_INST, s, frame, len));
    TEST_ASSERT_EQUAL_HEX8(72, frame[5]);
    // The coolant frame itself: 0x7D 09 [00][78 - 90 = 0xF4]; the tablet
    // shows (78 - D2) mod 256 (owner's sweep 2026-10-25), so 90.
    run(coolant);
    TEST_ASSERT_TRUE(e.preview(E::MSG_COOLANT, s, frame, len));
    const uint8_t cool[] = {0x2E, 0x7D, 0x03, 0x09, 0x00, 0xF4};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(cool, frame, sizeof(cool));
}

static int g_sub06;
static uint8_t g_gear[8];
static void gearCapture(const uint8_t* f, uint8_t n, void*)
{
    if (f[1] == 0x7D && f[3] == 0x06) { ++g_sub06; if (n <= sizeof(g_gear)) memcpy(g_gear, f, n); }
}

// 0x7D 06 is an unknown frame to the tablet: its field starts off, so nothing
// builds it, schedule or test, until the owner maps it; then only from the probe.
void test_selector_probe_goes_out_only_when_its_field_is_on()
{
    State s;
    E e;
    e.begin(gearCapture, nullptr);
    uint8_t frame[64], len = 0;
    g_sub06 = 0;
    s.pin(SIG_PRND, 2);
    for (uint32_t t = 0; t < 5000; t += 100) e.tick(s, 1000 + t);
    TEST_ASSERT_EQUAL_INT(0, g_sub06);
    TEST_ASSERT_FALSE(e.preview(E::MSG_GEAR, s, frame, len));
    TEST_ASSERT_FALSE(e.sendNow(E::MSG_GEAR, s));
    TEST_ASSERT_EQUAL_UINT8(FK_OFF, Canbox::activeProtocol().ruleFor(FieldMap(), SIG_PRND)->kind);
    // On: 0x7D 06 [00][02], and each new value goes out at once.
    e.setFieldMap(fields({own(SIG_PRND)}));
    TEST_ASSERT_NULL(Canbox::activeProtocol().ruleFor(FieldMap(), SIG_SPEED));
    for (uint32_t t = 0; t < 2000; t += 100) e.tick(s, 10000 + t);
    TEST_ASSERT_TRUE(g_sub06 > 0);
    const uint8_t two[] = {0x2E, 0x7D, 0x03, 0x06, 0x00, 0x02};
    TEST_ASSERT_EQUAL_HEX8_ARRAY(two, g_gear, sizeof(two));
    s.pin(SIG_PRND, 9);
    e.tick(s, 12050);
    TEST_ASSERT_EQUAL_HEX8(0x09, g_gear[5]);
    // The probe is clamped to the nibble by its signal's range.
    s.pin(SIG_PRND, 40);
    TEST_ASSERT_TRUE(e.preview(E::MSG_GEAR, s, frame, len));
    TEST_ASSERT_EQUAL_HEX8(0x0F, frame[5]);
    // No probe value: nothing, even with the field on.
    s.unpin(SIG_PRND);
    TEST_ASSERT_FALSE(s.has(SIG_PRND));
    TEST_ASSERT_FALSE(e.preview(E::MSG_GEAR, s, frame, len));
}

// Battery volts in another field (the RAV4 profile has none): batt_v ÷10,
// rounded (12.55 V -> 126), in the field the owner maps it to.
void test_battery_in_another_field()
{
    State s;
    s.set(SIG_BATT_V, 1255, 1);                                      // 12.55 V
    s.set(SIG_ODO_CLUSTER, 1000, 1);
    E e;
    uint8_t f[64], n = 0;
    // 0x21: the range, BE at D4-D5.
    e.setFieldMap(fields({from(SIG_RANGE, SIG_BATT_V, 1, 10)}));
    TEST_ASSERT_TRUE(e.preview(E::MSG_TRIP, s, f, n));
    TEST_ASSERT_EQUAL_HEX8(0x21, f[1]);
    TEST_ASSERT_EQUAL_HEX8(0x00, f[3 + 4]);
    TEST_ASSERT_EQUAL_HEX8(126, f[3 + 5]);
    // 0x7D 04 D4-D5, LE; the cluster's odometer carries the frame.
    e.setFieldMap(fields({from(SIG_FUEL_PCT, SIG_BATT_V, 1, 10)}));
    TEST_ASSERT_TRUE(e.preview(E::MSG_ODO, s, f, n));
    TEST_ASSERT_EQUAL_HEX8(0x04, f[3]);
    TEST_ASSERT_EQUAL_HEX8(126, f[3 + 4]);
    TEST_ASSERT_EQUAL_HEX8(0x00, f[3 + 5]);
    // 0x23: the current value, BE at D1-D2.
    e.setFieldMap(fields({from(SIG_FUEL_AVG, SIG_BATT_V, 1, 10)}));
    TEST_ASSERT_TRUE(e.preview(E::MSG_FUEL_HIST, s, f, n));
    TEST_ASSERT_EQUAL_HEX8(0x23, f[1]);
    TEST_ASSERT_EQUAL_HEX8(0x00, f[3 + 1]);
    TEST_ASSERT_EQUAL_HEX8(126, f[3 + 2]);
    // None: 0x23 has nothing to say, 0x7D 04 keeps F2 08.
    e.setFieldMap(FieldMap());
    TEST_ASSERT_FALSE(e.preview(E::MSG_FUEL_HIST, s, f, n));
    TEST_ASSERT_TRUE(e.preview(E::MSG_ODO, s, f, n));
    TEST_ASSERT_EQUAL_HEX8(0xF2, f[3 + 4]);
    TEST_ASSERT_EQUAL_HEX8(0x08, f[3 + 5]);
}

// The climate overlay pops on a changed 0x28. The outside temperature in it
// is held: flicker never changes the frame, a lasting change does after the
// hold, a test pin at once.
void test_outside_temp_is_held_against_flicker()
{
    Canbox::TempHold h;
    TEST_ASSERT_EQUAL_INT32(12, h.step(12, 0));          // the first reading at once
    TEST_ASSERT_EQUAL_INT32(12, h.step(13, 1000));       // flicker 12/13 ...
    TEST_ASSERT_EQUAL_INT32(12, h.step(12, 2000));
    TEST_ASSERT_EQUAL_INT32(12, h.step(13, 3000));       // ... the hold restarts
    TEST_ASSERT_EQUAL_INT32(12, h.step(13, 3000 + Canbox::TempHold::HOLD_MS - 1));
    TEST_ASSERT_EQUAL_INT32(13, h.step(13, 3000 + Canbox::TempHold::HOLD_MS));
    TEST_ASSERT_EQUAL_INT32(13, h.step(13, 200000));
}

static int g_frames28;
static uint8_t g_d5[8];
static void cap28(const uint8_t* f, uint8_t n, void*)
{
    if (f[1] == 0x28) { if (g_frames28 < 8 && n > 8) g_d5[g_frames28] = f[3 + 5]; ++g_frames28; }
}

void test_climate_frame_changes_only_on_a_lasting_value()
{
    State s;
    E e;
    e.begin(cap28, nullptr);
    g_frames28 = 0;
    uint32_t t = 0;
    // 30 minutes of a reading flickering between 12 and 13 C every 2 s.
    for (int i = 0; i < 900; ++i) {
        t += 2000;
        s.set(SIG_OUT_TEMP, (i & 1) ? 13 : 12, t);
        e.tick(s, t);
    }
    TEST_ASSERT_TRUE(g_frames28 > 0);
    TEST_ASSERT_EQUAL_UINT32(0, e.climateChanges());     // one value the whole time
    // A real change, held for a minute: one change.
    for (int i = 0; i < 40; ++i) { t += 2000; s.set(SIG_OUT_TEMP, 15, t); e.tick(s, t); }
    TEST_ASSERT_EQUAL_UINT32(1, e.climateChanges());
    // A pinned test value goes at once.
    s.pin(SIG_OUT_TEMP, 20);
    uint8_t f[64], n = 0;
    TEST_ASSERT_TRUE(e.preview(E::MSG_CLIMATE, s, f, n));
    TEST_ASSERT_EQUAL_HEX8((20 + 40) * 2, f[3 + 5]);
}

// The panel bytes never go out on guessed rows: only a measured signal or a
// hand-pinned one may open the overlay. With nothing trusted and no outside
// temperature there is no 0x28 at all.
void test_ac_form_needs_a_trusted_signal()
{
    State s;
    E e;
    uint8_t f[64], n = 0;
    s.set(SIG_AC_ON, 1, 10);                                     // decoded, not measured
    Vehicle::setVerified(SIG_AC_ON, false);
    TEST_ASSERT_FALSE(E::acTrusted(s));
    TEST_ASSERT_FALSE(e.preview(E::MSG_CLIMATE, s, f, n));
    Vehicle::setVerified(SIG_AC_ON, true);                       // measured in the car
    TEST_ASSERT_TRUE(e.preview(E::MSG_CLIMATE, s, f, n));
    TEST_ASSERT_EQUAL_HEX8(0x80, f[3]);
    Vehicle::setVerified(SIG_AC_ON, false);
    State p;
    p.pin(SIG_AC_FAN, 3);                                        // a test or a constant
    TEST_ASSERT_TRUE(E::acTrusted(p));
    TEST_ASSERT_TRUE(e.preview(E::MSG_CLIMATE, p, f, n));
}

// Step 7: the diagnostic reads' signals, by name like the others.
void test_diag_signals_have_names()
{
    TEST_ASSERT_EQUAL_UINT8(SIG_IND_FAULT_L, sigByName("ind_fault_l"));
    TEST_ASSERT_EQUAL_UINT8(SIG_IND_CUR_R, sigByName("ind_cur_r"));
    TEST_ASSERT_EQUAL_UINT8(SIG_ENG_DTC_N, sigByName("eng_dtc_n"));
    TEST_ASSERT_EQUAL_UINT8(SIG_ENG_BATT, sigByName("eng_batt"));
    TEST_ASSERT_TRUE(fromDiag(SIG_ENG_BATT));
    TEST_ASSERT_TRUE(SIG_ENG_BATT < SIG_USER_0);
    // the boost the app reads from 21 A0 (2026-12-15): a diagnostic signal, bar x100
    TEST_ASSERT_EQUAL_UINT8(SIG_BOOST, sigByName("boost"));
    TEST_ASSERT_TRUE(fromDiag(SIG_BOOST));
    TEST_ASSERT_EQUAL_INT32(-100, meta(SIG_BOOST).min);
    TEST_ASSERT_EQUAL_UINT8(2, meta(SIG_BOOST).decimals);
    TEST_ASSERT_EQUAL_UINT8(51, USER_SIGNALS);   // one given to dtc_climate (2026-12-22)
}

// CAN architecture step 6: where a value came from, as the writer recorded it.
void test_origin_is_what_the_writer_recorded()
{
    State s;
    char b[24];
    TEST_ASSERT_EQUAL_UINT8(Origin::None, s.origin(SIG_SPEED).kind);
    TEST_ASSERT_EQUAL_STRING("", s.origin(SIG_SPEED).text(b, sizeof(b)));
    s.set(SIG_SPEED, 5000, 10, Origin::frame(0x354));
    TEST_ASSERT_EQUAL_UINT8(Origin::Frame, s.origin(SIG_SPEED).kind);
    TEST_ASSERT_EQUAL_STRING("A 0x354", s.origin(SIG_SPEED).text(b, sizeof(b)));
    s.set(SIG_CABIN_TEMP, 215, 10, Origin::diag(0x744));
    TEST_ASSERT_EQUAL_STRING("A diag 0x744", s.origin(SIG_CABIN_TEMP).text(b, sizeof(b)));
    s.set(SIG_CABIN_TEMP, 220, 20);                          // no origin given: the recorded one stays
    TEST_ASSERT_EQUAL_UINT8(Origin::Diag, s.origin(SIG_CABIN_TEMP).kind);
    s.pin(SIG_SPEED, 0);                                     // a pin is pinned(), not an origin
    TEST_ASSERT_EQUAL_UINT8(Origin::Frame, s.origin(SIG_SPEED).kind);
    s.busSilent(30);                                         // its zero keeps the frame's origin
    TEST_ASSERT_EQUAL_UINT8(Origin::Frame, s.origin(SIG_SPEED).kind);
    s.set(SIG_RANGE, 400, 40, Origin::of(Origin::Formula));
    TEST_ASSERT_EQUAL_STRING("formula", s.origin(SIG_RANGE).text(b, sizeof(b)));
    s.set(SIG_GEAR, 3, 40, Origin::of(Origin::Derived));
    TEST_ASSERT_EQUAL_STRING("derived", s.origin(SIG_GEAR).text(b, sizeof(b)));
    s.set(SIG_BOARD_HEAP, 99, 40, Origin::of(Origin::Board));
    TEST_ASSERT_EQUAL_STRING("board", s.origin(SIG_BOARD_HEAP).text(b, sizeof(b)));
    s.set(SIG_ODOMETER, 123456, 40, Origin::of(Origin::Keep));
    TEST_ASSERT_EQUAL_STRING("keep", s.origin(SIG_ODOMETER).text(b, sizeof(b)));
    s.set(SIG_SPEED, 1, 50, Origin::frame(0x18DAF110, true));
    TEST_ASSERT_EQUAL_STRING("A ext", s.origin(SIG_SPEED).text(b, sizeof(b)));
}


// The app's signals (mo-protocol-2.0.md §13): origin "app", "--" 30 s after
// the last set, a fresh bus value wins, a pin wins.
void test_app_signal_goes_stale_after_30_s()
{
    State s;
    char b[16];
    TEST_ASSERT_TRUE(s.setApp(SIG_CABIN_TEMP, 215, 1000));
    TEST_ASSERT_TRUE(s.has(SIG_CABIN_TEMP));
    TEST_ASSERT_EQUAL_INT32(215, s.get(SIG_CABIN_TEMP));
    TEST_ASSERT_EQUAL_UINT8(Origin::App, s.origin(SIG_CABIN_TEMP).kind);
    TEST_ASSERT_EQUAL_STRING("app", s.origin(SIG_CABIN_TEMP).text(b, sizeof(b)));
    TEST_ASSERT_EQUAL_UINT8(0, s.expireApp(1000 + State::APP_STALE_MS));        // exactly 30 s: still there
    TEST_ASSERT_TRUE(s.has(SIG_CABIN_TEMP));
    TEST_ASSERT_EQUAL_UINT8(1, s.expireApp(1001 + State::APP_STALE_MS));
    TEST_ASSERT_FALSE(s.has(SIG_CABIN_TEMP));
}

// The car, 2026-12-15 (boot 2151): Companion's climate reads came every ~5 s
// (21 C1 replies at 565.6, 570.8, 575.9 ... s, blackbox dump 8), then its
// poll backed off after timeouts (8.1, 18.2, 67.3, 85.9 min) with the app
// still on USB, and the climate screen showed "--" in between. With the app
// linked the last value stays (APP_HOLD_MS); the app gone, 30 s as before.
void test_app_value_held_while_the_app_is_linked_car_2151()
{
    State s;
    const uint32_t replies[] = {565576, 570767, 575937, 581107, 586302};   // ms, the car's 61 C1 replies
    for (uint32_t t : replies) TEST_ASSERT_TRUE(s.setApp(SIG_CABIN_TEMP, 235, t));
    const uint32_t last = replies[4];
    // The poll backs off: no set for a minute, the app still on the link.
    TEST_ASSERT_EQUAL_UINT8(0, s.expireApp(last + 60000, true));
    TEST_ASSERT_TRUE(s.has(SIG_CABIN_TEMP));
    TEST_ASSERT_EQUAL_INT32(235, s.get(SIG_CABIN_TEMP));
    TEST_ASSERT_EQUAL_UINT8(0, s.expireApp(last + State::APP_HOLD_MS, true));
    TEST_ASSERT_EQUAL_UINT8(1, s.expireApp(last + State::APP_HOLD_MS + 1, true));   // a cap, not forever
    // The app gone: 30 s.
    State g;
    g.setApp(SIG_CABIN_TEMP, 235, 1000);
    TEST_ASSERT_EQUAL_UINT8(0, g.expireApp(1000 + State::APP_STALE_MS, false));
    TEST_ASSERT_EQUAL_UINT8(1, g.expireApp(1001 + State::APP_STALE_MS, false));
    // Linked for a while, then gone: the 30 s count from the last set.
    State h;
    h.setApp(SIG_CABIN_TEMP, 235, 1000);
    TEST_ASSERT_EQUAL_UINT8(0, h.expireApp(1000 + 120000, true));
    TEST_ASSERT_EQUAL_UINT8(1, h.expireApp(1000 + 120001, false));
}

void test_app_signal_kept_fresh_by_a_new_set()
{
    State s;
    s.setApp(SIG_CABIN_TEMP, 215, 1000);
    s.setApp(SIG_CABIN_TEMP, 216, 25000);
    TEST_ASSERT_EQUAL_UINT8(0, s.expireApp(40000));
    TEST_ASSERT_EQUAL_INT32(216, s.get(SIG_CABIN_TEMP));
    TEST_ASSERT_EQUAL_UINT8(1, s.expireApp(55001));
}

void test_app_signal_clear_and_the_bus_wins()
{
    State s;
    s.setApp(SIG_CABIN_TEMP, 215, 1000);
    TEST_ASSERT_TRUE(s.clearApp(SIG_CABIN_TEMP));
    TEST_ASSERT_FALSE(s.has(SIG_CABIN_TEMP));
    TEST_ASSERT_FALSE(s.clearApp(SIG_CABIN_TEMP));
    // A fresh bus value stands; the app cannot clear it either.
    s.set(SIG_SPEED, 5000, 2000, Origin::frame(0x354));
    TEST_ASSERT_FALSE(s.setApp(SIG_SPEED, 100, 3000));
    TEST_ASSERT_FALSE(s.clearApp(SIG_SPEED));
    TEST_ASSERT_EQUAL_INT32(5000, s.get(SIG_SPEED));
    // The bus value gone stale (30 s), the app's may take its place.
    TEST_ASSERT_TRUE(s.setApp(SIG_SPEED, 100, 2000 + State::APP_STALE_MS + 1));
    TEST_ASSERT_EQUAL_INT32(100, s.get(SIG_SPEED));
    // A pin wins over all; the bus going silent leaves the app's value to its own clock.
    s.pin(SIG_CABIN_TEMP, 50);
    TEST_ASSERT_FALSE(s.setApp(SIG_CABIN_TEMP, 1, 5000));
    s.unpin(SIG_CABIN_TEMP);
    s.setApp(SIG_CABIN_TEMP, 215, 6000);
    s.busSilent(7000);
    TEST_ASSERT_TRUE(s.has(SIG_CABIN_TEMP));
}

// ---- every SIG_ constant names its own table row (generated) ----
// The table (Signals.cpp kMeta) is indexed by the enum's order; its size is
// static_assert'ed, its order is not: a signal added in one place and another
// dropped elsewhere keeps the count and moves every name in between (2.0.2:
// boost added, wifi_rssi dropped, on two branches). Each constant against the
// name it must give. tools/sig_pairs.py writes this list from
// the two files: run it again when a signal is added, dropped or moved.
void test_every_signal_constant_names_its_row()
{
    struct P { uint8_t s; const char* name; };
    static const P kPairs[] = {
        {SIG_SPEED, "speed"},
        {SIG_RPM, "rpm"},
        {SIG_STEERING, "steering"},
        {SIG_ODOMETER, "odometer"},
        {SIG_OUT_TEMP, "out_temp"},
        {SIG_ENG_TEMP, "eng_temp"},
        {SIG_DOOR_FL, "door_fl"},
        {SIG_DOOR_FR, "door_fr"},
        {SIG_DOOR_RL, "door_rl"},
        {SIG_DOOR_RR, "door_rr"},
        {SIG_BOOT, "boot"},
        {SIG_REVERSE, "reverse"},
        {SIG_HANDBRAKE, "handbrake"},
        {SIG_BRAKE, "brake"},
        {SIG_KEY_ON, "key_on"},
        {SIG_KEY_ACC, "key_acc"},
        {SIG_BACKLIGHT, "backlight"},
        {SIG_LIGHT_POS, "light_pos"},
        {SIG_LIGHT_DIPPED, "light_dip"},
        {SIG_LIGHT_MAIN, "light_main"},
        {SIG_IND_LEFT, "ind_left"},
        {SIG_IND_RIGHT, "ind_right"},
        {SIG_FOG_FRONT, "fog_front"},
        {SIG_FOG_REAR, "fog_rear"},
        {SIG_AVG_SPEED, "avg_speed"},
        {SIG_TRIP1, "trip1"},
        {SIG_TRIP2, "trip2"},
        {SIG_TRIP_ELAPSED, "trip_min"},
        {SIG_RANGE, "range"},
        {SIG_FUEL_INST, "fuel_inst"},
        {SIG_FUEL_AVG, "fuel_avg"},
        {SIG_AC_ON, "ac_on"},
        {SIG_AC_COMPRESSOR, "ac_compressor"},
        {SIG_AC_RECIRC, "ac_recirc"},
        {SIG_AC_AUTO_HI, "ac_auto_hi"},
        {SIG_AC_AUTO_LO, "ac_auto_lo"},
        {SIG_AC_DUAL, "ac_dual"},
        {SIG_AC_MAX_FRONT, "ac_max_front"},
        {SIG_AC_REAR, "ac_rear"},
        {SIG_AC_VENT_UP, "ac_vent_up"},
        {SIG_AC_VENT_FACE, "ac_vent_face"},
        {SIG_AC_VENT_FLOOR, "ac_vent_floor"},
        {SIG_AC_DISPLAY_REQ, "ac_display_req"},
        {SIG_AC_FAN, "ac_fan"},
        {SIG_AC_TEMP_DRV, "ac_temp_drv"},
        {SIG_AC_TEMP_PASS, "ac_temp_pass"},
        {SIG_AC_DEFOG, "ac_defog"},
        {SIG_AC_AQS, "ac_aqs"},
        {SIG_AC_ECO, "ac_eco"},
        {SIG_AC_UNIT_F, "ac_unit_f"},
        {SIG_SEAT_HEAT_DRV, "seat_heat_drv"},
        {SIG_SEAT_HEAT_PASS, "seat_heat_pass"},
        {SIG_SEAT_VENT_DRV, "seat_vent_drv"},
        {SIG_SEAT_VENT_PASS, "seat_vent_pass"},
        {SIG_RADAR_RL, "radar_rl"},
        {SIG_RADAR_RLM, "radar_rlm"},
        {SIG_RADAR_RRM, "radar_rrm"},
        {SIG_RADAR_RR, "radar_rr"},
        {SIG_RADAR_FR, "radar_fr"},
        {SIG_RADAR_FRM, "radar_frm"},
        {SIG_RADAR_FLM, "radar_flm"},
        {SIG_RADAR_FL, "radar_fl"},
        {SIG_RADAR_ENABLE, "radar_enable"},
        {SIG_RADAR_DISPLAY, "radar_display"},
        {SIG_RADAR_FAR, "radar_far"},
        {SIG_RADAR_VOLUME, "radar_volume"},
        {SIG_TPMS_PRESENT, "tpms_present"},
        {SIG_TPMS_ALARM, "tpms_alarm"},
        {SIG_TPMS_SHOW_SPARE, "tpms_spare_on"},
        {SIG_TPMS_DIAGRAM, "tpms_diagram"},
        {SIG_TPMS_UNIT, "tpms_unit"},
        {SIG_TPMS_FL, "tpms_fl"},
        {SIG_TPMS_FR, "tpms_fr"},
        {SIG_TPMS_RL, "tpms_rl"},
        {SIG_TPMS_RR, "tpms_rr"},
        {SIG_TPMS_SPARE, "tpms_spare"},
        {SIG_AMP_FAD, "amp_fad"},
        {SIG_AMP_BAL, "amp_bal"},
        {SIG_AMP_BASS, "amp_bass"},
        {SIG_AMP_TREBLE, "amp_treble"},
        {SIG_AMP_MID, "amp_mid"},
        {SIG_AMP_ASL, "amp_asl"},
        {SIG_AMP_VOLUME, "amp_volume"},
        {SIG_AMP_SDVC, "amp_sdvc"},
        {SIG_AMP_BEEP, "amp_beep"},
        {SIG_NODE_AMP, "node_amp"},
        {SIG_NODE_REAR, "node_rear"},
        {SIG_NODE_360, "node_360"},
        {SIG_NODE_360_CUTIN, "node_360_cutin"},
        {SIG_AMP_POWER, "amp_power"},
        {SIG_MUTE, "mute"},
        {SIG_SET_DRL, "set_drl"},
        {SIG_SET_LAMP_SENS, "set_lamp_sens"},
        {SIG_SET_ROOM_DELAY, "set_room_delay"},
        {SIG_SET_LAMP_AUTOOFF, "set_lamp_autooff"},
        {SIG_SET_LOCK1, "set_lock1"},
        {SIG_SET_LOCK2, "set_lock2"},
        {SIG_SET_GUIDELINE, "set_guideline"},
        {SIG_SET_RELOCK, "set_relock"},
        {SIG_ILLUM_DELAY, "illum_delay"},
        {SIG_VSET_RADAR_DIST, "vset_radar_dist"},
        {SIG_VSET_FUEL_UNIT, "vset_fuel_unit"},
        {SIG_VSET_THEME, "vset_theme"},
        {SIG_HYBRID_PRESENT, "hybrid_present"},
        {SIG_HYBRID_BATT, "hybrid_batt"},
        {SIG_HYBRID_FLOW, "hybrid_flow"},
        {SIG_FUEL_LEVEL, "fuel_level"},
        {SIG_FUEL_LOW, "fuel_low"},
        {SIG_FUEL_GAUGE_DIAG, "fuel_gauge_diag"},
        {SIG_ODO_CLUSTER, "odo_cluster"},
        {SIG_FUEL_LEVEL_APV, "fuel_level_apv"},
        {SIG_OIL_LEVEL, "oil_level"},
        {SIG_MIL, "mil"},
        {SIG_SERVICE_KM, "service_km"},
        {SIG_FUEL_COUNTER, "fuel_counter"},
        {SIG_BATT_V, "batt_v"},
        {SIG_OIL_PRESS_SW, "oil_press_sw"},
        {SIG_BATT_LAMP, "batt_lamp"},
        {SIG_AC_COMP_UPC, "ac_comp_upc"},
        {SIG_REAR_DEFROST, "rear_defrost"},
        {SIG_THROTTLE, "throttle"},
        {SIG_CLUTCH, "clutch"},
        {SIG_NEUTRAL, "neutral"},
        {SIG_REVERSE_UPC, "reverse_upc"},
        {SIG_LOCKED, "locked"},
        {SIG_BELT_DRV, "belt_drv"},
        {SIG_BELT_PASS, "belt_pass"},
        {SIG_PASS_PRESENT, "pass_present"},
        {SIG_AIRBAG_FAULT, "airbag_fault"},
        {SIG_PASS_AIRBAG_OFF, "pass_airbag_off"},
        {SIG_ROOF_POS, "roof_pos"},
        {SIG_ROOF_FAULT, "roof_fault"},
        {SIG_CLIM_AIR_SET, "clim_air_set"},
        {SIG_CLIM_FAN_STATE, "clim_fan_state"},
        {SIG_CLIM_AC_SEL, "clim_ac_sel"},
        {SIG_CLIM_EVAP, "clim_evap"},
        {SIG_AC_REQUEST, "ac_request"},
        {SIG_REAR_DEFROST_REQ, "rear_defrost_req"},
        {SIG_WIPERS, "wipers"},
        {SIG_ROLLING, "rolling"},
        {SIG_SUN_LUX, "sun_lux"},
        {SIG_ACCEL_LONG, "accel_long"},
        {SIG_ACCEL_LAT, "accel_lat"},
        {SIG_YAW_RATE, "yaw_rate"},
        {SIG_GEAR, "gear"},
        {SIG_GEAR_RATIO, "gear_ratio"},
        {SIG_FUEL_RATE, "fuel_rate"},
        {SIG_CONS_INST, "cons_inst"},
        {SIG_CONS_AVG, "cons_avg"},
        {SIG_RANGE_CALC, "range_calc"},
        {SIG_TRIP_FUEL, "trip_fuel"},
        {SIG_TRIP_KM, "trip_km"},
        {SIG_PRND, "prnd"},
        {SIG_BONNET, "bonnet"},
        {SIG_INTAKE_TEMP, "intake_temp"},
        {SIG_CABIN_TEMP, "cabin_temp"},
        {SIG_CLIM_SUN, "clim_sun"},
        {SIG_DRIVE_NO_LIGHTS, "drive_no_lights"},
        {SIG_DRIVE_HANDBRAKE, "drive_handbrake"},
        {SIG_FUEL_PCT, "fuel_pct"},
        {SIG_SERVICE_CALC, "service_calc"},
        {SIG_CLIM_SET, "clim_set"},
        {SIG_CLIM_BLOWER, "clim_blower"},
        {SIG_CLIM_DIST, "clim_dist"},
        {SIG_CLIM_RECIRC, "clim_recirc"},
        {SIG_CLIM_AC_REQ, "clim_ac_req"},
        {SIG_CLIM_CLEAR, "clim_clear"},
        {SIG_BOARD_HEAP, "board_heap"},
        {SIG_BOARD_HEAP_MIN, "board_heap_min"},
        {SIG_BOARD_PSRAM, "board_psram"},
        {SIG_BOARD_UPTIME, "board_uptime"},
        {SIG_HU_QUIET, "hu_quiet"},
        {SIG_WHEEL_FL, "wheel_fl"},
        {SIG_WHEEL_FR, "wheel_fr"},
        {SIG_WHEEL_RL, "wheel_rl"},
        {SIG_WHEEL_RR, "wheel_rr"},
        {SIG_STARTER, "starter"},
        {SIG_HEATER_W, "heater_w"},
        {SIG_IND_FAULT_L, "ind_fault_l"},
        {SIG_IND_FAULT_R, "ind_fault_r"},
        {SIG_IND_CUR_L, "ind_cur_l"},
        {SIG_IND_CUR_R, "ind_cur_r"},
        {SIG_ENG_DTC_N, "eng_dtc_n"},
        {SIG_ENG_BATT, "eng_batt"},
        {SIG_BOOST, "boost"},
        {SIG_DTC_ABS, "dtc_abs"},
        {SIG_DTC_DAE, "dtc_dae"},
        {SIG_DTC_CLUSTER, "dtc_cluster"},
        {SIG_DTC_UCH, "dtc_uch"},
        {SIG_DTC_ROOF, "dtc_roof"},
        {SIG_DTC_UPC, "dtc_upc"},
        {SIG_DTC_ESCL, "dtc_escl"},
        {SIG_DTC_AIRBAG, "dtc_airbag"},
        {SIG_DTC_FPA, "dtc_fpa"},
        {SIG_DTC_GEARBOX, "dtc_gearbox"},
        {SIG_DTC_LPG, "dtc_lpg"},
        {SIG_DTC_CLIMATE, "dtc_climate"},
    };
    for (const P& p : kPairs) TEST_ASSERT_EQUAL_STRING_MESSAGE(p.name, meta(p.s).name, p.name);
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_field_rules_fill_their_frames);
    RUN_TEST(test_battery_in_another_field);
    RUN_TEST(test_outside_temp_is_held_against_flicker);
    RUN_TEST(test_climate_frame_changes_only_on_a_lasting_value);
    RUN_TEST(test_ac_form_needs_a_trusted_signal);
    RUN_TEST(test_selector_probe_goes_out_only_when_its_field_is_on);
    RUN_TEST(test_raise_targets_ids_are_unique_and_name_real_signals);
    RUN_TEST(test_every_sent_raise_target_changes_its_message);
    RUN_TEST(test_raise_values_place_the_decimal_point);
    RUN_TEST(test_an_old_doors_length_one_is_migrated_once);
    RUN_TEST(test_the_migration_marker_reads_as_rpm_times_four_in_the_old_layout);
    RUN_TEST(test_pin_beats_can_and_never_goes_stale);
    RUN_TEST(test_pin_makes_an_unknown_signal_sendable);
    RUN_TEST(test_a_value_stamped_after_the_readers_now_is_fresh);
    RUN_TEST(test_pin_is_clamped_to_the_signal_range);
    RUN_TEST(test_every_signal_has_metadata);

    RUN_TEST(test_silent_about_data_it_does_not_have);
    RUN_TEST(test_pinned_temperature_is_emitted_with_the_documented_encoding);
    RUN_TEST(test_send_now_refuses_a_message_with_no_data);
    RUN_TEST(test_on_change_message_beats_its_interval);
    RUN_TEST(test_on_change_sees_the_fifth_payload_byte);
    RUN_TEST(test_disabled_emitter_is_silent_but_send_now_still_works);
    RUN_TEST(test_speed_is_little_endian_hundredths);

    RUN_TEST(test_rpm_goes_on_the_wire_times_four);
    RUN_TEST(test_doors_are_keyed_by_side_not_by_role);
    RUN_TEST(test_doors_defaults_to_length_two);
    RUN_TEST(test_doors_message_carries_the_bonnet);
    RUN_TEST(test_doors_message_carries_the_ignition_bit);
    RUN_TEST(test_doors_length_is_switchable);
    RUN_TEST(test_speed_carries_average_in_the_trailing_pair);
    RUN_TEST(test_steering_is_signed_int16_lsb_first);
    RUN_TEST(test_steering_clamps_and_inverts);
    RUN_TEST(test_trip_is_big_endian_and_history_is_thirteen_bytes);
    RUN_TEST(test_instant_fuel_matches_the_worked_example);

    RUN_TEST(test_one_0x28_carries_the_panel_and_the_outside_temperature);
    RUN_TEST(test_the_panel_packs_the_units_bits);
    RUN_TEST(test_radar_front_is_mirrored_relative_to_rear);
    RUN_TEST(test_rear_radar_is_scheduled_before_front);
    RUN_TEST(test_tpms_unknown_wheels_are_no_data_not_zero);
    RUN_TEST(test_hybrid_stays_silent_until_explicitly_asked_for);
    RUN_TEST(test_lights_match_the_worked_example);
    RUN_TEST(test_odometer_matches_the_worked_example);

    RUN_TEST(test_send_by_cmd_answers_a_request);
    RUN_TEST(test_send_by_cmd_0x28_is_the_one_frame);
    RUN_TEST(test_a_disabled_message_leaves_the_schedule_but_not_the_button);
    RUN_TEST(test_preview_matches_what_is_sent);
    RUN_TEST(test_every_message_has_a_name_and_a_command);

    RUN_TEST(test_tuning_survives_a_blob_round_trip);
    RUN_TEST(test_a_blob_from_another_layout_is_rejected);
    RUN_TEST(test_an_absurd_history_length_falls_back_to_the_spec_value);
    RUN_TEST(test_the_steering_knobs_each_change_the_wire);
    RUN_TEST(test_the_unit_bytes_are_settable);
    RUN_TEST(test_trip_fields_can_be_blanked);
    RUN_TEST(test_radar_polarity_inverts_but_leaves_no_display_alone);
    RUN_TEST(test_the_version_string_is_settable_and_always_sixteen_bytes);
    RUN_TEST(test_the_version_string_follows_the_firmware_unless_the_owner_wrote_one);
    RUN_TEST(test_a_silent_bus_zeroes_speed_and_rpm_and_drops_the_rest);
    RUN_TEST(test_signal_groups_have_ids_and_the_side_is_computed);
    RUN_TEST(test_origin_is_what_the_writer_recorded);
    RUN_TEST(test_diag_signals_have_names);
    RUN_TEST(test_app_signal_goes_stale_after_30_s);
    RUN_TEST(test_app_signal_kept_fresh_by_a_new_set);
    RUN_TEST(test_app_value_held_while_the_app_is_linked_car_2151);
    RUN_TEST(test_app_signal_clear_and_the_bus_wins);
    RUN_TEST(test_every_signal_constant_names_its_row);
    return UNITY_END();
}
