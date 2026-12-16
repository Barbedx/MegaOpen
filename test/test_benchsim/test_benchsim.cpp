#include <unity.h>
#include <stdlib.h>
#include <string.h>
#include <string>
#include <vector>
#include <initializer_list>
#include "benchsim/core/Hub.h"
#include "benchsim/core/Wiring.h"
#include "benchsim/core/Glass.h"
#include "vehicle/CanDecode.h"
#include "vehicle/VehicleState.h"
#include "diag/IsoTp.h"
#include "benchsim/core/ClimRef.h"
#include "benchsim/core/S3000.h"
#include <AffaDisplay.h>
#include "link/LoopbackLink.h"

// The bench emulator's core (src/benchsim/core, docs/design/benchsim.md),
// each part against MegaOpen's own other half: the car's frames through
// CanDecode, the ECUs through Diag::IsoTp and the ClimDiag/S3000 decoders,
// the panel against a real AffaDisplay CarminatDisplay.

using namespace Bsim;

namespace
{
    struct Lines : Log {
        std::vector<std::string> v;
        void line(const char* t) override { v.push_back(t); }
        bool has(const char* part) const
        {
            for (const auto& s : v) if (s.find(part) != std::string::npos) return true;
            return false;
        }
        std::string all() const { std::string a; for (const auto& s : v) a += s + "\n"; return a; }
    };
    struct Bus : Port {
        std::vector<Msg> out;
        bool ok = true;
        bool send(const Msg& m) override { if (ok) out.push_back(m); return ok; }
    };

    Frame toFrame(const Msg& m)
    {
        Frame f;
        f.id = m.id;
        f.len = m.len;
        memcpy(f.data, m.d, 8);
        f.source = Frame::SRC_VH_CAN;
        return f;
    }
}

void setUp() {}
void tearDown() {}

// ---- the car's broadcast ----------------------------------------------------------

void test_drive_frames_decode_back_through_megaopens_table()
{
    CarSim car;
    car.setMode(CarMode::Drive, 0);
    car.model(35000);   // cruising at 90 km/h, 35 s in (first cycle)
    Vehicle::CanDecode dec;
    TEST_ASSERT_TRUE(dec.loadDefaults());
    Vehicle::State s;
    uint8_t n;
    const CarSim::Sched* sc = CarSim::schedule(n);
    for (uint8_t i = 0; i < n; ++i) {
        Msg m;
        TEST_ASSERT_TRUE_MESSAGE(car.encode(sc[i].id, m), "every scheduled id has a decode row");
        dec.apply(toFrame(m), s, 35000);
    }
    TEST_ASSERT_EQUAL_INT32(9000, s.get(Vehicle::SIG_SPEED));
    TEST_ASSERT_EQUAL_INT32(car.sig(Vehicle::SIG_RPM), s.get(Vehicle::SIG_RPM));
    TEST_ASSERT_TRUE(s.get(Vehicle::SIG_RPM) > 2000);
    TEST_ASSERT_EQUAL_INT32(car.sig(Vehicle::SIG_ENG_TEMP), s.get(Vehicle::SIG_ENG_TEMP));
    TEST_ASSERT_EQUAL_INT32(12, s.get(Vehicle::SIG_OUT_TEMP));
    TEST_ASSERT_EQUAL_INT32(car.sig(Vehicle::SIG_ODO_CLUSTER), s.get(Vehicle::SIG_ODO_CLUSTER));
    TEST_ASSERT_EQUAL_INT32(car.sig(Vehicle::SIG_FUEL_LEVEL), s.get(Vehicle::SIG_FUEL_LEVEL));
    TEST_ASSERT_EQUAL_INT32(1, s.get(Vehicle::SIG_LIGHT_DIPPED));
    TEST_ASSERT_EQUAL_INT32(0, s.get(Vehicle::SIG_DOOR_FL));
    TEST_ASSERT_EQUAL_INT32(1, s.get(Vehicle::SIG_BELT_DRV));
    TEST_ASSERT_EQUAL_INT32(0, s.get(Vehicle::SIG_THROTTLE) - car.sig(Vehicle::SIG_THROTTLE) > 5);
    TEST_ASSERT_EQUAL_UINT32(0, dec.invalid());
}

void test_drive_cycle_opens_the_door_and_starts_the_engine()
{
    CarSim car;
    car.setMode(CarMode::Drive, 1000);
    car.model(1000 + 1000);
    TEST_ASSERT_EQUAL(0, car.runState());
    car.model(1000 + 3500);
    TEST_ASSERT_EQUAL(3, car.runState());
    car.model(1000 + 5000);
    TEST_ASSERT_EQUAL(2, car.runState());
    car.model(1000 + 67000);
    TEST_ASSERT_EQUAL_INT32(1, car.sig(Vehicle::SIG_DOOR_FL));
    TEST_ASSERT_EQUAL_INT32(0, car.sig(Vehicle::SIG_SPEED));
    Msg m;
    TEST_ASSERT_TRUE(car.encode(0x60D, m));
    TEST_ASSERT_TRUE((m.d[0] << 16 | m.d[1] << 8 | m.d[2]) & (1u << 19));
}

