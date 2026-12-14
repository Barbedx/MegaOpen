#include "BootGuard.h"
#include <Arduino.h>
#include <driver/gpio.h>
#include <driver/i2c.h>
#include <esp_attr.h>
#include <esp_ota_ops.h>
#include <esp_system.h>
#include "../utils/Log.h"
#include "../utils/LogBus.h"
#include "../board/BoardProfile.h"

namespace App
{
    namespace BootGuard
    {
        namespace
        {
            namespace G = ::BootGuard;

            // Survives a panic, a watchdog and esp_restart(); garbage after a
            // power-up (G::valid() says so).
            RTC_NOINIT_ATTR G::Mem s_mem;

            G::Verdict s_v;
            bool s_stable = false;
            esp_reset_reason_t s_reason = ESP_RST_UNKNOWN;

            G::Reset sort(esp_reset_reason_t r)
            {
                switch (r) {
                    case ESP_RST_PANIC:
                    case ESP_RST_INT_WDT:
                    case ESP_RST_TASK_WDT:
                    case ESP_RST_WDT:      return G::Reset::Crash;
                    case ESP_RST_POWERON:
                    case ESP_RST_UNKNOWN:  return G::Reset::PowerOn;
                    default:               return G::Reset::Other;
                }
            }

            // The right knob's button, read once. On the T-2CAN it is a bit of
            // the PCF8574 on QWIIC 2 (BoardProfile.h): the IDF driver is
            // installed for these few reads and removed, so the knob task's
            // Wire.begin() later finds the port free. Every transfer is
            // bounded; no expander costs ~2 ms.
            constexpr i2c_port_t I2C_PORT = I2C_NUM_0;
            constexpr TickType_t I2C_WAIT = 2;

            bool i2cUp()
            {
                i2c_config_t c = {};
                c.mode = I2C_MODE_MASTER;
                c.sda_io_num = Board::PIN_I2C_SDA;
                c.scl_io_num = Board::PIN_I2C_SCL;
                c.sda_pullup_en = GPIO_PULLUP_ENABLE;
                c.scl_pullup_en = GPIO_PULLUP_ENABLE;
                c.master.clk_speed = 100000;
                return i2c_param_config(I2C_PORT, &c) == ESP_OK &&
                       i2c_driver_install(I2C_PORT, I2C_MODE_MASTER, 0, 0, 0) == ESP_OK;
            }

            // 0 when nothing answers on 0x20-0x27 / 0x38-0x3F.
            uint8_t findExpander()
            {
                for (uint8_t i = 0; i < 16; ++i) {
                    const uint8_t a = (uint8_t)((i < 8 ? 0x20 : 0x30) + i);
                    uint8_t b;
                    const esp_err_t e = i2c_master_read_from_device(I2C_PORT, a, &b, 1, I2C_WAIT);
                    if (e == ESP_OK) return a;
                    if (e == ESP_ERR_TIMEOUT) return 0;   // the bus is stuck: every address would wait
                }
                return 0;
            }

            bool knobHeld()
            {
                bool low[G::KEY_SAMPLES] = {};
                uint8_t n = 0;
                if (Board::KNOBS_I2C) {
                    if (!i2cUp()) return false;
                    const uint8_t addr = findExpander();
                    for (; addr && n < G::KEY_SAMPLES; ++n) {
                        if (n) vTaskDelay(pdMS_TO_TICKS(G::KEY_GAP_MS));
                        uint8_t b;
                        if (i2c_master_read_from_device(I2C_PORT, addr, &b, 1, I2C_WAIT) != ESP_OK) break;
                        low[n] = !(b & (1u << Board::PCF_BIT_KEY));
                    }
                    i2c_driver_delete(I2C_PORT);
                } else if (Board::PIN_KNOB_KEY >= 0) {
                    const gpio_num_t pin = (gpio_num_t)Board::PIN_KNOB_KEY;
                    gpio_set_direction(pin, GPIO_MODE_INPUT);
                    for (; n < G::KEY_SAMPLES; ++n) {
                        if (n) vTaskDelay(pdMS_TO_TICKS(G::KEY_GAP_MS));
                        low[n] = gpio_get_level(pin) == 0;
                    }
                }
                return G::keyHeld(low, n);
            }
        }

        void begin()
        {
            s_reason = esp_reset_reason();
            const esp_partition_t* run = esp_ota_get_running_partition();
            const uint32_t slot = run ? run->address : 0;
            // Only at power-up: after a crash or our restart a held knob is a
            // person turning up the volume, not a request.
            const G::Reset why = sort(s_reason);
            const bool key = why == G::Reset::PowerOn && knobHeld();
            s_v = G::onBoot(s_mem, why, slot, key, [] { return esp_ota_check_rollback_is_possible(); });
            if (s_v.start == G::Start::Rollback) {
                // Before anything starts: an image that dies in setup() is
                // caught too. The other image says it (report(), BootGuard's
                // record), or, if it is older than the guard, OtaTrial's
                // "the last update did not stay".
                esp_ota_mark_app_invalid_rollback_and_reboot();
                // Not reached unless the rollback failed: safe mode instead.
                s_mem.rolledBack = 0;
                s_v.start = G::Start::Safe;
                s_v.safe = G::Safe::Loop;
                G::seal(s_mem);
            }
        }

        void restartSafe()
        {
            G::requestSafe(s_mem);
            esp_restart();
        }

        void report()
        {
            if (s_v.rolledBack)
                LOGW("boot", "boot-loop guard: the image at 0x%06lx crashed %u times in its first %us; "
                             "went back to this one",
                     (unsigned long)s_v.fromSlot, (unsigned)G::FAST_ROLLBACK, (unsigned)(G::STABLE_MS / 1000));
            if (s_v.start == G::Start::Safe)
                LOGW("boot", "SAFE MODE (%s): only the USB link, OTA and /api/status; the WiFi AP if no app "
                             "comes over USB in 10 s. Restart for a normal boot",
                     G::safeName(s_v.safe));
            else if (s_v.fast)
                LOGW("boot", "boot-loop guard: %u fast crash(es) in a row (reset %d); at %u it goes back to "
                             "the other image",
                     (unsigned)s_v.fast, (int)s_reason, (unsigned)G::FAST_ROLLBACK);
        }

        void tick(uint32_t nowMs, bool started)
        {
            if (s_stable || nowMs < G::STABLE_MS || !started) return;
            s_stable = true;
            G::onStable(s_mem);
            if (s_v.fast) LOGI("boot", "boot-loop guard: up %us, the crash count is cleared", (unsigned)(nowMs / 1000));
        }

        bool safe() { return s_v.start == G::Start::Safe; }
        G::Safe safeWhy() { return s_v.safe; }
        uint8_t fast() { return s_v.fast; }
        bool rolledBack() { return s_v.rolledBack; }
    }
}
