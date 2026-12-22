#pragma once
#include <stddef.h>

// A track's three texts as the media screens may show them: no two the same.
// Players repeat themselves (a single's album is its title, a radio app's
// artist is its station, a podcast's album is its show), and every media
// screen gives each text a row of its own: the same words ran on two rows at
// once (owner, 2026-12-22). The title stays; an artist that repeats it goes;
// an album that repeats the title or the artist goes. A row left without its
// text is empty.
//
// Compared as the glass shows them (after the fold to ASCII): letter case and
// the spaces at the ends do not count.
//
// Pure: host-tested in test/test_media.
namespace MegaOpen
{
    namespace TrackFields
    {
        inline bool same(const char* a, const char* b)
        {
            auto lower = [](char c) { return (c >= 'A' && c <= 'Z') ? (char)(c + 32) : c; };
            if (!a) a = "";
            if (!b) b = "";
            while (*a == ' ') ++a;
            while (*b == ' ') ++b;
            while (*a && *b && lower(*a) == lower(*b)) { ++a; ++b; }
            while (*a == ' ') ++a;
            while (*b == ' ') ++b;
            // Only the spaces at the end may be left: "ab  c" is not "ab".
            return !*a && !*b;
        }

        // In place. `title` is not changed.
        inline void distinct(const char* title, char* artist, char* album)
        {
            if (artist && artist[0] && same(artist, title)) artist[0] = 0;
            if (album && album[0] && (same(album, title) || same(album, artist))) album[0] = 0;
        }
    }
}