void test_check_injection_raises_both_flags()
{
    CarSim car;
    car.setMode(CarMode::Drive, 0);
    car.model(30000);
    Msg a, b;
    car.encode(0x181, a);
    car.encode(0x551, b);
    TEST_ASSERT_EQUAL_HEX8(0, a.d[5] & 0x80);
    TEST_ASSERT_EQUAL_HEX8(0, b.d[3] & 0x04);
    TEST_ASSERT_EQUAL_HEX8(2, b.d[5] & 3);
    car.setCheckInj(true);
    car.encode(0x181, a);
    car.encode(0x551, b);
    TEST_ASSERT_EQUAL_HEX8(0x80, a.d[5] & 0x80);
    TEST_ASSERT_EQUAL_HEX8(0x04, b.d[3] & 0x04);
}

void test_drive_rate_and_silent_mode()
{
    CarSim car;
    Bus bus;
    car.tick(0, bus);
    TEST_ASSERT_EQUAL(0, (int)bus.out.size());   // silent until asked
    car.setMode(CarMode::Drive, 0);
    for (uint32_t t = 0; t < 1000; ++t) car.tick(t, bus);
    TEST_ASSERT_TRUE(bus.out.size() > 450 && bus.out.size() < 650);
    car.setMode(CarMode::Replay, 1000);
    const size_t n = bus.out.size();
    for (uint32_t t = 1000; t < 1500; ++t) car.tick(t, bus);
    TEST_ASSERT_EQUAL((int)n, (int)bus.out.size());
}

// ---- the ECUs, against MegaOpen's own ISO-TP client --------------------------------

namespace
{
    // The DUT's side: Diag::IsoTp; frames between it and the hub on one "car bus".
    struct Rig {
        Hub hub;
        Lines log;
        Bus toDut;      // what the ECUs put on the bus
        Bus panel;
        std::vector<Msg> fromDut;
        uint8_t room[256];
        Diag::IsoTp tp{&Rig::send, this, room, sizeof(room)};
        uint32_t now = 0;

        static bool send(uint32_t id, const uint8_t* d, uint8_t len, void* ctx)
        {
            Msg m;
            m.id = id;
            m.len = len;
            memcpy(m.d, d, len);
            static_cast<Rig*>(ctx)->fromDut.push_back(m);
            return true;
        }
        Diag::IsoTp::Status ask(uint32_t tx, uint32_t rx, std::initializer_list<uint8_t> q, uint32_t maxMs = 8000)
        {
            std::vector<uint8_t> r(q);
            tp.clear();
            TEST_ASSERT_TRUE(tp.start(tx, rx, r.data(), (uint16_t)r.size(), now, 1000));
            for (uint32_t i = 0; i < maxMs && tp.status() == Diag::IsoTp::Status::Waiting; ++i, ++now) {
                for (size_t k = 0; k < fromDut.size(); ++k) hub.onCar(fromDut[k], now, toDut, log);
                fromDut.clear();
                hub.tick(now, toDut, panel, log);
                for (const Msg& m : toDut.out) tp.onFrame(m.id, m.d, m.len, now);
                toDut.out.clear();
                tp.tick(now);
            }
            return tp.status();
        }
    };
    using St = Diag::IsoTp::Status;
}

void test_climate_21C1_multi_frame_decodes()
{
    Rig r;
    r.hub.car.setMode(CarMode::Silent, 0);
    r.hub.car.set(Vehicle::SIG_OUT_TEMP, 12);
    r.hub.car.set(Vehicle::SIG_ENG_TEMP, 85);
    r.hub.car.set(Vehicle::SIG_BATT_V, 1410);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0xC1}) == St::Ok);
    Diag::ClimValues v;
    TEST_ASSERT_TRUE(Diag::decode21C1(r.tp.reply(), (uint8_t)r.tp.replyLen(), v));
    TEST_ASSERT_EQUAL_INT16(215, v.cabinX10);
    TEST_ASSERT_EQUAL_INT16(12, v.outsideC);
    TEST_ASSERT_EQUAL_INT16(85, v.coolantC);
    TEST_ASSERT_TRUE(r.log.has("FC clim 30 00 00"));
    TEST_ASSERT_TRUE(r.log.has("REQ clim 21 C1"));
}

void test_climate_2190_only_in_the_session()
{
    Rig r;
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0x90}) == St::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x80, r.tp.nrc());
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x10, 0xC0}) == St::Ok);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x3E, 0x01}) == St::Ok);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0x90}) == St::Ok);
    Diag::Clim2190 c;
    TEST_ASSERT_TRUE(Diag::decode2190(r.tp.reply(), (uint8_t)r.tp.replyLen(), c));
    TEST_ASSERT_EQUAL_UINT16(200, c.setX10);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x10, 0x81}) == St::Ok);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0x90}) == St::Negative);
}

