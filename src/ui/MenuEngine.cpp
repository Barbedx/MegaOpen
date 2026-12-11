#include "MenuEngine.h"
#include <stdio.h>
#include <string.h>

namespace MenuUi
{
    using namespace Cfg;

    namespace
    {
        constexpr uint8_t ROOT = 0xFF;
        constexpr uint8_t TEXT = ROW_COLS;      // the whole row: the cursor is the panel's highlight

        // `left` from column 0, `right` flush with the end; `right` wins the
        // space when both do not fit.
        void lay(char* out, size_t cap, const char* left, const char* right, size_t width = TEXT)
        {
            const size_t w = cap - 1 < width ? cap - 1 : width;
            const size_t rl = right ? strlen(right) : 0;
            const size_t r = rl < w ? rl : w;
            const size_t room = w - r;
            size_t l = left ? strlen(left) : 0;
            if (l > room) l = room;
            memset(out, ' ', w);
            if (l) memcpy(out, left, l);
            if (r) memcpy(out + (w - r), right, r);
            // Trailing blanks only cost wire bytes.
            size_t end = w;
            while (end > 0 && out[end - 1] == ' ') --end;
            out[end] = 0;
        }
    }

    void Engine::begin(Model* m, const CarView* car, const AddressView* addr)
    {
        _m = m;
        _car = car;
        _addr = addr;
        _open = false;
    }

    void Engine::open()
    {
        _open = true;
        _editing = false;
        _depth = 0;
        _stack[0] = Level{Kind::Group, ROOT, 0, 0};
        build();
        _cursor = _n > 1 ? 1 : 0;      // past "< Exit"
        _top = 0;                      // "< Exit" on the top row, the cursor below it
    }

    void Engine::close()
    {
        _open = false;
        _editing = false;
    }

    bool Engine::groupHasItems(uint8_t regIndex) const
    {
        const SEntry& g = Registry::at(regIndex);
        for (size_t i = 0; i < Registry::count(); ++i) {
            const SEntry& e = Registry::at(i);
            if (!e.parent || strcmp(e.parent, g.id) || !(e.flags & F_MENU)) continue;
            if (e.type == SType::Group ? groupHasItems((uint8_t)i) : Registry::available(*_m, e))
                return true;
        }
        return false;
    }

    void Engine::build()
    {
        _n = 0;
        const Level& lv = _stack[_depth];
        auto add = [&](Kind k, uint8_t ref) { if (_n < MAX_ITEMS) _items[_n++] = Item{k, ref}; };

        // Every level opens with a way out: "< Back", or at the root "< Exit"
        // (the hold that opened the menu also closes it, but nobody has to know).
        add(_depth > 0 ? Kind::Back : Kind::Exit, 0);

        switch (lv.kind) {
            case Kind::Group: {
                const char* parent = lv.ref == ROOT ? nullptr : Registry::at(lv.ref).id;
                for (size_t i = 0; i < Registry::count() && i < ROOT; ++i) {
                    const SEntry& e = Registry::at(i);
                    if (!(e.flags & F_MENU)) continue;
                    if (parent ? (!e.parent || strcmp(e.parent, parent)) : e.parent != nullptr) continue;
                    if (e.type == SType::Group) {
                        if (groupHasItems((uint8_t)i)) add(Kind::Group, (uint8_t)i);
                    } else if (_m && Registry::available(*_m, e)) {
                        add(Kind::Setting, (uint8_t)i);
                    }
                }
                if (lv.ref == ROOT) {
                    if (_car && _car->groups) add(Kind::CarRoot, 0);
                    if (_addr && _addr->row) add(Kind::Address, 0);
                    if (_addr && _addr->join) add(Kind::WifiJoin, 0);
                    add(Kind::PowerOff, 0);
                    add(Kind::Restart, 0);
                }
                break;
            }
            case Kind::CarRoot: {
                uint8_t sig[1];
                const uint8_t n = _car->groups(_car->ctx);
                for (uint8_t g = 0; g < n; ++g)
                    if (_car->signals(_car->ctx, g, sig, 1)) add(Kind::CarGroup, g);
                break;
            }
            case Kind::CarGroup: {
                uint8_t sig[MAX_ITEMS];
                const uint8_t n = _car->signals(_car->ctx, lv.ref, sig, MAX_ITEMS - 1);
                for (uint8_t i = 0; i < n; ++i) add(Kind::Signal, sig[i]);
                break;
            }
            default:
                break;
        }
    }

