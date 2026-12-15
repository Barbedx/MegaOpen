#include "PaneText.h"
#include <stdio.h>
#include <string.h>

namespace MegaOpen
{
    namespace PaneText
    {
        void track(const char* artist, const char* title, char* out, size_t cap)
        {
            if (!cap) return;
            const bool t = title && title[0] && strcmp(title, "---") != 0;
            const bool a = artist && artist[0];
            if (a && t)  snprintf(out, cap, "%s - %s", artist, title);
            else if (t)  snprintf(out, cap, "%s", title);
            else if (a)  snprintf(out, cap, "%s", artist);
            else         out[0] = 0;
        }

        namespace
        {
            // The page starting at `i` (spaces skipped): its first character
            // and length; returns where the next one starts.
            size_t span(const char* s, size_t i, size_t& from, size_t& len, size_t w)
            {
                const size_t n = strlen(s);
                while (i < n && s[i] == ' ') ++i;
                from = i;
                if (n - i <= w) { len = n - i; return n; }
                // Cut at the last space that leaves the next word whole.
                size_t cut = 0;
                for (size_t j = i + 1; j <= i + w; ++j)
                    if (s[j] == ' ') cut = j;
                len = cut ? cut - i : w;
                return i + len;
            }
        }

        uint8_t pages(const char* text, uint8_t width)
        {
            if (!text) return 0;
            const size_t n = strlen(text);
            uint8_t k = 0;
            for (size_t i = 0; i < n && k < 255;) {
                size_t from, len;
                i = span(text, i, from, len, width);
                if (len) ++k;
            }
            return k;
        }

        void page(const char* text, uint8_t k, char* out, uint8_t width)
        {
            out[0] = 0;
            const uint8_t n = pages(text, width);
            if (!n) return;
            k %= n;
            size_t i = 0, from = 0, len = 0;
            for (uint8_t p = 0; p <= k;) {
                i = span(text, i, from, len, width);
                if (len) ++p;
            }
            while (len && text[from + len - 1] == ' ') --len;
            memcpy(out, text + from, len);
            out[len] = 0;
        }

        void pageAt(const char* text, uint32_t elapsedMs, char* out, uint8_t width)
        {
            page(text, (uint8_t)((elapsedMs / PAGE_MS) % 255), out, width);
        }

        uint8_t pictureOrder(bool withLine, Frame* out)
        {
            uint8_t n = 0;
            if (withLine) out[n++] = Frame::Street;
            out[n++] = Frame::Picture;
            return n;
        }

        void twoRows(const char* r1, const char* r2, char* out)
        {
            size_t n = 0;
            for (size_t i = 0; i < ROW; ++i) out[n++] = (r1 && i < strlen(r1)) ? r1[i] : ' ';
            const size_t l2 = r2 ? strlen(r2) : 0;
            for (size_t i = 0; i < ROW && i < l2; ++i) out[n++] = r2[i];
            while (n && out[n - 1] == ' ') --n;
            out[n] = 0;
        }

        void position(uint32_t secs, char* out)
        {
            if (secs > 99 * 60 + 59) secs = 99 * 60 + 59;
            snprintf(out, VALUE + 1, "%u:%02u", (unsigned)(secs / 60), (unsigned)(secs % 60));
        }
    }
}
