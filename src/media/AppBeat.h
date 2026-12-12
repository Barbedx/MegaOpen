#pragma once
#include <stddef.h>
#include <stdint.h>

// The music's level and bands from Companion (Android's Visualizer on the
// head unit's output mix), ~15 a second: the link's BEAT frame (USB, BLE) or
// POST /api/app/beat (WiFi). Payload: level, then BANDS bands, a byte each
// (0..255). The street screen's picture takes the loudest since its last
// picture, so a beat between two pictures is not lost. Any task.
namespace AppBeat
{
    constexpr uint8_t  BANDS   = 8;
    constexpr size_t   PAYLOAD = 1 + BANDS;
    // No beat for this long: Companion does not hear the music (no Visualizer,
    // no permission, silence it stopped sending): the screen falls back.
    constexpr uint32_t FRESH_MS = 1000;

    // False (nothing kept) when the payload is short.
    bool feed(const uint8_t* p, size_t n, uint32_t nowMs);
    // The loudest level and bands since the last take, reset; the last take's
    // again when nothing came in between. False when the last feed is older
    // than FRESH_MS (or none came). One caller (the ui task).
    bool take(uint8_t* bands, uint8_t& level, uint32_t nowMs);
    // Feeds taken since boot (the log's counter).
    uint32_t count();
}
