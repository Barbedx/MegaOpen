#include "Mcp2518Source.h"
#if FEATURE_CAN2
#include <SPI.h>
#include <ACAN2517FD.h>
#include "../board/BoardProfile.h"
#include "../utils/LogBus.h"

// Its own SPI host: the default SPI object belongs to nobody here today, but the
// controller should not be the reason that changes.
static SPIClass   g_spi(HSPI);
static ACAN2517FD g_can(Board::PIN_CAN2_CS, g_spi, Board::PIN_CAN2_INT);

// The ISR's two words: a flag for the car task's next look, and the task to
// wake. See the class comment for why it is ours and not the library's.
static volatile bool         s_intPending = false;
static TaskHandle_t volatile s_notify = nullptr;

static void IRAM_ATTR canIsr()
{
    s_intPending = true;
    TaskHandle_t t = s_notify;
    if (t) {
        BaseType_t woke = pdFALSE;
        vTaskNotifyGiveFromISR(t, &woke);
        if (woke) portYIELD_FROM_ISR();
    }
}

namespace
{
    // CiTREC (DS20005688 §4.4): TXBO 21 bus off, TXBP 20 transmit error passive.
    constexpr uint32_t TREC_TXBO = 1u << 21, TREC_TXBP = 1u << 20;

    // How often normal mode reads the error registers (SPI, ~20 us each).
    constexpr uint32_t ERR_CHECK_MS   = 100;
    // A begin() that failed for any reason but a mode timeout: the chip itself.
    constexpr uint32_t RETRY_MS       = 5000;
    constexpr uint32_t PUBLISH_MS     = 250;
    // The controller's error registers, for the status only.
    constexpr uint32_t STATUS_READ_MS = 1000;

    inline unsigned kbps(uint32_t bps) { return (unsigned)(bps / 1000); }
}

Mcp2518Source& Mcp2518Source::instance()
{
    static Mcp2518Source s;
    return s;
}

void Mcp2518Source::setNotifyTask(TaskHandle_t t) { s_notify = t; }

uint32_t Mcp2518Source::bitrate() const
{
    return _live ? Bus::TxGate::BITRATE : 0;
}

void Mcp2518Source::stop()
{
    // end() detaches the ISR, resets the chip, deletes the library's handler
    // task and frees its rings and callback array: nothing of this rate is
    // left behind. It masks interrupts on this core for up to ~2 ms while it
    // waits for configuration mode.
    if (_begun) g_can.end();
    _begun = false;
    _live = false;
}

bool Mcp2518Source::start(uint32_t nowMs)
{
    stop();
    ACAN2517FDSettings s(ACAN2517FDSettings::OSC_40MHz, Bus::TxGate::BITRATE, DataBitRateFactor::x1);
    // Listen-only, the board's way on the car bus. Normal mode (classic 2.0B)
    // only while CarDiag has something to send (setTransmit()).
    s.mRequestedMode = _tx ? ACAN2517FDSettings::Normal20B : ACAN2517FDSettings::ListenOnly;
    // The car bus runs ~1500 frames/s; 256 is ~170 ms of slack against a
    // stalled car task, and the chip's own FIFO is behind that.
    s.mDriverReceiveFIFOSize = 256;
    // At most one diagnostic frame in flight: give the rest of the chip's RAM
    // to reception.
    s.mDriverTransmitFIFOSize = 1;
    s.mControllerTransmitFIFOSize = 1;
    if (_once) s.mControllerTransmitFIFORetransmissionAttempts = ACAN2517FDSettings::Disabled;
    s.mControllerTXQSize = 0;
    // 8-byte slots: classic frames only, and 32 of them fit the chip's 2 KB RAM
    // where 32 of the default 64-byte slots would make begin() fail.
    s.mControllerTransmitFIFOPayload = ACAN2517FDSettings::PAYLOAD_8;
    s.mControllerReceiveFIFOPayload = ACAN2517FDSettings::PAYLOAD_8;
    s.mControllerReceiveFIFOSize = 32;

    const uint32_t err = g_can.begin(s, canIsr);
    _begun = true;           // even a failed begin() may have attached and created
    ++_restarts;
    _beginErr = err;
    _anyRx = false;
    (void)nowMs;
    if (err) {
        // A half-started controller (mode timeout) would keep its ISR attached
        // and its task alive with nobody draining: stop it.
        stop();
        return false;
    }
    _live = true;
    // INT is armed on a FALLING edge only after the chip has gone listen-only.
    // A frame in between leaves INT low with no edge to come, so look now
    //; drain() keeps looking at the level.
    s_intPending = true;
    return true;
}

