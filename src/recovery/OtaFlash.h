#pragma once
#include <esp_ota_ops.h>
#include <mbedtls/sha256.h>
#include "../boot/OtaSession.h"

// Boot::OtaSink on the chip: ota_0 through esp_ota_* (sequential writes: the
// slot is erased sector by sector as the writes reach it), SHA-256 by mbedTLS.
// The recovery image's only flash writer; used under Rec's lock.
namespace Rec
{
    class OtaFlash final : public Boot::OtaSink {
    public:
        OtaFlash();
        uint32_t slotSize() const override;
        int open(uint32_t size) override;
        int write(const uint8_t* d, size_t n) override;
        void digest(uint8_t out[32]) override;
        int finish() override;
        int activate() override;
        void abort() override;

        const esp_partition_t* slot() const { return _slot; }
        // Something was written into ota_0 since boot: the old image is gone.
        bool touched() const { return _touched; }

    private:
        const esp_partition_t*   _slot;
        esp_ota_handle_t         _h = 0;
        bool                     _open = false;
        bool                     _touched = false;
        bool                     _wrote = false;   // this transfer wrote bytes
        mbedtls_sha256_context   _sha;
    };
}