void test_uch_indicator_faults()
{
    Rig r;
    Bus p;
    r.hub.command("uch fault left", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.ask(0x745, 0x765, {0x10, 0xC0}) == St::Ok);
    TEST_ASSERT_TRUE(r.ask(0x745, 0x765, {0x21, 0x14}) == St::Ok);
    Diag::Indicators ind;
    TEST_ASSERT_TRUE(Diag::decode2114(r.tp.reply(), (uint8_t)r.tp.replyLen(), ind));
    TEST_ASSERT_TRUE(ind.leftOpen);
    TEST_ASSERT_TRUE(ind.leftOpenStored);
    TEST_ASSERT_FALSE(ind.rightOpen);
    TEST_ASSERT_TRUE(r.ask(0x745, 0x765, {0x21, 0x15}) == St::Ok);
    uint16_t left = 1, right = 0;
    TEST_ASSERT_TRUE(Diag::decode2115(r.tp.reply(), (uint8_t)r.tp.replyLen(), left, right));
    TEST_ASSERT_EQUAL_UINT16(0, left);
    TEST_ASSERT_EQUAL_UINT16(0x1F4, right);
}

void test_engine_stop_frame_reads_and_codes()
{
    Rig r;
    r.hub.car.set(Vehicle::SIG_RPM, 2345);
    r.hub.car.set(Vehicle::SIG_ENG_TEMP, 88);
    // As the car's: nothing of its own outside the 10 C0 session.
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x17, 0xFF, 0x00}) == St::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x80, r.tp.nrc());
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x10, 0xC0}) == St::Ok);
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x17, 0xFF, 0x00}) == St::Ok);
    Diag::EngDtc d[4];
    uint8_t cnt = 9;
    TEST_ASSERT_TRUE(Diag::decodeEngDtc(r.tp.reply(), (uint8_t)r.tp.replyLen(), d, 4, cnt));
    TEST_ASSERT_EQUAL(0, cnt);
    Bus p;
    r.hub.command("checkinj on", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x17, 0xFF, 0x00}) == St::Ok);
    TEST_ASSERT_TRUE(Diag::decodeEngDtc(r.tp.reply(), (uint8_t)r.tp.replyLen(), d, 4, cnt));
    TEST_ASSERT_EQUAL(2, cnt);
    TEST_ASSERT_EQUAL_HEX16(0x0300, d[0].code);
    // Every 21 xx DDT lists, at DDT's length; 21 A0 carries the rpm and the coolant.
    for (size_t i = 0; i < S3k::reqCount(); ++i) {
        const S3k::Req& q = S3k::req(i);
        TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x21, q.pid}) == St::Ok);
        TEST_ASSERT_EQUAL_UINT16(q.minBytes, r.tp.replyLen());
        if (q.pid != 0xA0) continue;
        for (uint16_t k = 0; k < q.count; ++k) {
            const S3k::Field& f = S3k::field(q.first + k);
            char v[48];
            const char* nm = S3k::str(f.name);
            if (!strcmp(nm, "Regime moteur")) { S3k::value(r.tp.reply(), (uint8_t)r.tp.replyLen(), f, v, sizeof(v)); TEST_ASSERT_EQUAL_STRING("2345", v); }
            if (!strcmp(nm, "Temperature eau mesuree")) { S3k::value(r.tp.reply(), (uint8_t)r.tp.replyLen(), f, v, sizeof(v)); TEST_ASSERT_FLOAT_WITHIN(0.7f, 88.0f, (float)atof(v)); }
        }
    }
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x21, 0x01}) == St::Negative);
}

void test_ecu_modes_pending_timeout_negative()
{
    Rig r;
    Bus p;
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x10, 0xC0}) == St::Ok);
    r.hub.command("ecu eng pending", 0, r.toDut, p, r.log);
    const uint32_t t0 = r.now;
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x21, 0xA0}) == St::Ok);
    TEST_ASSERT_TRUE(r.now - t0 >= Ecu::PENDING_MS);
    TEST_ASSERT_TRUE(r.log.has("PENDING eng 7F 21 78"));
    r.hub.command("ecu eng timeout", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x21, 0xA0}) == St::Timeout);
    r.hub.command("ecu all negative", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0xC1}) == St::Negative);
    TEST_ASSERT_EQUAL_HEX8(0x22, r.tp.nrc());
}

void test_isotp_server_block_size_and_fc_timeout()
{
    IsoTpServer s(0x7E0, 0x7E8);
    Bus b;
    uint8_t p[30];
    for (int i = 0; i < 30; ++i) p[i] = (uint8_t)i;
    s.send(p, 30, 0, b);
    TEST_ASSERT_EQUAL(1, (int)b.out.size());
    TEST_ASSERT_EQUAL_HEX8(0x10, b.out[0].d[0]);
    TEST_ASSERT_EQUAL_HEX8(30, b.out[0].d[1]);
    Msg fc;
    fc.id = 0x7E0; fc.len = 3; fc.d[0] = 0x30; fc.d[1] = 2; fc.d[2] = 5;   // BS 2, STmin 5 ms
    TEST_ASSERT_TRUE(s.onFrame(fc, 10) == IsoTpServer::In::FlowControl);
    s.tick(10, b);
    TEST_ASSERT_EQUAL(2, (int)b.out.size());
    s.tick(12, b);
    TEST_ASSERT_EQUAL(2, (int)b.out.size());   // STmin
    s.tick(15, b);
    TEST_ASSERT_EQUAL(3, (int)b.out.size());   // the block's second; now waits
    s.tick(100, b);
    TEST_ASSERT_EQUAL(3, (int)b.out.size());
    TEST_ASSERT_EQUAL_HEX8(0x22, b.out[2].d[0]);
    TEST_ASSERT_TRUE(s.tick(20 + IsoTpServer::FC_TIMEOUT_MS, b));
    TEST_ASSERT_EQUAL_UINT32(1, s.fcTimeouts);
    TEST_ASSERT_FALSE(s.busy());
}

