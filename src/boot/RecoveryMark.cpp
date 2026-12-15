#include "RecoveryMark.h"
#include <nvs.h>
#include <nvs_flash.h>

namespace Boot
{
    namespace Mark
    {
        // The IDF's NVS directly, not Preferences: begin() runs before the
        // Arduino side has opened anything (nvs_flash_init is idempotent).
        Why read()
        {
            nvs_flash_init();
            nvs_handle_t h;
            if (nvs_open(NS, NVS_READONLY, &h) != ESP_OK) return Why::None;
            uint8_t v = 0;
            const esp_err_t e = nvs_get_u8(h, KEY, &v);
            nvs_close(h);
            return e == ESP_OK ? whyOf(v) : Why::None;
        }

        bool write(Why w)
        {
            nvs_flash_init();
            nvs_handle_t h;
            if (nvs_open(NS, NVS_READWRITE, &h) != ESP_OK) return false;
            esp_err_t e = w == Why::None ? nvs_erase_key(h, KEY) : nvs_set_u8(h, KEY, (uint8_t)w);
            if (e == ESP_ERR_NVS_NOT_FOUND) e = ESP_OK;
            if (e == ESP_OK) e = nvs_commit(h);
            nvs_close(h);
            return e == ESP_OK;
        }

        uint8_t readQuick()
        {
            nvs_flash_init();
            nvs_handle_t h;
            if (nvs_open(NS, NVS_READONLY, &h) != ESP_OK) return 0;
            uint8_t v = 0;
            if (nvs_get_u8(h, QUICK, &v) != ESP_OK) v = 0;
            nvs_close(h);
            return v;
        }

        bool writeQuick(uint8_t n)
        {
            nvs_flash_init();
            nvs_handle_t h;
            if (nvs_open(NS, NVS_READWRITE, &h) != ESP_OK) return false;
            esp_err_t e = n ? nvs_set_u8(h, QUICK, n) : nvs_erase_key(h, QUICK);
            if (e == ESP_ERR_NVS_NOT_FOUND) e = ESP_OK;
            if (e == ESP_OK) e = nvs_commit(h);
            nvs_close(h);
            return e == ESP_OK;
        }
    }
}
