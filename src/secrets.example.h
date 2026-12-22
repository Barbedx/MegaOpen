#pragma once
// Build-time secrets. Copy this file to src/secrets.h (gitignored) and fill it
// in; without src/secrets.h the build uses the values below.
//
// They are DEFAULTS: what a fresh or factory-reset board starts with. Anything
// saved in NVS wins over them.

// The board's own access point. 8 to 63 characters, or the AP comes up open.
#define MO_AP_PASS   "megaopen"

// env:benchsim only (the bench emulator): the WiFi network it joins when none
// is saved. Empty = none.
#define MO_WIFI_SSID ""
#define MO_WIFI_PASS ""
