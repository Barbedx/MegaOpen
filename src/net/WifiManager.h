#pragma once
#include <Arduino.h>
#include <atomic>
#include "../cfg/Config.h"

// STA if credentials exist and associate within the timeout, otherwise an AP,
// so the module is always reachable from a phone.
//
// NOTHING HERE WAITS. begin() and loop() run on the loop task, which also owns
// the panel and the keys: the old 15 s boot wait and the 8 s retry every minute
// froze both, dropped the panel's session and delivered keys seconds late. A
// connection is now a phase that loop() polls (Scanning -> Joining -> Idle).
class WifiManager {
public:
    void begin(Cfg::Config& cfg);
    void loop(uint32_t nowMs);

    bool isSta() const { return _sta; }
    // Settings › «WiFi off on USB» (wifiAuto): WiFi stops once the app has been
    // on the USB link for OFF_AFTER_MS, and comes back ON_AFTER_MS after it is
    // gone, so the board is never out of reach (docs/design/usb-link.md).
    // `alive` is AppLink::usbNet, asked on every pass (BLE never turns WiFi off).
    void setLinkAlive(bool (*alive)()) { _linkAlive = alive; }
    // A link that is "connected" and carries nothing (the head unit's hotspot
    // after its own uplink dropped, a router that lost the lease): `noAnswer`
    // is LogPush::wifiNoAnswer. After DEAD_AFTER of them in a row it leaves and
    // rejoins the network, then waits twice as long before the next try
    // (DEAD_WAIT_MS up to DEAD_WAIT_MAX_MS), so a hotspot that simply has no
    // internet (the garage) costs a few seconds an hour, not a reconnect loop.
    void setUplinkProbe(uint32_t (*noAnswer)()) { _noAnswer = noAnswer; }
    bool off() const { return _off; }
    // Any task (the panel menu): scan and join the saved networks now, instead
    // of waiting for the AP retry. The head unit's hotspot is dual-band and
    // moves to 5 GHz once a phone joins it first; the board (2.4 GHz only) has
    // to get in while it is still on 2.4, or after it was switched back.
    // Ignored while STA is up, a join is running, or WiFi is off for USB.
    void joinNow() { _joinReq.store(true, std::memory_order_release); }
    // joinNow() asked and not yet taken by loop().
    bool joinPending() const { return _joinReq.load(std::memory_order_acquire); }
    // A boot join, scan or AP retry in progress; neither STA nor AP is settled.
    bool connecting() const { return _phase != Phase::Idle; }
    bool sleeping() const { return _sleepOn; }
    String ip() const;
    // AP name is derived from the MAC; set in begin(), never changed after.
    const String& apSsid() const { return _apSsid; }
    // e.g. "megaopen.local"; a copy, for any task (net_svc rewrites the name).
    String mdnsHost() const;

    // Second network (the head unit's hotspot), NVS namespace "net2".
    // Applied at the next boot or AP retry. Called on httpd: it persists and
    // stages; loop() (net_svc) takes the staged pair into the Strings it uses.
    // An empty pass keeps the stored one for the same ssid.
    void setNet2(const String& ssid, String pass);
    // Copies, safe from any task: snapshots net_svc refreshes under a lock,
    // never the Strings it reassigns.
    String net2Ssid() const;
    String curSsid() const;

    // Bracket a scan: the station interface only exists between these.
    void scanBegin();
    void scanEnd();

    // Improv (src/net/ImprovSerial.cpp), net_svc only, like loop(): join this
    // network now, no reboot. Joined: it becomes the first network and is
    // saved (under tryLock, next passes until the lock is free). Failed: the
    // old first network comes back and nothing is saved.
    enum class Prov : uint8_t { None, Pending, Joined, Failed };
    void provision(const char* ssid, const char* pass, uint32_t nowMs);
    Prov provResult() const { return _prov; }

private:
    static constexpr uint32_t CONNECT_TIMEOUT_MS = 15000;  // boot: then the AP comes up
    static constexpr uint32_t RETRY_JOIN_MS = 8000;        // a retry from AP mode
    static constexpr uint32_t SCAN_TIMEOUT_MS = 6000;
    static constexpr uint32_t RETRY_MS = 15000;   // periodic STA retry while in AP (was 60 s: a dual-band hotspot is lost to 5 GHz in that time)
    // STA down this long (drove away from home): bring the AP back, so the board
    // is reachable in the car again; the AP retry rejoins whichever net is near.
    static constexpr uint32_t STA_LOST_TO_AP_MS = 30000;