bool Mcp2518Source::begin()
{
    if (!_spiUp) {
        g_spi.begin(Board::PIN_CAN2_SCK, Board::PIN_CAN2_MISO, Board::PIN_CAN2_MOSI);
        _spiUp = true;
    }
    const uint32_t now = millis();
    const bool ok = start(now);
    LOGI("can2", "MCP2518FD listen-only at %uk; cs=GPIO%d int=GPIO%d%s",
                   kbps(Bus::TxGate::BITRATE), (int)Board::PIN_CAN2_CS, (int)Board::PIN_CAN2_INT,
                   ok ? "" : " - begin FAILED");
    if (!ok) {
        LOGI("can2", "begin err=0x%lX (no chip, or a 2515 board?); retrying every %u s",
                       (unsigned long)_beginErr, (unsigned)(RETRY_MS / 1000));
        _retryAtMs = now + RETRY_MS;
    }
    publish(now);
    return ok;
}

void Mcp2518Source::service(uint32_t nowMs)
{
    // Normal mode watched every ERR_CHECK_MS: the transmit error counter past
    // the warning level (96), error passive or bus off is a bus our frames
    // trouble: back to listen-only at once, and latched until clearTxFault().
    // A dead controller, too.
    if (_tx && (uint32_t)(nowMs - _txCheckAtMs) >= ERR_CHECK_MS) {
        _txCheckAtMs = nowMs;
        const uint32_t trec = _live ? g_can.errorCounters() : 0;
        const uint32_t tec = (trec >> 8) & 0xFFu;
        const bool passiveOrOff = (trec & (TREC_TXBP | TREC_TXBO)) != 0;
        if (!_live || tec >= 96 || passiveOrOff) {
            _txFault = true;
            LOGW("can2", "diagnostic read stopped: %s (tec=%u trec=0x%08lX); listen-only",
                           !_live ? "controller down" : passiveOrOff ? "error passive / bus off" : "transmit errors",
                           (unsigned)tec, (unsigned long)trec);
            _tx = _once = false;
            if (_live) start(nowMs);
        }
    }

    if (!_live && _spiUp && (int32_t)(nowMs - _retryAtMs) >= 0 && !start(nowMs))
        _retryAtMs = nowMs + RETRY_MS;

    if ((uint32_t)(nowMs - _fpsAtMs) >= 1000) {
        _fpsAtMs = nowMs;
        _fps = _fpsCount;
        _fpsCount = 0;
    }
    if ((uint32_t)(nowMs - _publishAtMs) >= PUBLISH_MS) publish(nowMs);
}

void Mcp2518Source::publish(uint32_t nowMs)
{
    static uint32_t s_readAtMs = 0;
    // The status registers, once a second, on this task (it owns the SPI).
    if (_live && (uint32_t)(nowMs - s_readAtMs) >= STATUS_READ_MS) {
        s_readAtMs = nowMs;
        _trec = g_can.errorCounters();
        _bdiag1 = g_can.diagInfos(1);
    }
    _publishAtMs = nowMs;
    Status s;
    s.live          = _live;
    s.bps           = bitrate();
    s.fps           = _fps;
    s.frames        = _frames;
    s.fdDropped     = _fdDropped;
    s.remoteDropped = _remoteDropped;
    s.intKicks      = _intKicks;
    s.maskMaxUs     = _maskMaxUs;
    if (_live) {
        s.hwOverflows = g_can.hardwareReceiveBufferOverflowCount();
        s.ringPeak    = g_can.driverReceiveBufferPeakCount();
    }
    s.trec          = _trec;
    s.tx            = _tx;
    s.txFault       = _txFault;
    s.txFrames      = _txFrames;
    s.bdiag1        = _bdiag1;
    s.restarts      = _restarts;
    s.beginErr      = _beginErr;
    _snap.publish(s);
}

