#include <unity.h>
#include <string.h>
#include <stdio.h>
#include <string>
#include <functional>
#include <initializer_list>
#include "ui/MenuEngine.h"
#include "ui/MenuInput.h"
#include "ui/MenuSender.h"
#include "ui/SignalText.h"

// The panel menu without a panel: the tree it builds from the registry and a
// fake car, the cursor, editing, commits, and which keys it takes.

using namespace MenuUi;
using Cfg::Registry::find;

void setUp() {}
void tearDown() {}

namespace
{
    // Two groups: engine with two signals that have data, body with none.
    struct FakeCar {
        bool hasData = true;
        static uint8_t groups(void*) { return 2; }
        static const char* tag(void*, uint8_t g) { return g ? "Body" : "Engine"; }
        static uint8_t signals(void* c, uint8_t g, uint8_t* out, uint8_t cap)
        {
            if (g != 0 || !static_cast<FakeCar*>(c)->hasData) return 0;
            uint8_t n = 0;
            if (n < cap) out[n++] = 7;
            if (n < cap) out[n++] = 9;
            return n;
        }
        static void row(void*, uint8_t sig, char* out, size_t cap)
        {
            snprintf(out, cap, "sig%u          %u", (unsigned)sig, (unsigned)sig * 10);
        }
    };

    struct Fixture {
        Cfg::Settings s;
        Knobs::Config k;
        Cfg::Model    m{&s, &k};
        FakeCar       fc;
        CarView       car;
        Engine        e;
        Fixture()
        {
            car.groups = FakeCar::groups;
            car.groupTag = FakeCar::tag;
            car.signals = FakeCar::signals;
            car.row = FakeCar::row;
            car.ctx = &fc;
            // A layout beside the pane, so its rows (Scene, Carousel) edit;
            // test_pane_rows_inactive_full_width covers the other case.
            s.mediaLayout = "info";
            e.begin(&m, &car);
            e.open();
        }
        std::string item(uint8_t i) { char b[COLS + 1]; e.item(i, b, sizeof(b)); return b; }
        // Move the cursor onto the row starting with `text` (after a Bool's check box).
        bool go(const char* text)
        {
            for (uint8_t i = 0; i < e.count(); ++i) {
                std::string r = item(i);
                if (r.rfind(BOX_ON, 0) == 0 || r.rfind(BOX_OFF, 0) == 0) r.erase(0, sizeof(BOX_ON));
                if (r.rfind(text, 0) == 0) {
                    while (e.cursor() != i) e.key(e.cursor() < i ? Cmd::Next : Cmd::Prev);
                    return true;
                }
            }
            return false;
        }
        // Open each level in turn ("Display", "Popups"): go + Select.
        bool into(std::initializer_list<const char*> levels)
        {
            for (const char* l : levels) {
                if (!go(l)) return false;
                e.key(Cmd::Select);
            }
            return true;
        }
    };

    // A row as the menu lays it out: left text, right text flush with column w.
    std::string pad(const char* l, const char* r, size_t w = ROW_COLS)
    {
        std::string s(l);
        s.append(w - strlen(l) - strlen(r), ' ');
        return s + r;
    }
    // A Bool row: its check box, a space, the name (MenuUi::BOX_ON/OFF).
    std::string box(const char* name, bool on)
    {
        return std::string(on ? BOX_ON : BOX_OFF) + " " + name;
    }

    Keys::Event ev(Keys::Action a, Keys::State st = Keys::State::Press, uint8_t src = 0)
    {
        Keys::Event e;
        e.action = a;
        e.state = st;
        e.srcId = src;
        return e;
    }
}

// ---- the tree ----------------------------------------------------------------------

void test_root_rows()
{
    Fixture f;
    TEST_ASSERT_TRUE(f.e.isOpen());
    TEST_ASSERT_EQUAL(0, f.e.depth());
    // The owner's audit (2026-12-11): no address or WiFi row without the
    // glue's AddressView (test_network_level), Service last.
    TEST_ASSERT_EQUAL(7, f.e.count());
    TEST_ASSERT_EQUAL_STRING("< Exit", f.item(0).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Display", ">").c_str(), f.item(1).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Sources", ">").c_str(), f.item(2).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Lights", ">").c_str(), f.item(3).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Live data", ">").c_str(), f.item(4).c_str());
    TEST_ASSERT_EQUAL_STRING("Screen off (knob on)", f.item(5).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Service", ">").c_str(), f.item(6).c_str());
    TEST_ASSERT_EQUAL(1, f.e.cursor());     // opens past "< Exit"
}

// Display: the one Screen choice, then its groups (Picture: the screens with
// the picture, owner 2026-12-12).
void test_display_level()
{
    Fixture f;
    f.s.screenMode = (uint8_t)Cfg::ScreenMode::Music;   // the default is the box screen
    TEST_ASSERT_TRUE(f.into({"Display"}));
    TEST_ASSERT_EQUAL(6, f.e.count());
    TEST_ASSERT_EQUAL_STRING("< Back", f.item(0).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Screen", "music").c_str(), f.item(1).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Picture", ">").c_str(), f.item(2).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Music", ">").c_str(), f.item(3).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Car", ">").c_str(), f.item(4).c_str());
    TEST_ASSERT_EQUAL_STRING(pad("Popups", ">").c_str(), f.item(5).c_str());
    // Picture: how the picture screens behave (which screen is Screen's alone:
    // no switch here duplicates it, docs/design/screens.md).
    TEST_ASSERT_TRUE(f.into({"Picture"}));
    TEST_ASSERT_EQUAL_STRING(box("Anim pic only", true).c_str(), f.item(1).c_str());
    TEST_ASSERT_TRUE(f.go("Picture line"));
    TEST_ASSERT_TRUE(f.go("Picture text"));
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Display"}));
    // Screen is an Enum: Select, step, Select stores the next mode.
    f.go("Screen");
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    f.e.key(Cmd::Next);
    TEST_ASSERT_EQUAL_STRING(pad("Screen", "[car]").c_str(), f.item(f.e.cursor()).c_str());
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
    TEST_ASSERT_EQUAL_PTR(find("screenMode"), f.e.commitEntry());
    TEST_ASSERT_EQUAL((uint8_t)Cfg::ScreenMode::Car, f.s.screenMode);
    // Sources: the track's and the clock's.
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Sources"}));
    TEST_ASSERT_TRUE(f.go("Track source"));
    TEST_ASSERT_TRUE(f.go("Clock by phone"));
}

// One choice, and what each mode turns on on the glass (UiTask reads these).
void test_screen_modes()
{
    using Cfg::ScreenMode;
    const Cfg::SEntry* e = find("screenMode");
    TEST_ASSERT_NOT_NULL(e);
    TEST_ASSERT_EQUAL_STRING("display", e->parent);
    TEST_ASSERT_EQUAL((int)ScreenMode::_Count - 1, Cfg::Registry::maxOf(*e));
    const char* const ids[] = {"music", "car", "caricon", "clock", "auto"};
    for (uint8_t i = 0; i < 5; ++i) TEST_ASSERT_EQUAL_STRING(ids[i], Cfg::Registry::enumId(*e, i));
    TEST_ASSERT_TRUE(Cfg::showsMedia((uint8_t)ScreenMode::Music));
    TEST_ASSERT_FALSE(Cfg::showsCar((uint8_t)ScreenMode::Music));
    TEST_ASSERT_TRUE(Cfg::showsCar((uint8_t)ScreenMode::Car));
    TEST_ASSERT_TRUE(Cfg::showsCar((uint8_t)ScreenMode::CarIcon));     // the car rows, beside a picture
    TEST_ASSERT_FALSE(Cfg::showsMedia((uint8_t)ScreenMode::Clock));
    TEST_ASSERT_FALSE(Cfg::showsCar((uint8_t)ScreenMode::Clock));
    TEST_ASSERT_NULL(find("mediaScreen"));
    TEST_ASSERT_NULL(find("carScreen"));
}