// ---- the panel, against the real radio side (AffaDisplay) --------------------------

namespace
{
    struct Clock final : affa::IClock {
        uint32_t t = 0;
        uint32_t millis() const override { return t; }
    };
    struct PanelBus : Port {
        affa::LoopbackLink<512>* link;
        uint32_t sent = 0;
        bool send(const Msg& m) override
        {
            affa::Frame f;
            f.id = m.id;
            f.len = m.len;
            memcpy(f.data, m.d, 8);
            link->inject(f);
            ++sent;
            return true;
        }
    };
    affa::Key g_key = affa::Key::Load;
    affa::KeyEdge g_edge = affa::KeyEdge::Click;
    int g_keys = 0;
    void onKey(affa::Key k, affa::KeyEdge e, void*) { g_key = k; g_edge = e; ++g_keys; }

    struct PanelRig {
        affa::LoopbackLink<512> link;
        Clock clk;
        affa::CarminatDisplay d{link, clk};
        PanelSim panel;
        PanelBus bus;
        Lines log;
        PanelRig() { bus.link = &link; }
        void run(uint32_t ms)
        {
            for (uint32_t i = 0; i < ms; ++i) {
                ++clk.t;
                d.poll();
                affa::Frame f;
                while (link.takeSent(f)) {
                    Msg m;
                    m.id = f.id;
                    m.len = f.len;
                    memcpy(m.d, f.data, 8);
                    panel.onFrame(m, clk.t, bus, log);
                }
                panel.tick(clk.t, bus, log);
            }
        }
    };
}

void test_panel_opens_a_session_with_affadisplay()
{
    PanelRig r;
    r.d.begin();
    r.d.onKey(onKey, nullptr);
    r.panel.setOn(true, 0);
    r.run(3000);
    TEST_ASSERT_TRUE_MESSAGE(r.d.registered(), r.log.all().c_str());
    TEST_ASSERT_TRUE(r.panel.state() == PanelSim::State::Registered);
    TEST_ASSERT_TRUE(r.log.has("PANEL reg 151"));
    TEST_ASSERT_TRUE(r.log.has("PANEL reg 1F1"));
    TEST_ASSERT_TRUE(r.panel.keyAcks >= 1);    // the radio acknowledged our 1C1 70

    // Text, a menu, the clock.
    r.run(1000);
    (void)r.d.setText("HELLO");
    r.run(500);
    TEST_ASSERT_TRUE_MESSAGE(r.log.has("PANEL text \"HELLO\""), r.log.all().c_str());
    (void)r.d.showMenu("MegaOpen", "Row one", "Row two");
    r.run(1000);
    TEST_ASSERT_TRUE_MESSAGE(r.log.has("Row one|Row two") || r.log.has("Row one"), r.log.all().c_str());
    TEST_ASSERT_TRUE(r.panel.flowCtl > 0);
    (void)r.d.setTime("1234");
    r.run(300);
    TEST_ASSERT_TRUE_MESSAGE(r.log.has("PANEL clock 12:34"), r.log.all().c_str());

    // A key, as the panel sends it; the radio decodes it and acknowledges it.
    const uint32_t acks = r.panel.keyAcks;
    r.panel.key(PanelKey::VolUp, false, r.bus, r.log);
    r.run(50);
    TEST_ASSERT_EQUAL(1, g_keys);
    TEST_ASSERT_TRUE(g_key == affa::Key::VolUp);
    TEST_ASSERT_TRUE(g_edge == affa::KeyEdge::Click);
    TEST_ASSERT_EQUAL_UINT32(acks + 1, r.panel.keyAcks);
    r.panel.key(PanelKey::Pause, true, r.bus, r.log);
    r.run(50);
    TEST_ASSERT_TRUE(g_key == affa::Key::Pause);
    TEST_ASSERT_TRUE(g_edge == affa::KeyEdge::Hold);

    // Still open after a while: pings keep the radio's watchdog fed.
    r.run(20000);
    TEST_ASSERT_TRUE(r.d.registered());
    TEST_ASSERT_TRUE(r.panel.state() == PanelSim::State::Registered);
}

void test_panel_goes_back_to_waking_when_the_radio_is_gone()
{
    PanelRig r;
    r.d.begin();
    r.panel.setOn(true, 0);
    r.run(3000);
    TEST_ASSERT_TRUE(r.panel.state() == PanelSim::State::Registered);
    // The radio stops: nothing is polled any more.
    for (uint32_t i = 0; i < PanelSim::LOST_MS + 100; ++i) r.panel.tick(++r.clk.t, r.bus, r.log);
    TEST_ASSERT_TRUE(r.panel.state() == PanelSim::State::Waking);
}

