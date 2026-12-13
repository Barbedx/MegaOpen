#pragma once
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <ArduinoJson.h>
#ifndef CLOUD_PAUSED            // set by platformio.ini (src/Features.h says what it does)
#define CLOUD_PAUSED 0
#endif
#include "Cloud.h"

// «Хмара»'s pure half (Cloud.h, docs/design/cloud-sync.md §2.2): what the
// board knows, as plain values, into the answers of GET /api/cloud and GET
// /api/cloud/devices; the POST bodies, checked whole, into calls on the
// owners (LogPush, CfgSync). No Arduino: env:native tests it against
// test/fixtures/cloud (test_cloud_api). Cloud.cpp fills the snapshot from
// LogPush::view and CfgSync::view and hands the calls to them.
namespace Cloud
{
    constexpr uint32_t LIMIT_MB_MAX = 5000;     // = LogPush::CAN_MB_MAX (static_assert in Cloud.cpp)
    constexpr size_t   ERR_MAX      = 48;
    constexpr size_t   REPO_LEN     = 100;      // = LogPush::REPO_MAX

    // One file's side (CfgSync::View), by CfgSync::File: Car, Settings, App.
    struct FileIn {
        bool     on = false, autoPull = false, busy = false, trial = false;
        CfgSync::Verdict verdict = CfgSync::Verdict::Unknown;
        char     sha[CfgSync::SHA_LEN + 1] = "";    // the board's copy (git's blob sha), "" not known
        char     err[ERR_MAX] = "";
        int      status = 0;                        // HTTP status of its last request
        uint32_t okAgoMs = 0;                       // 0: not checked this boot
    };

    // Everything GET /api/cloud says, read once.
    struct Snapshot {
        // the connection (LogPush)
        bool     hasToken = false;
        bool     stopped = false;       // LogPush::State::Stopped: GitHub refused the token or the repo
        bool     jobBusy = false;       // a network job runs or waits
        Via      via = Via::None;
        char     repo[REPO_LEN + 1] = "";
        char     device[DEVICE_MAX + 1] = "";
        char     name[NAME_BYTES + 1] = "";     // "" = the folder's id
        char     err[ERR_MAX] = "";
        int      lastStatus = 0;
        // the three files
        FileIn   file[3];
        // the log
        bool     logOn = false, logPushing = false;
        uint32_t logOkAgoMs = 0, queuedB = 0, lostB = 0, files = 0;
        // the CAN recording (goes with the log)
        bool     canOn = false, canSending = false, canBudget = false;
        uint32_t canMB = 200, canTodayB = 0;
    };

    // A field of a const struct into the answer. ArduinoJson 7.4 takes a
    // `const char (&)[N]` for a string literal and keeps only the pointer, so
    // `o["sha"] = f.sha` pointed into a Snapshot that was gone before the
    // answer was written (stack garbage on the bench, 1.21.0). As a plain
    // `const char*` the text is copied into the document.
    inline const char* str(const char* s) { return s; }

    inline bool refusedCode(const char* e)
    {
        return e && (!strcmp(e, "push_token") || !strcmp(e, "push_denied") || !strcmp(e, "push_repo"));
    }

    inline void agoOut(JsonObject o, uint32_t ms)
    {
        if (ms) o["okAgoS"] = ms / 1000;
        else    o["okAgoS"] = nullptr;
    }

    inline void actsOut(JsonObject o, uint8_t mask)
    {
        if (CLOUD_PAUSED) mask = 0;
        JsonArray a = o["acts"].to<JsonArray>();
        for (uint8_t b = ACT_CHECK; b <= ACT_PUSH; b <<= 1)
            if (mask & b) a.add(actId(b));
    }

