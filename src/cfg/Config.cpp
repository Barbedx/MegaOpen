#include "../utils/LogBus.h"
#include "Config.h"
#include "Migrations.h"
#include <nvs.h>

namespace Cfg
{
    static constexpr const char* NS = "megaopen";

    namespace
    {
        // NVS as the migrations see it (cfg/Migrations.h).
        struct NvsStore : Migrations::Store {
            Preferences& p;
            explicit NvsStore(Preferences& pr) : p(pr) {}
            bool    has(const char* k) override                { return p.isKey(k); }
            bool    getBool(const char* k, bool d) override    { return p.getBool(k, d); }
            uint8_t getU8(const char* k, uint8_t d) override   { return p.isKey(k) ? p.getUChar(k, d) : d; }
            uint16_t getU16(const char* k, uint16_t d) override { return p.isKey(k) ? p.getUShort(k, d) : d; }
            void    getStr(const char* k, char* out, size_t cap) override
            {
                if (!cap) return;
                out[0] = 0;
                if (p.isKey(k)) p.getString(k, out, cap);
            }
            bool    putU8(const char* k, uint8_t v) override        { return p.putUChar(k, v) != 0; }
            bool    putBool(const char* k, bool v) override         { return p.putBool(k, v) != 0; }
            bool    putStr(const char* k, const char* v) override   { return p.putString(k, v) != 0; }
            void    remove(const char* k) override                  { p.remove(k); }
        };
    }

    namespace
    {
        // The settings that are one NVS key each: the key, the field. Load and
        // save both walk this table; the default is the field's own (Settings.h),
        // so a setting is its field there, this line and its registry row.
        // The ones with more to them (the WiFi seed, the gears, the timing,
        // the clamped enums, the car rows by name) are written out below.
        void get(Preferences& p, const char* k, bool& v, bool d)         { v = p.isKey(k) ? p.getBool(k, d) : d; }
        void get(Preferences& p, const char* k, uint8_t& v, uint8_t d)   { v = p.isKey(k) ? p.getUChar(k, d) : d; }
        void get(Preferences& p, const char* k, uint16_t& v, uint16_t d) { v = p.isKey(k) ? p.getUShort(k, d) : d; }
        void get(Preferences& p, const char* k, uint32_t& v, uint32_t d) { v = p.isKey(k) ? p.getULong(k, d) : d; }
        template <size_t N> void get(Preferences& p, const char* k, Text<N>& v, const Text<N>& d)
        {
            if (p.isKey(k)) v = p.getString(k, d.c_str()); else v = d;
        }
        void put(Preferences& p, const char* k, bool v)     { p.putBool(k, v); }
        void put(Preferences& p, const char* k, uint8_t v)  { p.putUChar(k, v); }
        void put(Preferences& p, const char* k, uint16_t v) { p.putUShort(k, v); }
        void put(Preferences& p, const char* k, uint32_t v) { p.putULong(k, v); }
        template <size_t N> void put(Preferences& p, const char* k, const Text<N>& v) { p.putString(k, v.c_str()); }

        struct Field {
            const char* key;
            void (*load)(Preferences&, const char*, Settings&);
            void (*save)(Preferences&, const char*, const Settings&);
        };
        // One copy of the defaults for every field: a `static const Settings`
        // inside each field's lambda was one more ~600-byte Settings in DRAM
        // per field (~30 kB; env:direct stopped linking at one more field).
        const Settings& defaults()
        {
            static const Settings d;
            return d;
        }
        template <auto M> Field field(const char* key)
        {
            return {key,
                    [](Preferences& p, const char* k, Settings& s) { get(p, k, s.*M, defaults().*M); },
                    [](Preferences& p, const char* k, const Settings& s) { put(p, k, s.*M); }};
        }

