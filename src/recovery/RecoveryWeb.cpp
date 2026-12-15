// The recovery image's one page on its WiFi AP (decision 3): choose a file,
// upload it (the page sends its SHA-256; the board checks it and the image),
// "start the main image". esp_http_server directly: nothing else is served.
// Writes pass the main image's gate (src/net/RequestGate.h): an IP or the
// board's name as Host, and `X-MegaOpen: 1`.
#include <Arduino.h>
#include <esp_http_server.h>
#include <string.h>
#include "Recovery.h"
#include "RecoveryPage.h"
#include "../net/RequestGate.h"
#include "../utils/Log.h"

namespace Rec
{
    namespace
    {
        constexpr size_t BUF = 1024;   // the chunk the session takes (OtaSession::CHUNK_MAX rounds it)
        uint8_t s_buf[BUF];            // one upload at a time: the session says busy to a second
        constexpr Boot::OtaSession::Who PAGE = Boot::OtaSession::Who::Page;
        httpd_handle_t s_httpd = nullptr;

        bool header(httpd_req_t* r, const char* name, char* out, size_t cap)
        {
            out[0] = 0;
            return httpd_req_get_hdr_value_str(r, name, out, cap) == ESP_OK;
        }

        // RequestGate::check for this request; replies 403 and false when refused.
        bool gate(httpd_req_t* r, bool isRead)
        {
            char host[64], hdr[8];
            header(r, "Host", host, sizeof(host));
            header(r, RequestGate::HEADER, hdr, sizeof(hdr));
            const RequestGate::Why w = RequestGate::check(host, "megaopen", isRead, r->uri, hdr);
            if (w == RequestGate::Why::Ok) return true;
            httpd_resp_set_status(r, "403 Forbidden");
            httpd_resp_sendstr(r, RequestGate::whyText(w));
            return false;
        }

        esp_err_t text(httpd_req_t* r, const char* status, const char* body)
        {
            httpd_resp_set_status(r, status);
            httpd_resp_set_type(r, "text/plain");
            return httpd_resp_sendstr(r, body);
        }

        int hexNibble(char c)
        {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }

        bool sha(const char* hex, uint8_t out[32])
        {
            if (strlen(hex) != 64) return false;
            for (int i = 0; i < 32; ++i) {
                const int a = hexNibble(hex[2 * i]), b = hexNibble(hex[2 * i + 1]);
                if (a < 0 || b < 0) return false;
                out[i] = (uint8_t)(a << 4 | b);
            }
            return true;
        }

        const char* codeName(Link::Result c)
        {
            switch (c) {
                case Link::Result::Ok:        return "ok";
                case Link::Result::Busy:      return "busy";
                case Link::Result::OtaSize:   return "ota_size";
                case Link::Result::OtaSha:    return "ota_sha";
                case Link::Result::OtaImage:  return "ota_image";
                case Link::Result::OtaShort:  return "ota_short";
                case Link::Result::Flash:     return "flash";
                case Link::Result::OtaOffset: return "ota_offset";
                default:                      return "bad";
            }
        }

        esp_err_t page(httpd_req_t* r)
        {
            if (!gate(r, true)) return ESP_OK;
            httpd_resp_set_type(r, "text/html");
            httpd_resp_set_hdr(r, "X-MegaOpen-Page", "recovery");
            return httpd_resp_send(r, RECOVERY_PAGE, HTTPD_RESP_USE_STRLEN);
        }

        esp_err_t status(httpd_req_t* r)
        {
            if (!gate(r, true)) return ESP_OK;
            char j[320];
            const size_t n = statusJson(j, sizeof(j));
            httpd_resp_set_type(r, "application/json");
            return httpd_resp_send(r, j, (ssize_t)n);
        }

