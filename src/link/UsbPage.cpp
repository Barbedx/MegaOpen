#include "UsbPage.h"

#include <cstring>
#include <mutex>

namespace UsbPage
{
    namespace
    {
        std::mutex s_lock;
        char s_url[MAX + 1] = "";
        const char kPrefix[] = "https://github.com/";
    }

    bool valid(const char* url)
    {
        if (!url) return false;
        const size_t n = strlen(url);
        if (n == 0) return true;
        if (n > MAX || strncmp(url, kPrefix, sizeof(kPrefix) - 1) != 0 || n == sizeof(kPrefix) - 1) return false;
        for (size_t i = 0; i < n; ++i) {
            const char c = url[i];
            if (c <= ' ' || c > '~' || c == '"' || c == '\'' || c == '<' || c == '>' || c == '\\') return false;
        }
        return true;
    }

    void set(const char* url)
    {
        std::lock_guard<std::mutex> g(s_lock);
        if (!valid(url)) url = "";
        strncpy(s_url, url, MAX);
        s_url[MAX] = 0;
    }

    size_t descriptor(uint8_t* out, size_t cap)
    {
        std::lock_guard<std::mutex> g(s_lock);
        const size_t n = strlen(s_url);
        if (n == 0 || cap < 3 + n) return 0;
        out[0] = (uint8_t)(3 + n);
        out[1] = 3;     // WEBUSB_URL
        out[2] = 255;   // the scheme is in the address
        memcpy(out + 3, s_url, n);
        return 3 + n;
    }
}