        const Field FIELDS[] = {
            field<&Settings::mdnsName>("mdns"),
            field<&Settings::mdnsOn>("mdnsOn"),
            field<&Settings::wifiAuto>("wifiAuto"),
            field<&Settings::logLevel>("logLv"),
            field<&Settings::logTags>("logTags"),
            field<&Settings::logWeb>("logWeb"),
            field<&Settings::logFlash>("logFlash"),
            field<&Settings::logPush>("logPush"),
            field<&Settings::logSerial>("logSer"),
            field<&Settings::logStatus>("logStat"),
            field<&Settings::apName>("apName"),
            field<&Settings::apPass>("apPass"),
            field<&Settings::encInverted>("encInv"),
            field<&Settings::displayType>("dispType"),
            field<&Settings::panelRole>("panelRole"),
            field<&Settings::bleMode>("bleMode"),
            field<&Settings::huProtocol>("huProto"),
            field<&Settings::radioCode>("radioCode"),
            field<&Settings::autoTime>("autoTime"),
            field<&Settings::ancsPopup>("ancsPop"),
            field<&Settings::mediaLayout>("medLay"),
            field<&Settings::mediaStyle>("medSty"),
            field<&Settings::mediaPane>("medPane"),
            field<&Settings::paneSpeed>("paneSpd"),
            field<&Settings::menuRowEdit>("menuRow"),
            field<&Settings::boxPicOnly>("boxPic"),
            field<&Settings::trackSplashMs>("splashMs"),
            field<&Settings::paneCycleS>("paneCyc"),
            field<&Settings::mediaSource>("medSrc"),
            field<&Settings::huTitleFirst>("huTtlFst"),
            field<&Settings::keyPopup>("keyPop"),
            field<&Settings::keyPopupMs>("keyPopMs"),
            field<&Settings::ledHuSleepS>("ledHuSleep"),
            field<&Settings::huBright>("huBr"),
            field<&Settings::huBrightGain>("huBrGain"),
            field<&Settings::huBrightMin>("huBrMin"),
            field<&Settings::huBrightMax>("huBrMax"),
            field<&Settings::routeUart>("rtUart"),
            field<&Settings::routeAms>("rtAms"),
            field<&Settings::routeHid>("rtHid"),
            field<&Settings::routeRes>("rtRes"),
            field<&Settings::routeUsb>("rtUsb"),
            field<&Settings::uartEnabled>("uartEn"),
            field<&Settings::uartBaud>("baud"),
            field<&Settings::pulseMs>("pulse"),
            field<&Settings::resEnabled>("resEn"),
            field<&Settings::can2Bitrate>("can2Bps"),
            field<&Settings::can2Detected>("can2Det"),
        };
    }

    void Config::begin()
    {
        _p.begin(NS, false);
        // What older firmware stored, rewritten into today's keys first:
        // everything below reads only those (cfg/Migrations.h).
        {
            NvsStore st(_p);
            // The config sync's namespace (net/CfgSync.h): a step may move its keys.
            Preferences sp;
            const bool spOk = sp.begin("cfgsync", false);
            NvsStore sync(sp);
            _ver = Migrations::run(st, sync, _verWas, _carry);
            if (spOk) sp.end();
        }

        // Read first, seed afterwards. The seed calls save(), which writes every
        // field; run before the reads it would blank values already in a
        // namespace without a `seeded` key (AffaDisplay's examples share the
        // `megaopen` namespace and the `ssid`/`pass` keys).
        for (const Field& f : FIELDS) f.load(_p, f.key, _s);
        _s.ssid  = _p.getString("ssid", "");
        _s.pass   = _p.getString("pass", "");
        if (!_s.ssid.length()) { _s.ssid = MO_WIFI_SSID; _s.pass = MO_WIFI_PASS; }

        {
            // The defaults are the struct's own (Settings.h, KeyDebouncer::Params).
            const Settings& d = defaults();
            static const char* const key[6] = {"g1", "g2", "g3", "g4", "g5", "g6"};
            for (int i = 0; i < 6; ++i) get(_p, key[i], _s.gearRatio[i], d.gearRatio[i]);
            get(_p, "dbMs",  _s.timing.debounceMs,     d.timing.debounceMs);
            get(_p, "fdbMs", _s.timing.fastDebounceMs, d.timing.fastDebounceMs);
            get(_p, "lngMs", _s.timing.longMs,         d.timing.longMs);
            get(_p, "repMs", _s.timing.repeatMs,       d.timing.repeatMs);
            get(_p, "rep",   _s.timing.repeatEnabled,  d.timing.repeatEnabled);
        }

        {
            // isKey first: an absent key costs an IDF error line per boot.
            // 1.12.16's two switches become this in Migrations::toV8.
            const uint8_t v = _p.isKey("scrMode") ? _p.getUChar("scrMode", 0) : 0;
            _s.screenMode = v < (uint8_t)ScreenMode::_Count ? v : 0;
        }
        {
            // By NAME ("carSigN<i>", "" = an empty row): a user signal's id is
            // known only once its formula is (resolveCarSigs). Absent: the
            // default row.
            static const char* const kName[3] = {"carSigN0", "carSigN1", "carSigN2"};
            for (uint8_t i = 0; i < 3; ++i) {
                if (_p.isKey(kName[i])) {
                    _carSigName[i] = _p.getString(kName[i], "");
                } else {
                    const uint8_t s = _s.carSig[i];
                    _carSigName[i] = s < Vehicle::SIG_COUNT ? Vehicle::meta(s).name : "";
                }
            }
            resolveCarSigs();
        }
        {
            const uint8_t v = _p.isKey("carPre") ? _p.getUChar("carPre", 0) : 0;
            _s.carPreset = v < (uint8_t)CarPreset::_Count ? v : 0;
        }

        // isKey first: an absent key costs an IDF error line per boot.
        {
            const uint8_t v = _p.isKey("splMode") ? _p.getUChar("splMode", 1) : 1;
            _s.splashMode = v < (uint8_t)SplashMode::_Count ? v : 1;
        }
        {
            const uint8_t l = _p.isKey("paneLine") ? _p.getUChar("paneLine", 1) : 1;
            _s.paneLine = l < (uint8_t)PaneLine::_Count ? l : 1;
            const uint8_t v = _p.isKey("paneVal") ? _p.getUChar("paneVal", 1) : 1;
            _s.paneValue = v < (uint8_t)PaneValue::_Count ? v : 1;
        }

        // Seed: every absent key makes the IDF print an error line at boot.
        // Everything above is stored or default, so this contradicts nothing.
        if (!_p.isKey("seeded")) {
            save();
            _p.putBool("seeded", true);
        }
    }

