#include "OtaFlash.h"
#include <esp_partition.h>

namespace Rec
{
    OtaFlash::OtaFlash()
        : _slot(esp_partition_find_first(ESP_PARTITION_TYPE_APP, ESP_PARTITION_SUBTYPE_APP_OTA_0, nullptr))
    {
        mbedtls_sha256_init(&_sha);
    }

    uint32_t OtaFlash::slotSize() const { return _slot ? _slot->size : 0; }

    int OtaFlash::open(uint32_t size)
    {
        if (!_slot) return ESP_ERR_NOT_FOUND;
        (void)size;
        const esp_err_t e = esp_ota_begin(_slot, OTA_WITH_SEQUENTIAL_WRITES, &_h);
        if (e != ESP_OK) return e;
        _open = true;
        _touched = true;
        _wrote = false;
        mbedtls_sha256_starts(&_sha, 0);
        return 0;
    }

    int OtaFlash::write(const uint8_t* d, size_t n)
    {
        const esp_err_t e = esp_ota_write(_h, d, n);
        if (e != ESP_OK) return e;
        _wrote = true;
        mbedtls_sha256_update(&_sha, d, n);
        return 0;
    }

    void OtaFlash::digest(uint8_t out[32]) { mbedtls_sha256_finish(&_sha, out); }

    int OtaFlash::finish()
    {
        _open = false;
        return esp_ota_end(_h);   // verifies the image; frees the handle either way
    }

    int OtaFlash::activate() { return esp_ota_set_boot_partition(_slot); }

    // A transfer that wrote anything and did not finish: the slot's first
    // sector is erased, so the half image is never taken for a main one, by
    // this boot or the next (`main` false in HELLO; a Manual entry does not
    // go back to it at the next power-on). A reset mid-transfer, with no
    // abort, leaves a slot whose image hash fails esp_image_verify the same.
    void OtaFlash::abort()
    {
        if (_open) esp_ota_abort(_h);
        _open = false;
        if (_wrote && _slot) esp_partition_erase_range(_slot, 0, SPI_FLASH_SEC_SIZE);
        _wrote = false;
    }
}
