// The image's attachInterrupt / attachInterruptArg / detachInterrupt: they
// replace the Arduino core's weak ones (esp32-hal-gpio.c:234-236).
//
// WHY. The core's first attachInterrupt installs IDF's GPIO ISR service, and
// IDF 4.4 does that through esp_ipc_call_blocking (gpio.c:541, on every
// dual-core build): esp_intr_alloc and its heap allocation run on the target
// core's ipc task, whose stack is CONFIG_ESP_IPC_TASK_STACK_SIZE = 1024 in
// the prebuilt SDK and cannot be raised without rebuilding the framework's
// libraries. An interrupt landing on that deep stack overflows it: mo-4580's
// 1.23.4 coredumps (13 of them, the stack-end watchpoint on ipc0) and the
// 2.0.0-rc1 first boot after OTA (boot 1979, the panic itself overflowing
// ipc0 into a DoubleException) all have the car task in
// Mcp2518Source::begin -> ACAN2517FD::begin -> attachInterrupt ->
// gpio_install_isr_service, waiting on ipc0.
//
// WHAT. One GPIO interrupt, allocated with esp_intr_alloc on the calling
// task's own stack and core (no IPC), and a table of handlers by pin. The
// rest of the IDF GPIO driver (gpio_config, pinMode) is untouched. Nothing in
// the image may use IDF's GPIO ISR service (gpio_install_isr_service,
// gpio_isr_handler_add, the core's std::function attachInterrupt): it would
// take the GPIO source from this one. tools/check_rules.py fails on them.
#include <Arduino.h>
#if defined(ARDUINO_ARCH_ESP32)
#include "esp_intr_alloc.h"
#include "driver/gpio.h"
#include "hal/gpio_ll.h"
#include "soc/gpio_struct.h"
#include "soc/soc_caps.h"
#include "soc/periph_defs.h"
#include "GpioIrqLogic.h"

typedef void (*IrqFn)(void);
typedef void (*IrqFnArg)(void*);

namespace
{
    struct Slot {
        IrqFnArg fn;   // nullptr = no handler
        void*          arg;
        bool           withArg;
    };
    Slot s_slot[SOC_GPIO_PIN_COUNT];
    // Pins whose status is cleared before the handler (edges); a level is
    // cleared after it, as IDF's gpio_isr_loop does.
    volatile uint64_t s_edge = 0;
    intr_handle_t s_handle = nullptr;
    uint32_t s_core = 0;
    portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;

    void IRAM_ATTR isr(void*)
    {
        uint32_t lo = 0, hi = 0;
        gpio_ll_get_intr_status(&GPIO, s_core, &lo);
        gpio_ll_get_intr_status_high(&GPIO, s_core, &hi);
        const uint64_t edge = s_edge;
        const uint32_t elo = lo & (uint32_t)edge, ehi = hi & (uint32_t)(edge >> 32);
        if (elo) gpio_ll_clear_intr_status(&GPIO, elo);
        if (ehi) gpio_ll_clear_intr_status_high(&GPIO, ehi);
        GpioIrq::forEachPin(lo, hi, [](unsigned pin) {
            if (pin >= SOC_GPIO_PIN_COUNT) return;
            const Slot& s = s_slot[pin];
            if (!s.fn) return;
            if (s.withArg) s.fn(s.arg);
            else ((IrqFn)s.fn)();
        });
        if (lo & ~elo) gpio_ll_clear_intr_status(&GPIO, lo & ~elo);
        if (hi & ~ehi) gpio_ll_clear_intr_status_high(&GPIO, hi & ~ehi);
    }

    // Once, on the first attach, from the attaching task: esp_intr_alloc runs
    // on its stack and binds the interrupt to its core. Flags 0, as the
    // core's ARDUINO_ISR_FLAG here: off while the flash cache is.
    bool install()
    {
        if (s_handle) return true;
        s_core = (uint32_t)xPortGetCoreID();
        const esp_err_t err = esp_intr_alloc(ETS_GPIO_INTR_SOURCE, 0, isr, nullptr, &s_handle);
        if (err != ESP_OK) {
            s_handle = nullptr;
            log_e("GPIO interrupt not allocated: %d", (int)err);
            return false;
        }
        return true;
    }

    void attach(uint8_t pin, IrqFnArg fn, void* arg, bool withArg, int mode)
    {
        if (pin >= SOC_GPIO_PIN_COUNT || !fn || !GpioIrq::validMode(mode)) return;
        if (!install()) return;
        const gpio_num_t g = (gpio_num_t)pin;
        portENTER_CRITICAL(&s_mux);
        gpio_ll_intr_disable(&GPIO, g);
        s_slot[pin].arg = arg;
        s_slot[pin].withArg = withArg;
        s_slot[pin].fn = fn;
        if (GpioIrq::isEdge(mode)) s_edge = s_edge | (1ull << pin);
        else                       s_edge = s_edge & ~(1ull << pin);
        gpio_ll_set_intr_type(&GPIO, g, (gpio_int_type_t)(mode & 0x7));
        gpio_ll_input_enable(&GPIO, g);
        gpio_ll_intr_enable_on_core(&GPIO, s_core, g);
        portEXIT_CRITICAL(&s_mux);
        if (mode & 0x8) gpio_wakeup_enable(g, (gpio_int_type_t)(mode & 0x7));
    }
}

void attachInterruptArg(uint8_t pin, IrqFnArg handler, void* arg, int mode)
{
    attach(pin, handler, arg, true, mode);
}

void attachInterrupt(uint8_t pin, IrqFn handler, int mode)
{
    attach(pin, (IrqFnArg)handler, nullptr, false, mode);
}

// ACAN2517FD::end() calls this with interrupts masked: no allocation, no wait.
void detachInterrupt(uint8_t pin)
{
    if (pin >= SOC_GPIO_PIN_COUNT) return;
    const gpio_num_t g = (gpio_num_t)pin;
    portENTER_CRITICAL(&s_mux);
    gpio_ll_intr_disable(&GPIO, g);
    gpio_ll_set_intr_type(&GPIO, g, GPIO_INTR_DISABLE);
    s_slot[pin].fn = nullptr;
    s_slot[pin].arg = nullptr;
    s_edge = s_edge & ~(1ull << pin);
    portEXIT_CRITICAL(&s_mux);
}
#endif
