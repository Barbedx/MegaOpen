#include "OtaFlash.h"
#include <esp_heap_caps.h>
#include <esp_partition.h>
#include <esp_task_wdt.h>
#include <string.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include "../utils/Log.h"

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
        if (!_buf) {
            // OTA_BEGIN answers `flash` with arg ESP_ERR_NO_MEM (0x101): said, never a quiet half.
            LOGW("ota", "no PSRAM for the image: %lu B asked, %lu B free in PSRAM (largest %lu)",
                 (unsigned long)size, (unsigned long)heap_caps_get_free_size(MALLOC_CAP_SPIRAM),
                 (unsigned long)heap_caps_get_largest_free_block(MALLOC_CAP_SPIRAM));
            return ESP_ERR_NO_MEM;
        }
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
    // fed between the 4 kB writes, and every 64 kB the task sleeps a tick so
    // IDLE (also watched, 5 s) runs: a 3 MB image writes for ~10 s. The
    // erase of ~1 MB takes ~1.4 s (the IDF yields inside it). The link's
    // watches do not run meanwhile (this is their task), and the transfer is
    // closed before this starts, so neither the wedge watch nor the liveness
    // restarts (RecoveryGuard::restartNow) count it.
    int OtaFlash::finish()
    {
        _open = false;
        _touched = true;
        esp_task_wdt_reset();
        esp_err_t e = esp_ota_begin(_slot, _n, &_h);
        if (e == ESP_OK) {
            for (uint32_t at = 0; at < _n && e == ESP_OK; at += WRITE_STEP) {
                esp_task_wdt_reset();
                if (at && at % (16 * WRITE_STEP) == 0) vTaskDelay(1);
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