    // GET /api/cloud. The token is not an input: it cannot come out.
    inline void build(const Snapshot& s, JsonObject out)
    {
        bool anyOn = s.logOn || s.canOn;
        bool fileRefused = false;
        const char* fileErr = "";
        int fileStatus = 0;
        for (const FileIn& f : s.file) {
            anyOn |= f.on;
            if (f.on && refusedCode(f.err) && !fileRefused) { fileRefused = true; fileErr = f.err; }
            if (f.on && f.status > 0 && !fileStatus) fileStatus = f.status;
        }
        const bool refused = s.stopped || fileRefused;
        const Conn conn = CLOUD_PAUSED ? Conn::Paused : connState(anyOn, s.hasToken, refused, s.via != Via::None);

        JsonObject c = out["conn"].to<JsonObject>();
        c["state"]      = connId(conn);
        c["via"]        = viaId(s.via);
        c["repo"]       = str(s.repo);
        c["device"]     = str(s.device);
        c["name"]       = s.name[0] ? s.name : s.device;
        c["hasToken"]   = s.hasToken;
        c["err"]        = s.err[0] ? s.err : fileErr;
        const int st    = s.lastStatus > 0 ? s.lastStatus : fileStatus;
        c["lastStatus"] = st > 0 ? (uint32_t)st : 0u;
        c["busy"]       = s.jobBusy;

        JsonArray cats = out["cats"].to<JsonArray>();
        for (uint8_t i = 0; i < CAT_COUNT; ++i) {
            const Cat cat = (Cat)i;
            JsonObject o = cats.add<JsonObject>();
            o["id"]  = catId(cat);
            o["dir"] = dirId(cat);
            if (isFile(cat)) {
                const FileIn& f = s.file[fileOf(cat)];
                const FileState fs = fileState(f.on, f.busy, f.verdict);
                o["on"]    = f.on;
                o["state"] = fileStateId(fs);
                agoOut(o, f.okAgoMs);
                o["err"]   = str(f.err);
                actsOut(o, fileActs(fs, s.hasToken));
                char path[DEVICE_MAX + 32];
                snprintf(path, sizeof(path), "%s/config/%s", s.device, fileName(cat));
                o["path"]  = path;
                o["sha"]   = str(f.sha);
                o["trial"] = cat == Cat::Settings && f.trial;
                if (cat == Cat::Car) o["autoPull"] = f.autoPull;
                continue;
            }
            const bool logs = cat == Cat::Logs;
            const bool on = logs ? s.logOn : s.canOn;
            UpState us = UpState::Off;
            if (on) us = s.stopped ? UpState::Stopped
                       : (logs ? s.logPushing : s.canSending) ? UpState::Sending
                       : UpState::Waiting;
            o["on"]    = on;
            o["state"] = upStateId(us);
            agoOut(o, on ? s.logOkAgoMs : 0);
            o["err"]   = on ? s.err : "";
            actsOut(o, upActs(cat, on, s.hasToken));
            if (logs) {
                o["queuedB"] = s.queuedB;
                o["lostB"]   = s.lostB;
                o["files"]   = s.files;
            } else {
                o["limitMB"] = s.canMB;
                o["todayB"]  = s.canTodayB;
                o["budget"]  = s.canBudget;
            }
        }
    }

    // ---- POST /api/cloud ----------------------------------------------------
    // The owners' setters; each argument may be null (unchanged). nullptr:
    // saved; else an error code.
    struct Setter {
        virtual const char* conn(const char* token, const char* repo) = 0;   // LogPush::set
        virtual const char* name(const char* n) = 0;                         // LogPush::setName
        virtual const char* file(Cat c, const bool* on, const bool* autoPull) = 0;   // CfgSync::set
        virtual const char* logs(const bool* on) = 0;                        // LogPush::set
        virtual const char* can(const bool* on, const uint32_t* mb) = 0;   // LogPush::setCan
        virtual ~Setter() = default;
    };