size_t Mcp2518Source::drain(Frame* out, size_t max, uint32_t nowMs)
{
    if (!_live) return 0;
    // Service the chip on a flag, or on INT simply being low: the level is the
    // truth, an edge can be missed.
    if (s_intPending || digitalRead(Board::PIN_CAN2_INT) == LOW) {
        if (!s_intPending) ++_intKicks;
        s_intPending = false;
        const uint32_t t0 = micros();
        // Masks interrupts on this core while it drains the chip's FIFO into
        // the driver ring (ACAN2517FD.cpp:891-933).
        g_can.isr_poll_core();
        const uint32_t dt = micros() - t0;
        if (dt > _maskMaxUs) _maskMaxUs = dt;
    }
    size_t n = 0;
    CANFDMessage m;
    // receive() only touches SPI to re-enable the RX interrupt after the ring
    // was full; the ring itself is this task's alone now.
    while (n < max && g_can.receive(m)) {
        if (m.type != CANFDMessage::CAN_DATA) {
            // FD frames do not fit Frame; a remote frame has no payload and
            // would be passed on as stale bytes.
            if (m.type == CANFDMessage::CAN_REMOTE) ++_remoteDropped;
            else                                    ++_fdDropped;
            continue;
        }
        Frame& f = out[n++];
        f.id = m.id;
        f.extended = m.ext;
        f.len = m.len > 8 ? 8 : m.len;
        for (uint8_t i = 0; i < 8; ++i) f.data[i] = i < f.len ? m.data[i] : 0;
        f.source = Frame::SRC_VH_CAN;
    }
    _frames += (uint32_t)n;
    if (n) { _anyRx = true; _lastRxMs = nowMs; }
    _fpsCount += (uint32_t)n;
    return n;
}

IVehicleSource::Stats Mcp2518Source::stats() const
{
    Stats s;
    s.frames  = _frames;
    s.dropped = _fdDropped + _remoteDropped;
    return s;
}

// ---- the diagnostic read --------------------------------------------------------

uint32_t Mcp2518Source::errorsNow() { return _live ? g_can.errorCounters() : 0; }

bool Mcp2518Source::setTransmit(bool on, uint32_t nowMs, bool once)
{
    // The scheduler's own setTransmit(true) while one shot is on: already so.
    if (on == _tx && (!on || !once || _once)) return true;
    // Normal mode on a silent bus (the car off, or not 500k) would put error
    // frames on it: only while the bus is heard and no fault is latched.
    if (on) {
        const Bus::TxGate::Why why = Bus::TxGate::check(_live, _txFault, _anyRx, _lastRxMs, nowMs);
        if (why != Bus::TxGate::Why::Ok) {
            LOGD("can2", "normal mode refused: %s", Bus::TxGate::whyName(why));
            return false;
        }
    }
    _tx = on;
    _once = on && once;
    const bool ok = start(nowMs);
    _txCheckAtMs = nowMs;
    LOGI("can2", "%s at %uk%s", !on ? "back to listen-only" : _once ? "normal mode (fog test, each frame once)" : "normal mode (diagnostic read)",
                   kbps(Bus::TxGate::BITRATE), ok ? "" : " - begin FAILED");
    if (!ok) {
        _tx = _once = false;
        start(nowMs);
        _retryAtMs = nowMs + RETRY_MS;
        return false;
    }
    return true;
}

bool Mcp2518Source::send(uint32_t id, const uint8_t* data, uint8_t len)
{
    if (!_tx || !_live || !data || len > 8 || id > 0x7FF) return false;
    CANFDMessage m;
    m.id = id;
    m.ext = false;
    m.type = CANFDMessage::CAN_DATA;
    m.len = len;
    memcpy(m.data, data, len);
    if (!g_can.tryToSend(m)) return false;
    ++_txFrames;
    return true;
}
#endif