void test_exit_row_closes()
{
    Fixture f;
    TEST_ASSERT_TRUE(f.go("< Exit"));
    TEST_ASSERT_EQUAL(Out::Closed, f.e.key(Cmd::Select));
    TEST_ASSERT_FALSE(f.e.isOpen());
}

void test_lights_hidden_without_knobs()
{
    Fixture f;
    Cfg::Model noKnobs{&f.s, nullptr};
    f.e.begin(&noKnobs, &f.car);
    f.e.open();
    TEST_ASSERT_EQUAL(6, f.e.count());
    TEST_ASSERT_FALSE(f.go("Lights"));
    TEST_ASSERT_TRUE(f.go("Live data"));
}

void test_web_only_settings_stay_out()
{
    Fixture f;
    TEST_ASSERT_FALSE(f.go("Keys"));
    TEST_ASSERT_FALSE(f.go("System"));
    f.go("Display");
    f.e.key(Cmd::Select);
    TEST_ASSERT_EQUAL(1, f.e.depth());
    TEST_ASSERT_EQUAL_STRING("< Back", f.item(0).c_str());
    TEST_ASSERT_TRUE(f.go("Screen"));
    TEST_ASSERT_FALSE(f.go("Debounce"));
}

void test_submenu_and_back_keep_the_cursor()
{
    Fixture f;
    f.go("Lights");
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    TEST_ASSERT_TRUE(f.go("Right knob"));
    f.e.key(Cmd::Select);
    TEST_ASSERT_EQUAL(2, f.e.depth());
    TEST_ASSERT_TRUE(f.go("Colour"));
    f.go("< Back");
    f.e.key(Cmd::Select);
    TEST_ASSERT_EQUAL(1, f.e.depth());
    TEST_ASSERT_EQUAL_STRING(pad("Right knob", ">").c_str(), f.item(f.e.cursor()).c_str());
    f.go("< Back");
    f.e.key(Cmd::Select);
    TEST_ASSERT_EQUAL(0, f.e.depth());
    TEST_ASSERT_EQUAL(3, f.e.cursor());     // back on Lights
}

// The ends stop the cursor (the Carminat's menus, MeganeCAN's "no wrap"): a
// fast turn cannot lap the list (#292).
void test_cursor_stops_at_the_ends()
{
    Fixture f;
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Prev));   // onto "< Exit"
    TEST_ASSERT_EQUAL(0, f.e.cursor());
    TEST_ASSERT_EQUAL(Out::None, f.e.key(Cmd::Prev));     // stays
    TEST_ASSERT_EQUAL(0, f.e.cursor());
    for (uint8_t i = 0; i < 3 * f.e.count(); ++i) f.e.key(Cmd::Next);
    TEST_ASSERT_EQUAL(f.e.count() - 1, f.e.cursor());     // the last, not round again
    TEST_ASSERT_EQUAL(Out::None, f.e.key(Cmd::Next));
    TEST_ASSERT_EQUAL(f.e.count() - 1, f.e.cursor());
}

// ---- editing ------------------------------------------------------------------------

void test_bool_toggles_at_once()
{
    Fixture f;
    f.into({"Display", "Popups"});
    f.go("Key popup");
    TEST_ASSERT_EQUAL_STRING(box("Key popup", true).c_str(), f.item(f.e.cursor()).c_str());
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
    TEST_ASSERT_EQUAL_PTR(find("keyPopup"), f.e.commitEntry());
    TEST_ASSERT_EQUAL_INT32(0, f.e.commitValue());
    TEST_ASSERT_FALSE(f.e.editing());
}

// Two presses before the owner has stored the first: the second toggles the
// pending value back, it does not repeat the first commit.
void test_bool_pressed_twice_toggles_twice()
{
    Fixture f;
    f.into({"Display", "Popups"});
    f.go("Key popup");
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
    TEST_ASSERT_EQUAL_INT32(0, f.e.commitValue());
    TEST_ASSERT_EQUAL_STRING(box("Key popup", false).c_str(), f.item(f.e.cursor()).c_str());
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
    TEST_ASSERT_EQUAL_INT32(1, f.e.commitValue());
    TEST_ASSERT_EQUAL_STRING(box("Key popup", true).c_str(), f.item(f.e.cursor()).c_str());
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
    TEST_ASSERT_EQUAL_INT32(0, f.e.commitValue());
}

void test_int_edit_in_brackets_then_commit()
{
    Fixture f;
    f.into({"Display", "Music"});
    f.go("Carousel");
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    TEST_ASSERT_TRUE(f.e.editing());
    TEST_ASSERT_EQUAL_STRING(pad("Carousel", "[30s]").c_str(), f.item(f.e.cursor()).c_str());
    f.e.key(Cmd::Next);
    f.e.key(Cmd::Next);
    TEST_ASSERT_EQUAL_STRING(pad("Carousel", "[40s]").c_str(), f.item(f.e.cursor()).c_str());
    // The stored value is untouched until committed.
    TEST_ASSERT_EQUAL(30, f.s.paneCycleS);
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
    TEST_ASSERT_EQUAL_PTR(find("paneCycleS"), f.e.commitEntry());
    TEST_ASSERT_EQUAL_INT32(40, f.e.commitValue());
    // The menu's copy takes it at once: the row shows what was chosen.
    TEST_ASSERT_EQUAL(40, f.s.paneCycleS);
    TEST_ASSERT_EQUAL_STRING(pad("Carousel", "40s").c_str(), f.item(f.e.cursor()).c_str());
}


// A live entry (the lights' brightness) is stored at every step, so the LEDs
// follow the knob; the press that ends the edit adds nothing.
void test_live_entry_commits_every_step()
{
    Fixture f;
    f.go("Lights");
    f.e.key(Cmd::Select);
    TEST_ASSERT_TRUE(f.go("Brightness"));
    const int32_t was = f.k.brightness;
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    TEST_ASSERT_TRUE(f.e.editing());
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Next));
    TEST_ASSERT_EQUAL_PTR(find("ledBrightness"), f.e.commitEntry());
    TEST_ASSERT_TRUE(f.e.commitValue() != was);
    TEST_ASSERT_EQUAL_INT32(f.e.commitValue(), f.k.brightness);   // stored already
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Next));
    TEST_ASSERT_TRUE(f.e.editing());
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));            // nothing left to keep
    TEST_ASSERT_FALSE(f.e.editing());
}

void test_edit_back_to_same_value_is_no_commit()
{
    Fixture f;
    f.into({"Display", "Music"});
    f.go("Text style");
    f.e.key(Cmd::Select);
    f.e.key(Cmd::Next);
    f.e.key(Cmd::Prev);
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
}

void test_enum_wraps_while_editing()
{
    Fixture f;
    f.into({"Display", "Music"});
    f.go("Text style");
    f.e.key(Cmd::Select);
    f.e.key(Cmd::Prev);
    TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
    // The last style the menu offers (the page has more after it).
    TEST_ASSERT_EQUAL_INT32(Cfg::Registry::enumIndex(*find("mediaStyle"), "tape"), f.e.commitValue());
}

void test_int_stops_at_its_end()
{
    Fixture f;
    f.s.paneSpeed = 6;
    f.into({"Display", "Music"});
    f.go("Scene speed");
    f.e.key(Cmd::Select);
    TEST_ASSERT_EQUAL(Out::None, f.e.key(Cmd::Next));
}

void test_close_from_inside_an_edit()
{
    Fixture f;
    f.into({"Display", "Music"});
    f.go("Carousel");
    f.e.key(Cmd::Select);
    f.e.key(Cmd::Next);
    TEST_ASSERT_EQUAL(Out::Closed, f.e.key(Cmd::Close));
    TEST_ASSERT_FALSE(f.e.isOpen());
    TEST_ASSERT_EQUAL(30, f.s.paneCycleS);
    TEST_ASSERT_EQUAL(Out::None, f.e.key(Cmd::Next));
    // Opens at the root again.
    f.e.open();
    TEST_ASSERT_EQUAL(0, f.e.depth());
    TEST_ASSERT_FALSE(f.e.editing());
}