// ---- the glass, rebuilt from a real radio's transfers --------------------------------

namespace
{
    std::string glassJson(PanelRig& r)
    {
        static char b[2048];
        r.panel.glass.json(b, sizeof(b));
        return b;
    }
    bool has(const std::string& s, const char* part) { return s.find(part) != std::string::npos; }
}

void test_glass_follows_what_the_radio_draws()
{
    PanelRig r;
    r.d.begin();
    r.panel.setOn(true, 0);
    r.run(3000);
    TEST_ASSERT_TRUE(r.d.registered());
    r.run(800);

    (void)r.d.setText("RADIO 1");
    r.run(300);
    std::string j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "\"layout\":\"text77\",\"text\":\"RADIO 1 \""), j.c_str());

    (void)r.d.setTime("0945");
    r.run(300);
    TEST_ASSERT_TRUE_MESSAGE(has(glassJson(r), "\"clock\":\"09:45\""), glassJson(r).c_str());

    (void)r.d.showMenu("SETTINGS", "Brightness", "Language");
    r.run(800);
    j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "\"layout\":\"menu\",\"header\":\"SETTINGS\",\"items\":[\"Brightness\",\"Language\"]"), j.c_str());
    TEST_ASSERT_TRUE(has(j, "\"sel\":0"));
    (void)r.d.highlightItem(1);
    r.run(300);
    TEST_ASSERT_TRUE_MESSAGE(has(glassJson(r), "\"sel\":1"), glassJson(r).c_str());

    const char* items[] = {"One", "Two", "Three", "Four"};
    (void)r.d.showMenuN("LIST", items, 4, 2, 0x03, 0x26, 0x30);
    r.run(800);
    j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "\"items\":[\"One\",\"Two\",\"Three\",\"Four\"],\"sel\":2,\"glyph\":38,\"thumb\":48,\"up\":true,\"down\":true"), j.c_str());
    (void)r.d.selectMenuItem(3, 0x26, 0x58);
    r.run(300);
    TEST_ASSERT_TRUE_MESSAGE(has(glassJson(r), "\"sel\":3"), glassJson(r).c_str());

    (void)r.d.showFullscreenText("FIRST ROW", "SECOND", "THIRD ROW HERE");
    r.run(800);
    j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "\"layout\":\"full\"") && has(j, "FIRST ROW") && has(j, "THIRD ROW HERE") && has(j, "\"buttons\":[]"), j.c_str());

    const char* labels[] = {"YES", "NO"};
    (void)r.d.showMessageBox("Delete it?", "Really", labels, 2, 1);
    r.run(800);
    j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "\"buttons\":[\"YES\",\"NO\"],\"selected\":1") && has(j, "Delete it?"), j.c_str());
    (void)r.d.selectBoxButton(0);
    r.run(300);
    TEST_ASSERT_TRUE_MESSAGE(has(glassJson(r), "\"selected\":0"), glassJson(r).c_str());

    (void)r.d.showPopupText("VOL 28");
    r.run(400);
    j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "{\"layout\":\"popup74\",\"text\":\"VOL 28\",\"under\":{\"layout\":\"full\""), j.c_str());
    (void)r.d.hidePopup();
    r.run(300);
    TEST_ASSERT_TRUE_MESSAGE(has(glassJson(r), "{\"layout\":\"full\""), glassJson(r).c_str());

    (void)r.d.showInfoPopup("Range", "540 km", "Fuel");
    r.run(800);
    j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "\"layout\":\"info\",\"sel\":-1,\"rows\":[\"Range\",\"540 km\",\"Fuel\"]"), j.c_str());

    uint8_t bmp[288];
    for (int i = 0; i < 288; ++i) bmp[i] = (uint8_t)i;
    (void)r.d.showTextBesidePicture("ENGINE", "80C", "12.4V", bmp, true);
    r.run(1500);
    j = glassJson(r);
    TEST_ASSERT_TRUE_MESSAGE(has(j, "\"layout\":\"box\"") && has(j, "ENGINE") && has(j, "\"pic\":\"000102"), j.c_str());

    (void)r.d.showNavStreet("RUE DE LA PAIX");
    r.run(500);
    TEST_ASSERT_TRUE_MESSAGE(has(glassJson(r), "\"layout\":\"street\",\"text\":\"RUE DE LA PAIX\""), glassJson(r).c_str());

    (void)r.d.setPower(false);
    r.run(300);
    TEST_ASSERT_EQUAL_STRING("{\"layout\":\"off\"}", glassJson(r).c_str());
}

void test_glass_radio_code_cursor()
{
    Glass g;
    // The stock radio's code entry: 77 cells "  B0 0 0 0 ", the cursor on the first place.
    const uint8_t p[16] = {0x10, 0x0E, 0x77, 0x55, 0x55, 0xFF, 0x60, 0x01, ' ', ' ', 0xB2, '0', '0', '0', ' ', ' '};
    g.apply(0x151, p, 16);
    char b[512];
    g.json(b, sizeof(b));
    TEST_ASSERT_TRUE_MESSAGE(strstr(b, "\"text\":\"  2000  \",\"blink\":2") != nullptr, b);
}

