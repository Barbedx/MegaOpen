#pragma once
#include <stddef.h>
#include <stdint.h>

// The last ~4 kB of log lines, kept where a crash or a watchdog does not
// clear them (RTC no-init RAM on the board, src/app/Rings.cpp) and sent to
// the app after the next boot's HELLO (LAST_WORDS, mo-protocol-2.0.md §3).
// Nothing is written to flash. Pure: host-tested in test/test_rings.
//
// After a power-up the memory is garbage: valid() says whether it holds a
// tail (a magic and a check over the indices).
namespace Rings
{
    struct LastWords {
        static constexpr uint32_t CAP = 4096 - 16;
        static constexpr uint32_t MAGIC = 0x4C575244;   // "DRWL"

        uint32_t magic;
        uint32_t head;        // the next byte's index
        uint32_t used;        // bytes held, <= CAP
        uint32_t check;       // magic ^ head ^ used ^ CAP
        char     buf[CAP];

        bool valid() const { return magic == MAGIC && head < CAP && used <= CAP && check == (MAGIC ^ head ^ used ^ CAP); }
        void clear() { head = used = 0; seal(); }
        // A line, '\n' added; the oldest bytes make room.
        void line(const char* s, size_t n);
        // The tail, oldest first, from the first whole line, into out (CAP
        // bytes is always enough); its length. 0 when not valid().
        size_t copy(char* out, size_t cap) const;

    private:
        void seal() { magic = MAGIC; check = MAGIC ^ head ^ used ^ CAP; }
        void put(char c);
    };
}