// «Reboot board» reboots the board (not the panel) and asks first: the
// question opens on «< No», which goes back without a reboot.
void test_reboot_board_asks_first()
{
    Fixture f;
    TEST_ASSERT_FALSE(f.go("Restart"));
    TEST_ASSERT_TRUE(f.into({"Service"}));
    TEST_ASSERT_TRUE(f.go("Log level"));
    TEST_ASSERT_TRUE(f.go("Reboot board"));
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    TEST_ASSERT_EQUAL(2, f.e.depth());
    Engine::Screen s;
    f.e.screen(s);
    TEST_ASSERT_EQUAL_STRING("Reboot board?", s.header);
    TEST_ASSERT_EQUAL(2, f.e.count());
    TEST_ASSERT_EQUAL_STRING("< No", f.item(0).c_str());
    TEST_ASSERT_EQUAL_STRING("Yes, reboot", f.item(1).c_str());
    TEST_ASSERT_EQUAL(0, f.e.cursor());                   // on «No»
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));  // No: back, nothing else
    TEST_ASSERT_EQUAL(1, f.e.depth());
    TEST_ASSERT_TRUE(f.e.isOpen());
    TEST_ASSERT_TRUE(f.into({"Reboot board"}));
    TEST_ASSERT_TRUE(f.go("Yes"));
    TEST_ASSERT_EQUAL(Out::Restart, f.e.key(Cmd::Select));
    TEST_ASSERT_FALSE(f.e.isOpen());
}

// «Recovery mode» (2.0, decision 3): offered only when the glue says the image
// has one; asks first like «Reboot board»; «Yes, recovery» is Out::Recovery.
void test_recovery_mode_asks_first()
{
    Fixture f;
    TEST_ASSERT_TRUE(f.into({"Service"}));
    TEST_ASSERT_FALSE(f.go("Recovery mode"));
    f.e.close();
    f.e.offerRecovery(true);
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Service"}));
    TEST_ASSERT_TRUE(f.go("Recovery mode"));
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    Engine::Screen s;
    f.e.screen(s);
    TEST_ASSERT_EQUAL_STRING("Recovery mode?", s.header);
    TEST_ASSERT_EQUAL_STRING("< No", f.item(0).c_str());
    TEST_ASSERT_EQUAL_STRING("Yes, recovery", f.item(1).c_str());
    TEST_ASSERT_EQUAL(0, f.e.cursor());
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));   // No: back
    TEST_ASSERT_TRUE(f.e.isOpen());
    TEST_ASSERT_TRUE(f.into({"Recovery mode"}));
    TEST_ASSERT_TRUE(f.go("Yes"));
    TEST_ASSERT_EQUAL(Out::Recovery, f.e.key(Cmd::Select));
    TEST_ASSERT_FALSE(f.e.isOpen());
}

// «Save CAN» (2.0, decision 6a): under Service only when the glue has the
// blackbox; one press is Out::SaveCan and the menu shuts.
void test_save_can_row()
{
    Fixture f;
    TEST_ASSERT_TRUE(f.into({"Service"}));
    TEST_ASSERT_FALSE(f.go("Save CAN"));
    f.e.close();
    f.e.offerSaveCan(true);
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Service"}));
    TEST_ASSERT_TRUE(f.go("Save CAN"));
    TEST_ASSERT_TRUE(f.item(f.e.cursor()).size() <= ROW_COLS);
    TEST_ASSERT_EQUAL(Out::SaveCan, f.e.key(Cmd::Select));
    TEST_ASSERT_FALSE(f.e.isOpen());
}

// «Screen off» darkens the glass only; its row says how it comes back.
void test_screen_off()
{
    Fixture f;
    TEST_ASSERT_FALSE(f.go("Power off"));
    TEST_ASSERT_TRUE(f.go("Screen off"));
    TEST_ASSERT_TRUE(f.item(f.e.cursor()).size() <= ROW_COLS);
    TEST_ASSERT_EQUAL(Out::PowerOff, f.e.key(Cmd::Select));
    TEST_ASSERT_FALSE(f.e.isOpen());
}

// Network: one root row, before «Screen off», when the glue gives an address
// or a join. Its header is the address; «Show address» shuts the menu for the
// full-size notice; «Join WiFi» keeps it open on the same row.
void test_network_level()
{
    Fixture f;
    TEST_ASSERT_FALSE(f.go("Network"));               // no AddressView: no row
    AddressView a;
    a.row = [](void*, char* out, size_t cap) { snprintf(out, cap, "AP MegaOpen-4580"); };
    a.join = [](void*) {};
    f.e.begin(&f.m, &f.car, &a);
    f.e.open();
    TEST_ASSERT_EQUAL(8, f.e.count());
    TEST_ASSERT_EQUAL_STRING(pad("Network", ">").c_str(), f.item(5).c_str());
    TEST_ASSERT_TRUE(f.item(6).rfind("Screen off", 0) == 0);
    TEST_ASSERT_TRUE(f.into({"Network"}));
    Engine::Screen s;
    f.e.screen(s);
    TEST_ASSERT_EQUAL_STRING("AP MegaOpen-4580", s.header);
    TEST_ASSERT_EQUAL(3, f.e.count());
    TEST_ASSERT_EQUAL_STRING("Show address", f.item(1).c_str());
    TEST_ASSERT_EQUAL_STRING("Join WiFi", f.item(2).c_str());
    TEST_ASSERT_TRUE(f.go("Join WiFi"));
    TEST_ASSERT_EQUAL(Out::WifiJoin, f.e.key(Cmd::Select));
    TEST_ASSERT_TRUE(f.e.isOpen());
    TEST_ASSERT_EQUAL(2, f.e.cursor());
    // The glue's text for the row: a join under way shows where the cursor is.
    a.joinRow = [](void*, char* out, size_t cap) { snprintf(out, cap, "Joining WiFi.."); };
    TEST_ASSERT_EQUAL_STRING("Joining WiFi..", f.item(2).c_str());
    TEST_ASSERT_TRUE(f.go("Show address"));
    TEST_ASSERT_EQUAL(Out::Address, f.e.key(Cmd::Select));
    TEST_ASSERT_FALSE(f.e.isOpen());
}

// No join in the glue: Network holds the address alone.
void test_network_without_join()
{
    Fixture f;
    AddressView a;
    a.row = [](void*, char* out, size_t cap) { snprintf(out, cap, "IP 192.168.234.46"); };
    f.e.begin(&f.m, &f.car, &a);
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Network"}));
    TEST_ASSERT_EQUAL(2, f.e.count());
    TEST_ASSERT_FALSE(f.go("Join"));
    Engine::Screen s;
    f.e.screen(s);
    TEST_ASSERT_EQUAL_STRING("IP 192.168.234.46", s.header);
}

// ---- the car ------------------------------------------------------------------------

void test_car_groups_with_data_only()
{
    Fixture f;
    f.go("Live data");
    f.e.key(Cmd::Select);
    TEST_ASSERT_EQUAL(2, f.e.count());                // Back + Engine; Body has none
    TEST_ASSERT_EQUAL_STRING(pad("Engine", ">").c_str(), f.item(1).c_str());
    f.go("Engine");
    f.e.key(Cmd::Select);
    TEST_ASSERT_EQUAL(3, f.e.count());
    TEST_ASSERT_EQUAL_STRING("sig7          70", f.item(1).c_str());
    f.go("sig7");
    TEST_ASSERT_EQUAL(Out::None, f.e.key(Cmd::Select));   // read-only
}

void test_refresh_when_data_goes()
{
    Fixture f;
    f.go("Live data");
    f.e.key(Cmd::Select);
    f.go("Engine");
    f.e.key(Cmd::Select);
    f.go("sig9");
    f.fc.hasData = false;
    f.e.refresh();
    TEST_ASSERT_EQUAL(1, f.e.count());
    TEST_ASSERT_EQUAL(0, f.e.cursor());
}

// ---- the screen ---------------------------------------------------------------------

