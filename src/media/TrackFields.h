#pragma once
#include <stddef.h>

// A track's three texts as the media screens may show them: no two the same.
// Players repeat themselves (a single's album is its title, a radio app's
// artist is its station, a podcast's album is its show), and every media
// screen gives each text a row of its own: the same words ran on two rows at
// once (owner, 2026-12-22). The title stays; an artist that repeats it goes;
// an album that repeats the title or the artist goes. A title that already
// says its artist ("Artist - Track", a Bluetooth or radio source) is enough:
// the artist's own row goes then too. A row left without its text is empty.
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

        // `title` opens with `artist` and a dash set off by spaces: "Queen - Radio
        // Ga Ga". Not a name that is part of a word ("Blink-182 hits" by "Blink")
        // nor one further in ("Live - Queen").
        inline bool leads(const char* title, const char* artist)
        {
            auto lower = [](char c) { return (c >= 'A' && c <= 'Z') ? (char)(c + 32) : c; };
            if (!title || !artist) return false;
            while (*title == ' ') ++title;
            while (*artist == ' ') ++artist;
            if (!*artist) return false;
            bool spaced = false;                 // a space before the dash (the artist's own last one counts)
            while (*artist && lower(*artist) == lower(*title)) { spaced = *title == ' '; ++artist; ++title; }
            while (*artist == ' ') ++artist;
            if (*artist) return false;
            if (*title == ' ') spaced = true;
            if (!spaced) return false;
            while (*title == ' ') ++title;
            return title[0] == '-' && title[1] == ' ';
        }

        // In place. `title` is not changed.
        inline void distinct(const char* title, char* artist, char* album)
        {
            // Against the artist as the player gave it, also when its row goes.
            if (album && album[0] && (same(album, title) || same(album, artist))) album[0] = 0;
            if (artist && artist[0] && (same(artist, title) || leads(title, artist))) artist[0] = 0;
        }

        // The firmware's street screen, row 2: the artist and the album take
        // turns (`albumTurn`); with only one of them, that one, every turn.
        inline const char* second(const char* artist, const char* album, bool albumTurn)
        {
            const bool a = artist && artist[0], al = album && album[0];
            if (a && al) return albumTurn ? album : artist;
            return a ? artist : al ? album : "";
        }
    }
}