    void Config::save()
    {
        Guard g(*this);
        for (const Field& f : FIELDS) f.save(_p, f.key, _s);
        _p.putString("ssid", _s.ssid.c_str());
        _p.putString("pass", _s.pass.c_str());

        {
            static const char* const key[6] = {"g1", "g2", "g3", "g4", "g5", "g6"};
            for (int i = 0; i < 6; ++i) _p.putUShort(key[i], _s.gearRatio[i]);
        }

        _p.putUShort("dbMs",  _s.timing.debounceMs);
        _p.putUShort("fdbMs", _s.timing.fastDebounceMs);
        _p.putUShort("lngMs", _s.timing.longMs);
        _p.putUShort("repMs", _s.timing.repeatMs);
        _p.putBool  ("rep",   _s.timing.repeatEnabled);

        _p.putUChar ("scrMode",  _s.screenMode);
        {
            static const char* const kName[3] = {"carSigN0", "carSigN1", "carSigN2"};
            for (uint8_t i = 0; i < 3; ++i) {
                const uint8_t s = _s.carSig[i];
                // A row whose signal is not there now (a user signal not yet
                // defined at boot) keeps the name it was saved with.
                if (s < Vehicle::SIG_COUNT && Vehicle::exists(s)) _carSigName[i] = Vehicle::meta(s).name;
                else if (s >= Vehicle::SIG_COUNT && !_carSigPending[i]) _carSigName[i] = "";
                _p.putString(kName[i], _carSigName[i].c_str());
            }
        }
        _p.putUChar ("carPre",   _s.carPreset);

        _p.putUChar ("splMode",  _s.splashMode);
        _p.putUChar ("paneLine", _s.paneLine);
        _p.putUChar ("paneVal",  _s.paneValue);

        _gen.fetch_add(1, std::memory_order_release);
    }

    bool Config::trySnapshot(Settings& out)
    {
        if (!tryLock()) return false;
        out = _s;
        unlock();
        return true;
    }

    void Config::saveCan2Detected(uint32_t bps)
    {
        // No lock: one aligned word, and net_svc must not wait behind a web
        // request. A save() racing it stores the old or the new rate.
        _s.can2Detected = bps;
        _p.putULong("can2Det", bps);
    }

    void Config::saveKeyMap(const Keys::KeyMap& m)
    {
        uint8_t blob[Keys::KeyMap::BLOB_SIZE];
        m.toBlob(blob);
        _p.putBytes("keymap", blob, sizeof(blob));
    }

    void Config::loadKeyMap(Keys::KeyMap& m)
    {
        uint8_t blob[Keys::KeyMap::BLOB_SIZE];
        size_t n = _p.getBytes("keymap", blob, sizeof(blob));
        if (n != sizeof(blob) || !m.fromBlob(blob, sizeof(blob))) m.loadDefaults();
    }

#if FEATURE_DISPLAY_CAN
    void Config::saveAffaMap(const Keys::AffaMap& m)
    {
        uint8_t blob[Keys::AffaMap::BLOB_SIZE];
        m.toBlob(blob);
        _p.putBytes("affamap", blob, sizeof(blob));
    }