    void Engine::enter(Kind kind, uint8_t ref)
    {
        if (_depth + 1 >= MAX_DEPTH) return;
        _stack[_depth].cursor = _cursor;
        _stack[_depth].top = _top;
        _stack[++_depth] = Level{kind, ref, 0, 0};
        build();
        _cursor = 0;
        _top = 0;
    }

    void Engine::leave()
    {
        if (!_depth) return;
        --_depth;
        build();
        _cursor = _stack[_depth].cursor;
        _top = _stack[_depth].top;
        if (_cursor >= _n) _cursor = _n ? _n - 1 : 0;
        follow();
    }

    // The window moves only as far as the cursor needs: a step inside it
    // moves the highlight, a step past an edge scrolls by one row.
    void Engine::follow()
    {
        if (_n <= 2) { _top = 0; return; }
        if (_cursor < _top) _top = _cursor;
        else if (_cursor > _top + 1) _top = (uint8_t)(_cursor - 1);
        if (_top > _n - 2) _top = (uint8_t)(_n - 2);
    }

    void Engine::refresh()
    {
        if (!_open) return;
        const bool had = _cursor < _n;
        const Item was = had ? _items[_cursor] : Item{Kind::Back, 0};
        build();
        if (had)
            for (uint8_t i = 0; i < _n; ++i)
                if (_items[i].kind == was.kind && _items[i].ref == was.ref) { _cursor = i; follow(); return; }
        if (_cursor >= _n) _cursor = _n ? _n - 1 : 0;
        follow();
        _editing = false;
    }

    Out Engine::key(Cmd c)
    {
        if (!_open) return Out::None;
        if (c == Cmd::Close) { close(); return Out::Closed; }

        if (_editing) {
            const SEntry& e = Registry::at(_items[_cursor].ref);
            if (c == Cmd::Next || c == Cmd::Prev) {
                const int32_t v = Registry::stepped(e, _editValue, c == Cmd::Next ? +1 : -1);
                if (v == _editValue) return Out::None;
                _editValue = v;
                // A live entry is stored at every step (the lights follow the
                // knob); the press that ends the edit then has nothing to add.
                if (e.flags & F_LIVE) {
                    _commitEntry = &e;
                    _commitValue = v;
                    Registry::set(*_m, e, v);
                    return Out::Commit;
                }
                return Out::Redraw;
            }
            _editing = false;
            if (_editValue == Registry::get(*_m, e)) return Out::Redraw;
            _commitEntry = &e;
            _commitValue = _editValue;
            Registry::set(*_m, e, _commitValue);
            return Out::Commit;
        }

        if (!_n) return Out::None;
        // The ends stop the cursor, as the Carminat's own menus do (MeganeCAN's
        // MenuModel: "no wrap"). A wrap let a fast turn lap the list and land
        // anywhere (#292: 35 steps in 1.7 s, three laps of nine rows).
        if (c == Cmd::Next) {
            if (_cursor + 1 >= _n) return Out::None;
            ++_cursor; follow(); return Out::Redraw;
        }
        if (c == Cmd::Prev) {
            if (!_cursor) return Out::None;
            --_cursor; follow(); return Out::Redraw;
        }

        const Item it = _items[_cursor];
        switch (it.kind) {
            case Kind::Back:     leave(); return Out::Redraw;
            case Kind::Exit:     close(); return Out::Closed;
            case Kind::Group:    enter(Kind::Group, it.ref); return Out::Redraw;
            case Kind::CarRoot:  enter(Kind::CarRoot, 0); return Out::Redraw;
            case Kind::CarGroup: enter(Kind::CarGroup, it.ref); return Out::Redraw;
            case Kind::Signal:   return Out::None;
            case Kind::Address:  close(); return Out::Address;
            case Kind::WifiJoin: return Out::WifiJoin;
            case Kind::PowerOff: close(); return Out::PowerOff;
            case Kind::Restart:  close(); return Out::Restart;
            case Kind::Setting: {
                const SEntry& e = Registry::at(it.ref);
                if (e.flags & F_RO) return Out::None;
                const int32_t v = Registry::get(*_m, e);
                if (e.type == SType::Bool) {
                    _commitEntry = &e;
                    _commitValue = v ? 0 : 1;
                    Registry::set(*_m, e, _commitValue);
                    return Out::Commit;
                }
                _editing = true;
                _editValue = v;
                return Out::Redraw;
            }
        }
        return Out::None;
    }

