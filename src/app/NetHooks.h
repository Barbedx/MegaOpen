#pragma once
#include "../Features.h"
#include <Arduino.h>
#include "../cfg/Config.h"

class WebUi;
#if FEATURE_KNOBS
namespace Knobs { class Service; }
#endif

// What net_svc runs (App::Housekeeping, Housekeeping.h stays the generic
// task): the commits of the panel menu and the screens, the failed-alloc
// report, and the heartbeat lines no task owns ([stk], [can2], [media], [hb]).
namespace App
{
    namespace NetHooks
    {
        // setup(), first: the shared objects the hooks read.
        void bind(Cfg::Config& cfg, WebUi& web);
        // setup(), after every attach: net_svc with these hooks.
        void start();

    }
}
