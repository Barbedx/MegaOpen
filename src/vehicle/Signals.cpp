#include "Signals.h"
#include "../utils/PsHeap.h"
#include <atomic>
#include <stdlib.h>
#include <string.h>
#ifndef NATIVE
#include <esp_heap_caps.h>
#endif

namespace Vehicle
{
    // Order must match enum Sig; indexed, not searched.
    static const Meta kMeta[] = {
        // ---- drive ----------------------------------------------------------
        // Wire limit, not a car's: 0x7D03 carries km/h x100 as u16. Pinning must
        // be able to send any value the protocol can carry.
        {"speed",        "km/h",    0,   65535, 2, false, GRP_DRIVE},
        {"rpm",          "rpm",     0,    8000, 0, false, GRP_DRIVE},
        {"steering",     "deg",  -5400,   5400, 1, false, GRP_DRIVE},
        {"odometer",     "km",      0,  999999, 0, false, GRP_DRIVE},

        // ---- body -----------------------------------------------------------
        {"out_temp",     "C",     -40,      87, 0, false, GRP_BODY},
        {"eng_temp",     "C",     -40,     215, 0, false, GRP_BODY},
        {"door_fl",      "",        0,       1, 0, true,  GRP_BODY},
        {"door_fr",      "",        0,       1, 0, true,  GRP_BODY},
        {"door_rl",      "",        0,       1, 0, true,  GRP_BODY},
        {"door_rr",      "",        0,       1, 0, true,  GRP_BODY},
        {"boot",         "",        0,       1, 0, true,  GRP_BODY},
        {"reverse",      "",        0,       1, 0, true,  GRP_BODY},
        {"handbrake",    "",        0,       1, 0, true,  GRP_BODY},
        {"brake",        "",        0,       1, 0, true,  GRP_BODY},
        {"key_on",       "",        0,       1, 0, true,  GRP_BODY},
        {"key_acc",      "",        0,       1, 0, true,  GRP_BODY},
        {"backlight",    "",        0,     255, 0, false, GRP_BODY},

        // ---- lights ----------------------------------------------------------
        {"light_pos",    "",        0,       1, 0, true,  GRP_LIGHTS},
        {"light_dip",    "",        0,       1, 0, true,  GRP_LIGHTS},
        {"light_main",   "",        0,       1, 0, true,  GRP_LIGHTS},
        {"ind_left",     "",        0,       1, 0, true,  GRP_LIGHTS},
        {"ind_right",    "",        0,       1, 0, true,  GRP_LIGHTS},
        {"fog_front",    "",        0,       1, 0, true,  GRP_LIGHTS},
        {"fog_rear",     "",        0,       1, 0, true,  GRP_LIGHTS},

        // ---- trip -------------------------------------------------------------
        // Same 0x7D03 field width as `speed`.
        {"avg_speed",    "km/h",    0,   65535, 2, false, GRP_TRIP},
        {"trip1",        "km",      0,   99999, 1, false, GRP_TRIP},
        {"trip2",        "km",      0,   99999, 1, false, GRP_TRIP},
        {"trip_min",     "min",     0,   65535, 0, false, GRP_TRIP},
        {"range",        "km",      0,    9999, 0, false, GRP_TRIP},
        {"fuel_inst",    "L/100km", 0,    9999, 1, false, GRP_TRIP},
        {"fuel_avg",     "L/100km", 0,    9999, 1, false, GRP_TRIP},

        // ---- climate ----------------------------------------------------------
        {"ac_on",         "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_compressor", "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_recirc",     "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_auto_hi",    "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_auto_lo",    "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_dual",       "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_max_front",  "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_rear",       "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_vent_up",    "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_vent_face",  "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_vent_floor", "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_display_req","",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_fan",        "0-7",    0,       7, 0, false, GRP_CLIMATE},
        {"ac_temp_drv",   "C",    100,     350, 1, false, GRP_CLIMATE},
        {"ac_temp_pass",  "C",    100,     350, 1, false, GRP_CLIMATE},
        {"ac_defog",      "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_aqs",        "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_eco",        "",       0,       1, 0, true,  GRP_CLIMATE},
        {"ac_unit_f",     "",       0,       1, 0, true,  GRP_CLIMATE},
        {"seat_heat_drv", "0-15",   0,      15, 0, false, GRP_CLIMATE},
        {"seat_heat_pass","0-15",   0,      15, 0, false, GRP_CLIMATE},
        {"seat_vent_drv", "0-15",   0,      15, 0, false, GRP_CLIMATE},
        {"seat_vent_pass","0-15",   0,      15, 0, false, GRP_CLIMATE},

        // ---- radar --------------------------------------------------------------
        {"radar_rl",      "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_rlm",     "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_rrm",     "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_rr",      "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_fr",      "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_frm",     "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_flm",     "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_fl",      "0-4",    0,       4, 0, false, GRP_RADAR},
        {"radar_enable",  "",       0,       1, 0, true,  GRP_RADAR},
        {"radar_display", "",       0,       1, 0, true,  GRP_RADAR},
        {"radar_far",     "",       0,       1, 0, true,  GRP_RADAR},
        {"radar_volume",  "1-5",    0,       5, 0, false, GRP_RADAR},

        // ---- tpms ----------------------------------------------------------------
        {"tpms_present",  "",       0,       1, 0, true,  GRP_TPMS},
        {"tpms_alarm",    "",       0,       1, 0, true,  GRP_TPMS},
        {"tpms_spare_on", "",       0,       1, 0, true,  GRP_TPMS},
        {"tpms_diagram",  "",       0,       1, 0, true,  GRP_TPMS},
        {"tpms_unit",     "0-2",    0,       2, 0, false, GRP_TPMS},
        {"tpms_fl",       "raw",    0,     255, 0, false, GRP_TPMS},
        {"tpms_fr",       "raw",    0,     255, 0, false, GRP_TPMS},
        {"tpms_rl",       "raw",    0,     255, 0, false, GRP_TPMS},
        {"tpms_rr",       "raw",    0,     255, 0, false, GRP_TPMS},
        {"tpms_spare",    "raw",    0,     255, 0, false, GRP_TPMS},

        // ---- audio ----------------------------------------------------------------
        {"amp_fad",       "0-14",   0,      14, 0, false, GRP_AUDIO},
        {"amp_bal",       "0-14",   0,      14, 0, false, GRP_AUDIO},
        {"amp_bass",      "-5..5",  -5,      5, 0, false, GRP_AUDIO},
        {"amp_treble",    "-5..5",  -5,      5, 0, false, GRP_AUDIO},
        {"amp_mid",       "-5..5",  -5,      5, 0, false, GRP_AUDIO},
        {"amp_asl",       "",       0,       1, 0, true,  GRP_AUDIO},
        {"amp_volume",    "0-63",   0,      63, 0, false, GRP_AUDIO},
        {"amp_sdvc",      "",       0,       1, 0, true,  GRP_AUDIO},
        {"amp_beep",      "",       0,       1, 0, true,  GRP_AUDIO},
        {"node_amp",      "",       0,       1, 0, true,  GRP_AUDIO},
        {"node_rear",     "",       0,       1, 0, true,  GRP_AUDIO},
        {"node_360",      "",       0,       1, 0, true,  GRP_AUDIO},
        {"node_360_cutin","",       0,       1, 0, true,  GRP_AUDIO},
        {"amp_power",     "",       0,       1, 0, true,  GRP_AUDIO},
        {"mute",          "",       0,       1, 0, true,  GRP_AUDIO},

        // ---- settings ---------------------------------------------------------------
        {"set_drl",         "",     0,       1, 0, true,  GRP_SETTINGS},
        {"set_lamp_sens",   "0-7",  0,       7, 0, false, GRP_SETTINGS},
        {"set_room_delay",  "0-3",  0,       3, 0, false, GRP_SETTINGS},
        {"set_lamp_autooff","0-3",  0,       3, 0, false, GRP_SETTINGS},
        {"set_lock1",       "raw",  0,     255, 0, false, GRP_SETTINGS},
        {"set_lock2",       "raw",  0,     255, 0, false, GRP_SETTINGS},
        {"set_guideline",   "0-2",  0,       2, 0, false, GRP_SETTINGS},
        {"set_relock",      "0-3",  0,       3, 0, false, GRP_SETTINGS},
        {"illum_delay",     "0-3",  0,       3, 0, false, GRP_SETTINGS},
        {"vset_radar_dist", "",     0,       1, 0, true,  GRP_SETTINGS},
        {"vset_fuel_unit",  "",     0,       1, 0, true,  GRP_SETTINGS},
        {"vset_theme",      "0-7",  0,       7, 0, false, GRP_SETTINGS},

        // ---- hybrid -------------------------------------------------------------------
        {"hybrid_present",  "",     0,       1, 0, true,  GRP_DRIVE},
        {"hybrid_batt",     "0-8",  0,     8,   0, false, GRP_DRIVE},
        {"hybrid_flow",     "raw",  0,      63, 0, false, GRP_DRIVE},

        // ---- Mégane II broadcast: ranges are what the wire field can carry ------------
        {"fuel_level",      "L",    0,     127, 0, false, GRP_TRIP},
        {"fuel_low",        "",     0,       1, 0, true,  GRP_TRIP},
        {"fuel_gauge_diag", "0-3",  0,       3, 0, false, GRP_TRIP},
        {"odo_cluster",     "km",   0, 16777215, 0, false, GRP_DRIVE},
        {"fuel_level_apv",  "L",    0,     127, 0, false, GRP_TRIP},
        {"oil_level",       "0-15", 0,      15, 0, false, GRP_ENGINE},
        {"mil",             "0-3",  0,       3, 0, false, GRP_ENGINE},
        {"service_km",      "km",   0,   63750, 0, false, GRP_ENGINE},
        {"fuel_counter",    "raw",  0,     255, 0, false, GRP_ENGINE},
        {"batt_v",          "V",    0,    1600, 2, false, GRP_ENGINE},
        {"oil_press_sw",    "",     0,       1, 0, true,  GRP_ENGINE},
        {"batt_lamp",       "",     0,       1, 0, true,  GRP_ENGINE},
        {"ac_comp_upc",     "",     0,       1, 0, true,  GRP_CLIMATE},
        {"rear_defrost",    "",     0,       1, 0, true,  GRP_BODY},
        {"throttle",        "%",    0,    1000, 1, false, GRP_ENGINE},
        {"clutch",          "",     0,       1, 0, true,  GRP_ENGINE},
        {"neutral",         "",     0,       1, 0, true,  GRP_ENGINE},
        {"reverse_upc",     "",     0,       1, 0, true,  GRP_ENGINE},
        {"locked",          "0-3",  0,       3, 0, false, GRP_SAFETY},
        {"belt_drv",        "",     0,       1, 0, true,  GRP_SAFETY},
        {"belt_pass",       "",     0,       1, 0, true,  GRP_SAFETY},
        {"pass_present",    "",     0,       1, 0, true,  GRP_SAFETY},
        {"airbag_fault",    "",     0,       1, 0, true,  GRP_SAFETY},
        {"pass_airbag_off", "",     0,       1, 0, true,  GRP_SAFETY},
        {"roof_pos",        "0-7",  0,       7, 0, false, GRP_SAFETY},
        {"roof_fault",      "",     0,       1, 0, true,  GRP_SAFETY},
        {"clim_air_set",    "C",  -40,     215, 0, false, GRP_CLIMATE},
        {"clim_fan_state",  "0-3",  0,       3, 0, false, GRP_CLIMATE},
        {"clim_ac_sel",     "",     0,       1, 0, true,  GRP_CLIMATE},
        {"clim_evap",       "C",  -400,    875, 1, false, GRP_CLIMATE},
        {"ac_request",      "",     0,       1, 0, true,  GRP_CLIMATE},
        {"rear_defrost_req","0-3",  0,       3, 0, false, GRP_BODY},
        {"wipers",          "0-7",  0,       7, 0, false, GRP_BODY},
        {"rolling",         "",     0,       1, 0, true,  GRP_DYNAMICS},
        {"sun_lux",         "lux",  0,  255000, 0, false, GRP_BODY},
        {"accel_long",      "m/s2", -1000,  275, 2, false, GRP_DYNAMICS},
        {"accel_lat",       "g", -131068, 131072, 3, false, GRP_DYNAMICS},
        {"yaw_rate",        "deg/s", -65534, 65536, 1, false, GRP_DYNAMICS},

        // ---- derived ------------------------------------------------------------------
        {"gear",            "",    -1,       6, 0, false, GRP_ENGINE},
        {"gear_ratio",      "km/h/krpm", 0, 9999, 1, false, GRP_ENGINE},
        {"fuel_rate",       "L/h",  0,    9999, 1, false, GRP_TRIP},
        {"cons_inst",       "L/100km", 0, 9999, 1, false, GRP_TRIP},
        {"cons_avg",        "L/100km", 0, 9999, 1, false, GRP_TRIP},
        {"range_calc",      "km",   0,    9999, 0, false, GRP_TRIP},
        {"trip_fuel",       "L",    0, 9999999, 2, false, GRP_TRIP},
        {"trip_km",         "km",   0, 9999999, 1, false, GRP_TRIP},
        {"prnd",            "0-15", 0,      15, 0, false, GRP_DRIVE},
        {"bonnet",          "",     0,       1, 0, true,  GRP_BODY},
        {"intake_temp",     "C",    -40,     215, 0, false, GRP_ENGINE},
        {"cabin_temp",      "C",   -400,    875, 1, false, GRP_CLIMATE},
        {"clim_sun",        "W/m2",   0,    765, 0, false, GRP_CLIMATE},
        {"drive_no_lights", "",       0,       1, 0, true,  GRP_SAFETY},
        {"drive_handbrake", "",       0,       1, 0, true,  GRP_SAFETY},
        {"fuel_pct",        "%",      0,    1000, 1, false, GRP_TRIP},
        {"service_calc",    "km",     0,   63750, 0, false, GRP_ENGINE},
        {"clim_set",        "C",    150,     305, 1, false, GRP_CLIMATE},
        {"clim_blower",     "0-9",    0,       9, 0, false, GRP_CLIMATE},
        {"clim_dist",       "0-5",    0,       5, 0, false, GRP_CLIMATE},
        {"clim_recirc",     "0-2",    0,       2, 0, false, GRP_CLIMATE},
        {"clim_ac_req",     "0-2",    0,       2, 0, false, GRP_CLIMATE},
        {"clim_clear",      "",       0,       1, 0, true,  GRP_CLIMATE},
        {"board_heap",      "kB",     0,     512, 0, false, GRP_BOARD},
        {"board_heap_min",  "kB",     0,     512, 0, false, GRP_BOARD},
        {"board_psram",     "kB",     0,   16384, 0, false, GRP_BOARD},
        {"board_uptime",    "min",    0,   65535, 0, false, GRP_BOARD},
        {"wifi_rssi",       "dBm", -127,       0, 0, false, GRP_BOARD},
        {"hu_quiet",        "s",      0,  999999, 0, false, GRP_BOARD},
        {"wheel_fl",        "raw",    0,   65535, 0, false, GRP_DYNAMICS},
        {"wheel_fr",        "raw",    0,   65535, 0, false, GRP_DYNAMICS},
        {"wheel_rl",        "raw",    0,   65535, 0, false, GRP_DYNAMICS},
        {"wheel_rr",        "raw",    0,   65535, 0, false, GRP_DYNAMICS},
        {"starter",         "",       0,       1, 0, true,  GRP_ENGINE},
        {"heater_w",        "W",      0,    3100, 0, false, GRP_CLIMATE},
        {"ind_fault_l",     "",       0,       3, 0, false, GRP_LIGHTS},
        {"ind_fault_r",     "",       0,       3, 0, false, GRP_LIGHTS},
        {"ind_cur_l",       "",       0,   65535, 0, false, GRP_LIGHTS},
        {"ind_cur_r",       "",       0,   65535, 0, false, GRP_LIGHTS},
        {"eng_dtc_n",       "",       0,     255, 0, false, GRP_ENGINE},
        {"eng_batt",        "V",      0,    2000, 2, false, GRP_ENGINE},
        {"boost",           "bar", -100,     300, 2, false, GRP_ENGINE},
        {"dtc_abs",       "",       0,     255, 0, false, GRP_SAFETY},
        {"dtc_dae",       "",       0,     255, 0, false, GRP_DRIVE},
        {"dtc_cluster",   "",       0,     255, 0, false, GRP_BODY},
        {"dtc_uch",       "",       0,     255, 0, false, GRP_BODY},
        {"dtc_roof",      "",       0,     255, 0, false, GRP_SAFETY},
        {"dtc_upc",       "",       0,     255, 0, false, GRP_ENGINE},
        {"dtc_escl",      "",       0,     255, 0, false, GRP_SAFETY},
        {"dtc_airbag",    "",       0,     255, 0, false, GRP_SAFETY},
        {"dtc_fpa",       "",       0,     255, 0, false, GRP_SAFETY},
        {"dtc_gearbox",   "",       0,     255, 0, false, GRP_ENGINE},
        {"dtc_lpg",       "",       0,     255, 0, false, GRP_ENGINE},
        // SIG_DDT_0..5: named at run time (setDdtSignal); "" while free.
        {"", "", 0, 0, 0, false, GRP_USER}, {"", "", 0, 0, 0, false, GRP_USER}, {"", "", 0, 0, 0, false, GRP_USER},
        {"", "", 0, 0, 0, false, GRP_USER}, {"", "", 0, 0, 0, false, GRP_USER}, {"", "", 0, 0, 0, false, GRP_USER},
    };

    static_assert(sizeof(kMeta) / sizeof(kMeta[0]) == SIG_USER_0,
                  "Signals.cpp metadata table is out of step with enum Sig — the table is "
                  "INDEXED by the enum, so a missing row shifts every signal after it and "
                  "the web UI silently edits the wrong one.");

    static const Meta kUnknown = {"?", "", 0, 0, 0, false, GRP_COUNT};

    // The user slots, twice: readers use the live one, the writer fills the
    // other and swaps. In PSRAM (~7.7 kB), made by the first write: until
    // then every slot is free.
    namespace
    {
        struct UserSlot {
            char name[USER_NAME + 1];
            char unit[USER_UNIT + 1];
            Meta m;
        };
        typedef UserSlot UserTable[USER_SIGNALS];
        std::atomic<UserTable*> g_user{nullptr};   // two tables
        std::atomic<uint8_t> g_live{0};

        UserTable* userTables()
        {
            UserTable* t = g_user.load(std::memory_order_acquire);
            if (t) return t;
            const size_t n = 2 * sizeof(UserTable);
            void* m = PsHeap::calloc(1, n);
            t = static_cast<UserTable*>(m);
            g_user.store(t, std::memory_order_release);
            return t;
        }
        const Meta kFreeUser = {"", "", 0, 0, 0, false, GRP_USER};
    }

    namespace
    {
        struct GroupRow { const char* id; const char* tag; };
        const GroupRow kGroups[GRP_COUNT] = {
            {"drive", "Drive"},           {"body", "Body"},       {"lights", "Lights"},   {"trip", "Trip"},
            {"climate", "Climate"},       {"radar", "Parking"},   {"tpms", "Tyres"},      {"audio", "Audio"},
            {"settings", "Car settings"}, {"engine", "Engine"},   {"safety", "Safety"},   {"dynamics", "Dynamics"},
            {"user", "Own"},              {"board", "Board"},
        };
    }

    const char* groupId(uint8_t g)  { return g < GRP_COUNT ? kGroups[g].id : ""; }
    const char* groupTag(uint8_t g) { return g < GRP_COUNT ? kGroups[g].tag : ""; }

    namespace
    {
        // The DDT watch's slots: written when a car file's watch rows are
        // applied (rare), read by anyone; a name is bounded and ends in 0.
        struct DdtSlot { char name[24]; char unit[8]; Meta m; };
        // In PSRAM, taken at the first name (most boots have no watch row).
        DdtSlot* g_ddt = nullptr;
    }

    void setDdtSignal(uint8_t i, const char* name, const char* unit, uint8_t decimals)
    {
        if (i > SIG_DDT_LAST - SIG_DDT_0) return;
        if (!g_ddt) {
            if (!name || !name[0]) return;           // nothing to free
            g_ddt = static_cast<DdtSlot*>(PsHeap::calloc(SIG_DDT_LAST - SIG_DDT_0 + 1, sizeof(DdtSlot)));
            if (!g_ddt) return;
        }
        DdtSlot& d = g_ddt[i];
        strncpy(d.name, name ? name : "", sizeof(d.name) - 1);
        d.name[sizeof(d.name) - 1] = 0;
        strncpy(d.unit, unit ? unit : "", sizeof(d.unit) - 1);
        d.unit[sizeof(d.unit) - 1] = 0;
        d.m.name = d.name;
        d.m.unit = d.unit;
        d.m.min = INT32_MIN + 1;
        d.m.max = INT32_MAX;
        d.m.decimals = decimals > 3 ? 3 : decimals;
        d.m.boolean = false;
        d.m.group = GRP_USER;
    }

    const Meta& meta(uint8_t s)
    {
        if (s >= SIG_DDT_0 && s <= SIG_DDT_LAST) {
            if (!g_ddt) return kMeta[s];
            const DdtSlot& d = g_ddt[s - SIG_DDT_0];
            return d.m.name && d.name[0] ? d.m : kMeta[s];
        }
        if (s < SIG_USER_0) return kMeta[s];
        if (s < SIG_COUNT) {
            UserTable* t = g_user.load(std::memory_order_acquire);
            if (!t) return kFreeUser;
            const UserSlot& u = t[g_live.load(std::memory_order_acquire)][s - SIG_USER_0];
            // Never written yet (zeroed): a free slot.
            return u.m.name ? u.m : kFreeUser;
        }
        return kUnknown;
    }

    bool exists(uint8_t s) { return s < SIG_COUNT && meta(s).name[0]; }

    void setUserSignals(const UserDef* defs)
    {
        UserTable* t = userTables();
        if (!t) return;   // no memory: the slots stay as they were
        const uint8_t w = (uint8_t)(1 - g_live.load(std::memory_order_relaxed));
        for (uint8_t i = 0; i < USER_SIGNALS; ++i) {
            UserSlot& u = t[w][i];
            const UserDef& d = defs[i];
            const bool on = d.name && d.name[0];
            strncpy(u.name, on ? d.name : "", USER_NAME);
            u.name[USER_NAME] = 0;
            strncpy(u.unit, on && d.unit ? d.unit : "", USER_UNIT);
            u.unit[USER_UNIT] = 0;
            u.m.name     = u.name;
            u.m.unit     = u.unit;
            u.m.min      = INT32_MIN + 1;
            u.m.max      = INT32_MAX;
            u.m.decimals = on ? (d.decimals > 3 ? 3 : d.decimals) : 0;
            u.m.boolean  = on && d.boolean;
            u.m.group    = GRP_USER;
            if (u.m.boolean) { u.m.min = 0; u.m.max = 1; u.m.decimals = 0; }
        }
        g_live.store(w, std::memory_order_release);
    }


    // One bit a signal, written by the car task only; a byte store is atomic,
    // so a reader sees each signal's old or new answer, never a torn one.
    static volatile uint8_t s_verified[(SIG_COUNT + 7) / 8];

    bool verified(uint8_t s)
    {
        return s < SIG_COUNT && (s_verified[s >> 3] & (1u << (s & 7)));
    }

    void setVerified(uint8_t s, bool v)
    {
        if (s >= SIG_COUNT) return;
        const uint8_t bit = (uint8_t)(1u << (s & 7));
        s_verified[s >> 3] = v ? (uint8_t)(s_verified[s >> 3] | bit) : (uint8_t)(s_verified[s >> 3] & ~bit);
    }

    static volatile uint32_t s_diagPeriodMs = 0;   // an aligned word: atomic on the S3
    void     setDiagPeriodMs(uint32_t ms) { s_diagPeriodMs = ms; }
    uint32_t diagPeriodMs() { return s_diagPeriodMs; }

    uint8_t sigByName(const char* name)
    {
        if (!name) return SIG_COUNT;
        if (!name[0]) return SIG_COUNT;
        for (uint8_t i = 0; i < SIG_COUNT; ++i)
            if (strcmp(meta(i).name, name) == 0) return i;
        return SIG_COUNT;
    }
}
