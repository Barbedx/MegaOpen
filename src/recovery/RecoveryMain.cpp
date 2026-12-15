// The recovery image's start and loop (Recovery.h). Built only by
// env:recovery, from its own small source set (platformio.ini).
#include <Arduino.h>
#include <Preferences.h>
#include <WiFi.h>
#include <esp_image_format.h>
#include <esp_ota_ops.h>
#include <esp_partition.h>
#include <esp_system.h>
#include <freertos/semphr.h>
#include <stdarg.h>
#include "Recovery.h"
#include "OtaFlash.h"
#include "../Version.h"
#include "../boot/RecoveryMark.h"
#include "../cfg/Secrets.h"
#include "../rings/LastWords.h"
#include "../utils/Log.h"
#include "../utils/LogBus.h"

namespace Rec
{
    namespace
    {
        Facts             s_facts;
        // The main image's last words (src/app/Rings.cpp s_rtc) sit at the
        // start of RTC no-init RAM. Reserved here at the same place, so this
        // image's own no-init (the IDF's s_rtc_last_ticks, which otherwise
        // lands there) does not overwrite their header: the main image boots
        // after an OTA from here with its crash's last words still valid and
        // sends them (LAST_WORDS). This image sends none (HELLO `lw` 0).
        // After them, in the same object (so the order is fixed), the note of
        // this image's last watchdog restart (noteRestart).
        struct RestartNote {
            static constexpr uint32_t MAGIC = 0x52574454;   // "RWDT"
            uint32_t magic, check;
            char     text[80];
            uint32_t sum() const { uint32_t h = 2166136261u; for (char c : text) h = (h ^ (uint8_t)c) * 16777619u; return h; }
        };
        struct Rtc {
            ::Rings::LastWords main;
            RestartNote        note;
        };
        RTC_NOINIT_ATTR Rtc s_rtc;
        ::Rings::LastWords& s_mainWords = s_rtc.main;
        char s_lastRestart[sizeof(RestartNote::text)] = "";
        bool              s_mainChecked = false;   // the start's check
        OtaFlash*         s_flash = nullptr;
        Boot::OtaSession* s_ota = nullptr;
        SemaphoreHandle_t s_lock = nullptr;
        volatile int      s_restart = -1;          // Restart, -1 none
        volatile uint32_t s_restartAt = 0;

        bool verifyMain()
        {
            const esp_partition_t* p =
                esp_partition_find_first(ESP_PARTITION_TYPE_APP, ESP_PARTITION_SUBTYPE_APP_OTA_0, nullptr);
            if (!p) return false;
            const esp_partition_pos_t pos = {p->address, p->size};
            esp_image_metadata_t md;
            return esp_image_verify(ESP_IMAGE_VERIFY_SILENT, &pos, &md) == ESP_OK;
        }

        // Clears the mark and boots ota_0. False when ota_0 cannot be set.
        bool toMain()
        {
            Boot::Mark::write(Boot::Why::None);
            const esp_partition_t* p =
                esp_partition_find_first(ESP_PARTITION_TYPE_APP, ESP_PARTITION_SUBTYPE_APP_OTA_0, nullptr);
            return p && esp_ota_set_boot_partition(p) == ESP_OK;
        }

        uint32_t countBoot()
        {
            Preferences p;
            if (!p.begin("sys", false)) return 0;
            const uint32_t n = p.getUInt("boots", 0) + 1;
            p.putUInt("boots", n);
            p.end();
            return n;
        }

        void apName(char* out, size_t cap, char* pass, size_t pcap)
        {
            // The AP name and password the main image stores (Settings apName/apPass),
            // read only; the defaults when it never stored them.
            char name[33] = "MegaOpen";
            snprintf(pass, pcap, "%s", MO_AP_PASS);
            Preferences p;
            if (p.begin("megaopen", true)) {
                if (p.isKey("apName")) p.getString("apName", name, sizeof(name));
                if (p.isKey("apPass")) p.getString("apPass", pass, pcap);
                p.end();
            }
            snprintf(out, cap, "%s-%04X", name, (unsigned)(ESP.getEfuseMac() & 0xFFFF));
        }

        void serialSink(const char* line, int len, uint32_t)
        {
            Serial.write((const uint8_t*)line, (size_t)len);
            Serial.write('\n');
        }
    }

    const Facts& facts() { return s_facts; }

    bool mainValid() { return s_mainChecked && !(s_flash && s_flash->touched()); }

    Locked::Locked() { xSemaphoreTake(s_lock, portMAX_DELAY); }
    Locked::~Locked() { xSemaphoreGive(s_lock); }
    Boot::OtaSession& Locked::ota() { return *s_ota; }

    void restartSoon(Restart r)
    {
        s_restartAt = millis() + RESTART_MS;
        s_restart = (int)r;
    }

