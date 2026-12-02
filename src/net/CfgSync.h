#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../Features.h"
#include "../cfg/SettingsSync.h"
#include "CfgSyncLogic.h"

// Two files of the board kept in step with a copy on GitHub, in the log
// push's repository and with its token:
//   <repo>/<device>/config/car.json        the car file (/cfg/car.json: the
//                                          bindings, the head unit's fields,
//                                          the formulas, the rules)
//   <repo>/<device>/config/settings.json   the board's settings (the registry,
//                                          cfg/SettingsSync.h)
// so the owner sees at home what is set, edits it there, and the board takes
// it back.
//
// UP, by itself: a minute after a file changed (and once after boot) the
// board reads GitHub's copy and, when only the board's side moved, PUTs its
// own. DOWN: the car file by the owner's button «Взяти з GitHub» or the
// switch «брати автоматично» (the boot's first check only); the SETTINGS
// file by itself, at every check (the first, 45 s after the link comes up,
// then every 10 minutes): the owner edits it at home and the board takes it
// when only GitHub's side changed. Changed on both sides is a conflict:
// shown, nothing is overwritten until one of the two buttons says which side
// wins.
//
// A copy coming down is checked whole before any of it is applied, and the
// car file it replaces is kept as /cfg/car.prev. What the board then writes
// is its own wording of it, so a hand-edited copy is pushed back once,
// normalised.
//
// A settings copy that needs a reboot (a setting read once at boot) reboots
// the board at once, 3 s later, moving or not (the owner's call, 2026-12-02:
// the car is only read). A change to a RISKY entry (cfg/SettingsSync.h: the
// CAN speed, the panel, the head unit's link) goes on a trial: the old
// values are kept, and after TRIAL_S of the next boot every bus the change
// could break must show life, or the old values go back and the board
// reboots again.
//
// The job runs on the network worker (NetJob.h), one file a job.
#if FEATURE_LOG_PUSH
namespace CfgSync
{
    enum class File : uint8_t { Car = 0, Settings = 1 };
    constexpr uint8_t FILES = 2;

    // setup(), after LogPush::begin() and CarStore::begin().
    void begin();
    // net_svc, every pass.
    void tick(uint32_t now, bool online);
    // The file was just written by its owner (CarStore's hook, the settings
    // form's). Any task.
    void changed(File f);

    // Applies a copy from GitHub: the text of the file. nullptr = applied and
    // saved; else an error code. `reboot`: the board must reboot for it to
    // take. Called on the network worker.
    using ApplyFn = const char* (*)(const char* json, size_t n, bool& reboot);
    // The board's file as text, NUL-terminated, in a PsHeap block the caller
    // frees; `n` its length. nullptr: not ready, busy or no memory.
    using TextFn = char* (*)(size_t& n);
    // Which buses show life now (the trial's evidence).
    using AliveFn = bool (*)(Cfg::SettingsSync::Alive& out);

    void setApply(ApplyFn car);
    // The settings file: its text, how a copy is applied, the evidence for a
    // trial, and how the old values go back (an ApplyFn on the undo text).
    void setSettings(TextFn text, ApplyFn apply, AliveFn alive, ApplyFn undo);

    // A pulled settings copy is about to change risky entries: `undoJson` is
    // their present values (one object), `buses` what they can break. Written
    // to NVS before the change is applied; the next boot judges it.
    void armTrial(const char* undoJson, uint8_t buses);
    // The change was refused after arming: no trial.
    void disarmTrial();

    struct View {
        bool     on = false, autoPull = false, ready = false, busy = false;
        Verdict  verdict = Verdict::Unknown;
        char     base[SHA_LEN + 1] = "", local[SHA_LEN + 1] = "", remote[SHA_LEN + 1] = "";
        char     err[40] = "";          // a code for the page (e.<code>), "" none
        int      lastStatus = 0;        // HTTP status of the last request, 0 none
        uint32_t checkedAgoMs = 0;      // 0: not checked this boot
        uint32_t pushes = 0, pulls = 0; // this boot
        char     path[160] = "";        // <repo>/<device>/config/<file>
        bool     trial = false;         // a risky change is on trial (settings)
    };
    void view(File f, View& out);

    // httpd. nullptr: saved; else an error code. The switches are shared.
    const char* set(const bool* on, const bool* autoPull);
    // "check", "pull" (GitHub's copy wins) or "push" (the board's wins): at
    // the next pass when online. nullptr: queued.
    const char* act(File f, const char* what);
}
#endif
