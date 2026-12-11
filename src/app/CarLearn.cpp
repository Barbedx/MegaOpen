#include "../Features.h"
#include "CarTask.h"
#include "CarTaskOwn.h"
#include <string.h>
#include "../utils/LogBus.h"

// The car task's gear learner (App::Car, CarTask.cpp runs it): steady ratios
// with the clutch up, binned, their peaks logged once a minute ([gear]).
namespace App
{
    namespace Car
    {
        namespace Own
        {
            // The gear learner: steady ratios with the clutch up, binned (2 units
            // a bin, km/h per 1000 rpm x10), sampled at most every 200 ms; the
            // peaks go to the log once a minute ([gear]). This task's own.
            constexpr uint16_t LEARN_BINS = 300;
            constexpr uint32_t LEARN_SAMPLE_MS = 200, LEARN_LOG_MS = 60000;
            uint16_t s_hist[LEARN_BINS] = {};
            int32_t  s_lastRatio = 0;
            uint32_t s_learnAt = 0, s_learnLogAt = 0, s_learnN = 0;

            void learn(const Vehicle::State& st, uint32_t now)
            {
                using namespace Vehicle;
                if ((uint32_t)(now - s_learnAt) < LEARN_SAMPLE_MS) return;
                s_learnAt = now;
                if (!st.has(SIG_SPEED) || !st.has(SIG_RPM)) return;
                const int32_t v = st.get(SIG_SPEED), rpm = st.get(SIG_RPM);
                const bool clutch = st.has(SIG_CLUTCH) && st.get(SIG_CLUTCH);
                const bool neutral = st.has(SIG_NEUTRAL) && st.get(SIG_NEUTRAL);
                const bool rev = st.has(SIG_REVERSE) && st.get(SIG_REVERSE);
                if (v < 1500 || rpm < 1100 || clutch || neutral || rev) { s_lastRatio = 0; return; }
                const int32_t ratio = (int32_t)((int64_t)v * 100 / rpm);
                // Steady: within 3 % of the last sample (no shift, no slip).
                const bool steady = s_lastRatio && (ratio > s_lastRatio ? ratio - s_lastRatio : s_lastRatio - ratio) * 100 <= s_lastRatio * 3;
                s_lastRatio = ratio;
                if (!steady || ratio / 2 >= LEARN_BINS) return;
                if (s_hist[ratio / 2] < 0xFFFF) ++s_hist[ratio / 2];
                ++s_learnN;
            }

            // The peaks: bins (smoothed over 3) above their neighbours within
            // ±8 %, each with at least 25 samples (5 s steady), up to 6.
            // The peaks: bins (smoothed over 3) above their neighbours within
            // ±8 %, each with at least 25 samples (5 s steady), up to max. Any
            // task: the bins are read without a lock (a count off by one at worst).
            uint8_t peaks(uint16_t* ratio, uint32_t* secs, uint8_t max)
            {
                uint8_t found = 0;
                for (uint16_t b = 1; b + 1 < LEARN_BINS && found < max; ++b) {
                    const uint32_t c = (uint32_t)s_hist[b - 1] + s_hist[b] + s_hist[b + 1];
                    if (c < 25) continue;
                    const uint16_t w = (uint16_t)(b * 8 / 100 + 1);
                    bool top = true;
                    for (uint16_t k = b > w ? b - w : 1; k <= b + w && k + 1 < LEARN_BINS && top; ++k) {
                        if (k == b) continue;
                        const uint32_t ck = (uint32_t)s_hist[k - 1] + s_hist[k] + s_hist[k + 1];
                        if (ck > c || (ck == c && k < b)) top = false;
                    }
                    if (!top) continue;
                    ratio[found] = (uint16_t)(b * 2 + 1);
                    secs[found] = c * LEARN_SAMPLE_MS / 1000;
                    ++found;
                }
                return found;
            }

            void learnLog(uint32_t now)
            {
                if ((uint32_t)(now - s_learnLogAt) < LEARN_LOG_MS || s_learnN < 25) return;
                s_learnLogAt = now;
                char out[160];
                int n = 0;
                uint16_t pr[6];
                uint32_t ps[6];
                const uint8_t found = peaks(pr, ps, 6);
                for (uint8_t i = 0; i < found; ++i)
                    n += snprintf(out + n, sizeof(out) - n, " %u (%lu s)", (unsigned)pr[i], (unsigned long)ps[i]);
                uint16_t g[6];
                portENTER_CRITICAL(&s_gearMux);
                memcpy(g, s_gearSet, sizeof(g));
                portEXIT_CRITICAL(&s_gearMux);
                LOGI("gear", "steady ratios seen (km/h per 1000 rpm x10, clutch up):%s; table %u %u %u %u %u %u",
                               found ? out : " none yet", g[0], g[1], g[2], g[3], g[4], g[5]);
            }
        }

        uint8_t gearPeaks(uint16_t* ratio, uint32_t* secs, uint8_t max) { return Own::peaks(ratio, secs, max); }
    }
}
