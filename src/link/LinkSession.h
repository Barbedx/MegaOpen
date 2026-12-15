#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../Features.h"

// One app on the USB link (docs/design/usb-link.md): the frames, HTTP piped
// to the board's own web server on 127.0.0.1, the alerts pushed as events.
// What moves the bytes is a Pipe (UsbPipe, the vendor interface). The
// session is served by the one "applink" task (AppLink.cpp). The board has
// no internet of its own since 2.0: the app's NET frames are gone.
namespace Link
{
    // The link's protocol (docs/design/usb-link.md), said in HELLO; the app
    // closes a session whose number is not its own.
    constexpr uint8_t  PROTO = 3;
    // Two requests at a time: each holds two of the web server's four sockets.
    constexpr uint8_t  CHANS = 2;
    // An HTTP frame's `chan`: the channel in the low 4 bits, the app's request
    // number above them, echoed on every answer, so a late frame of a request
    // the app gave up on is never taken for the next one's.
    constexpr uint16_t chanOf(uint16_t x) { return x & 0x0F; }
    constexpr uint16_t reqOf(uint16_t x) { return x >> 4; }
    constexpr uint32_t IDLE_MS = 15000;    // a channel this quiet is closed
    constexpr uint32_t ALIVE_MS = 3000;    // a frame this recent: the app is there
    // What every transport counts the same way.
    struct SessionStats {
        bool     up = false;          // the transport has a host / peer
        bool     alive = false;       // the app sent a frame in the last ALIVE_MS
        bool     hello = false;       // ... and said HELLO since it came up
        uint8_t  open = 0;            // channels with a socket
        uint32_t rxFrames = 0, txFrames = 0, bad = 0;
        uint32_t reqs = 0, fails = 0, events = 0;
        uint32_t hellos = 0, helloAckFails = 0;   // HELLOs in, HELLO_ACKs that did not go out
        uint32_t rxBytes = 0, txBytes = 0;
        uint32_t lastRxAgoMs = 0;     // UINT32_MAX: never
        // The longest stall, ms, counted across applink passes: for room in
        // the transport, connect(), a socket send(). And frames given up
        // half-written / not sent (the app gone quiet, a full control queue).
        uint32_t txWaitMax = 0, connectMax = 0, sockSendMax = 0, cut = 0, dropped = 0;
    };

}

#if FEATURE_APP_LINK
#include "freertos/FreeRTOS.h"
#include "freertos/stream_buffer.h"
#include "LinkFrame.h"
#include "MoData.h"
#include "../knobs/KnobEvents.h"
#include "../knobs/LedOverride.h"

namespace Link
{
    // The bytes' way. Every call but the constructor's on the applink task;
    // none waits (R2: no applink pass blocks, car 2026-11-22 `applink
    // busy=3597703us` in a 10 s window).
    class Pipe {
    public:
        virtual ~Pipe() = default;
        virtual const char* tag() const = 0;    // "usb": the log's and the API's name
        virtual bool up() = 0;                  // a host / a subscribed peer is there
        virtual size_t read(uint8_t* buf, size_t n) = 0;   // what is there
        // A frame may start now (USB: the FIFO is empty, LinkFrame.h usbFiller).
        virtual bool ready() { return true; }
        // Bytes appended to a frame of n (USB: the filler, 0x00).
        virtual size_t pad(size_t n) const { (void)n; return 0; }
        // As much of f as there is room for now; the bytes taken.
        virtual size_t write(const uint8_t* f, size_t n) = 0;
        // A frame stalled while the app keeps writing is given up after
        // TX_RX_WAITING_MS (USB: a host that writes and does not read).
        virtual bool cutWhileTalking() const { return false; }
        // Every pass, after the session's reads and writes: whatever the
        // transport needs to keep moving (USB: re-arm OUT, flush IN). True:
        // it did not take yet, call again next tick.
        virtual bool kick() { return false; }
        // Everything written has left (USB: the IN FIFO is empty and the
        // endpoint idle). A REBOOT waits for it (Link::rebootDue).
        virtual bool drained() { return true; }
    };

