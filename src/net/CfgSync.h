#pragma once
#include <stddef.h>
#include <stdint.h>
#include "../Features.h"
#include "../cfg/SettingsSync.h"
#include "CfgSyncLogic.h"

// Three files of the board kept in step with a copy on GitHub, in the log
// push's repository and with its token:
//   <repo>/<device>/config/car.json        the car file (/cfg/car.json: the
//                                          bindings, the head unit's fields,
//                                          the formulas, the rules)
//   <repo>/<device>/config/settings.json   the board's settings (the registry,
//                                          cfg/SettingsSync.h)
//   <repo>/<device>/config/app.json        the Companion app's settings
//                                          (APP_PATH): the app hands the board
//                                          its file; the board does not read
//                                          it, only checks it is one JSON
//                                          object of at most APP_MAX bytes
//                                          (docs/design/cloud-sync.md §2.3)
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
// wins. The APP file goes like the settings file (up after the app's PUT,
// down by itself at every check: the board does not read it, so taking it
// costs nothing); while the board has none, GitHub's copy is newer.
//
// Each file has its own switch (NVS "cfgsync" ON_KEYS, CfgSyncLogic.h): off,
// it is neither checked nor sent, and its buttons answer "sync_off".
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
    enum class File : uint8_t { Car = 0, Settings = 1, App = 2 };
    constexpr uint8_t FILES = 3;
    // The app's file on the board's flash, and its size limit (= Cloud::APP_FILE_MAX).
    constexpr const char* APP_PATH = "/cfg/app.json";
    constexpr size_t      APP_MAX  = 16 * 1024;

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
        // on: this file's switch; autoPull: the car file's only (false for the others).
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

    // ONLY for /api/cfgsync (WebUiLogPush.cpp), and goes with it when cloud
    // S1 removes that route: `on` to both config files, as the old shared
    // switch was. Everything else uses the per-file set() below.
    const char* set(const bool* on, const bool* autoPull);

    // A switch per file (NVS "cfgsync": onCar, onSet, onApp; the old shared
    // "on" moved into the three by cfg/Migrations' v12 and was dropped).
    // autoPull is the car file's only: for another file it is "cl_cat". Each
    // argument may be null (unchanged). nullptr: saved; else an error code.
    const char* set(File f, const bool* on, const bool* autoPull);

    // The app's file (GET|PUT /api/cloud/file/app). appText: its text,
    // NUL-terminated, in a PsHeap block the caller frees, `n` its length;
    // nullptr: none yet (the route answers 404). appPut: checked whole (JSON,
    // at most APP_MAX: else "cl_app_json" / "cl_app_big"), written to
    // APP_PATH and marked changed (it goes up a minute later when its switch
    // is on). nullptr: saved; else an error code. Any task.
    char*       appText(size_t& n);
    const char* appPut(const char* json, size_t n);
    // "check", "pull" (GitHub's copy wins) or "push" (the board's wins): at
    // the next pass when online. nullptr: queued; else "cl_what" (no such
    // act), "sync_no_token" or "sync_off" (the file's switch is off).
    const char* act(File f, const char* what);
}
#endif