    // {repo?, token?, name?, cats?: {<id>: {on?, autoPull?, limitMB?}}}. All
    // of it is checked first: a body that names an unknown key, category or
    // switch, or carries a wrong type, changes nothing. The connection goes
    // first (LogPush checks the token and the repo before it writes), so a
    // refused token or repository also changes nothing. Each switch is its
    // own call: one category's change never touches another's.
    inline const char* applySet(JsonObjectConst body, Setter& s)
    {
        if (body.isNull()) return E_BODY;
        const char* token = nullptr;
        const char* repo = nullptr;
        const char* name = nullptr;
        struct Sw { bool hasOn = false, on = false, hasAuto = false, autoPull = false, hasMB = false; uint32_t mb = 0; };
        Sw sw[CAT_COUNT];
        for (JsonPairConst p : body) {
            const char* k = p.key().c_str();
            JsonVariantConst v = p.value();
            if (!strcmp(k, "token") || !strcmp(k, "repo") || !strcmp(k, "name")) {
                if (!v.is<const char*>()) return E_BODY;
                const char* t = v.as<const char*>();
                if (k[0] == 't') token = t; else if (k[0] == 'r') repo = t; else name = t;
                continue;
            }
            if (strcmp(k, "cats") || !v.is<JsonObjectConst>()) return E_BODY;
            for (JsonPairConst cp : v.as<JsonObjectConst>()) {
                Cat cat;
                if (!catFromId(cp.key().c_str(), cat) || !cp.value().is<JsonObjectConst>()) return E_CAT;
                Sw& w = sw[(uint8_t)cat];
                for (JsonPairConst sp : cp.value().as<JsonObjectConst>()) {
                    const char* sk = sp.key().c_str();
                    JsonVariantConst sv = sp.value();
                    if (!strcmp(sk, "on")) {
                        if (!sv.is<bool>()) return E_BODY;
                        w.hasOn = true; w.on = sv.as<bool>();
                    } else if (!strcmp(sk, "autoPull") && cat == Cat::Car) {
                        if (!sv.is<bool>()) return E_BODY;
                        w.hasAuto = true; w.autoPull = sv.as<bool>();
                    } else if (!strcmp(sk, "limitMB") && cat == Cat::Can) {
                        if (!sv.is<uint32_t>()) return E_BODY;
                        w.mb = sv.as<uint32_t>();
                        if (w.mb < 1 || w.mb > LIMIT_MB_MAX) return "push_can_mb";
                        w.hasMB = true;
                    } else {
                        return E_CAT;
                    }
                }
            }
        }
        if (name && nameCheck(name)) return E_NAME;

        const char* why = nullptr;
        if (token || repo) if ((why = s.conn(token, repo))) return why;
        if (name) if ((why = s.name(name))) return why;
        for (uint8_t i = 0; i < CAT_COUNT; ++i) {
            const Sw& w = sw[i];
            const Cat cat = (Cat)i;
            if (isFile(cat)) {
                if (w.hasOn || w.hasAuto)
                    if ((why = s.file(cat, w.hasOn ? &w.on : nullptr, w.hasAuto ? &w.autoPull : nullptr))) return why;
            } else if (cat == Cat::Logs) {
                if (w.hasOn) if ((why = s.logs(&w.on))) return why;
            } else if (w.hasOn || w.hasMB) {
                if ((why = s.can(w.hasOn ? &w.on : nullptr, w.hasMB ? &w.mb : nullptr))) return why;
            }
        }
        return nullptr;
    }

    // ---- POST /api/cloud/act ------------------------------------------------
    struct Actor {
        virtual bool on(Cat c) = 0;                                   // the category's switch
        virtual const char* file(Cat c, const char* what) = 0;        // CfgSync::act
        virtual void logsNow() = 0;                                   // LogPush::pushSoon
        virtual ~Actor() = default;
    };

    // `cat` nullptr: what must be "sync": every file that is on is checked,
    // the log (when on) pushed, at the next pass online. Else a file takes
    // check, pull or push; the log push only.
    inline const char* applyAct(const char* cat, const char* what, Actor& a)
    {
        if (!what) return E_WHAT;
        if (!cat) {
            if (strcmp(what, "sync")) return E_WHAT;
            for (uint8_t i = 0; i < CAT_COUNT; ++i) {
                const Cat c = (Cat)i;
                if (!isFile(c) || !a.on(c)) continue;
                if (const char* why = a.file(c, actId(ACT_CHECK))) return why;
            }
            if (a.on(Cat::Logs)) a.logsNow();
            return nullptr;
        }
        Cat c;
        if (!catFromId(cat, c)) return E_CAT;
        const uint8_t bit = actFromId(what);
        if (!bit) return E_WHAT;
        if (isFile(c)) return a.file(c, what);
        if (c == Cat::Logs && bit == ACT_PUSH) { a.logsNow(); return nullptr; }
        return E_WHAT;
    }

    // ---- GET /api/cloud/devices ---------------------------------------------
    struct DeviceRow {
        char     id[DEVICE_MAX + 1] = "";
        char     name[NAME_BYTES + 1] = "";
        char     env[16] = "";
        char     fw[24] = "";
        uint32_t boots = 0;
        char     seen[24] = "";
    };