// ---- the car panel's controls ----------------------------------------------------

void test_car_controls_drive_the_decoded_frames()
{
    CarSim car;
    car.setMode(CarMode::Drive, 0);
    car.model(35000);
    TEST_ASSERT_TRUE(car.setControl("speed", "42.5", 35000));
    TEST_ASSERT_TRUE(car.mode() == CarMode::Manual);
    TEST_ASSERT_TRUE(car.setControl("door_rr", "1", 35000));
    TEST_ASSERT_TRUE(car.setControl("gear", "R", 35000));
    TEST_ASSERT_TRUE(car.setControl("coolant", "97", 35000));
    TEST_ASSERT_TRUE(car.setControl("batt", "13.8", 35000));
    TEST_ASSERT_TRUE(car.setControl("odo", "123456", 35000));
    TEST_ASSERT_TRUE(car.setControl("fuel", "5", 35000));
    TEST_ASSERT_TRUE(car.setControl("hazard", "on", 35000));
    TEST_ASSERT_FALSE(car.setControl("speed", "999", 35000));
    TEST_ASSERT_FALSE(car.setControl("gear", "X", 35000));
    TEST_ASSERT_FALSE(car.setControl("warp", "1", 35000));
    Bus bus;
    Vehicle::CanDecode dec;
    TEST_ASSERT_TRUE(dec.loadDefaults());
    Vehicle::State s;
    bool sawLeft = false, sawRight = false;
    for (uint32_t t = 35001; t < 36500; ++t) {
        car.tick(t, bus);
        for (const Msg& m : bus.out) {
            dec.apply(toFrame(m), s, t);
            if (m.id == 0x60D) {
                const uint32_t w = (uint32_t)(m.d[0] << 16 | m.d[1] << 8 | m.d[2]);
                sawLeft |= (w >> 13) & 1;
                sawRight |= (w >> 14) & 1;
            }
        }
        bus.out.clear();
    }
    TEST_ASSERT_EQUAL_INT32(4250, s.get(Vehicle::SIG_SPEED));
    TEST_ASSERT_EQUAL_INT32(1, s.get(Vehicle::SIG_DOOR_RR));
    TEST_ASSERT_EQUAL_INT32(1, s.get(Vehicle::SIG_REVERSE));
    TEST_ASSERT_EQUAL_INT32(97, s.get(Vehicle::SIG_ENG_TEMP));
    TEST_ASSERT_INT32_WITHIN(7, 1380, s.get(Vehicle::SIG_BATT_V));
    TEST_ASSERT_EQUAL_INT32(123456, s.get(Vehicle::SIG_ODO_CLUSTER));
    TEST_ASSERT_EQUAL_INT32(5, s.get(Vehicle::SIG_FUEL_LEVEL));
    TEST_ASSERT_EQUAL_INT32(1, s.get(Vehicle::SIG_FUEL_LOW));
    TEST_ASSERT_TRUE(sawLeft && sawRight);   // hazard: both blink

    TEST_ASSERT_TRUE(car.setControl("key", "0", 36500));
    Msg m;
    car.encode(0x551, m);
    TEST_ASSERT_EQUAL_HEX8(0, m.d[5] & 3);     // the engine stops with the key
    char j[1500];
    car.json(j, sizeof(j));
    TEST_ASSERT_TRUE_MESSAGE(strstr(j, "\"mode\":\"manual\"") && strstr(j, "\"speed\":42.50") && strstr(j, "\"gear\":\"R\"") &&
                             strstr(j, "\"key\":0") && strstr(j, "\"engine\":0"), j);
}

