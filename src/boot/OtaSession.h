#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../link/LinkFrame.h"
#include "ImageMark.h"

// One transfer of a main image into ota_0 (docs/design/mo-protocol-2.0.md §6),
// whoever sends it: the MO link's OTA_* or the recovery page's upload. Pure:
// the flash and the SHA-256 are behind OtaSink (src/recovery/OtaFlash.* on the
// chip, a fake in test/test_boot). The recovery image's only writer of flash.
//
// The rules: one transfer at a time; chunks strictly in order (an offset
// other than the bytes written so far is refused with the expected one, and
// nothing is written); the chip's sink keeps the chunks in PSRAM and writes
// ota_0 only at finish() (no flash operation while the transfer moves:
// OtaFlash.h says why); OTA_END checks the length, the SHA-256, the 2.0 main
// image's mark (src/boot/ImageMark.h), then the sink writes and checks the
// image before the slot is set to boot. A failure before finish() leaves
// ota_0 as it was; one in finish() leaves it half overwritten.
namespace Boot
{
    class OtaSink {
    public:
        virtual ~OtaSink() = default;
        virtual uint32_t slotSize() const = 0;
        // 0 or an esp_err_t. Opens the slot for `size` bytes; starts the hash.
        virtual int open(uint32_t size) = 0;
        virtual int write(const uint8_t* d, size_t n) = 0;   // and hashes them
        virtual void digest(uint8_t out[32]) = 0;           // of what was written
        virtual int finish() = 0;     // closes the slot and verifies the image (esp_ota_end)
        virtual int activate() = 0;   // the slot boots next (esp_ota_set_boot_partition)
        virtual void abort() = 0;     // closes an open slot, nothing kept
    };

    struct OtaReply {
        Link::Result code = Link::Result::Ok;
        uint32_t     arg = 0;
        bool ok() const { return code == Link::Result::Ok; }
    };

    class OtaSession {
    public:
        static constexpr uint32_t TIMEOUT_MS = 30000;
        static constexpr size_t   CHUNK_MAX = 1020;

        explicit OtaSession(OtaSink& sink) : _sink(sink) {}

        // The writer: whoever opens the transfer owns it until it ends. The
        // other writer's chunk / end get Busy and its abort does nothing, so
        // the app's HELLO or a USB link drop never breaks an upload the page
        // is doing (and the page never breaks the link's).
        enum class Who : uint8_t { Link, Page };

        OtaReply begin(Who who, uint32_t size, const uint8_t sha[32], uint32_t now);
        OtaReply chunk(Who who, uint32_t offset, const uint8_t* d, size_t n, uint32_t now);
        // Ok: the image is in ota_0 and set to boot; the caller restarts.
        OtaReply end(Who who, uint32_t now);
        // Closes the transfer if `who` owns it.
        void abort(Who who);
        // Closes a transfer that has seen nothing for TIMEOUT_MS; true then.
        bool tick(uint32_t now);

        bool open() const { return _open; }
        bool openBy(Who who) const { return _open && _who == who; }
        uint32_t size() const { return _size; }
        uint32_t written() const { return _written; }

    private:
        OtaReply fail(Link::Result code, uint32_t arg);
        void close();
        OtaSink& _sink;
        bool     _open = false;
        Who      _who = Who::Link;
        uint32_t _size = 0;
        uint32_t _written = 0;
        uint32_t _last = 0;
        uint8_t  _sha[32] = {};
        uint8_t  _mark[ImageMark::LEN] = {};   // the image's bytes at ImageMark::OFFSET, as they pass
    };
}
