#include "UsbPipe.h"
#if FEATURE_USB_LINK
#include <Arduino.h>
#include <atomic>
#include <string.h>
#include "esp32-hal-tinyusb.h"
#include "esp_rom_sys.h"
#include "esp_system.h"
#include "USB.h"
#include "soc/usb_dwc_struct.h"
#include "soc/usb_reg.h"
#include "soc/usb_struct.h"
#include "UsbFifo.h"
#include "UsbStd.h"
#include "UsbPage.h"
#include "device/usbd_pvt.h"
#include "../utils/LogBus.h"

namespace UsbPipe
{
    namespace
    {
        // ---- the vendor interface ---------------------------------------
        // Registered with TinyUSB from a static constructor: the core starts
        // USB in app_main (CDC on boot), before setup(). The core's USBVendor
        // is not used: its byte queue drops what does not fit, where reading
        // TinyUSB's FIFO ourselves leaves the host NAKed until we read.
        uint8_t s_epOut = 0;   // the OUT endpoint's address (IN is 0x80 | it)

        uint16_t loadDescriptor(uint8_t* dst, uint8_t* itf)
        {
            const uint8_t str = tinyusb_add_string_descriptor("MegaOpen link");
            const uint8_t ep = tinyusb_get_free_duplex_endpoint();
            TU_VERIFY(ep != 0);
            s_epOut = ep;
            uint8_t d[TUD_VENDOR_DESC_LEN] = {
                TUD_VENDOR_DESCRIPTOR(*itf, str, ep, (uint8_t)(0x80 | ep), 64)
            };
            *itf += 1;
            memcpy(dst, d, TUD_VENDOR_DESC_LEN);
            return TUD_VENDOR_DESC_LEN;
        }
        struct Register {
            Register() { tinyusb_enable_interface(USB_INTERFACE_VENDOR, TUD_VENDOR_DESC_LEN, loadDescriptor); }
        } s_register;

        constexpr uint8_t ITF = 0;              // the one vendor interface
        // The TX FIFO is one packet: all room means empty.
        constexpr uint32_t FIFO = CFG_TUD_VENDOR_TX_BUFSIZE;
        static_assert(FIFO == Link::USB_PACKET, "the filler assumes a one-packet FIFO");

        // ---- the IN FIFOs ---------------------------------------------------
        // Arduino 2.0.17's TinyUSB port (esp32-arduino-lib-builder
        // release/v4.4, components/arduino_tinyusb/src/dcd_esp32sx.c,
        // dcd_edpt_open) gives IN endpoints FIFO numbers in the order they
        // open (get_free_fifo) and programs DIEPCTLn.TXFNUM with that number,
        // but writes the FIFO's start and size to DIEPTXF[epnum - 1]. Here the
        // link is EP 0x81 (FIFO 1, right) and the console's CDC data IN is EP
        // 0x84: it sends from FIFO 2, whose DIEPTXF2 nobody writes, so FIFO 2
        // keeps its power-on start and size, inside other FIFOs' RAM (the
        // values: the `[usb] IN FIFOs` line). While a host reads the CDC
        // console its log lines land in that RAM: the link's IN stopped for
        // good (every HELLO_ACK `dropped` until a reset; bench 2026-12-15,
        // mo-4580, only with COM4 open; 20 of 20 with the fix). The value
        // left there is past the 256-word FIFO RAM (UsbFifo.h).
        // Fixed on every configuration, before the host can open the console
        // (TinyUSB's mount event; begin() and watch() for a mount before the
        // handler was there): DIEPTXF[f - 1] for each FIFO f, by the driver's
        // own layout. Idempotent: a FIFO already right is not touched.
        using UsbFifo::TX_FIFOS;
        std::atomic<uint32_t> s_fifoFixes{0};
        uint32_t s_fifoSaid = 0;
        uint32_t s_fifoBefore[TX_FIFOS], s_fifoAfter[TX_FIFOS];   // written before s_fifoFixes, read after