// The window slides as MeganeCAN's and the OEM's did: the cursor is the panel's
// highlight (s.sel), it moves inside the two rows, and the text scrolls by one
// row only when it steps past an edge, the highlight staying on that edge.
// Root: 0 < Exit, 1 Display, 2 Sources, 3 Lights, 4 Live data, 5 Screen off, 6 Service.
void test_screen_sliding_window()
{
    Fixture f;
    Engine::Screen s;
    struct Step { uint8_t top, sel; bool up, down; };
    auto at = [&](const Step& w) {
        f.e.screen(s);
        TEST_ASSERT_EQUAL(w.top, f.e.top());
        TEST_ASSERT_EQUAL(w.sel, s.sel);
        TEST_ASSERT_EQUAL(w.up, s.more_up);
        TEST_ASSERT_EQUAL(w.down, s.more_down);
        TEST_ASSERT_EQUAL_STRING(f.item(w.top).c_str(), s.row[0]);
        TEST_ASSERT_EQUAL_STRING(f.item(w.top + 1).c_str(), s.row[1]);
        TEST_ASSERT_TRUE(s.row[0][0] != '>' && s.row[1][0] != '>');   // no marker character
    };
    // Opens on Display: "< Exit" above it in the same window.
    at({0, 1, false, true});
    TEST_ASSERT_EQUAL_STRING("MENU", s.header);   // fixed: a step changes no header
    f.e.key(Cmd::Next); at({1, 1, true, true});     // [Display  Sources*]
    f.e.key(Cmd::Next); at({2, 1, true, true});     // [Sources  Lights*]
    f.e.key(Cmd::Next); at({3, 1, true, true});
    f.e.key(Cmd::Next); at({4, 1, true, true});
    f.e.key(Cmd::Next); at({5, 1, true, false});    // the last: no down arrow
    f.e.key(Cmd::Prev); at({5, 0, true, false});    // up inside the window: highlight only
    f.e.key(Cmd::Prev); at({4, 0, true, true});     // past the top edge: scroll, stay on top
    f.e.key(Cmd::Prev); at({3, 0, true, true});
    f.e.key(Cmd::Prev); at({2, 0, true, true});
    f.e.key(Cmd::Prev); at({1, 0, true, true});
    f.e.key(Cmd::Prev); at({0, 0, false, true});    // "< Exit": no up arrow
    f.e.key(Cmd::Prev); at({0, 0, false, true});    // the first: stays
    f.e.key(Cmd::Next); at({0, 1, false, true});    // back down inside the window
    TEST_ASSERT_TRUE(strlen(s.header) <= COLS);
}

// A submenu opens on its first row; Back returns to the same window and row.
void test_window_kept_across_a_submenu()
{
    Fixture f;
    f.e.key(Cmd::Next);
    f.e.key(Cmd::Next);                             // Lights, window [Sources Lights*]
    Engine::Screen s;
    f.e.screen(s);
    const uint8_t top = f.e.top(), sel = s.sel;
    f.e.key(Cmd::Select);                           // into Lights
    f.e.screen(s);
    TEST_ASSERT_EQUAL(0, f.e.top());
    TEST_ASSERT_EQUAL(0, s.sel);
    f.e.key(Cmd::Select);                           // "< Back"
    f.e.screen(s);
    TEST_ASSERT_EQUAL(top, f.e.top());
    TEST_ASSERT_EQUAL(sel, s.sel);
}

// Every row the menu can show fits the panel and is ASCII (or a check box).
void test_every_row_fits()
{
    Fixture f;
    auto check = [&]() {
        Engine::Screen s;
        for (uint8_t i = 0; i < f.e.count(); ++i) {
            while (f.e.cursor() != i) f.e.key(f.e.cursor() < i ? Cmd::Next : Cmd::Prev);
            f.e.screen(s);
            // The header on the small font, the item rows on the big one.
            TEST_ASSERT_TRUE(strlen(s.header) <= COLS);
            for (const char* r : {s.header, s.row[0], s.row[1]}) {
                // A check box is BOX_CELLS on the glass, more bytes on the way.
                size_t cells = 0;
                for (const char* p = r; *p; ++p, ++cells) {
                    if (!strncmp(p, BOX_ON, sizeof(BOX_ON) - 1) || !strncmp(p, BOX_OFF, sizeof(BOX_OFF) - 1)) {
                        p += sizeof(BOX_ON) - 2; ++cells; continue;
                    }
                    TEST_ASSERT_TRUE(*p >= 0x20 && *p < 0x7F);
                }
                if (r != s.header) TEST_ASSERT_TRUE(cells <= ROW_COLS);
            }
        }
    };
    // Every level of the tree, the Network one and the reboot question too:
    // each row ending in ">" is opened, checked, and left by "< Back"/"< No".
    AddressView a;
    a.row = [](void*, char* out, size_t cap) { snprintf(out, cap, "AP MegaOpen-4580"); };
    a.join = [](void*) {};
    f.e.begin(&f.m, &f.car, &a);
    f.e.open();
    uint16_t levels = 0;
    std::function<void()> walk = [&]() {
        ++levels;
        check();
        for (uint8_t i = 1; i < f.e.count(); ++i) {
            const std::string r = f.item(i);
            if (r.empty() || r.back() != '>') continue;
            const uint8_t depth = f.e.depth();
            while (f.e.cursor() != i) f.e.key(f.e.cursor() < i ? Cmd::Next : Cmd::Prev);
            f.e.key(Cmd::Select);
            TEST_ASSERT_EQUAL_MESSAGE(depth + 1, f.e.depth(), r.c_str());
            walk();
            while (f.e.cursor()) f.e.key(Cmd::Prev);
            f.e.key(Cmd::Select);                  // the level's way back, row 0
            TEST_ASSERT_EQUAL(depth, f.e.depth());
        }
    };
    walk();
    // Root, Display + Picture/Music/Car/Popups, Sources, Lights + 2 knobs, Live data +
    // Engine, Network, Service + the question.
    TEST_ASSERT_EQUAL(15, levels);
}

// ---- the keys ----------------------------------------------------------------------

void test_closed_only_menu_opens()
{
    InputFilter in;
    TEST_ASSERT_EQUAL(Verdict::Do::Open, in.on(ev(Keys::Action::Menu, Keys::State::Press, 4), Mode::Closed).what);
    TEST_ASSERT_EQUAL(Verdict::Do::Swallow, in.on(ev(Keys::Action::Menu, Keys::State::Release, 4), Mode::Open).what);
    for (auto a : {Keys::Action::EncCw, Keys::Action::Ok, Keys::Action::VolUp, Keys::Action::Load})
        TEST_ASSERT_FALSE(in.on(ev(a), Mode::Closed).consumed());
}

void test_open_takes_scroll_and_select_passes_volume()
{
    InputFilter in;
    Verdict v = in.on(ev(Keys::Action::EncCw, Keys::State::Press, 4), Mode::Open);
    TEST_ASSERT_EQUAL(Verdict::Do::Command, v.what);
    TEST_ASSERT_EQUAL(Cmd::Next, v.cmd);
    TEST_ASSERT_EQUAL(Cmd::Prev, in.on(ev(Keys::Action::EncCcw), Mode::Open).cmd);
    TEST_ASSERT_EQUAL(Cmd::Next, in.on(ev(Keys::Action::SrcNext), Mode::Open).cmd);
    TEST_ASSERT_EQUAL(Cmd::Select, in.on(ev(Keys::Action::Ok), Mode::Open).cmd);
    TEST_ASSERT_EQUAL(Cmd::Select, in.on(ev(Keys::Action::Load), Mode::Open).cmd);
    TEST_ASSERT_EQUAL(Cmd::Close, in.on(ev(Keys::Action::Menu), Mode::Open).cmd);
    for (auto a : {Keys::Action::VolUp, Keys::Action::VolDown, Keys::Action::Mute, Keys::Action::Phone})
        TEST_ASSERT_FALSE(in.on(ev(a), Mode::Open).consumed());
}