    bool restartPending() { return s_restart >= 0; }

    void noteRestart(const char* fmt, ...)
    {
        RestartNote& n = s_rtc.note;
        memset(n.text, 0, sizeof(n.text));
        va_list ap;
        va_start(ap, fmt);
        vsnprintf(n.text, sizeof(n.text), fmt, ap);
        va_end(ap);
        n.check = n.sum();
        n.magic = RestartNote::MAGIC;
    }

    const char* lastRestart() { return s_lastRestart; }

    size_t statusJson(char* out, size_t cap)
    {
        uint32_t written = 0, size = 0;
        bool open = false;
        {
            Locked l;
            open = l.ota().open();
            written = l.ota().written();
            size = l.ota().size();
        }
        const int n = snprintf(out, cap,
            "{\"image\":\"recovery\",\"why\":\"%s\",\"main\":%s,\"fw\":\"" MEGAOPEN_VERSION "\",\"build\":\"%s\","
            "\"boot\":%lu,\"reset\":\"%s\",\"wdt\":\"%s\",\"ota\":{\"open\":%s,\"written\":%lu,\"size\":%lu}}",
            Boot::whyName(s_facts.why), mainValid() ? "true" : "false", MegaOpen::buildId(),
            (unsigned long)s_facts.boot, Boot::resetName(s_facts.reset), s_lastRestart, open ? "true" : "false",
            (unsigned long)written, (unsigned long)size);
        return n < 0 ? 0 : ((size_t)n < cap ? (size_t)n : cap - 1);
    }
}

void setup()
{
    using namespace Rec;
    s_lock = xSemaphoreCreateMutex();
    Serial.begin(115200);
    Serial.setTxTimeoutMs(0);   // nothing may wait on a console nobody reads
    LogBus::addSink(serialSink);
    LogBus::startTask(1, 0, 4096);

    s_facts.reset = (int)esp_reset_reason();
    const Boot::Why stored = Boot::Mark::read();
    s_mainChecked = verifyMain();
    const Boot::RecoveryStart st =
        Boot::onRecoveryStart(stored, Boot::sortReset(s_facts.reset), s_mainChecked);
    if (st.toMain && toMain()) {
        // Entered by hand, and this is a power-on: the main image again.
        esp_restart();
    }
    s_facts.why = st.why;
    s_facts.boot = countBoot();
    MegaOpen::setBootNo(s_facts.boot);

    static OtaFlash flash;
    static Boot::OtaSession ota(flash);
    s_flash = &flash;
    s_ota = &ota;

    char pass[65];
    apName(s_facts.ssid, sizeof(s_facts.ssid), pass, sizeof(pass));
    LOGW("boot", "RECOVERY image " MEGAOPEN_VERSION " (%s), why=%s reset=%s boots=%lu main=%s",
         MegaOpen::buildId(), Boot::whyName(st.why), Boot::resetName(s_facts.reset),
         (unsigned long)s_facts.boot, s_mainChecked ? "valid" : "none");
    {
        RestartNote& n = s_rtc.note;
        // Only a recovery restart leaves it: main's own RTC data may lie here
        // after a main boot, hence the sum. Read once, then gone.
        if (n.magic == RestartNote::MAGIC && n.check == n.sum() && s_facts.reset != ESP_RST_POWERON) {
            n.text[sizeof(n.text) - 1] = 0;
            memcpy(s_lastRestart, n.text, sizeof(s_lastRestart));
            for (char& c : s_lastRestart) if (c == '"' || c == '\\') c = '\'';
            LOGW("wdt", "the last restart: %s", s_lastRestart);
        }
        n.magic = 0;
    }
    LOGI("boot", "the main image's last words: %u B kept for its next boot",
         s_mainWords.valid() ? (unsigned)s_mainWords.used : 0u);

    linkBegin();
    WiFi.persistent(false);
    WiFi.mode(WIFI_AP);
    const bool apUp = WiFi.softAP(s_facts.ssid, pass);
    LOGI("wifi", "AP \"%s\" at http://%s/%s", s_facts.ssid, WiFi.softAPIP().toString().c_str(),
         apUp ? "" : " (did not start)");
    webBegin();
    watchBegin(apUp);
}

void loop()
{
    using namespace Rec;
    const uint32_t now = millis();
    linkPass(now);
    watchPass(now);
    if (s_restart >= 0 && (int32_t)(now - s_restartAt) >= 0) {
        const bool main = s_restart == (int)Restart::Main;
        LOGW("boot", "restarting %s", main ? "into the main image" : "the recovery image");
        LogBus::flushAndWait(200);
        if (main && !toMain()) {
            LOGW("boot", "ota_0 cannot be set to boot: staying");
            s_restart = -1;
            return;
        }
        esp_restart();
    }
}