// 2.0.0 bench: the glass said `Set 27.5C`, the emulator's page 20 - the page
// showed its sliders' first values, not the ECU's. The ECU now says what it
// answers (`clim`, the poll's "clim"), the same as its 21 90 reply decodes.
// 2.0.0 bench: ELM `0100` through the board went out as `7DF 02 01 00` and
// ended NO DATA - the engine model answered only its KWP reads. J1979 on the
// functional id (and on 0x7E0), the flow control of a long reply to 0x7E0.
void test_engine_answers_j1979()
{
    Rig r;
    Bus p;
    TEST_ASSERT_TRUE(r.ask(0x7DF, 0, {0x01, 0x00}) == St::Ok);
    const uint8_t sup[] = {0x41, 0x00, 0x88, 0x1A, 0x80, 0x10};
    TEST_ASSERT_EQUAL_UINT16(sizeof(sup), r.tp.replyLen());
    TEST_ASSERT_EQUAL_MEMORY(sup, r.tp.reply(), sizeof(sup));

    r.hub.command("set rpm 2000", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.ask(0x7E0, 0x7E8, {0x01, 0x0C, 0x05}) == St::Ok);   // two PIDs, physical
    TEST_ASSERT_EQUAL_UINT16(6, r.tp.replyLen());
    TEST_ASSERT_EQUAL_HEX8(0x41, r.tp.reply()[0]);
    TEST_ASSERT_EQUAL_HEX8(0x0C, r.tp.reply()[1]);
    TEST_ASSERT_EQUAL_UINT16(8000, (uint16_t)(r.tp.reply()[2] << 8 | r.tp.reply()[3]));   // 2000 rpm x 4
    TEST_ASSERT_EQUAL_HEX8(0x05, r.tp.reply()[4]);

    TEST_ASSERT_TRUE(r.ask(0x7DF, 0, {0x03}) == St::Ok);
    TEST_ASSERT_EQUAL_UINT16(2, r.tp.replyLen());                        // 43 00: none stored
    r.hub.command("checkinj on", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.ask(0x7DF, 0, {0x03}) == St::Ok);
    const uint8_t dtc[] = {0x43, 2, 0x03, 0x00, 0x03, 0x01};             // P0300 P0301
    TEST_ASSERT_EQUAL_MEMORY(dtc, r.tp.reply(), sizeof(dtc));
    TEST_ASSERT_TRUE(r.ask(0x7DF, 0, {0x01, 0x01}) == St::Ok);
    TEST_ASSERT_EQUAL_HEX8(0x82, r.tp.reply()[2]);                       // MIL, 2 codes

    TEST_ASSERT_TRUE(r.ask(0x7DF, 0, {0x09, 0x02}) == St::Ok);            // 20 bytes: first frame + FC to 0x7E0
    TEST_ASSERT_EQUAL_UINT16(20, r.tp.replyLen());
    TEST_ASSERT_EQUAL_MEMORY("VF1BENCHSIM000001", r.tp.reply() + 3, 17);

    // An unsupported PID: no answer (ISO 15765-4), so the tester times out.
    TEST_ASSERT_TRUE(r.ask(0x7DF, 0, {0x01, 0x42}, 300) != St::Ok);
}

void test_climate_panel_state_is_reported()
{
    Rig r;
    Bus p;
    r.hub.command("clim set 27.5", 0, r.toDut, p, r.log);
    r.hub.command("clim blower 6", 0, r.toDut, p, r.log);
    r.hub.command("clim cabin -0.5", 0, r.toDut, p, r.log);
    r.hub.command("clim recirc off", 0, r.toDut, p, r.log);
    r.hub.command("clim", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE_MESSAGE(r.log.has("CLIM {\"set\":27.5,\"blower\":6,\"cabin\":-0.5,\"ac\":\"auto\",\"recirc\":\"off\",\"dist\":0,\"clear\":0}"),
                             r.log.all().c_str());
    char b[160];
    TEST_ASSERT_TRUE(r.hub.clim.climJson(b, sizeof(b)) > 0);
    TEST_ASSERT_EQUAL_STRING("{\"set\":27.5,\"blower\":6,\"cabin\":-0.5,\"ac\":\"auto\",\"recirc\":\"off\",\"dist\":0,\"clear\":0}", b);
    // The reply says the same setpoint: 0x19 = (27.5 x 2) - 30.
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x10, 0xC0}) == St::Ok);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0x90}) == St::Ok);
    TEST_ASSERT_EQUAL_HEX8(0x40 | 0x19, r.tp.reply()[2]);
    r.hub.command("clim set 20", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0x90}) == St::Ok);
    TEST_ASSERT_EQUAL_HEX8(0x40 | 0x0A, r.tp.reply()[2]);   // the car's own `61 90 0A` = 20.0
}

void test_climate_panel_state_in_2190()
{
    Rig r;
    Bus p;
    r.hub.command("clim set 22.5", 0, r.toDut, p, r.log);
    r.hub.command("clim blower 4", 0, r.toDut, p, r.log);
    r.hub.command("clim ac off", 0, r.toDut, p, r.log);
    r.hub.command("clim recirc on", 0, r.toDut, p, r.log);
    r.hub.command("clim dist 5", 0, r.toDut, p, r.log);
    r.hub.command("clim cabin 19", 0, r.toDut, p, r.log);
    r.hub.command("clim set 99", 0, r.toDut, p, r.log);
    TEST_ASSERT_TRUE(r.log.has("ERR clim"));
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x10, 0xC0}) == St::Ok);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0x90}) == St::Ok);
    Diag::Clim2190 c;
    TEST_ASSERT_TRUE(Diag::decode2190(r.tp.reply(), (uint8_t)r.tp.replyLen(), c));
    TEST_ASSERT_EQUAL_UINT16(225, c.setX10);
    TEST_ASSERT_EQUAL_UINT8(4, c.blower);
    TEST_ASSERT_EQUAL_UINT8(1, c.ac);
    TEST_ASSERT_EQUAL_UINT8(1, c.recirc);
    TEST_ASSERT_EQUAL_UINT8(5, c.dist);
    TEST_ASSERT_TRUE(r.ask(0x744, 0x764, {0x21, 0xC1}) == St::Ok);
    Diag::ClimValues v;
    TEST_ASSERT_TRUE(Diag::decode21C1(r.tp.reply(), (uint8_t)r.tp.replyLen(), v));
    TEST_ASSERT_EQUAL_INT16(190, v.cabinX10);
}