void test_release_follows_its_press()
{
    InputFilter in;
    // Pressed before the menu opened: its release is not the menu's.
    TEST_ASSERT_FALSE(in.on(ev(Keys::Action::Ok, Keys::State::Release), Mode::Open).consumed());
    in.on(ev(Keys::Action::Ok), Mode::Open);
    TEST_ASSERT_EQUAL(Verdict::Do::Swallow, in.on(ev(Keys::Action::Ok, Keys::State::Long), Mode::Open).what);
    // Released after the menu closed: still the menu's, once.
    TEST_ASSERT_EQUAL(Verdict::Do::Swallow, in.on(ev(Keys::Action::Ok, Keys::State::Release), Mode::Closed).what);
    TEST_ASSERT_FALSE(in.on(ev(Keys::Action::Ok, Keys::State::Release), Mode::Closed).consumed());
}

void test_held_stalk_key_repeats_the_scroll()
{
    InputFilter in;
    in.on(ev(Keys::Action::SrcPrev), Mode::Open);
    Verdict v = in.on(ev(Keys::Action::SrcPrev, Keys::State::Repeat), Mode::Open);
    TEST_ASSERT_EQUAL(Verdict::Do::Command, v.what);
    TEST_ASSERT_EQUAL(Cmd::Prev, v.cmd);
}

void test_panel_off_knob_press_only_powers_on()
{
    InputFilter in;
    TEST_ASSERT_EQUAL(Verdict::Do::PowerOn, in.on(ev(Keys::Action::Ok, Keys::State::Press, 4), Mode::PanelOff).what);
    TEST_ASSERT_EQUAL(Verdict::Do::Swallow, in.on(ev(Keys::Action::Ok, Keys::State::Release, 4), Mode::Closed).what);
    // The left knob's click (Mute) too.
    TEST_ASSERT_EQUAL(Verdict::Do::PowerOn, in.on(ev(Keys::Action::Mute, Keys::State::Press, 4), Mode::PanelOff).what);
    TEST_ASSERT_EQUAL(Verdict::Do::PowerOn, in.on(ev(Keys::Action::Menu, Keys::State::Press, 4), Mode::PanelOff).what);
    // Turns keep their job: volume with the panel off.
    TEST_ASSERT_FALSE(in.on(ev(Keys::Action::VolUp, Keys::State::Press, 4), Mode::PanelOff).consumed());
    TEST_ASSERT_FALSE(in.on(ev(Keys::Action::EncCw, Keys::State::Press, 4), Mode::PanelOff).consumed());
    // The stalk is not a knob.
    TEST_ASSERT_FALSE(in.on(ev(Keys::Action::Ok, Keys::State::Press, 3), Mode::PanelOff).consumed());
}

// ---- one signal as text (the Live data rows and the car screen) ----------------------


void test_street_rows_leave_out_the_panels_own_temperature()
{
    const uint8_t in[3] = {Vehicle::SIG_ENG_TEMP, Vehicle::SIG_OUT_TEMP, Vehicle::SIG_BATT_V};
    uint8_t out[3];
    MenuUi::withoutPanelCells(in, 3, out);
    TEST_ASSERT_EQUAL(Vehicle::SIG_ENG_TEMP, out[0]);
    TEST_ASSERT_EQUAL(Vehicle::SIG_BATT_V, out[1]);
    TEST_ASSERT_EQUAL(Vehicle::SIG_COUNT, out[2]);
}
void test_signal_value_forms()
{
    char b[24];
    const Vehicle::Meta t{"eng_temp", "C", -40, 215, 0, false, 0};
    MenuUi::signalValue(b, sizeof(b), t, 92, true, true);
    TEST_ASSERT_EQUAL_STRING("92C", b);
    MenuUi::signalValue(b, sizeof(b), t, -7, true, false);
    TEST_ASSERT_EQUAL_STRING("-7C?", b);
    MenuUi::signalValue(b, sizeof(b), t, 92, false, true);
    TEST_ASSERT_EQUAL_STRING("--", b);

    const Vehicle::Meta v{"batt_v", "V", 0, 2000, 2, false, 0};
    MenuUi::signalValue(b, sizeof(b), v, 1412, true, true);
    TEST_ASSERT_EQUAL_STRING("14.12V", b);
    MenuUi::signalValue(b, sizeof(b), v, -5, true, true);
    TEST_ASSERT_EQUAL_STRING("-0.05V", b);
    // The picture's five cells: fewer decimals, the unit kept (1.20.4's bare "13.62").
    char c[6];
    MenuUi::signalValue(c, sizeof(c), v, 1362, true, true);
    TEST_ASSERT_EQUAL_STRING("13.6V", c);
    MenuUi::signalValue(c, sizeof(c), v, 1396, true, true);
    TEST_ASSERT_EQUAL_STRING("14.0V", c);
    const Vehicle::Meta km{"range", "km", 0, 2000, 0, false, 0};
    MenuUi::signalValue(c, sizeof(c), km, 412, true, true);
    TEST_ASSERT_EQUAL_STRING("412km", c);

    const Vehicle::Meta d{"door_fl", "", 0, 1, 0, true, 0};
    MenuUi::signalValue(b, sizeof(b), d, 1, true, true);
    TEST_ASSERT_EQUAL_STRING("on", b);
}

void test_signal_row_is_exactly_the_width()
{
    char b[33];
    const Vehicle::Meta t{"eng_temp", "C", -40, 215, 0, false, 0};
    MenuUi::signalRow(b, sizeof(b), 22, t, 92, true, true);
    TEST_ASSERT_EQUAL(22, strlen(b));
    TEST_ASSERT_EQUAL(0, strncmp(b, "Coolant ", 8));     // the label, not the id (#330)
    TEST_ASSERT_EQUAL_STRING("92C", b + 19);
    // A name too long for the value gives way; the value is never cut.
    const Vehicle::Meta l{"a_very_long_signal_name_x", "km", 0, 999999, 0, false, 0};
    MenuUi::signalRow(b, sizeof(b), 22, l, 123456, true, false);
    TEST_ASSERT_EQUAL(22, strlen(b));
    TEST_ASSERT_EQUAL_STRING("123456km?", b + 13);
}

// The car screen's rows: "none" is row 0, a signal is its id + 1, by name.
void test_car_rows_in_the_registry()
{
    Cfg::Settings s;
    Cfg::Model m{&s, nullptr};
    const Cfg::SEntry* e = find("carSig2");
    TEST_ASSERT_NOT_NULL(e);
    TEST_ASSERT_EQUAL_STRING(Vehicle::meta(Vehicle::SIG_BATT_V).name,
                             Cfg::Registry::enumId(*e, Cfg::Registry::get(m, *e)));
    TEST_ASSERT_TRUE(Cfg::Registry::set(m, *e, 0));
    TEST_ASSERT_EQUAL(Vehicle::SIG_COUNT, s.carSig[1]);
    TEST_ASSERT_EQUAL_STRING("none", Cfg::Registry::enumId(*e, 0));
    const int fuel = Cfg::Registry::enumIndex(*e, "fuel_level");
    TEST_ASSERT_TRUE(Cfg::Registry::set(m, *e, fuel));
    TEST_ASSERT_EQUAL(Vehicle::SIG_FUEL_LEVEL, s.carSig[1]);
}

