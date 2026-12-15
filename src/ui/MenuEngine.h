#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../cfg/SettingsRegistry.h"

// The panel menu: a tree drawn from the settings registry, the car's live
// signals and a few actions, walked with four commands. It decides what the
// two rows say; it never renders, never stores, never sees a key event.
//
//   MENU
//   ├─ < Exit        closes the menu (the cursor opens on the row below it)
//   ├─ the registry's top-level F_MENU groups but Service (Display, Sources,
//   │  Lights), each a list of its available children; a child group opens
//   │  another level (Display › Picture, Music, Car, Popups); Display ›
//   │  Screen is the one screen list (docs/design/screens.md)
//   ├─ Live data     one row per signal group the car has data for, then the
//   │                signals of that group, read-only
//   ├─ Network       header: the address; Show address (the full-size
//   │                notice), Join WiFi (the glue's text while it joins)
//   ├─ Screen off    the panel's glass only; a knob press lights it again
//   └─ Service       the registry's Service group, Test: text offset (a test
//                    screen on the glass, again = off), then Reboot board,
//                    which asks first: "< No" (the cursor) / "Yes, reboot"
//
// Every level below the root starts with "< Back". Next/Prev move the cursor
// and stop at the ends (no wrap, #292); Select opens, toggles a Bool, or starts
// editing an Int/Enum, whose value is then shown [in brackets] and stepped by
// Next/Prev (an Enum wraps) until a second Select commits it. Close shuts the
// menu from any depth. The owner's menu audit (2026-12-11) set the names.
//
// A commit is reported, not applied: the caller hands the entry and value to
// whoever owns the settings, and the next render reads the stored value.
//
// Pure (no Arduino): the native tests drive it with a fake car.
namespace MenuUi
{
    inline constexpr uint8_t COLS = 26;        // the header row (small font)
    // What the glass shows of an item row: the big font, ~58 px a cell against
    // the header's ~45, so 20 cells before the scroll bar (glass sweep
    // 2026-10-25: 20 digits and 20 W in a row, 26 in the header). The cursor
    // is the panel's own highlight (`29 01`), not a character in the row.
    // AffaDisplay 1.4.0+ says the same (kMenuRowCols, menuRowChars).
    inline constexpr uint8_t ROW_COLS = 20;

    // The OEM toggle list's check boxes, two cells at the start of a Bool row:
    // panel glyphs (U+F7B8 U+F7B9 on, U+F7A7 U+F7A8 off) that the library's
    // transliteration turns into the raw bytes B8 B9 / A7 A8 in any row.
    // AffaDisplay 2.0's carminat::kGlyphBoxOn/Off (PanelOps.cpp checks they
    // agree); never seen on glass yet.
    inline constexpr char BOX_ON[]  = "\xEF\x9E\xB8\xEF\x9E\xB9";
    inline constexpr char BOX_OFF[] = "\xEF\x9E\xA7\xEF\x9E\xA8";
    inline constexpr uint8_t BOX_CELLS = 2;

    // What the menu knows of the car, from the glue. Signals are ids the
    // glue understands; the menu only lists and prints them.
    struct CarView {
        uint8_t     (*groups)(void* ctx) = nullptr;
        const char* (*groupTag)(void* ctx, uint8_t g) = nullptr;     // ASCII
        // The signals of group g that have a value now, at most cap.
        uint8_t     (*signals)(void* ctx, uint8_t g, uint8_t* out, uint8_t cap) = nullptr;
        // One row, ASCII, already laid out ("eng_temp      92C").
        void        (*row)(void* ctx, uint8_t sig, char* out, size_t cap) = nullptr;
        void*       ctx = nullptr;
    };

    // The board's address and WiFi, from the glue: the Network level. Both
    // null: no Network row at the root.
    struct AddressView {
        // The address ("IP 192.168.1.15", "AP MegaOpen-4580"), ASCII, at most
        // ROW_COLS: the Network level's header. Null: no «Show address» row
        // and the header reads «Network».
        void  (*row)(void* ctx, char* out, size_t cap) = nullptr;
        // Null: no «Join WiFi» row. Set: Select asks the glue to scan and join
        // the saved networks now.
        void  (*join)(void* ctx) = nullptr;
        // Null: the row reads «Join WiFi». Set: its text, so a join under way
        // shows on the row the cursor is on ("Joining WiFi..").
        void  (*joinRow)(void* ctx, char* out, size_t cap) = nullptr;
        void* ctx = nullptr;
    };

    enum class Cmd : uint8_t { Next, Prev, Select, Close };

