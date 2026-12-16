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
        FACTORY    = 0x04,   // main (§4b): "factory" -> RESULT, then the settings wiped and a restart
        HTTP_REQ   = 0x10,
        HTTP_CLOSE = 0x11,
        BEAT       = 0x20,   // the music's level and bands (media/AppBeat.h), no answer
        // 0x40-0x42 and 0xC0-0xC3: the board's NET proxy (the app's internet),
        // retired in 2.0 (no GitHub client on the board). Never reused; a
        // frame of them is ignored as unknown.
        OTA_BEGIN  = 0x50,   // recovery only (mo-protocol-2.0.md §6): u32 size, sha256[32]
        OTA_CHUNK  = 0x51,   //   u32 offset, 1..1020 data bytes
        OTA_END    = 0x52,   //   check, boot main
        OTA_ABORT  = 0x53,
        CAN_START  = 0x60,   // main (§7): u8 buses, u8 flags, u16 batchMs
        CAN_STOP   = 0x61,
        RING_STAT  = 0x62,   // main (§8): u8 ring -> RING_INFO
        RING_PULL  = 0x63,   //   u8 ring, 0, u16 0, u32 seg, u32 offset, u32 maxBytes -> RING_DATA...
        RING_ACK   = 0x64,   //   u8 ring, 0, u16 0, u32 seg -> RESULT
        BB_LIST    = 0x65,   // main (§9): -> BB_INFO
        BB_PULL    = 0x66,   //   u8 slot, 0, u16 0, u32 seq, u32 offset, u32 maxBytes -> BB_DATA...
        BB_ACK     = 0x67,   //   u8 slot, 0, u16 0, u32 seq -> RESULT
        BB_SAVE    = 0x68,   //   -> RESULT (arg = the event's seq)
        DIAG_REQ   = 0x70,   // main (§10): u32 tx, u32 rx, u16 timeoutMs, u16 n, request -> DIAG_RESP...
        ELM_OPEN   = 0x71,   // main (§11): the ELM session (as ATZ) -> RESULT
        ELM_IN     = 0x72,   //   the client's bytes, any split
        ELM_CLOSE  = 0x73,   //   -> RESULT
        SIG_SET    = 0x74,   // main (§13): entries of name, op, i32 -> RESULT
        LEDS       = 0x76,   // main (§14): knobs, mode, u16 ms, n, colours -> RESULT
        HELLO_ACK  = 0x81,
        PONG       = 0x82,
        LAST_WORDS = 0x84,   // the previous run's log tail, after HELLO_ACK
        RESULT     = 0x8F,   // the generic reply / refusal (Result below)
        HTTP_RESP  = 0x90,
        HTTP_FAIL  = 0x91,
        EVENT      = 0xA0,
        CAN_FRAMES = 0xE0,   // the live stream's batches (MoData.h liveBatch)
        RING_INFO  = 0xE2,
        RING_DATA  = 0xE3,
        BB_INFO    = 0xE5,
        BB_DATA    = 0xE6,
        DIAG_RESP  = 0xF0,   // MoData.h diagRespFrame
        KNOB       = 0xF5,   // §14: 8-byte records, Knobs::KnobRec
        ELM_OUT    = 0xF2,   // the ELM's text; FIN with the prompt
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

    // FACTORY's payload: the word itself, so no stray frame wipes a board.
    constexpr const char FACTORY_WORD[] = "factory";

    // REBOOT's targets.
    enum class RebootTo : uint8_t { Normal = 0, Recovery = 1, StartMain = 2 };

    // REBOOT and FACTORY are answered first and done after: the restart waits
    // until the RESULT has left (`sent`: the session has nothing more to
    // send and the transport's buffer is empty), at least REBOOT_MIN_MS and
    // at most REBOOT_MAX_MS after the answer. A fixed 200 ms restarted with
    // the RESULT still queued behind a data frame: `usb_link.py ota` saw no
    // RESULT in 5 s, the board went to recovery all the same (bench
    // 2026-12-15, mo-8428, main up 42 s). The cap is the tool's own wait
    // for a RESULT: a PC under full load left its reader thread off for
    // over 2 s (2 of 5 restarts lost the answer at a 2 s cap).
    constexpr uint32_t REBOOT_MIN_MS = 200;
    constexpr uint32_t REBOOT_MAX_MS = 5000;
    // `now` may be older than the answer: the session takes it at the start
    // of its pass and stamps the REBOOT it parses in that pass with millis().
    // Read unsigned, that 1 ms back was 4294967295 ms, past REBOOT_MAX_MS: the
    // board restarted at once, the RESULT never sent (`restarting 4294967295
    // ms after the answer (not taken)`, bench 2026-12-16, mo-8428, 1 of 4
    // REBOOTs after a quick power-on).
    inline bool rebootDue(uint32_t now, uint32_t answeredAt, bool sent)
    {
        const int32_t w = (int32_t)(now - answeredAt);
        if (w < 0) return false;
        return (uint32_t)w >= REBOOT_MAX_MS || (sent && (uint32_t)w >= REBOOT_MIN_MS);
    }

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

    // The board's name for HELLO_ACK, owned: a copy, never the caller's
    // pointer (2.0-rc: setup() built the name in a stack buffer and the
    // session kept the pointer, so HELLO_ACK sent whatever later reused that
    // stack). Cut to fit, always terminated.
    class BoardName {
    public:
        static constexpr size_t CAP = 40;   // "MegaOpen-XXXX", an apName up to 34
        void set(const char* s)
        {
            size_t n = 0;
            if (s) while (n < CAP - 1 && s[n]) { _s[n] = s[n]; ++n; }
            _s[n] = 0;
        }
        const char* c_str() const { return _s; }
    private:
        char _s[CAP] = {};
    };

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