    static constexpr uint32_t OFF_AFTER_MS = 10000;   // the app this long on USB: WiFi off
    static constexpr uint32_t ON_AFTER_MS  = 10000;   // the app this long gone: WiFi back (its USB blips are ~1 s)

    static constexpr uint32_t DEAD_AFTER       = 3;                 // PUTs in a row with no answer
    static constexpr uint32_t DEAD_WAIT_MS     = 5UL * 60 * 1000;   // after the first rejoin
    static constexpr uint32_t DEAD_WAIT_MAX_MS = 60UL * 60 * 1000;
    // Connected STA: rejoin when the uplink is dead (setUplinkProbe).
    void deadLink(uint32_t nowMs);

    enum class Phase : uint8_t { Idle, Scanning, Joining };
    void start(uint32_t nowMs);   // STA (or a scan of two) if there are networks, else AP
    // The policy above; true while WiFi is off and loop() has nothing to do.
    bool linkPolicy(uint32_t nowMs);
    void startJoin(uint32_t nowMs, uint32_t timeoutMs);
    void pickFromScan(int n);

    bool sleepRequired() const;   // BT on => modem sleep is mandatory
    void applySleep();
    void startAp();
    // Binds mDNS to the interface up now; idempotent, call on every transition.
    void startMdns();

    void useNet(uint8_t i);
    void snap(char* dst, const String& src);   // under _snapMux

    Cfg::Config* _cfg = nullptr;
    // net_svc's own (and setup()'s, before net_svc starts). The first network
    // and the AP password are boot copies of cfg: see begin().
    String   _ssid1, _pass1, _apPass;
    bool     _btOn = false;
    String   _ssid2, _pass2;
    String   _curSsid, _curPass;
    // What other tasks may read, and what httpd hands over.
    mutable portMUX_TYPE _snapMux = portMUX_INITIALIZER_UNLOCKED;
    char     _curSnap[33] = {0};
    char     _ssid2Snap[33] = {0};
    char     _stSsid2[33] = {0};
    char     _stPass2[65] = {0};
    volatile bool _stDirty = false;
    uint8_t  _retryIdx = 0;
    String   _apSsid;
    char     _mdns[48] = {0};   // under _snapMux: the ui task reads it (the address row)
    void     setMdns(const char* name);
    bool     _sta = false;
    bool     _mdnsUp = false;
    bool     _sleepOn = false;
    uint32_t _bootMs = 0;
    uint32_t _lastRetry = 0;
    Phase    _phase = Phase::Idle;
    uint32_t _deadline = 0;
    uint32_t _staDownAt = 0;     // 0 = STA up (or not in STA)
    bool   (*_linkAlive)() = nullptr;
    bool     _off = false;
    std::atomic<bool> _joinReq{false};   // joinNow(), taken by loop()
    uint32_t _linkSince = 0;     // the app on USB since; 0 = not
    uint32_t _linkGoneAt = 0;    // the app gone since; 0 = there
    uint32_t (*_noAnswer)() = nullptr;
    uint32_t _deadBase = 0;      // the probe's count at the last rejoin
    uint32_t _deadAt = 0;        // millis() of the last rejoin, 0 none
    uint32_t _deadWait = 0;      // 0: the next rejoin needs no wait
    Prov     _prov = Prov::None;
    bool     _provSave = false;  // joined: write _ssid1/_pass1 into cfg
    String   _provOld1, _provOldPass1;   // to restore when the join fails
};