    enum class DevState : uint8_t { Idle, Loading, Ok, Err };
    inline const char* devStateId(DevState s)
    {
        switch (s) {
            case DevState::Loading: return "loading";
            case DevState::Ok:      return "ok";
            case DevState::Err:     return "err";
            default:                return "idle";
        }
    }

    // GitHub's listing of the repository's root (GET contents/: [{name,
    // type}, ...]) into the board folders it holds, at most `cap`, `self`
    // always among them when it is there. Anything else (files, other
    // folders) is not a board. Returns how many; -1: not a listing.
    inline int rootDirs(const char* json, size_t n, const char* self, char (*ids)[DEVICE_MAX + 1], uint8_t cap)
    {
        JsonDocument filter;
        filter[0]["name"] = true;
        filter[0]["type"] = true;
        JsonDocument d;
        if (deserializeJson(d, json, n, DeserializationOption::Filter(filter)) || !d.is<JsonArrayConst>()) return -1;
        uint8_t k = 0;
        for (JsonObjectConst e : d.as<JsonArrayConst>()) {
            const char* nm = e["name"] | "";
            if (strcmp(e["type"] | "", "dir") || !isDeviceDir(nm)) continue;
            const bool me = self && !strcmp(nm, self);
            if (k >= cap) {
                // full: the board's own folder takes the last place
                if (me && cap) snprintf(ids[cap - 1], DEVICE_MAX + 1, "%s", nm);
                continue;
            }
            snprintf(ids[k++], DEVICE_MAX + 1, "%s", nm);
        }
        return k;
    }

    // A folder's device.json ({name, env, fw, boots, seen}) into its row.
    // Whatever is missing or wrong stays empty; the name falls back to the id.
    // false: not a card (the row keeps the id only).
    inline bool deviceCard(const char* json, size_t n, DeviceRow& r)
    {
        JsonDocument d;
        bool ok = json && !deserializeJson(d, json, n) && d.is<JsonObjectConst>();
        if (ok) {
            const char* nm = d["name"] | "";
            if (!nameCheck(nm)) snprintf(r.name, sizeof(r.name), "%s", nm);
            snprintf(r.env, sizeof(r.env), "%s", d["env"] | "");
            snprintf(r.fw, sizeof(r.fw), "%s", d["fw"] | "");
            r.boots = d["boots"].is<uint32_t>() ? d["boots"].as<uint32_t>() : 0;
            snprintf(r.seen, sizeof(r.seen), "%s", d["seen"] | "");
        }
        if (!r.name[0]) snprintf(r.name, sizeof(r.name), "%s", r.id);
        return ok;
    }

    // The answer: this board first, then the newest `seen` (ISO dates sort as
    // text), the ones never seen last, by id.
    inline void buildDevices(DevState st, const char* err, uint32_t agoMs, const DeviceRow* rows, uint8_t n,
                             const char* self, JsonObject out)
    {
        out["state"] = devStateId(st);
        out["err"]   = err ? err : "";
        if (agoMs) out["agoS"] = agoMs / 1000;
        else       out["agoS"] = nullptr;
        uint8_t order[DEVICES_MAX];
        if (n > DEVICES_MAX) n = DEVICES_MAX;
        for (uint8_t i = 0; i < n; ++i) order[i] = i;
        auto before = [&](const DeviceRow& a, const DeviceRow& b) {
            const bool am = self && !strcmp(a.id, self), bm = self && !strcmp(b.id, self);
            if (am != bm) return am;
            const int s = strcmp(a.seen, b.seen);
            if (s) return s > 0;
            return strcmp(a.id, b.id) < 0;
        };
        for (uint8_t i = 1; i < n; ++i)
            for (uint8_t j = i; j > 0 && before(rows[order[j]], rows[order[j - 1]]); --j) {
                const uint8_t t = order[j]; order[j] = order[j - 1]; order[j - 1] = t;
            }
        JsonArray list = out["list"].to<JsonArray>();
        for (uint8_t i = 0; i < n; ++i) {
            const DeviceRow& r = rows[order[i]];
            JsonObject o = list.add<JsonObject>();
            o["id"]    = str(r.id);
            o["name"]  = r.name[0] ? r.name : r.id;
            o["env"]   = str(r.env);
            o["fw"]    = str(r.fw);
            o["boots"] = r.boots;
            o["seen"]  = str(r.seen);
            o["self"]  = self && !strcmp(r.id, self);
        }
    }
}
