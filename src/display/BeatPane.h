#pragma once
#include <stdint.h>
#include "display/MediaPane.h"

// The street screen's picture while music plays and Companion hears it
// (Android's Visualizer, sent as the link's BEAT frame, media/AppBeat.h):
// eight bars from the bands, a peak mark over each that falls back slowly,
// and the level as a strip across the top. One step() a picture (~8/s on the
// car's wire, `21 0B` alone). Pure: host-tested in test_pane.
namespace MegaOpen
{
    class BeatPane {
    public:
        static constexpr uint8_t BANDS   = 8;
        static constexpr uint8_t BAR_MAX = 40;    // rows 7..47
        static constexpr uint8_t PEAK_FALL = 2;   // rows a picture

        // The bands (0..255 each) and the level (0..255) for the next picture.
        void feed(const uint8_t* bands, uint8_t level)
        {
            for (uint8_t i = 0; i < BANDS; ++i) {
                _h[i] = (uint8_t)((uint16_t)bands[i] * BAR_MAX / 255);
                if (_h[i] >= _peak[i]) _peak[i] = _h[i];
                else _peak[i] = _peak[i] > _h[i] + PEAK_FALL ? (uint8_t)(_peak[i] - PEAK_FALL) : _h[i];
            }
            _level = level;
        }

        void compose(uint8_t* b) const
        {
            MediaPane::clear(b);
            const int lw = (int)_level * MediaPane::W / 255;
            if (lw > 0) MediaPane::rect(b, 0, 0, lw - 1, 2, true);
            constexpr int kBase = MediaPane::H - 1;
            for (int i = 0; i < (int)BANDS; ++i) {
                const int x0 = i * 6, x1 = x0 + 4;
                if (_h[i]) MediaPane::rect(b, x0, kBase - _h[i] + 1, x1, kBase, true);
                const int pk = kBase - (int)_peak[i] - 1;
                if (_peak[i] > _h[i] && pk >= 5) MediaPane::hline(b, x0, x1, pk);
            }
        }

    private:
        uint8_t _h[BANDS] = {0};
        uint8_t _peak[BANDS] = {0};
        uint8_t _level = 0;
    };
}