        // POST /ota, the body is the image; X-Sha256: its SHA-256 in hex.
        esp_err_t upload(httpd_req_t* r)
        {
            if (!gate(r, false)) return ESP_OK;
            char hex[72];
            uint8_t want[32];
            if (!header(r, "X-Sha256", hex, sizeof(hex)) || !sha(hex, want)) return text(r, "400 Bad Request", "bad");
            const uint32_t size = (uint32_t)r->content_len;
            {
                Locked l;
                const Boot::OtaReply b = l.ota().begin(PAGE, size, want, millis());
                if (!b.ok()) return text(r, "409 Conflict", codeName(b.code));
            }
            LOGI("ota", "page: upload of %lu bytes", (unsigned long)size);

            uint32_t got = 0;
            while (got < size) {
                const int n = httpd_req_recv(r, (char*)s_buf, BUF < size - got ? BUF : size - got);
                if (n == HTTPD_SOCK_ERR_TIMEOUT) {
                    // A client that left the AP sends no FIN: lwIP never sees
                    // it go. Waiting only while the transfer is still ours and
                    // open (the session's tick closes it after TIMEOUT_MS of
                    // nothing) keeps the single httpd task from hanging here.
                    Locked l;
                    if (l.ota().openBy(PAGE)) continue;
                    LOGW("ota", "page: nothing for %lu s at %lu bytes: the upload is dropped",
                         (unsigned long)(Boot::OtaSession::TIMEOUT_MS / 1000), (unsigned long)got);
                    return ESP_FAIL;
                }
                if (n <= 0) {
                    Locked l;
                    l.ota().abort(PAGE);
                    LOGW("ota", "page: the upload broke off at %lu bytes", (unsigned long)got);
                    return ESP_FAIL;
                }
                for (int off = 0; off < n;) {
                    const size_t k = (size_t)(n - off) < Boot::OtaSession::CHUNK_MAX ? (size_t)(n - off)
                                                                                      : Boot::OtaSession::CHUNK_MAX;
                    Locked l;
                    const Boot::OtaReply c = l.ota().chunk(PAGE, got, s_buf + off, k, millis());
                    if (!c.ok()) {
                        l.ota().abort(PAGE);
                        LOGW("ota", "page: refused at %lu: %s", (unsigned long)got, codeName(c.code));
                        return text(r, "409 Conflict", codeName(c.code));
                    }
                    got += (uint32_t)k;
                    off += (int)k;
                }
            }
            Boot::OtaReply e;
            {
                Locked l;
                e = l.ota().end(PAGE, millis());
            }
            if (!e.ok()) {
                LOGW("ota", "page: the image was refused: %s", codeName(e.code));
                return text(r, "409 Conflict", codeName(e.code));
            }
            LOGW("ota", "page: %lu bytes written and checked; starting the main image", (unsigned long)got);
            restartSoon(Restart::Main);
            return text(r, "200 OK", "ok");
        }

        esp_err_t startMain(httpd_req_t* r)
        {
            if (!gate(r, false)) return ESP_OK;
            if (!mainValid()) return text(r, "409 Conflict", "no_main");
            LOGW("boot", "page: start the main image");
            restartSoon(Restart::Main);
            return text(r, "200 OK", "ok");
        }
    }

    void webBegin()
    {
        httpd_config_t c = HTTPD_DEFAULT_CONFIG();
        c.max_uri_handlers = 4;
        c.max_open_sockets = 3;
        c.lru_purge_enable = true;
        c.recv_wait_timeout = 10;
        c.stack_size = 6144;
        httpd_handle_t h = nullptr;
        if (httpd_start(&h, &c) != ESP_OK) {
            LOGW("web", "httpd did not start");
            return;
        }
        const httpd_uri_t uris[] = {
            {"/", HTTP_GET, page, nullptr},
            {"/status", HTTP_GET, status, nullptr},
            {"/ota", HTTP_POST, upload, nullptr},
            {"/start-main", HTTP_POST, startMain, nullptr},
        };
        for (const auto& u : uris) httpd_register_uri_handler(h, &u);
        s_httpd = h;
    }

    bool webQueue(void (*fn)(void*))
    {
        return s_httpd && httpd_queue_work(s_httpd, fn, nullptr) == ESP_OK;
    }
}