// ---- wiring ----------------------------------------------------------------------

void test_wiring_verdicts()
{
    Probe m, t;
    // Straight: the DUT's TWAI (panel) ACKs and answers on our TWAI.
    t.sent = 3; t.acked = 3; t.sync = 2;
    m.sent = 3; m.nacked = 3;
    Verdict v = decide(m, t);
    TEST_ASSERT_TRUE(v.certain);
    TEST_ASSERT_TRUE(v.straight());
    TEST_ASSERT_TRUE(v.panel == Ctl::Twai);
    // Crossed: the answer came on our MCP.
    Probe m2 = t, t2 = m;
    v = decide(m2, t2);
    TEST_ASSERT_TRUE(v.certain);
    TEST_ASSERT_FALSE(v.straight());
    TEST_ASSERT_TRUE(v.panel == Ctl::Mcp);
    // No 3AF yet, only the ACK.
    Probe m3, t3;
    m3.sent = 3; m3.acked = 3;
    t3.sent = 3; t3.nacked = 3;
    v = decide(m3, t3);
    TEST_ASSERT_TRUE(v.panel == Ctl::Mcp);
    // Nothing: straight assumed, not certain.
    v = decide(Probe(), Probe());
    TEST_ASSERT_FALSE(v.certain);
    TEST_ASSERT_TRUE(v.straight());
    // Our own ports on one wire.
    m3.ownProbe = 2;
    v = decide(m3, t3);
    TEST_ASSERT_TRUE(v.joined);
    TEST_ASSERT_FALSE(v.certain);
}

void test_commands_and_replay()
{
    Hub h;
    Lines log;
    Bus car, panel;
    h.begin(0);
    h.command("mode replay", 0, car, panel, log);
    TEST_ASSERT_TRUE(h.car.mode() == CarMode::Replay);
    h.command("f 181 0102030405060708", 0, car, panel, log);
    h.command("f 7FF 00", 0, car, panel, log);
    TEST_ASSERT_EQUAL(2, (int)car.out.size());
    TEST_ASSERT_EQUAL_HEX32(0x181, car.out[0].id);
    TEST_ASSERT_EQUAL(8, car.out[0].len);
    TEST_ASSERT_EQUAL_HEX8(0x08, car.out[0].d[7]);
    TEST_ASSERT_EQUAL(1, car.out[1].len);
    h.command("f 181 zz", 0, car, panel, log);
    TEST_ASSERT_TRUE(log.has("ERR f"));
    TEST_ASSERT_TRUE(h.command("wiring", 0, car, panel, log) == Hub::Action::Wiring);
    h.command("bogus", 0, car, panel, log);
    TEST_ASSERT_TRUE(log.has("ERR unknown command"));
    h.command("key volup", 0, car, panel, log);
    TEST_ASSERT_EQUAL(1, (int)panel.out.size());
    TEST_ASSERT_EQUAL_HEX32(0x1C1, panel.out[0].id);
    TEST_ASSERT_EQUAL_HEX8(0x03, panel.out[0].d[3]);
    h.command("set speed 100", 0, car, panel, log);
    h.command("peek 354", 0, car, panel, log);
    TEST_ASSERT_TRUE_MESSAGE(log.has("PEEK 354 27 10"), log.all().c_str());   // 10000 = 0x2710
    h.command("set speed fast", 0, car, panel, log);
    TEST_ASSERT_TRUE(log.has("ERR set speed fast"));
    h.command("stats", 0, car, panel, log);
    TEST_ASSERT_TRUE(log.has("STATS mode=manual"));
    uint8_t b[4];
    TEST_ASSERT_EQUAL(3, parseHex("0a,1B 2c", b, 4));
    TEST_ASSERT_EQUAL(-1, parseHex("0a1", b, 4));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_drive_frames_decode_back_through_megaopens_table);
    RUN_TEST(test_drive_cycle_opens_the_door_and_starts_the_engine);
    RUN_TEST(test_check_injection_raises_both_flags);
    RUN_TEST(test_drive_rate_and_silent_mode);
    RUN_TEST(test_climate_21C1_multi_frame_decodes);
    RUN_TEST(test_climate_2190_only_in_the_session);
    RUN_TEST(test_uch_indicator_faults);
    RUN_TEST(test_engine_stop_frame_reads_and_codes);
    RUN_TEST(test_ecu_modes_pending_timeout_negative);
    RUN_TEST(test_isotp_server_block_size_and_fc_timeout);
    RUN_TEST(test_panel_opens_a_session_with_affadisplay);
    RUN_TEST(test_panel_goes_back_to_waking_when_the_radio_is_gone);
    RUN_TEST(test_glass_follows_what_the_radio_draws);
    RUN_TEST(test_glass_radio_code_cursor);
    RUN_TEST(test_car_controls_drive_the_decoded_frames);
    RUN_TEST(test_climate_panel_state_in_2190);
    RUN_TEST(test_climate_panel_state_is_reported);
    RUN_TEST(test_engine_answers_j1979);
    RUN_TEST(test_wiring_verdicts);
    RUN_TEST(test_commands_and_replay);
    return UNITY_END();
}