    enum class Out : uint8_t {
        None,       // nothing changed
        Redraw,     // the rows changed
        Commit,     // a value to store: commitEntry() / commitValue(); redraw too
        Closed,     // the menu shut
        PowerOff,   // «Screen off» chosen; the menu shut (the glue darkens the glass)
        Address,    // «Show address» chosen; the menu shut (the glue shows it full size)
        WifiJoin,   // «Join WiFi» chosen; the menu stays open (the header follows)
        Restart,    // «Yes, reboot» chosen; the menu shut (the glue reboots the board)
        TestScreen, // «Test: text offset» chosen; the menu shut (the glue toggles it)
        Recovery,   // «Yes, recovery» chosen; the menu shut (the glue restarts into the recovery image)
        SaveCan,    // «Save CAN» chosen; the menu shut (the glue starts a blackbox event)
    };

    class Engine {
    public:
        // `m` is read for values and availability, and a commit is written
        // into it at once: it is the menu's own copy, so the row shows the new
        // value, and a second press reads it, before the owner has stored the
        // first (a Bool pressed twice toggles twice). The owner re-reads its
        // copy once its commits are through.
        void begin(Cfg::Model* m, const CarView* car = nullptr, const AddressView* addr = nullptr);
        // «Recovery mode» under «Reboot board» (docs/design/megaopen-2.0.md
        // §14, decision 3): only where the image has a recovery image to go to.
        void offerRecovery(bool on) { _recovery = on; }
        // «Save CAN» beside «Reboot board» (decision 6a): only where the image
        // has the blackbox.
        void offerSaveCan(bool on) { _saveCan = on; }

        // Opens at the root, cursor on the first row after "< Exit".
        void open();
        void close();
        bool isOpen() const { return _open; }
        bool editing() const { return _editing; }

        Out key(Cmd c);

        // Valid after Out::Commit.
        const Cfg::SEntry* commitEntry() const { return _commitEntry; }
        int32_t            commitValue() const { return _commitValue; }

        // ---- the screen -----------------------------------------------------
        // The header, the two-row window onto the list, the window row the
        // cursor is on (the panel highlights it), and whether more rows lie
        // above / below the window.
        //
        // The window slides as MeganeCAN's did: the cursor moves inside it,
        // and only when it steps past an edge does the window follow by one
        // row, the cursor staying on that edge. i1..i4 going down:
        // [i1* i2] [i1 i2*] [i2 i3*] [i3 i4*]; back up: [i3* i4] [i2* i3].
        struct Screen {
            char header[COLS + 1];
            char row[2][COLS + 1];
            uint8_t sel;               // 0 top row, 1 bottom row
            bool more_up, more_down;
        };
        void screen(Screen& s) const;

        // The current level, for the tests and the log.
        uint8_t count() const { return _n; }
        uint8_t cursor() const { return _cursor; }
        uint8_t top() const { return _top; }      // the window's first row
        uint8_t depth() const { return _depth; }
        void    item(uint8_t i, char* out, size_t cap) const;   // unmarked row text

        // Rebuild the current level (signals come and go); keeps the cursor
        // on the same row when it is still there.
        void refresh();

        static constexpr uint8_t MAX_ITEMS = 64;
        static constexpr uint8_t MAX_DEPTH = 4;

    private:
        // Network, RebootAsk and RecoveryAsk open a level (Network's rows;
        // «< No» / «Yes, reboot» / «Yes, recovery»); Restart and Recovery are
        // those «Yes».
        enum class Kind : uint8_t { Back, Exit, Group, Setting, CarRoot, CarGroup, Signal,
                                    Network, Address, WifiJoin, PowerOff, RebootAsk, Restart, TestScreen,
                                    RecoveryAsk, Recovery, SaveCan };
        struct Item { Kind kind; uint8_t ref; };   // ref: registry index, car group or signal
        struct Level { Kind kind; uint8_t ref; uint8_t cursor; uint8_t top; };

        void build();
        bool groupHasItems(uint8_t regIndex) const;
        void enter(Kind kind, uint8_t ref);
        void leave();
        void title(char* out, size_t cap) const;
        void follow();                    // the window, after the cursor moved

        Cfg::Model*       _m = nullptr;
        const CarView*    _car = nullptr;
        const AddressView* _addr = nullptr;
        bool               _recovery = false;
        bool               _saveCan = false;
        bool    _open = false;
        bool    _editing = false;
        int32_t _editValue = 0;
        Level   _stack[MAX_DEPTH];
        uint8_t _depth = 0;               // 0 = root
        Item    _items[MAX_ITEMS];
        uint8_t _n = 0;
        uint8_t _cursor = 0;
        uint8_t _top = 0;
        const Cfg::SEntry* _commitEntry = nullptr;
        int32_t _commitValue = 0;
    };
}
