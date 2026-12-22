#include "../Features.h"
#if FEATURE_DISPLAY_CAN
#include "UiTaskOwn.h"
#include "../media/TrackFields.h"

// The ui task's now-playing screen (App::Ui, UiTask.cpp runs it): the rows
// composed from the media sources and rendered, the splash fed.
namespace App
{
    namespace Ui
    {
        namespace Own
        {
            // `s` over two rows of `cols`, broken at spaces; what does not fit
            // ends the second row with "..". Rows must hold cols + 1.
            void wrapTwoEllipsis(const char* s, uint8_t cols, char* a, char* b)
            {
                auto take = [](const char*& p, uint8_t cols, char* out) {
                    while (*p == ' ') ++p;
                    size_t len = strlen(p);
                    size_t n = len <= cols ? len : cols;
                    if (len > cols) {                       // break at the last space that fits
                        size_t k = cols;
                        while (k > 0 && p[k] != ' ') --k;
                        if (k > 0) n = k;
                    }
                    memcpy(out, p, n);
                    out[n] = '\0';
                    p += n;
                };
                const char* p = s;
                take(p, cols, a);
                take(p, cols, b);
                while (*p == ' ') ++p;
                if (*p) {                                   // more left: mark the cut
                    size_t n = strlen(b);
                    if (n + 2 > cols) n = cols - 2;
                    while (n > 0 && b[n - 1] == ' ') --n;
                    b[n] = '.'; b[n + 1] = '.'; b[n + 2] = '\0';
                }
            }

            // ---- rendering -------------------------------------------------------
            // Every render this task makes. Taken, its ticket is waited on and
            // the panel's verdict comes back as a Completion; refused at the
            // call, the refusal is answered now. NO_TICKET either way when
            // nothing is owed; `taken` says which.
            Ticket submitTracked(PanelOps::Req& r, Tag tag, uint32_t now, bool* taken)
            {
                r.quiet = true;
                const affa::Submitted s = s_d.ops->submit(r);
                if (taken) *taken = s.ok();
                if (!s) {
                    answer(tag, NO_TICKET, s.result, true, now);
                    return NO_TICKET;
                }
                s_postedThisPass = true;
                // A full table cannot time the render out, so it is not waited on.
                if (!s_waits.add(s.ticket, tag, now)) return NO_TICKET;
                return s.ticket;
            }

            // Three rows as a fullscreen. The library's showFullscreenText
            // sends the OEM geometry on a Carminat (0x69 / 0x49, rows read
            // from byte 32, ~22 columns) since AffaDisplay v1.1.0.
            void fullscreenReq(PanelOps::Req& r, const char* l1, const char* l2, const char* l3)
            {
                auto put = [](char* dst, const char* s) {
                    snprintf(dst, PanelOps::STR_MAX, "%s", s ? s : "");
                };
                r.op = PanelOps::Op::Fullscreen;
                put(r.a, l1); put(r.b, l2); put(r.c, l3);
                r.deliberate = false;
            }

            // MediaInfo -> the three rows. Not BLE-gated: the head unit is also
            // a source.
            void fillMediaScreen(const MediaInfo& m, uint32_t nowMs, bool linkUp)
            {
                // Fold to ASCII before MediaScreen, which measures the marquee in
                // bytes (UTF-8 Cyrillic would scroll at half speed and split
                // mid-sequence). normalizeTitle also strips the Apple Music video
                // tag ("• Є відео"). Static: this task alone calls it, and its
                // stack is sized without them (TaskPlan.h, UI_STACK).
                static char t[MegaOpen::MediaScreen::ROW_MAX * 2];
                static char a[MegaOpen::MediaScreen::ROW_MAX * 2];

                // Which source the router reads, said once per change (auto moves
                // between the app, the head unit and the phone: a jump on the glass
                // from one track to another is then in the log).
                {
                    static char s_src[12] = "";
                    const char* src = s_d.router->sourceName();
                    if (strncmp(src, s_src, sizeof(s_src) - 1) != 0) {
                        LOGI("media", "source: %s -> %s", s_src[0] ? s_src : "-", src);
                        snprintf(s_src, sizeof(s_src), "%s", src);
                    }
                }
                // The head unit reports no play state or position (Raise protocol).
                g_media3.setHasTransport(s_d.router->activeSource() != s_d.hu);

                if (!linkUp) {
                    // Show the missing source rather than leaving a stale track up.
                    affa::toAscii(s_d.router->statusText(), t, sizeof(t));
                    const IMediaSource* const as = s_d.router->activeSource();
                    const char* none = as == s_d.hu ? "NO HEAD UNIT" : (s_d.app && as == s_d.app) ? "NO APP" : "NO SOURCE";   // no phone source since 2.0
                    g_media3.setTitle(t[0] ? t : none);
                    g_media3.setArtist("");
                    g_media3.setAlbum("");
                    g_media3.setState(MegaOpen::MediaScreen::State::Paused);
                    g_media3.setProgress(0, 0);
                    return;
                }

                // AMS puts the video tag on the artist too.
                static char pre[MegaOpen::MediaScreen::ROW_MAX * 4];
                MegaOpen::preFold(m.title.c_str(), pre, sizeof(pre));
                affa::normalizeTitle(pre, t, sizeof(t));
                MegaOpen::preFold(m.artist.c_str(), pre, sizeof(pre));
                affa::normalizeTitle(pre, a, sizeof(a));

                static char al[MegaOpen::MediaScreen::ROW_MAX * 2];
                MegaOpen::preFold(m.album.c_str(), pre, sizeof(pre));
                affa::normalizeTitle(pre, al, sizeof(al));
                // No two rows the same, on any media screen (TrackFields.h).
                MegaOpen::TrackFields::distinct(t, a, al);

                // Empty title is normal for a freshly paired phone (nothing played yet).
                g_media3.setTitle(t[0] ? t : "---");
                g_media3.setArtist(a);
                g_media3.setAlbum(al);

                switch (m.playbackState) {
                    case MediaInfo::PlaybackState::Playing:
                        g_media3.setState(MegaOpen::MediaScreen::State::Playing); break;
                    case MediaInfo::PlaybackState::Rewinding:
                        g_media3.setState(MegaOpen::MediaScreen::State::Rewinding); break;
                    case MediaInfo::PlaybackState::FastForwarding:
                        g_media3.setState(MegaOpen::MediaScreen::State::Forwarding); break;
                    default:
                        g_media3.setState(MegaOpen::MediaScreen::State::Paused); break;
                }
                g_media3.setProgress((uint16_t)m.elapsedAt(nowMs), (uint16_t)m.duration);
            }

