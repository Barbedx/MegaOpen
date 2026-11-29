#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../Features.h"
#include "CfgSyncLogic.h"

// The car file (/cfg/car.json: the bindings, the head unit's fields, the
// formulas, the rules) kept in step with a copy on GitHub, in the log push's
// repository and with its token:
//   <repo>/<device>/config/car.json
// so the owner sees at home what is bound to what, edits it there, and the
// board takes it back.
//
// UP, by itself: a minute after the file changed (and once after boot) the
// board reads GitHub's copy and, when only the board's side moved, PUTs its
// own. DOWN, by the owner: the button «Взяти з GitHub», or the switch «брати
// автоматично», which lets the boot's first check take a copy only GitHub's
// side changed. Changed on both sides is a conflict: shown, nothing is
// overwritten until one of the two buttons says which side wins.
//
// A copy coming down is checked whole before any of it is applied (the
// settings file's import, WebUi::mapFromFile), and the file it replaces is
// kept as /cfg/car.prev. What the board then writes is its own wording of it,
// so a hand-edited copy is pushed back once, normalised.
//
// The job runs on the network worker (NetJob.h), one file a job.
#if FEATURE_LOG_PUSH
namespace CfgSync
{
    // setup(), after LogPush::begin() and CarStore::begin().
    void begin();
    // net_svc, every pass.
    void tick(uint32_t now, bool online);
    // The car file was just written (CarStore's hook). Any task.
    void changed();

    // Applies a copy from GitHub: the text of the file. nullptr = applied and
    // saved; else an error code. Called on the network worker.
    using ApplyFn = const char* (*)(const char* json, size_t n);
    void setApply(ApplyFn fn);

    struct View {
        bool     on = false, autoPull = false, ready = false, busy = false;
        Verdict  verdict = Verdict::Unknown;
        char     base[SHA_LEN + 1] = "", local[SHA_LEN + 1] = "", remote[SHA_LEN + 1] = "";
        char     err[40] = "";          // a code for the page (e.<code>), "" none
        int      lastStatus = 0;        // HTTP status of the last request, 0 none
        uint32_t checkedAgoMs = 0;      // 0: not checked this boot
        uint32_t pushes = 0, pulls = 0; // this boot
        char     path[160] = "";        // <repo>/<device>/config/car.json
    };
    void view(View& out);

    // httpd. nullptr: saved; else an error code.
    const char* set(const bool* on, const bool* autoPull);
    // "check", "pull" (GitHub's copy wins) or "push" (the board's wins): at
    // the next pass when online. nullptr: queued.
    const char* act(const char* what);
}
#endif