    // The head unit's screen level for the app (src/app/HuBright.h): 0..100,
    // -1 = nothing to say. Set once at boot, before the applink task starts;
    // asked on that task every pass.
    using BrightFn = int16_t (*)(uint32_t now);
    void setBrightSource(BrightFn fn);

    // The knobs, for the app (§14): the events since the last take, and the
    // rings' colours. Set once at boot, before the applink task starts; null
    // = no knobs in this image (LEDS: no_cap, no KNOB frames).
    using KnobTakeFn = uint8_t (*)(Knobs::KnobRec* out);
    using LedsFn = void (*)(const Knobs::LedCmd& c);
    void setKnobHooks(KnobTakeFn take, LedsFn leds);

    // FACTORY (§4b): wipes the stored settings (Cfg::Config::factoryReset),
    // called on the applink task right before the restart. Set once at boot;
    // null = FACTORY answers no_cap.
    using FactoryFn = void (*)();
    void setFactoryReset(FactoryFn fn);

    class Session {
    public:
        explicit Session(Pipe& pipe) : _pipe(pipe) {}
        const char* tag() const { return _pipe.tag(); }

        // ---- the applink task --------------------------------------------
        void begin(const char* name) { _name.set(name); }   // copied: setup() passes a stack buffer
        void service(uint32_t now);
        bool busy() const;                      // a channel is open, a pull or the live stream runs: poll fast
        bool txBusy() const { return !txIdle() || _kickAgain; }   // a frame waits for room: poll every tick

        // ---- any task ----------------------------------------------------
        bool alive() const;                     // up, and a frame lately
        bool helloDone() const { return _hello; }
        void stats(SessionStats& out) const;

    private:
        static constexpr uint32_t TX_GIVE_UP_MS = 3000;
        static constexpr uint32_t TX_GONE_MS = 20;
        // While the host is writing to us and not reading: its frames (a new
        // app's HELLO) come first.
        static constexpr uint32_t TX_RX_WAITING_MS = 500;
        // A request body (an OTA upload) waits on the server reading it, and
        // connect() on the server's accept: this long without progress, then
        // the channel fails. Counted across passes, never waited in one.
        static constexpr uint32_t SOCK_GIVE_UP_MS = 5000;
        static constexpr uint32_t EVENT_MS = 200;
        static constexpr size_t   RX_CHUNK = 256;
        static constexpr uint8_t  CTL_SLOTS = 4;
        static constexpr uint8_t  TX_FRAMES_PASS = 8;

        // A channel's request bytes are its own: the parser's buffer is
        // reused by the next frame. While any are unsent the pipe is not
        // read (USB NAKs, BLE fills its buffer), so one frame's payload plus
        // what was left of that read is the most a channel holds.
        struct Chan {
            int      fd = -1;
            bool     connecting = false;
            uint32_t lastMs = 0;
            uint32_t since = 0;           // connect() started / the last bytes the server took
            uint16_t reqN = 0, reqAt = 0;
            uint16_t id = 0;              // the request it serves (reqOf), kept past a close for its FAIL
            uint8_t  req[MAX_PAYLOAD + RX_CHUNK];
        };
        uint16_t tagOf(uint16_t c) const { return (uint16_t)(c | (_ch[c].id << 4)); }
        // One frame on its way out: the bytes (and the USB filler), how far.
        struct Out {
            uint16_t n = 0, at = 0;       // n 0: empty
            uint8_t  type = 0, flags = 0;
            uint16_t chan = 0;
            uint8_t  buf[MAX_FRAME + 1];
        };

        bool hostLive() const;
        bool fill(Out& o, uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* p, size_t len);
        bool control(uint8_t type, uint8_t flags, uint16_t chan, const uint8_t* p, size_t len);
        bool controlText(uint8_t type, uint16_t chan, const char* s);
        bool txIdle() const { return !_cur && !_ctlN && !_data.n; }
        void txService();
        bool txStalled(uint32_t t);
        void txDone(bool ok);
        bool nextData(uint32_t now);
        void closeChan(uint16_t c);
        void fail(uint16_t c, const char* why);
        void closeAll();
        bool openChan(uint16_t c);
        bool reqWaiting() const;
        void sockService(uint32_t now);
        void reqFlush(uint16_t c, uint32_t now);
        void onRequest(const Frame& f);
        bool pumpOne(uint32_t now);
        bool eventOne(uint32_t now);
        void hello(const Frame& f);
        void onFrame(const Frame& f);
        void down();
        static void frameCb(const Frame& f, void* ctx) { static_cast<Session*>(ctx)->onFrame(f); }

