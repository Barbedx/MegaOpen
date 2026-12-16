#include "OtaFlash.h"
#include <esp_heap_caps.h>
#include <esp_partition.h>
#include <esp_task_wdt.h>
#include <string.h>

namespace Rec
{
    OtaFlash::OtaFlash()
        : _slot(esp_partition_find_first(ESP_PARTITION_TYPE_APP, ESP_PARTITION_SUBTYPE_APP_OTA_0, nullptr))
    {
        mbedtls_sha256_init(&_sha);
    }

    uint32_t OtaFlash::slotSize() const { return _slot ? _slot->size : 0; }

    void OtaFlash::release()
    {
        heap_caps_free(_buf);
        _buf = nullptr;
        _size = _n = 0;
    }

    int OtaFlash::open(uint32_t size)
    {
        if (!_slot) return ESP_ERR_NOT_FOUND;
        release();
        _buf = (uint8_t*)heap_caps_malloc(size, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
        if (!_buf) return ESP_ERR_NO_MEM;
        _size = size;
        _open = true;
        mbedtls_sha256_starts(&_sha, 0);
        return 0;
    }

    int OtaFlash::write(const uint8_t* d, size_t n)
    {
        if (!_open || n > _size - _n) return ESP_ERR_INVALID_SIZE;
        memcpy(_buf + _n, d, n);
        _n += (uint32_t)n;
        mbedtls_sha256_update(&_sha, d, n);
        return 0;
    }

    void OtaFlash::digest(uint8_t out[32]) { mbedtls_sha256_finish(&_sha, out); }

    // The whole image at once, with the transfer over: the app waits for
    // OTA_END's RESULT and only polls IN. The loop task's watchdog (5 s) is
    // fed between the 4 kB writes; the erase of ~1 MB takes ~1.4 s.
    int OtaFlash::finish()
    {
        _open = false;
        _touched = true;
        esp_task_wdt_reset();
        esp_err_t e = esp_ota_begin(_slot, _n, &_h);
        if (e == ESP_OK) {
            for (uint32_t at = 0; at < _n && e == ESP_OK; at += WRITE_STEP) {
                esp_task_wdt_reset();
                e = esp_ota_write(_h, _buf + at, _n - at < WRITE_STEP ? _n - at : WRITE_STEP);
            }
            esp_task_wdt_reset();
            if (e == ESP_OK) e = esp_ota_end(_h);   // verifies the image; frees the handle either way
            else esp_ota_abort(_h);
        }
        release();
        return e;
    }

    int OtaFlash::activate() { return esp_ota_set_boot_partition(_slot); }

    // A transfer that did not finish never reached the flash: the main image
    // in ota_0 is the one that was there.
    void OtaFlash::abort()
    {
        _open = false;
        release();
    }
}
