#pragma once
#include "IMediaSource.h"

// Picks the active media source (ARCHITECTURE-V2 §6.1). Config media_source:
// "hu" | "app" | "auto" (auto: the app on the head unit while it plays, else
// the head unit's own text). Portable — native tests drive it with fake sources.
class MediaRouter {
public:
    enum class Mode : uint8_t { Hu, Auto, App };

    void setHu(IMediaSource* hu) { _hu = hu; }
    void setApp(IMediaSource* app) { _app = app; }
    void setMode(Mode m) { _mode = m; }
    Mode mode() const { return _mode; }
    static Mode modeFromStr(const char* s);
    static const char* modeStr(Mode m);

    // The settings' mediaSrc: every value of the media_source setting (pick,
    // with its Mode) and of sourceName() (all rows).
    struct SourceRow { const char* id; const char* name; bool pick; Mode mode; };
    static constexpr uint8_t SOURCE_ROWS = 4;
    static const SourceRow SOURCES[SOURCE_ROWS];

    // The source the current mode selects (may be inactive). Null only if that
    // slot was never registered.
    IMediaSource* activeSource() const;

    const MediaInfo& current() const;     // active source's info (empty if none)
    // Cross-task-safe read. Use it anywhere but the source's own writer task.
    MediaInfo snapshot() const;
    // The same, waiting at most waitMs for the source's lock (IMediaSource).
    bool trySnapshot(MediaInfo& out, uint32_t waitMs) const;
    bool active() const;                  // active source exists and is live
    const char* statusText() const;
    const char* sourceName() const;

private:
    IMediaSource* _hu = nullptr;
    IMediaSource* _app = nullptr;
    Mode _mode = Mode::Hu;
};
