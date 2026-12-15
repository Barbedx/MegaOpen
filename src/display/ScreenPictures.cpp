#include "ScreenPictures.h"
#include <string.h>
#include <new>
#include <carminat/OemPictures.h>
#include "CarIcon.h"
#include "MediaPane.h"
#include "PaneImages.h"
#include "PaneArt.h"
#include "CaptionTail.h"
#include "../utils/PsHeap.h"

namespace MegaOpen
{
    namespace ScreenPictures
    {
        bool still(const char* src, uint32_t daySecs, uint8_t* out)
        {
            using CarIcon::Icon;
            struct I { const char* src; Icon icon; };
            static const I kIcons[] = {{"icon:thermometer", Icon::Thermometer}, {"icon:battery", Icon::Battery},
                                       {"icon:fuel", Icon::Fuel},               {"icon:gauge", Icon::Gauge},
                                       {"icon:play", Icon::Play},               {"icon:pause", Icon::Pause},
                                       {"icon:clock", Icon::Clock}};
            for (const I& i : kIcons)
                if (!strcmp(src, i.src)) { CarIcon::draw(i.icon, daySecs, out); return true; }
            if (!strcmp(src, "bmp:arrow") || !strcmp(src, "bmp:arrow_offroad")) {
                // The OEM's navi-start arrow (the former web probe card's PB_ARROW): the
                // image's own Block 96 under Block 100, which writes OFF ROAD in
                // rows 40..; bmp:arrow is the arrow alone (PB_ARROW_CLEAN).
                memset(out, 0, MediaPane::BYTES);
                affa::carminat::oemPicture(affa::carminat::PictureSet::Block, 96, out, affa::carminat::Blend::Copy);
                affa::carminat::oemPicture(affa::carminat::PictureSet::Block, 100, out, affa::carminat::Blend::Or);
                if (!strcmp(src, "bmp:arrow")) memset(out + 240, 0, MediaPane::BYTES - 240);
                return true;
            }
            // #369's stills (PaneArt.h), as a bitmap or a scene name; #368's
            // calibration pictures (CaptionTail), scene names captail_x<n>_<m|z|p>.
            {
                struct A { const char* name; const uint8_t* bits; };
                static const A kArt[] = {{"cow_ufo", PaneArt::kCowUfo}, {"sunflower", PaneArt::kSunflower},
                                         {"night_road", PaneArt::kNightRoad}, {"tryzub_heart", PaneArt::kTryzubHeart}};
                const char* name = !strncmp(src, "bmp:", 4) ? src + 4 : !strncmp(src, "scene:", 6) ? src + 6 : nullptr;
                for (const A& a : kArt)
                    if (name && !strcmp(name, a.name)) { memcpy(out, a.bits, MediaPane::BYTES); return true; }
                if (name && name == src + 6 && CaptionTail::fromScene(name, out)) return true;
            }
            if (!strcmp(src, "bmp:tryzub")) { memcpy(out, PaneImages::kTryzub, MediaPane::BYTES); return true; }
            if (!strcmp(src, "bmp:renault")) { memcpy(out, PaneImages::kRenault, MediaPane::BYTES); return true; }
            if (!strcmp(src, "bmp:tryzub_clock")) {
                // MediaPane's TryzubClock with no track: the small tryzub, HH:MM under it.
                // 1.2 kB of pane: PSRAM, at the first use.
                static MediaPane* s_pane = nullptr;
                if (!s_pane) {
                    void* m = PsHeap::malloc(sizeof(MediaPane));
                    if (!m) return false;
                    s_pane = new (m) MediaPane();
                }
                MediaPane& pane = *s_pane;
                pane.setScene(MediaPane::Scene::TryzubClock);
                pane.setHasTransport(false);
                pane.setClockSecs(daySecs);
                pane.compose(out);
                return true;
            }
            return false;
        }
    }
}