        void fixTxFifos()
        {
            const uint32_t rx = USB0.grxfsiz & 0xFFFF;
            if (!UsbFifo::want(rx, 1)) return;
            for (uint8_t f = 1; f <= TX_FIFOS; ++f) {
                const uint32_t want = UsbFifo::want(rx, f);
                s_fifoBefore[f - 1] = USB0.dieptxf[f - 1];
                if (s_fifoBefore[f - 1] != want) {
                    USB0.dieptxf[f - 1] = want;
                    // Flushed once moved, unless an endpoint on it is sending.
                    bool busy = false;
                    for (uint8_t e = 1; e < USB_IN_EP_NUM; ++e) {
                        const uint32_t c = USB0.in_ep_reg[e].diepctl;
                        if (((c >> USB_D_TXFNUM1_S) & USB_D_TXFNUM1_V) == f && (c & USB_D_EPENA1_M)) busy = true;
                    }
                    if (!busy) {
                        USB0.grstctl = (uint32_t)f << USB_TXFNUM_S | USB_TXFFLSH_M;
                        for (int i = 0; i < 1000 && (USB0.grstctl & USB_TXFFLSH_M); ++i) {}
                    }
                }
                s_fifoAfter[f - 1] = USB0.dieptxf[f - 1];
            }
            s_fifoFixes.fetch_add(1, std::memory_order_release);
        }
        bool s_fifoMounted = false;   // watch(): the mount the fix was checked for

        // ---- off the bus around a restart ------------------------------------
        // 2026-12-16 (mo-8428, 6d536438): after one of twenty `REBOOT normal`s
        // Windows showed "Unknown USB Device (Device Descriptor Request
        // Failed)" for good, nothing on 303A, until the board was replugged:
        // the restart left the host mid-enumeration with a device that did not
        // answer, and nothing on the board ever let go of D+ again, so the host
        // never tried again. Now the board lets go of the bus for DETACH_MS
        // before every esp_restart() (a shutdown handler: the link's REBOOT,
        // the recovery's watchdogs, CrashGuard), and once more when the link
        // starts, so the host always sees a clean unplug and a new device.
        constexpr uint32_t DETACH_MS = 50;
        void detachOnRestart()
        {
            USB0.dctl |= USB_SFTDISCON_M;   // dcd_disconnect: D+ pull-up off
            esp_rom_delay_us(DETACH_MS * 1000);
        }

        void (*s_wake)() = nullptr;
        // OUT packets TinyUSB has put in the FIFO (tud_vendor_rx_cb, its task).
        std::atomic<uint32_t> s_rxCbs{0};
        // kick(): OUT unarmed with an empty FIFO is re-armed only once it has
        // stood so this long with no packet in between.
        constexpr uint32_t REARM_MS = 3;
        BusStats s_bus;
        bool     s_busOn = false;        // SOFs lately
        bool     s_sofSeen = false;
        uint32_t s_sof = 0;              // the last DSTS.SOFFN read
        uint32_t s_sofAt = 0;
        // The event counts watch() has said (written by the core's event task).
        uint32_t s_saidUnmounts = 0, s_saidSuspends = 0, s_saidResumes = 0, s_saidClears = 0;

