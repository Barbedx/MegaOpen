#pragma once
#include <stddef.h>
#include <stdint.h>

// The USB link's frames (docs/design/usb-link.md): magic, type, flags, chan,
// len, payload, CRC-16. Pure: host-tested in test/test_link.
namespace Link
{
    constexpr uint8_t  MAGIC0 = 0x4D;   // 'M'
    constexpr uint8_t  MAGIC1 = 0x4F;   // 'O'
    constexpr size_t   HEAD = 8;
    constexpr size_t   MAX_PAYLOAD = 1024;
    constexpr size_t   MAX_FRAME = HEAD + MAX_PAYLOAD + 2;
    constexpr uint8_t  FIN = 0x01;

    // The high bit is the direction: set, board to app.
    enum Type : uint8_t {
        HELLO      = 0x01,
        PING       = 0x02,
        REBOOT     = 0x03,   // u8 to: 0 normal, 1 recovery, 2 start-main (mo-protocol-2.0.md §4)
        HTTP_REQ   = 0x10,
        HTTP_CLOSE = 0x11,
        BEAT       = 0x20,   // the music's level and bands (media/AppBeat.h), no answer
        NET_HEAD   = 0x40,   // the app's internet: the answer's status, length, URL
        NET_DATA   = 0x41,   //   its body, FIN at the end
        NET_FAIL   = 0x42,   //   or why there is none
        OTA_BEGIN  = 0x50,   // recovery only (mo-protocol-2.0.md §6): u32 size, sha256[32]
        OTA_CHUNK  = 0x51,   //   u32 offset, 1..1020 data bytes
        OTA_END    = 0x52,   //   check, boot main
        OTA_ABORT  = 0x53,
        HELLO_ACK  = 0x81,
        PONG       = 0x82,
        LAST_WORDS = 0x84,   // the previous run's log tail, after HELLO_ACK
        RESULT     = 0x8F,   // the generic reply / refusal (Result below)
        HTTP_RESP  = 0x90,
        HTTP_FAIL  = 0x91,
        EVENT      = 0xA0,
        NET_REQ    = 0xC0,   // the board's request: JSON head, FIN when no body
        NET_BODY   = 0xC1,   //   its body, FIN on the last frame
        NET_ACK    = 0xC2,   //   bytes taken so far (u32): the app's credit
        NET_CANCEL = 0xC3,   //   stop sending
    };

    // RESULT's code (mo-protocol-2.0.md §15).
    enum class Result : uint8_t {
        Ok = 0, Bad = 1, Busy = 2, NoCap = 3, Range = 4, Gone = 5, State = 6,
        OtaOffset = 7, OtaSize = 8, OtaSha = 9, OtaImage = 10, OtaShort = 11,
        Flash = 12, SigUnknown = 13, NoMain = 14, NoSlot = 15,
    };
    constexpr size_t RESULT_LEN = 8;
    // RESULT's payload: the request's type, the code, 2 zero bytes, u32 arg.
    void resultPayload(uint8_t reqType, Result code, uint32_t arg, uint8_t out[RESULT_LEN]);

    // REBOOT's targets.
    enum class RebootTo : uint8_t { Normal = 0, Recovery = 1, StartMain = 2 };

    // Little-endian reads for the payloads.
    inline uint32_t u32le(const uint8_t* p)
    {
        return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
    }

    // CRC-16/CCITT-FALSE (poly 0x1021, init 0xFFFF), as Kotlin computes it.
    uint16_t crc16(const uint8_t* d, size_t n, uint16_t crc = 0xFFFF);

    // The whole frame into out (MAX_FRAME is always enough); its length, or 0
    // when len is over MAX_PAYLOAD.
    size_t encode(uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* payload, size_t len,
                  uint8_t* out);

    // USB bulk: a host read ends on a short packet. A frame that ends on a
    // 64-byte boundary leaves the app's read waiting for more (the car, boot
    // 291, 2026-11-22: a 128 B HELLO_ACK never seen, 129/130 B worked), and
    // the prebuilt vendor driver has no ZLP call. Such a frame gets one 0x00
    // after it, in the same write; a lone 0x00 between frames is skipped by
    // the parsers. The filler bytes a frame of `n` needs, board to app only.
    constexpr size_t USB_PACKET = 64;
    constexpr size_t usbFiller(size_t n) { return n && n % USB_PACKET == 0 ? 1 : 0; }

    struct Frame {
        uint8_t        type;
        uint8_t        flags;
        uint16_t       chan;
        const uint8_t* payload;   // valid until the next feed()
        uint16_t       len;
    };

    // Bytes in, frames out. A bad magic, length or CRC drops one byte and
    // searches for the magic again, so a frame cut by a replug costs only
    // itself.
    class Parser {
    public:
        typedef void (*OnFrame)(const Frame& f, void* ctx);
        void feed(const uint8_t* d, size_t n, OnFrame cb, void* ctx);
        uint32_t bad() const { return _bad; }
        void reset() { _n = 0; }

    private:
        // Hand out every complete frame at the front of the buffer, drop
        // garbage; leave a partial one.
        void drain(OnFrame cb, void* ctx);
        // Where a whole, CRC-good frame starts at or after `from`; 0 if none.
        size_t wholeAfter(size_t from) const;
        uint8_t  _buf[MAX_FRAME];
        size_t   _n = 0;
        uint32_t _bad = 0;
    };
}