// The «Поїздка» preset: consumption now/average, range, trip; "--" with no data.
void test_trip_rows()
{
    char a[33], b[33], c[33];
    char* const rows[3] = {a, b, c};
    MenuUi::tripRows(rows, sizeof(a), 22, {72, true, true}, {68, true, true}, {420, true, true},
                     {1234, true, true});
    TEST_ASSERT_EQUAL_STRING("L/100km        7.2/6.8", a);
    TEST_ASSERT_EQUAL_STRING("Range            420km", b);
    TEST_ASSERT_EQUAL_STRING("Trip           123.4km", c);
    // Standing still (no cons_inst), a fresh boot (nothing at all).
    MenuUi::tripRows(rows, sizeof(a), 22, {0, false, true}, {68, true, true}, {0, false, false},
                     {0, false, false});
    TEST_ASSERT_EQUAL_STRING("L/100km         --/6.8", a);
    TEST_ASSERT_EQUAL_STRING("Range               --", b);
    TEST_ASSERT_EQUAL_STRING("Trip                --", c);
    // Not yet verified: "?" once per row.
    MenuUi::tripRows(rows, sizeof(a), 22, {95, true, false}, {70, true, false}, {380, true, false},
                     {7, true, false});
    TEST_ASSERT_EQUAL_STRING("L/100km       9.5/7.0?", a);
    TEST_ASSERT_EQUAL_STRING("Range           380km?", b);
    TEST_ASSERT_EQUAL_STRING("Trip            0.7km?", c);
    // The trip is a total: after the engine stops it keeps its last value, "?".
    MenuUi::tripRows(rows, sizeof(a), 22, {0, false, true}, {68, false, true}, {420, false, true},
                     {1234, false, true, true});
    TEST_ASSERT_EQUAL_STRING("Range               --", b);
    TEST_ASSERT_EQUAL_STRING("Trip          123.4km?", c);
}

// Display › Car › Preset, stored as its number, by name on the wire.
void test_car_preset_in_the_registry()
{
    Cfg::Settings s;
    Cfg::Model m{&s, nullptr};
    const Cfg::SEntry* g = find("display.car");
    TEST_ASSERT_NOT_NULL(g);
    TEST_ASSERT_EQUAL_STRING("display", g->parent);
    const Cfg::SEntry* e = find("carPreset");
    TEST_ASSERT_NOT_NULL(e);
    TEST_ASSERT_EQUAL_STRING("display.car", e->parent);
    TEST_ASSERT_EQUAL_STRING("custom", Cfg::Registry::enumId(*e, Cfg::Registry::get(m, *e)));
    TEST_ASSERT_TRUE(Cfg::Registry::set(m, *e, Cfg::Registry::enumIndex(*e, "trip")));
    TEST_ASSERT_EQUAL((uint8_t)Cfg::CarPreset::Trip, s.carPreset);
    TEST_ASSERT_EQUAL_STRING("display.car", find("carSig1")->parent);
}

// The panel shows ASCII only: every row of every settings menu is a tag, a
// value id or a number, never the web's words (the registry has no labels;
// the page's are in web/i18n).
void test_every_menu_row_is_ascii_or_a_glyph()
{
    Fixture f;
    auto rows = [&](const char* where) {
        for (uint8_t i = 0; i < f.e.count(); ++i) {
            const std::string r = f.item(i);
            // ASCII, or a check box: a panel glyph (U+F780..U+F7FF, EF 9E/9F xx).
            for (size_t k = 0; k < r.size(); ++k) {
                const unsigned char c = (unsigned char)r[k];
                if (c == 0xEF && k + 2 < r.size() && ((unsigned char)r[k + 1] & 0xFE) == 0x9E) { k += 2; continue; }
                TEST_ASSERT_TRUE_MESSAGE(c >= 0x20 && c < 0x7F, (std::string(where) + ": " + r).c_str());
            }
        }
    };
    rows("root");
    for (const char* g : {"Display", "Sources", "Lights", "Service"}) {
        TEST_ASSERT_TRUE_MESSAGE(f.go(g), g);
        f.e.key(Cmd::Select);
        rows(g);
        if (!strcmp(g, "Display")) {
            for (const char* sub : {"Music", "Car", "Popups"}) {
                TEST_ASSERT_TRUE_MESSAGE(f.go(sub), sub);
                f.e.key(Cmd::Select);
                rows(sub);
                TEST_ASSERT_TRUE(f.go("< Back"));
                f.e.key(Cmd::Select);
            }
        }
        TEST_ASSERT_TRUE(f.go("< Back"));
        f.e.key(Cmd::Select);
        TEST_ASSERT_EQUAL(0, f.e.depth());
    }
}

// Service › «Test: text offset» shuts the menu and says so; the glue toggles
// the screen (App::Screens::toggleTest).
void test_service_test_screen()
{
    Fixture f;
    TEST_ASSERT_TRUE(f.into({"Service"}));
    TEST_ASSERT_TRUE(f.go("Test: text"));
    TEST_ASSERT_EQUAL_STRING("Test: text offset", f.item(f.e.cursor()).c_str());
    TEST_ASSERT_EQUAL(Out::TestScreen, f.e.key(Cmd::Select));
    TEST_ASSERT_FALSE(f.e.isOpen());
}

// ---- one op in flight (MenuSender, #292) --------------------------------------------
// A fake panel: each accepted op gets a ticket and is "on the glass" only when
// its verdict comes. What the glass shows is replayed in verdict order.
using Sender = MenuUi::Sender;
struct Glass {
    Sender tx;
    uint16_t next = 1, inFlight = 0;
    Sender::Op op = Sender::Op::None;
    Engine::Screen pending{}, screen{};
    int8_t hl = -1;
    std::string log;
    // One ui pass: send what the sender says for `want`.
    void pass(const Engine::Screen& want, uint32_t now)
    {
        const Sender::Op o = tx.next(want, now);
        if (o == Sender::Op::None) return;
        TEST_ASSERT_EQUAL_UINT16(0, inFlight);          // never two at once
        inFlight = next++;
        op = o;
        pending = want;
        tx.sent(o, want, inFlight, now);
        log += o == Sender::Op::Screen ? "S" : o == Sender::Op::Row ? "R" : "H";
    }
    // The panel answers the op in flight.
    void answer(bool ok = true)
    {
        if (!inFlight) return;
        if (ok) {
            if (op == Sender::Op::Screen) { screen = pending; hl = -1; }
            else if (op == Sender::Op::Row) {
                const uint8_t c = pending.sel ? 1 : 0;
                memcpy(screen.row[c], pending.row[c], sizeof(screen.row[c]));
                hl = (int8_t)pending.sel;
            }
            else hl = (int8_t)pending.sel;
        }
        TEST_ASSERT_TRUE(tx.done(inFlight, ok));
        inFlight = 0;
    }
};

void test_sender_folds_a_fast_turn_into_one_op_and_ends_on_the_cursor()
{
    Fixture f;
    Glass g;
    Engine::Screen s;
    f.e.screen(s);
    g.pass(s, 0);                                   // the menu opens: its screen
    TEST_ASSERT_EQUAL_STRING("S", g.log.c_str());
    // A fast turn while that screen waits: nothing else leaves.
    for (int i = 0; i < 6; ++i) { f.e.key(Cmd::Next); f.e.screen(s); g.pass(s, 1 + i); }
    TEST_ASSERT_EQUAL_STRING("S", g.log.c_str());
    // Answers come one at a time; each pass sends what the cursor needs NOW.
    for (uint32_t t = 100; g.inFlight; ++t) {
        g.answer();
        g.pass(s, t);
    }
    TEST_ASSERT_EQUAL(Sender::Op::None, g.tx.next(s, 200));
    // The glass ends on the cursor: the right window, the right row highlighted.
    TEST_ASSERT_TRUE(Sender::sameScreen(g.screen, s));
    TEST_ASSERT_EQUAL_INT8((int8_t)s.sel, g.hl);
    // Six steps cost at most a screen and a highlight after the first screen.
    TEST_ASSERT_TRUE(g.log.size() <= 3);
}

void test_sender_highlight_waits_for_its_screen()
{
    Fixture f;
    Glass g;
    Engine::Screen s;
    f.e.screen(s);
    g.pass(s, 0);
    g.answer();
    g.pass(s, 1);                                   // the highlight of the open screen
    g.answer();
    // Past the window's edge: a new screen; its highlight not before its verdict.
    for (int i = 0; i < 3; ++i) f.e.key(Cmd::Next);
    f.e.screen(s);
    g.pass(s, 10);
    TEST_ASSERT_EQUAL_STRING("SHS", g.log.c_str());
    g.pass(s, 11);
    TEST_ASSERT_EQUAL_STRING("SHS", g.log.c_str());  // still waiting
    g.answer();
    g.pass(s, 12);
    g.answer();
    TEST_ASSERT_EQUAL_STRING("SHSH", g.log.c_str());
    TEST_ASSERT_EQUAL_INT8((int8_t)s.sel, g.hl);
}

