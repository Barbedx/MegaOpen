#include "MediaRouter.h"
#include <string.h>

namespace { const MediaInfo kEmpty{}; }

// Ids match the sources' name(); "none" is sourceName() with no source.
const MediaRouter::SourceRow MediaRouter::SOURCES[SOURCE_ROWS] = {
    {"auto", nullptr, true,  Mode::Auto},
    {"hu",   nullptr, true,  Mode::Hu},
    {"app",  nullptr, true,  Mode::App},
    {"none", nullptr, false, Mode::Hu},
};

// The pickable rows of SOURCES, as Modes; anything else is the head unit.
MediaRouter::Mode MediaRouter::modeFromStr(const char* s)
{
    if (s) for (const auto& r : SOURCES) if (r.pick && !strcmp(s, r.id)) return r.mode;
    return Mode::Hu;
}

const char* MediaRouter::modeStr(Mode m)
{
    for (const auto& r : SOURCES) if (r.pick && r.mode == m) return r.id;
    return "hu";
}

IMediaSource* MediaRouter::activeSource() const
{
    switch (_mode) {
        case Mode::Hu:   return _hu;
        case Mode::App:  return _app;
        // The app while something plays on the head unit, else the head unit.
        case Mode::Auto:
            if (_app && _app->active()) return _app;
            return _hu ? _hu : _app;
        default:         return _hu;
    }
}

const MediaInfo& MediaRouter::current() const
{
    IMediaSource* s = activeSource();
    return s ? s->current() : kEmpty;
}

MediaInfo MediaRouter::snapshot() const
{
    IMediaSource* s = activeSource();
    return s ? s->snapshot() : kEmpty;
}

bool MediaRouter::trySnapshot(MediaInfo& out, uint32_t waitMs) const
{
    IMediaSource* s = activeSource();
    if (!s) { out = kEmpty; return true; }
    return s->trySnapshot(out, waitMs);
}

bool MediaRouter::active() const
{
    IMediaSource* s = activeSource();
    return s && s->active();
}

const char* MediaRouter::statusText() const
{
    IMediaSource* s = activeSource();
    return s ? s->statusText() : "no media source";
}

const char* MediaRouter::sourceName() const
{
    IMediaSource* s = activeSource();
    return s ? s->name() : "none";
}