        class Pipe final : public Link::Pipe {
        public:
            const char* tag() const override { return "usb"; }
            bool up() override { return tud_vendor_n_mounted(ITF); }
            size_t read(uint8_t* buf, size_t n) override
            {
                const uint32_t avail = tud_vendor_n_available(ITF);
                if (!avail) return 0;
                return tud_vendor_n_read(ITF, buf, avail < n ? avail : n);
            }
            // A frame starts on an empty FIFO: the driver takes the FIFO whole
            // into one packet, so the frame's packets start at its first byte
            // and the filler (pad, Link::usbFiller) makes its last one short.
            bool ready() override
            {
                if (tud_vendor_n_write_available(ITF) >= FIFO) return true;
                tud_vendor_n_write_flush(ITF);
                return false;
            }
            size_t pad(size_t n) const override { return Link::usbFiller(n); }
            // What fits in the FIFO now. Never waits: the session goes on next
            // pass, woken by tud_vendor_tx_cb when a packet went out.
            size_t write(const uint8_t* f, size_t n) override
            {
                if (!tud_vendor_n_mounted(ITF)) return 0;
                const uint32_t room = tud_vendor_n_write_available(ITF);
                const uint32_t w = room ? tud_vendor_n_write(ITF, f, n < room ? n : room) : 0;
                tud_vendor_n_write_flush(ITF);
                return w;
            }
            bool cutWhileTalking() const override { return true; }
            // The usbd task is not pinned (esp32-hal-tinyusb.c:718) and arms
            // the endpoints as we do, through usbd_edpt_claim; when both claim
            // at once one gives up and nobody arms. OUT: the packet that
            // filled the 64 B FIFO does not re-arm it, our read does, and a
            // lost claim there left OUT NAKing for good (bench 2026-11-22,
            // `usb_link.py cable`: rx stopped at 1566 frames, no rx callback
            // after). IN: the last frame's tail stayed in the FIFO (2 echoes
            // lost). A zero-byte read re-arms OUT when the FIFO has room (a
            // busy endpoint refuses the claim, harmless); a flush sends a
            // tail.
            // Again next tick while OUT is still not armed with an empty FIFO,
            // or a tail waits with IN idle: a lost claim costs a few ticks,
            // not the 50 ms poll.
            //
            // The re-arm waits REARM_MS. usbd clears the endpoint's busy flag
            // first and copies the packet into the FIFO after: a zero-byte
            // read between the two saw "empty, not busy" and armed OUT for a
            // packet the 64 B FIFO, filled a moment later, had no room for,
            // and the driver dropped it whole. Small exchanges passed; a body
            // of hundreds of packets lost a few (the car, 2026-11-29, boots
            // 308 and 313: `bad` up by thousands on each GitHub check through
            // the app, `gh_json: InvalidInput`). Unarmed and empty for 3 ms
            // with no packet in between is a lost claim, not a packet on its
            // way in.
            bool kick() override
            {
                if (!tud_vendor_n_mounted(ITF)) { _idle = false; return false; }
                uint8_t none;
                const bool empty = !tud_vendor_n_available(ITF);
                const bool idle = empty && !usbd_edpt_busy(0, s_epOut);
                const uint32_t cbs = s_rxCbs.load(std::memory_order_acquire);
                const uint32_t now = millis();
                if (!idle || !_idle || cbs != _idleCbs) {
                    _idle = idle;
                    _idleCbs = cbs;
                    _idleAt = now;
                } else if ((uint32_t)(now - _idleAt) >= REARM_MS) {
                    tud_vendor_n_read(ITF, &none, 0);
                    _idleAt = now;
                }
                if (tud_vendor_n_write_available(ITF) < FIFO) tud_vendor_n_write_flush(ITF);
                // A busy IN completes and flushes by itself (a host that
                // stopped reading must not keep us polling every tick).
                const bool tail = tud_vendor_n_write_available(ITF) < FIFO;
                return (empty && !usbd_edpt_busy(0, s_epOut)) || (tail && !usbd_edpt_busy(0, (uint8_t)(0x80 | s_epOut)));
            }
            // Nothing in the FIFO and IN idle: the host took the last packet.
            bool drained() override
            {
                if (!tud_vendor_n_mounted(ITF)) return true;
                return tud_vendor_n_write_available(ITF) >= FIFO && !usbd_edpt_busy(0, (uint8_t)(0x80 | s_epOut));
            }
        private:
            bool     _idle = false;      // OUT unarmed with an empty FIFO, last pass
            uint32_t _idleCbs = 0;       // s_rxCbs when that was first seen
            uint32_t _idleAt = 0;
        } s_pipe;
    }

    Link::Pipe& begin(void (*wake)())
    {
        s_wake = wake;
        // The frame number as it stands: a change from here on is a host.
        s_sof = USB_DWC.dsts_reg.soffn;
        // What the host does to the bus, for a link that drops: the core's
        // event loop calls this (tud_mount/umount/suspend/resume_cb). Counts
        // only: that task's stack is 2 kB (ARDUINO_SERIAL_EVENT_TASK_STACK_SIZE),
        // and a LOGI there overflowed it on every replug (car boots 289/290,
        // 2026-11-22, task arduino_usb_eve). watch() says it, on applink.
        USB.onEvent([](void*, esp_event_base_t, int32_t id, void*) {
            switch (id) {
                case ARDUINO_USB_STARTED_EVENT: fixTxFifos(); ++s_bus.mounts; break;
                case ARDUINO_USB_STOPPED_EVENT: ++s_bus.unmounts; break;
                case ARDUINO_USB_SUSPEND_EVENT: ++s_bus.suspends; break;
                case ARDUINO_USB_RESUME_EVENT:  ++s_bus.resumes;  break;
                default: break;
            }
        });
        esp_register_shutdown_handler(detachOnRestart);
        // A host that met the last image's restart half way sees us leave and
        // come back (the core attached already, in app_main).
        tud_disconnect();
        vTaskDelay(pdMS_TO_TICKS(DETACH_MS));
        tud_connect();
        return s_pipe;
    }