void test_sender_a_refused_op_or_a_lost_verdict_draws_again()
{
    Fixture f;
    Glass g;
    Engine::Screen s;
    f.e.screen(s);
    g.pass(s, 0);
    g.answer(false);                                // the panel did not show it
    g.pass(s, 1);
    TEST_ASSERT_EQUAL_STRING("SS", g.log.c_str());
    g.answer();
    g.pass(s, 2);                                   // its highlight
    TEST_ASSERT_EQUAL_STRING("SSH", g.log.c_str());
    // No verdict at all: held for TIMEOUT_MS, then the screen again.
    TEST_ASSERT_TRUE(g.tx.busy(2 + Sender::TIMEOUT_MS - 1));
    TEST_ASSERT_EQUAL(Sender::Op::None, g.tx.next(s, 2 + Sender::TIMEOUT_MS - 1));
    TEST_ASSERT_FALSE(g.tx.busy(2 + Sender::TIMEOUT_MS));
    TEST_ASSERT_EQUAL(Sender::Op::Screen, g.tx.next(s, 2 + Sender::TIMEOUT_MS));
    // Someone else's verdict is not ours.
    TEST_ASSERT_FALSE(g.tx.done(999, true));
}

// A toggle changes the cursor's row alone: one row rewrite (setMenuRow), not a
// screen and its highlight; the glass ends the same. Off (menuRowEdit): the screen.
void test_sender_a_toggle_rewrites_its_row()
{
    for (bool rowEdit : {true, false}) {
        Fixture f;
        Glass g;
        g.tx.setRowEdit(rowEdit);
        f.into({"Display", "Popups"});
        f.go("Key popup");
        Engine::Screen s;
        f.e.screen(s);
        uint32_t t = 0;
        g.pass(s, t++);
        while (g.inFlight) { g.answer(); g.pass(s, t++); }
        g.log.clear();
        TEST_ASSERT_EQUAL(Out::Commit, f.e.key(Cmd::Select));
        f.e.screen(s);
        g.pass(s, t++);
        while (g.inFlight) { g.answer(); g.pass(s, t++); }
        TEST_ASSERT_EQUAL_STRING(rowEdit ? "R" : "SH", g.log.c_str());
        TEST_ASSERT_TRUE(Sender::sameScreen(g.screen, s));
        TEST_ASSERT_EQUAL_INT8((int8_t)s.sel, g.hl);
    }
}

// The cursor's row changed and the window moved too: a screen, never a row.
void test_sender_row_only_when_nothing_else_changed()
{
    Engine::Screen a{}, b{};
    snprintf(a.header, sizeof(a.header), "MENU");
    snprintf(a.row[0], sizeof(a.row[0]), "Key popup  On");
    snprintf(a.row[1], sizeof(a.row[1]), "Popup time 2000");
    b = a;
    snprintf(b.row[0], sizeof(b.row[0]), "Key popup  Off");
    TEST_ASSERT_TRUE(Sender::onlyCursorRow(b, a));
    b.sel = 1;                                      // the other row is the cursor's
    TEST_ASSERT_FALSE(Sender::onlyCursorRow(b, a));
    b.sel = 0; b.more_down = true;                  // the arrows changed
    TEST_ASSERT_FALSE(Sender::onlyCursorRow(b, a));
    b.more_down = false; snprintf(b.header, sizeof(b.header), "POPUPS");
    TEST_ASSERT_FALSE(Sender::onlyCursorRow(b, a));
    TEST_ASSERT_FALSE(Sender::onlyCursorRow(a, a));  // nothing changed
}

// ---- #330: the screens' rules -------------------------------------------------------

// Auto: the car screen once nothing has played for 3 s, never within 5 s of a
// new track; not a car screen by itself (showsCar), our screens on (showsMedia).
void test_auto_screen_rule()
{
    using Cfg::autoShowsCar;
    TEST_ASSERT_FALSE(Cfg::showsCar((uint8_t)Cfg::ScreenMode::Auto));
    TEST_ASSERT_TRUE(Cfg::showsMedia((uint8_t)Cfg::ScreenMode::Auto));
    TEST_ASSERT_FALSE(autoShowsCar(0, 60000));          // playing
    TEST_ASSERT_FALSE(autoShowsCar(2999, 60000));       // a skip, a short pause
    TEST_ASSERT_TRUE(autoShowsCar(3000, 60000));        // stopped
    TEST_ASSERT_FALSE(autoShowsCar(60000, 4999));       // a new track while stopped: shown first
    TEST_ASSERT_TRUE(autoShowsCar(60000, 5000));
}

// The splash: off never; music over now-playing's narrow rows only; always
// over the car screens as well; never with our screens off (Clock).
void test_splash_rule()
{
    using Cfg::splashShows;
    const uint8_t off = 0, music = 1, always = 2;
    for (bool car : {false, true})
        for (bool narrow : {false, true}) TEST_ASSERT_FALSE(splashShows(off, true, car, narrow));
    TEST_ASSERT_TRUE(splashShows(music, true, false, true));
    TEST_ASSERT_FALSE(splashShows(music, true, false, false));    // full width shows the title
    TEST_ASSERT_FALSE(splashShows(music, true, true, true));      // not over the car screen
    TEST_ASSERT_TRUE(splashShows(always, true, true, false));     // over the car, any layout
    TEST_ASSERT_TRUE(splashShows(always, true, false, true));
    TEST_ASSERT_FALSE(splashShows(always, true, false, false));
    TEST_ASSERT_FALSE(splashShows(always, false, true, true));    // Clock: nothing of ours
}

// Display › Popups has the splash's two rows.
void test_popups_level()
{
    Fixture f;
    TEST_ASSERT_TRUE(f.into({"Display", "Popups"}));
    TEST_ASSERT_TRUE(f.go("Track splash"));
    TEST_ASSERT_EQUAL_STRING(pad("Track splash", "music").c_str(), f.item(f.e.cursor()).c_str());
    TEST_ASSERT_TRUE(f.go("Splash time"));
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Display", "Music"}));
    TEST_ASSERT_FALSE(f.go("Track splash"));            // moved out of Music
}

// With a full-width layout the pane is covered: Scene, Carousel and Scene speed
// read "hidden" and a press does nothing; beside the pane they edit.
void test_pane_rows_inactive_full_width()
{
    Fixture f;
    f.s.mediaLayout = "fullscreen";
    TEST_ASSERT_TRUE(f.into({"Display", "Music"}));
    for (const char* r : {"Scene", "Carousel", "Scene speed"}) {
        TEST_ASSERT_TRUE_MESSAGE(f.go(r), r);
        TEST_ASSERT_EQUAL_STRING_MESSAGE(pad(r, "hidden").c_str(), f.item(f.e.cursor()).c_str(), r);
        TEST_ASSERT_EQUAL(Out::None, f.e.key(Cmd::Select));
        TEST_ASSERT_FALSE(f.e.editing());
    }
    TEST_ASSERT_TRUE(f.go("Text style"));                // not about the pane
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    f.e.key(Cmd::Close);
    f.s.mediaLayout = "text";
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Display", "Music"}));
    TEST_ASSERT_TRUE(f.go("Carousel"));
    TEST_ASSERT_EQUAL(Out::Redraw, f.e.key(Cmd::Select));
    TEST_ASSERT_TRUE(f.e.editing());
}

