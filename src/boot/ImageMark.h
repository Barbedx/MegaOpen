#pragma once
#include <stddef.h>
#include <stdint.h>

// What makes an image a MegaOpen 2.0 main image, for the recovery image's
// OTA (src/boot/OtaSession.*): it takes nothing else into ota_0. A 1.x release
// asset there would run with no crash guard and no way back to factory; the
// recovery image's own firmware.bin there would run as "recovery" from ota_0
// and could never write ota_0 again. Either would strand the frozen recovery.
//
// The mark is the IDF's custom app descriptor: the main image puts TEXT in
// section .rodata_custom_desc (src/boot/CrashGuard.cpp), which the linker
// script places right after esp_app_desc_t, first in the first segment: at
// OFFSET in the image file (the 24-byte image header, the 8-byte segment
// header, the 256-byte esp_app_desc_t). The recovery image has no such
// section, and 1.x images had none either.
namespace Boot
{
    namespace ImageMark
    {
        constexpr uint32_t OFFSET = 24 + 8 + 256;
        constexpr uint32_t LEN = 16;
        constexpr char TEXT[LEN] = "MegaOpen-2-main";   // 15 chars and its NUL
    }
}