    void Config::loadAffaMap(Keys::AffaMap& m)
    {
        uint8_t blob[Keys::AffaMap::BLOB_SIZE];
        size_t n = _p.getBytes("affamap", blob, sizeof(blob));
        if (n != sizeof(blob) || !m.fromBlob(blob, sizeof(blob))) m.loadDefaults();
    }

    bool Config::savePaneBits(const uint8_t* b, size_t n)
    {
        return _p.putBytes("paneBits", b, n) == n;
    }

    bool Config::loadPaneBits(uint8_t* b, size_t n)
    {
        // isKey first: getBytes on an absent key prints an IDF error per boot.
        if (!_p.isKey("paneBits") || _p.getBytesLength("paneBits") != n) return false;
        return _p.getBytes("paneBits", b, n) == n;
    }
#endif

    void Config::resolveCarSigs()
    {
        for (uint8_t i = 0; i < 3; ++i) {
            const uint8_t s = _carSigName[i].length() ? Vehicle::sigByName(_carSigName[i].c_str()) : Vehicle::SIG_COUNT;
            _s.carSig[i] = s;
            // Named, but not (yet) a signal: a user signal whose formula
            // comes later. Kept by name until then.
            _carSigPending[i] = _carSigName[i].length() && s >= Vehicle::SIG_COUNT;
        }
    }

    void Config::saveTuning(const Canbox::Protocol& p, const void* t)
    {
        uint8_t blob[64];
        const uint8_t n = p.tuningBlobSize();
        if (n > sizeof(blob)) return;
        p.tuningToBlob(t, blob);
        _p.putBytes(p.tuningKey(), blob, n);
    }

    void Config::loadTuning(const Canbox::Protocol& p, void* t)
    {
        uint8_t blob[64];
        // isKey first: getBytes on an absent key prints an IDF error per boot.
        if (!_p.isKey(p.tuningKey())) return;
        // As long as it was written: an older layout may be shorter, and
        // the protocol decides what it reads. Unknown layout: the defaults stay.
        const size_t n = _p.getBytesLength(p.tuningKey());
        if (n && n <= sizeof(blob) && _p.getBytes(p.tuningKey(), blob, n) == n)
            p.tuningFromBlob(t, blob, (uint8_t)n);
    }

    int Config::nvsFreeEntries()
    {
        nvs_stats_t st;
        return nvs_get_stats(nullptr, &st) == ESP_OK ? (int)st.free_entries : -1;
    }

#if FEATURE_RESISTIVE_KEYS
    void Config::saveResMap(const Sinks::ResistiveMap& m)
    {
        uint8_t blob[Sinks::ResistiveMap::BLOB_SIZE];
        m.toBlob(blob);
        _p.putBytes("resmap", blob, sizeof(blob));
    }

    void Config::loadResMap(Sinks::ResistiveMap& m)
    {
        uint8_t blob[Sinks::ResistiveMap::BLOB_SIZE];
        size_t n = _p.getBytes("resmap", blob, sizeof(blob));
        // Defaults (every rung unassigned) on any doubt.
        if (n != sizeof(blob) || !m.fromBlob(blob, sizeof(blob))) m.loadDefaults();
    }
#endif

#if FEATURE_KNOBS
    void Config::saveKnobs(const Knobs::Config& k)
    {
        uint8_t blob[Knobs::Config::BLOB_SIZE];
        k.toBlob(blob);
        _p.putBytes("knobs", blob, sizeof(blob));
    }

    void Config::loadKnobs(Knobs::Config& k)
    {
        uint8_t blob[Knobs::Config::BLOB_SIZE];
        // isKey first: getBytes on an absent key prints an IDF error per boot.
        const size_t n = _p.isKey("knobs") ? _p.getBytes("knobs", blob, sizeof(blob)) : 0;
        // Defaults (everything off) on any doubt. The length goes to
        // fromBlob(): a v3 blob is shorter than v4 and still valid.
        if (!n || n > sizeof(blob) || !k.fromBlob(blob, (uint8_t)n)) k = Knobs::Config{};
    }
#endif

    void Config::factoryReset()
    {
        Guard g(*this);
        _p.clear();
        _s = Settings{};
        _gen.fetch_add(1, std::memory_order_release);
    }
}