            // The only place MediaScreen is written from the sources. Refills when:
            //   1. the track changed (g_mediaPending);
            //   2. once a second, the position (AMS only reports changes;
            //      elapsedAt() extrapolates; a bar cell is ~18 s of a 3-minute track);
            //   3. the router's active source or its liveness changed.
            void serviceMediaScreen(uint32_t now)
            {
                // The head-unit sources expire on silence, so they need the time.
                s_d.hu->setNow(now);
                if (s_d.app) s_d.app->setNow(now);

                static MediaInfo     s_shown;
                static uint32_t      s_mediaMs = 0;
                static IMediaSource* s_wasSrc = nullptr;
                static int8_t        s_wasLive = -1;      // -1: not yet decided either way

                IMediaSource* const src = s_d.router->activeSource();
                const bool live = s_d.router->active();

                // The cover on the pane (Scene::Cover): the app's, while the app is the
                // source on the glass; fetched once per track (its hash moves).
                if (s_d.app) {
                    static uint32_t s_coverHash = 0;
                    const uint32_t want = (src == s_d.app && live) ? s_d.app->artHash() : 0;
                    if (want != s_coverHash) {
                        static uint8_t s_cover[MegaOpen::MediaPane::BYTES];
                        if (!want)                       { g_pane.setCover(nullptr);  s_coverHash = 0; }
                        else if (s_d.app->art(s_cover))  {
                            g_pane.setCover(s_cover);
                            s_coverHash = want;
                            // The cover's last step on the board (the track's line below names its hash).
                            LOGI("media", "cover %08x: on the pane", (unsigned)want);
                        }
                    }
                }

                if (g_mediaPending || src != s_wasSrc || s_wasLive != (int8_t)live) {
                    // The copy is taken under the source's mutex, which the AMS
                    // writer (NimBLE) or a web reader may hold: at most 5 ms, and
                    // only this task waits for it now, at priority 2. A miss
                    // consumes nothing, so the refill happens on a later pass.
                    MediaInfo fresh;
                    if (live && !s_d.router->trySnapshot(fresh, 5)) {
                        ++s_mediaLockMisses;
                        return;
                    }
                    g_mediaPending = false;
                    s_wasSrc  = src;
                    s_wasLive = (int8_t)live;
                    s_shown = live ? fresh : MediaInfo{};
                    fillMediaScreen(s_shown, now, live);
                    s_mediaMs = now;

                    // A new (normalised) title owes a splash; only while live.
                    static char s_lastTitle[MegaOpen::MediaScreen::ROW_MAX * 2] = {0};
                    if (live && strcmp(s_lastTitle, g_media3.title()) != 0) {
                        snprintf(s_lastTitle, sizeof(s_lastTitle), "%s", g_media3.title());
                        g_media3.restartMarquee(now);
                        g_trackMs = now;                // Auto shows a new track (AUTO_TRACK_MS)
                        // What the rows got, once a track: the source, the three texts as the
                        // glass shows them, and the cover the app named (0: it has none).
                        LOGI("media", "track (%s): title \"%s\" artist \"%s\" album \"%s\" cover %08x",
                             s_d.router->sourceName(), g_media3.title(), g_media3.artist(), g_media3.album(),
                             (unsigned)((s_d.app && src == s_d.app) ? s_d.app->artHash() : 0));
                        if (g_splashMs && strcmp(s_lastTitle, "---") != 0)
                            g_splashDueMs = now + SPLASH_SETTLE_MS;
                    }

                    // Single-line fallback when the three-row screen is off. Posted
                    // with deliberate=false, or it would arm the glass hold and
                    // starve the pane.
                    if (!g_mediaAuto && live && s_d.ops->postText(g_media3.title(), /*deliberate=*/false))
                        s_postedThisPass = true;
                } else if (live && (uint32_t)(now - s_mediaMs) >= 1000) {
                    s_mediaMs = now;
                    // Only where there is a position (not the head unit).
                    if (g_media3.hasTransport())
                        g_media3.setProgress((uint16_t)s_shown.elapsedAt(now),
                                             (uint16_t)s_shown.duration);
                }
            }
        }
    }
}
#endif