// The menu steps through five styles; the page offers all fifteen.
void test_menu_steps_five_styles()
{
    Fixture f;
    TEST_ASSERT_TRUE(f.into({"Display", "Music"}));
    TEST_ASSERT_TRUE(f.go("Text style"));
    f.e.key(Cmd::Select);
    std::string seen;
    for (int i = 0; i < 5; ++i) {
        f.e.key(Cmd::Next);
        const std::string row = f.item(f.e.cursor());
        seen += row.substr(row.find('[') + 1, row.find(']') - row.find('[') - 1) + " ";
    }
    TEST_ASSERT_EQUAL_STRING("minimal bigtitle plain tape classic ", seen.c_str());
    TEST_ASSERT_EQUAL(15, Cfg::Registry::maxOf(*find("mediaStyle")) + 1);
    // A style the page chose shows; the next step leaves it for a menu one.
    f.e.key(Cmd::Close);
    f.s.mediaStyle = "winamp";
    f.e.open();
    TEST_ASSERT_TRUE(f.into({"Display", "Music"}));
    TEST_ASSERT_TRUE(f.go("Text style"));
    TEST_ASSERT_EQUAL_STRING(pad("Text style", "winamp").c_str(), f.item(f.e.cursor()).c_str());
    f.e.key(Cmd::Select);
    f.e.key(Cmd::Next);
    TEST_ASSERT_EQUAL_STRING(pad("Text style", "[tape]").c_str(), f.item(f.e.cursor()).c_str());   // the next menu one after it
}

// Labels: the driver's words, at most LABEL_MAX ASCII; the name when none.
void test_signal_labels()
{
    TEST_ASSERT_EQUAL_STRING("Coolant", MenuUi::label(Vehicle::meta(Vehicle::SIG_ENG_TEMP)));
    TEST_ASSERT_EQUAL_STRING("Battery", MenuUi::label(Vehicle::meta(Vehicle::SIG_BATT_V)));
    TEST_ASSERT_EQUAL_STRING("Fuel", MenuUi::label(Vehicle::meta(Vehicle::SIG_FUEL_LEVEL)));
    const Vehicle::Meta own{"my_signal", "", 0, 1, 0, false, 0};
    TEST_ASSERT_EQUAL_STRING("my_signal", MenuUi::label(own));
    for (uint16_t s = 0; s < Vehicle::SIG_COUNT; ++s) {
        const Vehicle::Meta& m = Vehicle::meta((uint8_t)s);
        if (!m.name) continue;
        const char* l = MenuUi::label(m);
        if (l == m.name) continue;
        TEST_ASSERT_TRUE_MESSAGE(strlen(l) <= MenuUi::LABEL_MAX, m.name);
        for (const char* p = l; *p; ++p) TEST_ASSERT_TRUE_MESSAGE(*p >= 0x20 && *p < 0x7F, m.name);
    }
}

// The knob's screen list is the setting's list (Cfg::nextScreen): its order,
// Clock and Auto skipped, a screen not offered skipped, wrapping.
void test_next_screen_walks_the_one_list()
{
    using Cfg::ScreenMode;
    auto u = [](ScreenMode m) { return (uint8_t)m; };
    TEST_ASSERT_EQUAL_UINT8(u(ScreenMode::Car), Cfg::nextScreen(u(ScreenMode::Music), 1, nullptr, nullptr));
    TEST_ASSERT_EQUAL_UINT8(u(ScreenMode::Street), Cfg::nextScreen(u(ScreenMode::CarIcon), 1, nullptr, nullptr));
    TEST_ASSERT_EQUAL_UINT8(u(ScreenMode::Music), Cfg::nextScreen(u(ScreenMode::BoxDrive), 1, nullptr, nullptr));
    TEST_ASSERT_EQUAL_UINT8(u(ScreenMode::BoxDrive), Cfg::nextScreen(u(ScreenMode::Music), -1, nullptr, nullptr));
    // Only the media screens offered (no car data): car pages skipped.
    auto media = [](uint8_t s, void*) { return !Cfg::isBox(s) || Cfg::boxPage(s) == 0; };
    TEST_ASSERT_EQUAL_UINT8(u(ScreenMode::Music), Cfg::nextScreen(u(ScreenMode::BoxMedia), 1, media, nullptr));
    TEST_ASSERT_EQUAL_UINT8(u(ScreenMode::BoxMedia), Cfg::nextScreen(u(ScreenMode::Street), 1, media, nullptr));
    // From Clock (not a stop) the knob still moves on.
    TEST_ASSERT_EQUAL_UINT8(u(ScreenMode::Street), Cfg::nextScreen(u(ScreenMode::Clock), 1, nullptr, nullptr));
    // Every id is the page's and the menu's (one list).
    for (uint8_t m = 0; m < u(ScreenMode::_Count); ++m) TEST_ASSERT_TRUE(strlen(Cfg::screenModeId(m)) > 0);
    TEST_ASSERT_EQUAL_STRING("street", Cfg::screenModeId(u(ScreenMode::Street)));
    TEST_ASSERT_EQUAL_STRING("box_engine", Cfg::screenModeId(u(ScreenMode::BoxEngine)));
}

int main(int, char**)
{
    UNITY_BEGIN();
    RUN_TEST(test_trip_rows);
    RUN_TEST(test_car_preset_in_the_registry);
    RUN_TEST(test_signal_value_forms);
    RUN_TEST(test_street_rows_leave_out_the_panels_own_temperature);
    RUN_TEST(test_signal_row_is_exactly_the_width);
    RUN_TEST(test_car_rows_in_the_registry);
    RUN_TEST(test_root_rows);
    RUN_TEST(test_every_menu_row_is_ascii_or_a_glyph);
    RUN_TEST(test_exit_row_closes);
    RUN_TEST(test_lights_hidden_without_knobs);
    RUN_TEST(test_web_only_settings_stay_out);
    RUN_TEST(test_submenu_and_back_keep_the_cursor);
    RUN_TEST(test_cursor_stops_at_the_ends);
    RUN_TEST(test_sender_folds_a_fast_turn_into_one_op_and_ends_on_the_cursor);
    RUN_TEST(test_sender_highlight_waits_for_its_screen);
    RUN_TEST(test_sender_a_refused_op_or_a_lost_verdict_draws_again);
    RUN_TEST(test_sender_a_toggle_rewrites_its_row);
    RUN_TEST(test_sender_row_only_when_nothing_else_changed);
    RUN_TEST(test_bool_toggles_at_once);
    RUN_TEST(test_bool_pressed_twice_toggles_twice);
    RUN_TEST(test_int_edit_in_brackets_then_commit);
    RUN_TEST(test_live_entry_commits_every_step);
    RUN_TEST(test_edit_back_to_same_value_is_no_commit);
    RUN_TEST(test_enum_wraps_while_editing);
    RUN_TEST(test_int_stops_at_its_end);
    RUN_TEST(test_close_from_inside_an_edit);
    RUN_TEST(test_display_level);
    RUN_TEST(test_screen_modes);
    RUN_TEST(test_auto_screen_rule);
    RUN_TEST(test_next_screen_walks_the_one_list);
    RUN_TEST(test_splash_rule);
    RUN_TEST(test_popups_level);
    RUN_TEST(test_pane_rows_inactive_full_width);
    RUN_TEST(test_menu_steps_five_styles);
    RUN_TEST(test_signal_labels);
    RUN_TEST(test_screen_off);
    RUN_TEST(test_reboot_board_asks_first);
    RUN_TEST(test_recovery_mode_asks_first);
    RUN_TEST(test_save_can_row);
    RUN_TEST(test_service_test_screen);
    RUN_TEST(test_network_level);
    RUN_TEST(test_network_without_join);
    RUN_TEST(test_car_groups_with_data_only);
    RUN_TEST(test_refresh_when_data_goes);
    RUN_TEST(test_screen_sliding_window);
    RUN_TEST(test_window_kept_across_a_submenu);
    RUN_TEST(test_every_row_fits);
    RUN_TEST(test_closed_only_menu_opens);
    RUN_TEST(test_open_takes_scroll_and_select_passes_volume);
    RUN_TEST(test_release_follows_its_press);
    RUN_TEST(test_held_stalk_key_repeats_the_scroll);
    RUN_TEST(test_panel_off_knob_press_only_powers_on);
    return UNITY_END();
}