    // The bus itself, whatever TinyUSB reports. In the car (boots 196-204,
    // 2026-10-30/31) every link counter stayed at zero for days and could not
    // say whether a host was even there. DSTS.SOFFN moves once a millisecond
    // while a host drives the bus, enumeration or not: still, there is no
    // host, no data wire, or a dead port. tud_connected(): the host gave us
    // an address, so it read our descriptors; addressed and never configured
    // is a host that refused them.
    void watch(uint32_t now)
    {
        // The core's event task wrote these; one word each, read whole.
        const uint32_t un = *(volatile uint32_t*)&s_bus.unmounts;
        const uint32_t su = *(volatile uint32_t*)&s_bus.suspends;
        const uint32_t re = *(volatile uint32_t*)&s_bus.resumes;
        if (un != s_saidUnmounts) { LOGI("usb", "host: bus reset or unplugged (x%lu)", (unsigned long)(un - s_saidUnmounts)); s_saidUnmounts = un; }
        if (su != s_saidSuspends) { LOGI("usb", "host: bus suspended (x%lu)", (unsigned long)(su - s_saidSuspends)); s_saidSuspends = su; }
        if (re != s_saidResumes)  { LOGI("usb", "host: bus resumed (x%lu)", (unsigned long)(re - s_saidResumes)); s_saidResumes = re; }
        const uint32_t cl = *(volatile uint32_t*)&s_bus.clears;
        if (cl != s_saidClears) {
            LOGW("usb", "host: cleared a halted link pipe (x%lu): data toggle back to DATA0", (unsigned long)(cl - s_saidClears));
            s_saidClears = cl;
        }
        const bool cfg = tud_mounted();
        if (cfg && !s_fifoMounted) fixTxFifos();
        s_fifoMounted = cfg;
        const uint32_t fx = s_fifoFixes.load(std::memory_order_acquire);
        if (fx != s_fifoSaid) {
            s_fifoSaid = fx;
            s_bus.fifoFixes = fx;
            LOGI("usb", "IN FIFOs 1-4 (DIEPTXF, depth<<16|start): %08lX %08lX %08lX %08lX -> %08lX %08lX %08lX %08lX",
                 (unsigned long)s_fifoBefore[0], (unsigned long)s_fifoBefore[1], (unsigned long)s_fifoBefore[2],
                 (unsigned long)s_fifoBefore[3], (unsigned long)s_fifoAfter[0], (unsigned long)s_fifoAfter[1],
                 (unsigned long)s_fifoAfter[2], (unsigned long)s_fifoAfter[3]);
        }
        const uint32_t sof = USB_DWC.dsts_reg.soffn;
        if (sof != s_sof) { s_sof = sof; s_sofAt = now; s_sofSeen = true; }
        const bool on = s_sofSeen && now - s_sofAt < BUS_IDLE_MS;
        if (on != s_busOn) {
            s_busOn = on;
            if (on) { ++s_bus.busUps; LOGI("usb", "host: SOFs on the bus, a host drives it"); }
            else      LOGI("usb", "host: bus idle, no SOF for %lu ms", (unsigned long)(now - s_sofAt));
        }
        const bool addr = tud_connected();
        if (addr != s_bus.addressed) {
            s_bus.addressed = addr;
            LOGI("usb", addr ? "host: addressed the device (it reads our descriptors)" : "host: address gone");
        }
        const bool m = tud_vendor_n_mounted(ITF);
        if (m != s_bus.mounted) {
            s_bus.mounted = m;
            LOGI("usb", "link %s", m ? "up: a host configured the device" : "down");
        }
        s_bus.sof       = on;
        s_bus.suspended = tud_suspended();
        s_bus.sofAgoMs  = s_sofSeen ? now - s_sofAt : UINT32_MAX;
    }

    void bus(BusStats& out) { out = s_bus; }

    void wakeFromRx() { if (s_wake) s_wake(); }   // rx and tx callbacks alike
    uint8_t epOut() { return s_epOut; }
    void reattach()
    {
        tud_disconnect();
        vTaskDelay(pdMS_TO_TICKS(DETACH_MS));
        tud_connect();
    }
    void countClear() { ++s_bus.clears; }
    void countRx() { s_rxCbs.fetch_add(1, std::memory_order_release); }
    uint32_t rxPackets() { return s_rxCbs.load(std::memory_order_acquire); }
}

