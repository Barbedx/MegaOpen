#pragma once
#include <esp_ota_ops.h>
#include <mbedtls/sha256.h>
#include "../boot/OtaSession.h"

// Boot::OtaSink on the chip: the image into PSRAM as it comes, then ota_0
// through esp_ota_* at finish(), SHA-256 by mbedTLS. The recovery image's
// only flash writer; used under Rec's lock.
//
// No flash operation while a transfer moves: each one holds the USB
// interrupt off (cache disabled), and on the bench (2026-12-16, mo-8428, #428,
// Windows) one in about three OTAs written chunk by chunk left the link
// wedged: the host halted the pipes, the board took neither its OUT data nor
// any control request until it restarted 30 s later. With no write during
// the transfer: 0 in 20 OTAs.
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
        // finish() began writing ota_0 since boot: the old image is gone.
        bool touched() const { return _touched; }

    private:
        static constexpr uint32_t WRITE_STEP = 4096;
        void release();

        const esp_partition_t*   _slot;
        esp_ota_handle_t         _h = 0;
        bool                     _open = false;
        bool                     _touched = false;
        uint8_t*                 _buf = nullptr;   // the image so far, in PSRAM
        uint32_t                 _size = 0, _n = 0;
        mbedtls_sha256_context   _sha;
    };
}