        Pipe&        _pipe;
        BoardName    _name;
        Parser       _parser;
        Chan         _ch[CHANS];
        uint8_t      _rx[RX_CHUNK];
        uint8_t      _body[MAX_PAYLOAD];
        // Out: one data frame (HTTP, an event) and a few control frames
        // (PONG, HELLO_ACK, 91), sent at
        // frame boundaries before the data.
        Out          _data;
        Out          _ctl[CTL_SLOTS];
        uint8_t      _ctlHead = 0, _ctlN = 0;
        Out*         _cur = nullptr;      // the frame being written
        uint32_t     _txSince = 0;        // its last progress
        uint32_t     _txRx = 0;           // rxFrames then
        uint8_t      _rr = 0;             // the data producer to ask first
        uint8_t      _pumpC = 0;          // the channel to read first
        bool         _up = false;
        bool         _kickAgain = false;  // the pipe's kick() did not take
        bool         _hello = false;
        // REBOOT (mo-protocol-2.0.md §4): answered, then done once the
        // answer left (Link::rebootDue).
        uint8_t      _rebootTo = 0xFF;   // Link::RebootTo, 0xFF none
        uint32_t     _rebootAt = 0;      // when it was answered
        bool         _wipe = false;      // FACTORY: wipe the settings before that restart
        void reboot(const Frame& f);
        void factory(const Frame& f);
        void result(uint8_t type, uint16_t chan, Result code, uint32_t arg = 0);
        // Protocol 3's data (mo-protocol-2.0.md §3, §7, §8): the last words
        // after HELLO_ACK, the live CAN batches, one ring pull, paced.
        void canStart(const Frame& f);
        void ringStat(const Frame& f);
        void ringPull(const Frame& f);
        void ringAck(const Frame& f);
        // The blackbox (§9): its list, pull (the one pull), ack and save.
        void bbList(const Frame& f);
        void bbPull(const Frame& f);
        void bbAck(const Frame& f);
        void bbSave(const Frame& f);
        bool bbOne(uint32_t now);
        bool lastWordsOne();
        bool liveOne();
        // The diagnostic request and the ELM channel (§10, §11): one DIAG_REQ
        // of ours in flight; its DIAG_RESP frames and the ELM's text go
        // first among the data.
        void diagReq(const Frame& f);
        void diagRefuse(uint16_t chan, uint8_t code);
        bool diagOne();
        // SIG_SET, LEDS, and the KNOB frames out (§13, §14).
        void sigSet(const Frame& f);
        void ledsFrame(const Frame& f);
        bool knobOne();
        bool elmOne();
        void elmFrame(const Frame& f);
        struct DiagOut {
            bool     on = false;
            uint16_t chan = 0;
            uint16_t off = 0;
        };
        DiagOut      _diag;
        bool ringOne(uint32_t now);
        void dropSession();
        // The one pull (§8, §9): a ring's segment, or a blackbox slot (bb:
        // ring = the slot, seg = its seq).
        struct Pull {
            bool     on = false;
            bool     bb = false;
            uint8_t  ring = 0;
            uint16_t chan = 0;
            uint32_t seg = 0, off = 0, left = 0;   // left: bytes still to send (maxBytes)
        };
        Pull         _pull;
        Pacer        _pacer;
        uint16_t     _liveSeq = 0;
        uint32_t     _lwAt = 0;           // LAST_WORDS bytes sent this HELLO
        uint16_t     _lwIdx = 0;
        bool         _lwOn = false;
        bool         _evMore = false;     // the last ask found an alert: ask again now
        uint32_t     _evSeq = 0;
        uint32_t     _evAt = 0;
        int16_t      _brSent = -1;        // the screen level the app has, -1 none
        uint32_t     _brAt = 0;
        volatile uint32_t _lastRx = 0;
        volatile bool     _anyRx = false;
        SessionStats _st;

    };
}
#endif
