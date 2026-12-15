#include "../Features.h"
#if FEATURE_DISPLAY_CAN
#include "UiTaskOwn.h"

// The ui task's watch on the panel (App::Ui, UiTask.cpp runs it each pass):
// the counts PanelStatus publishes, acted on once each.
namespace App
{
    namespace Ui
    {
        namespace Own
        {
            // ---- what the panel task did since the last pass ----------------------
            // Counts, not events, so nothing is lost however long this task was
            // away; each one stands for a callback the old inline policy got.
            void watchPanel(const MegaOpen::PanelStatus& ps, uint32_t now)
            {
                // Sync changed (either edge): re-owe the clock, and resend the
                // pane: the panel forgets every layer on a new session, and the
                // pane only sends on change. The waits are dropped.
                if (ps.syncChanges != s_syncSeen) {
                    s_syncSeen = ps.syncChanges;
                    if (g_clockHhmm[0]) g_clockPending = true;
                    if (g_clockReq) { s_waits.forget(g_clockReq); g_clockReq = NO_TICKET; }
                    g_paneResend = true;
                    if (g_paneReq) { s_waits.forget(g_paneReq); g_paneReq = NO_TICKET; }
                    // And the rows: they are credited at post time, so a new
                    // session would otherwise keep a blank glass until they change.
                    g_media3.invalidate();
                }

                // A person's screen was accepted: hold the glass from now.
                const uint16_t deliberate = s_d.ops->deliberateSeq();
                if (deliberate != s_holdSeq) {
                    s_holdSeq = deliberate;
                    g_glassHeldUntilMs = now + g_glassHoldMs;
                    if (!g_glassHeldUntilMs) g_glassHeldUntilMs = 1;
                }

                // Clear: ends a splash or notification, takes a popup down, drops
                // the glass hold and forces the text and the pane to be sent again.
                const uint32_t clears = s_d.ops->clears();
                if (clears != s_clearsSeen) {
                    s_clearsSeen = clears;
                    g_glassHeldUntilMs = 0;
                    if (g_splashUntilMs) g_splashUntilMs = now;
                    g_popupUntilMs = now ? now : 1;
                    g_media3.invalidate();
                    g_paneResend = true;
                }

                // The handshake was re-run: re-owe the clock, and hold the 30 s
                // automatic resync off for a full period.
                const uint32_t resyncs = s_d.ops->resyncs();
                if (resyncs != s_resyncsSeen) {
                    const uint32_t n = resyncs - s_resyncsSeen;
                    s_resyncsSeen = resyncs;
                    s_lastAutoMs = now;
                    if (g_clockHhmm[0]) g_clockPending = true;
                    const uint32_t own = n < s_ownResyncs ? n : s_ownResyncs;
                    s_ownResyncs -= own;
                    if (n > own) LOGI("disp", "resync: FSMs reset, queue cleared (requested)");
                }

                const bool listenOnly = Diag::CanBench::listenOnly();
                // Re-arm the bring-up probe when listen-only is switched off.
                if (s_wasListenOnly && !listenOnly) {
                    s_tries = 0; s_ok = false; s_nextTryMs = now + 500;
                    LOGI("disp", "transmit enabled — retrying registration");
                }
                s_wasListenOnly = listenOnly;

                if (ps.synced != s_wasSynced) {
                    s_wasSynced = ps.synced;
                    LOGI("disp", "sync %s", s_wasSynced ? "ESTABLISHED" : "lost");
                    if (s_wasSynced) { s_tries = 0; s_ok = false; s_nextTryMs = now + 200; }
                }

                // ---- the opening phase, logged on change ---------------------------
                // Says what the opening is waiting for, e.g. stuck at Announced (panel
                // never heard us) vs AwaitPeerChannel (panel never opened its 1C1).
                {
                    static uint8_t s_phase = 0;
                    static bool s_phaseSeen = false;
                    if (!s_phaseSeen || ps.phase != s_phase) {
                        LOGI("disp", "phase %s -> %s",
                                       s_phaseSeen ? affa::phaseName((affa::Phase)s_phase) : "(boot)",
                                       affa::phaseName((affa::Phase)ps.phase));
                        s_phase = ps.phase;
                        s_phaseSeen = true;
                    }
                }

                // Why the last session ended.
                {
                    static uint32_t s_lostSeen = 0;
                    if (ps.sessionsLost != s_lostSeen) {
                        s_lostSeen = ps.sessionsLost;
                        LOGI("disp", "session lost (#%u): %s", (unsigned)ps.sessionsLost,
                                       affa::lossReasonName((affa::LossReason)ps.lastLoss));
                    }
                }

                // ---- registration: watch it, and get it back -------------------------
                // Losing FUNCSREG: the panel forgot us and the queue was cancelled.
                if (ps.registered != g_wasRegistered) {
                    g_wasRegistered = ps.registered;
                    if (!ps.registered) {
                        ++g_resyncs;
                        g_lastResyncMs = now;
                        LOGI("disp", "REGISTRATION LOST (#%u) — re-arming", (unsigned)g_resyncs);
                        // Re-owe the clock (the library restores power itself).
                        if (g_clockHhmm[0]) g_clockPending = true;
                        // The queue was cancelled: the credited rows never landed.
                        g_media3.invalidate();
                    } else {
                        LOGI("disp", "registered again after %u ms",
                                       (unsigned)(now - g_lastResyncMs));
                    }
                }

                // Resync after 30 s unregistered: begin() resets the FSMs, re-arms the
                // peer deadline and cancels the queue. 30 s, because normal recovery
                // (`61 11` + lazy 0x70 probes) takes a few seconds. From here
                // the library posts begin() to the panel task.
                {
                    const bool stuck = !ps.registered && g_lastResyncMs &&
                                       (uint32_t)(now - g_lastResyncMs) > 30000 &&
                                       (uint32_t)(now - s_lastAutoMs) > 30000;
                    if (stuck) {
                        s_lastAutoMs = now;
                        if (s_d.ops->postResync()) {
                            ++s_ownResyncs;
                            s_postedThisPass = true;
                        }
                        if (g_clockHhmm[0]) g_clockPending = true;
                        LOGI("disp", "resync: FSMs reset, queue cleared (unregistered 30 s)");
                    }
                }
            }
        }
    }
}
#endif