// The device descriptor, in place of the core's (a weak default there). With
// WebUSB on, the core makes the whole device class 02 (CDC) and leaves bcdUSB
// at 2.00: Windows then sees one function, not a composite, never reads the
// BOS, and binds nothing (code 28). Here: a composite with IADs (EF/02/01), and
// 2.10 so the BOS with the MS OS 2.0 descriptor (WinUSB on interface 0, the
// link) is read. Strings 1-3 as the core numbers them.
extern "C" uint8_t const* tud_descriptor_device_cb(void)
{
    static const tusb_desc_device_t d = {
        .bLength = sizeof(tusb_desc_device_t),
        .bDescriptorType = TUSB_DESC_DEVICE,
        .bcdUSB = 0x0210,
        .bDeviceClass = TUSB_CLASS_MISC,
        .bDeviceSubClass = MISC_SUBCLASS_COMMON,
        .bDeviceProtocol = MISC_PROTOCOL_IAD,
        .bMaxPacketSize0 = 64,
        .idVendor = USB_VID,
        .idProduct = USB_PID,
        .bcdDevice = 0x0100,
        .iManufacturer = 0x01,
        .iProduct = 0x02,
        .iSerialNumber = 0x03,
        .bNumConfigurations = 0x01,
    };
    return (uint8_t const*)&d;
}

// USB 2.0 §9.4.5: ClearFeature(ENDPOINT_HALT) resets the endpoint's data
// toggle to DATA0, halted or not. A host that halted a pipe on transaction
// errors (WinUSB: `Pipe error`; the bench, 2026-12-16, mo-8428, during the
// recovery image's flash writes) clears it with exactly that request
// (WinUsb_ResetPipe) and starts again at DATA0. Here nobody followed:
// TinyUSB 0.16 touches the endpoint only if it stalled it itself
// (usbd_edpt_clear_stall), and the core's tud_vendor_control_xfer_cb, where
// usbd forwards the request, takes any bRequest 1 for WebUSB's. Our toggle
// stayed where it was, and the host's next packets were taken for repeats
// and dropped, ACKed: every write after the clear timed out or vanished,
// and the recovery restarted itself 30 s later (`ota: no data`). The core's
// function is wrapped (-Wl,--wrap in platformio.ini) so this sees the
// standard requests to the link's endpoints first.
//
// The same wrap serves the WebUSB landing page (#449, src/link/UsbPage.h):
// the core copies its URL once when USB starts in app_main, before any
// setting is read; the page set from the setting usbPage is answered here,
// and with none set (the recovery never sets one) the core answers its own.
extern "C" bool __real_tud_vendor_control_xfer_cb(uint8_t rhport, uint8_t stage, tusb_control_request_t const* r);
extern "C" bool __wrap_tud_vendor_control_xfer_cb(uint8_t rhport, uint8_t stage, tusb_control_request_t const* r)
{
    // Only the standard requests usbd forwards for the link's endpoints
    // (Clear/SetFeature) are ours: usbd ignores the answer and sends their
    // status itself. Everything else, the vendor requests (WebUSB's URL, the
    // MS OS 2.0 descriptor that binds WinUSB) and the standard requests to
    // the interface (Get/SetInterface: usbd answers them itself only when
    // this says false), goes to the core as before.
    if (!UsbStd::endpointStd(r->bmRequestType)) {
#ifdef USB_WEBUSB_ENABLED
        // WebUSB's GET_URL: the core's VENDOR_REQUEST_WEBUSB (bRequest 1), the landing page (wIndex 2)
        if (r->bRequest == 1 && r->wIndex == 2) {
            static uint8_t d[3 + UsbPage::MAX];
            const size_t n = UsbPage::descriptor(d, sizeof(d));
            if (n) return stage == CONTROL_STAGE_SETUP ? tud_control_xfer(rhport, r, d, (uint16_t)n) : true;
        }
#endif
        return __real_tud_vendor_control_xfer_cb(rhport, stage, r);
    }
    if (stage == CONTROL_STAGE_SETUP && UsbStd::clearHalt(r->bmRequestType, r->bRequest, r->wValue, r->wIndex, UsbPipe::epOut())) {
        const uint8_t ep = (uint8_t)r->wIndex, n = ep & 0x7F;
        if (ep & 0x80) USB0.in_ep_reg[n].diepctl |= USB_DI_SETD0PID1_M;
        else           USB0.out_ep_reg[n].doepctl |= USB_DO_SETD0PID1_M;
        UsbPipe::countClear();
    }
    return true;
}

// TinyUSB, on its own task: data from the host. Wake the link.
extern "C" void tud_vendor_rx_cb(uint8_t itf)
{
    (void)itf;
    UsbPipe::countRx();
    UsbPipe::wakeFromRx();
}

// TinyUSB, on its own task: a packet went out, the FIFO has room. Wake the
// link (notify only: a foreign context, R1).
extern "C" void tud_vendor_tx_cb(uint8_t itf, uint32_t sent)
{
    (void)itf;
    (void)sent;
    UsbPipe::wakeFromRx();
}
#endif