    void Engine::item(uint8_t i, char* out, size_t cap) const
    {
        if (!cap) return;
        out[0] = 0;
        if (i >= _n) return;
        const Item& it = _items[i];
        switch (it.kind) {
            case Kind::Back:     lay(out, cap, "< Back", nullptr); break;
            case Kind::Exit:     lay(out, cap, "< Exit", nullptr); break;
            case Kind::Group:    lay(out, cap, Registry::at(it.ref).tag, ">"); break;
            case Kind::CarRoot:  lay(out, cap, "Car data", ">"); break;
            case Kind::CarGroup: lay(out, cap, _car->groupTag(_car->ctx, it.ref), ">"); break;
            case Kind::PowerOff: lay(out, cap, "Power off", nullptr); break;
            case Kind::Restart:  lay(out, cap, "Restart", nullptr); break;
            case Kind::WifiJoin: {
                char row[COLS + 1] = "WiFi: connect";
                if (_addr->joinRow) _addr->joinRow(_addr->ctx, row, sizeof(row));
                lay(out, cap, row, nullptr);
                break;
            }
            case Kind::Address: {
                char row[COLS + 1];
                _addr->row(_addr->ctx, row, sizeof(row));
                lay(out, cap, row, nullptr);
                break;
            }
            case Kind::Signal: {
                char row[COLS + 1];
                _car->row(_car->ctx, it.ref, row, sizeof(row));
                lay(out, cap, row, nullptr);
                break;
            }
            case Kind::Setting: {
                const SEntry& e = Registry::at(it.ref);
                char v[COLS + 1];
                if (_editing && i == _cursor) {
                    char raw[COLS - 1];
                    Registry::formatValue(e, _editValue, raw, sizeof(raw));
                    snprintf(v, sizeof(v), "[%s]", raw);
                } else {
                    Registry::format(*_m, e, v, sizeof(v));
                }
                lay(out, cap, e.tag, v);
                break;
            }
        }
    }

    void Engine::title(char* out, size_t cap) const
    {
        const Level& lv = _stack[_depth];
        const char* t = "MENU";
        if (lv.kind == Kind::Group && lv.ref != ROOT) t = Registry::at(lv.ref).tag;
        else if (lv.kind == Kind::CarRoot)            t = "Car data";
        else if (lv.kind == Kind::CarGroup)           t = _car->groupTag(_car->ctx, lv.ref);
        // No "2/6" counter: the header would change on every step, and a
        // step inside the window must stay a highlight, not a whole new
        // screen (which blinks). The scroll arrows say where the window is.
        lay(out, cap, t, nullptr, COLS);
    }

    void Engine::screen(Screen& s) const
    {
        title(s.header, sizeof(s.header));
        // The sliding window (follow()); the panel highlights row s.sel.
        const uint8_t top = _top;
        for (uint8_t k = 0; k < 2; ++k) {
            const uint8_t i = top + k;
            if (i >= _n) { s.row[k][0] = 0; continue; }
            item(i, s.row[k], sizeof(s.row[k]));
        }
        s.sel = _cursor > top ? 1 : 0;
        s.more_up = top > 0;
        s.more_down = top + 2 < _n;
    }
}
