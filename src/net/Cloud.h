#pragma once
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include "../Features.h"
#include "CfgSyncLogic.h"

// «Хмара» (docs/design/cloud-sync.md): everything the board keeps on GitHub,
// as one answer for the web page and the app. A thin facade over LogPush (the
// connection: token, repository, the board's folder and name; the log and the
// CAN recording going up) and CfgSync (the three files kept in step both
// ways). It has no state and no NVS of its own.
//
//   GET  /api/cloud              json(): {conn, cats[5]}
//   POST /api/cloud              set(): {repo?, token?, name?, cats?: {<id>: {on?, autoPull?, limitMB?}}}
//   POST /api/cloud/act          act(): {what: "sync"} or {cat, what: "check|pull|push"}
//   GET  /api/cloud/devices      devices(): the boards in the repository (§2.6)
//   GET|PUT /api/cloud/file/app  CfgSync::appText / CfgSync::appPut (the app's file)
// An error reply is text/plain with a code (e.<code> in web/i18n, the same in
// the app's strings_cloud.xml). The token never goes back, in no answer.
//
// THE CONTRACT IS THE EXAMPLES: test/fixtures/cloud/*.json (ok, no_token,
// refused, conflict, offline: GET /api/cloud; devices: GET /api/cloud/devices;
// device: <device>/device.json on GitHub; requests: the POST bodies). The
// board's tests and the app's parse the same files; test_cloud checks them
// against the ids and rules below.
//
// The part above `#if FEATURE_LOG_PUSH` is pure: env:native tests it.
namespace Cloud
{
    // ---- sizes ----------------------------------------------------------
    constexpr size_t  NAME_CHARS   = 24;            // the board's name, in characters (UTF-8 code points)
    constexpr size_t  NAME_BYTES   = NAME_CHARS * 4;  // its storage, NUL not counted
    constexpr size_t  DEVICE_MAX   = 15;            // "mo-XXXX" and room
    constexpr uint8_t DEVICES_MAX  = 8;             // boards listed from the repository's root
    constexpr size_t  APP_FILE_MAX = 16 * 1024;     // the app's file: JSON, at most this
    // Under <repo>/<device>/: the board's card, written once a boot (after the
    // first log file) and after a rename.
    constexpr const char* DEVICE_FILE = "device.json";
    // The folder's prefix: mo-XXXX, the MAC's low 16 bits in upper-case hex,
    // the same digits as the access point's MegaOpen-XXXX. Never renamed.
    constexpr const char* DEVICE_PREFIX = "mo-";

    // ---- the connection: conn.state, conn.via ---------------------------
    enum class Conn : uint8_t {
        Off,        // every category switched off: nothing to do
        Ok,         // a token, something on, GitHub answers
        NoToken,    // no token stored
        Refused,    // GitHub refused the token or the repository (conn.err says which)
        Offline,    // a token and something on, but no way out or no answer
    };
    constexpr uint8_t CONN_COUNT = 5;
    inline const char* connId(Conn c)
    {
        switch (c) {
            case Conn::Ok:      return "ok";
            case Conn::NoToken: return "no_token";
            case Conn::Refused: return "refused";
            case Conn::Offline: return "offline";
            default:            return "off";
        }
    }
    // The order the states win in: off first (the owner said so), then what
    // the owner must fix.
    inline Conn connState(bool anyOn, bool hasToken, bool refused, bool online)
    {
        if (!anyOn) return Conn::Off;
        if (!hasToken) return Conn::NoToken;
        if (refused) return Conn::Refused;
        if (!online) return Conn::Offline;
        return Conn::Ok;
    }

    enum class Via : uint8_t { None, Wifi, App };   // the app: AppLink::netOpen over USB or BLE
    constexpr uint8_t VIA_COUNT = 3;
    inline const char* viaId(Via v)
    {
        switch (v) {
            case Via::Wifi: return "wifi";
            case Via::App:  return "app";
            default:        return "none";
        }
    }

    // ---- the categories: cats[], always all five, in this order ---------
    enum class Cat : uint8_t { Settings, Car, App, Logs, Can };
    constexpr uint8_t CAT_COUNT = 5;
    inline const char* catId(Cat c)
    {
        switch (c) {
            case Cat::Settings: return "settings";
            case Cat::Car:      return "car";
            case Cat::App:      return "app";
            case Cat::Logs:     return "logs";
            default:            return "can";
        }
    }
    // false: not a category.
    inline bool catFromId(const char* id, Cat& out)
    {
        if (!id) return false;
        for (uint8_t i = 0; i < CAT_COUNT; ++i)
            if (!strcmp(id, catId((Cat)i))) { out = (Cat)i; return true; }
        return false;
    }
    // The three files (CfgSync), both ways; the log and the CAN recording go up only.
    inline bool isFile(Cat c) { return c == Cat::Settings || c == Cat::Car || c == Cat::App; }
    inline const char* dirId(Cat c) { return isFile(c) ? "both" : "up"; }
    // A file category's CfgSync::File (Car = 0, Settings = 1, App = 2).
    inline uint8_t fileOf(Cat c) { return c == Cat::Car ? 0 : c == Cat::Settings ? 1 : 2; }
    // The file's name under <device>/config/.
    inline const char* fileName(Cat c)
    {
        return c == Cat::Settings ? "settings.json" : c == Cat::Car ? "car.json" : "app.json";
    }

    // A file's state. ahead = the board's copy is newer, behind = GitHub's is.
    enum class FileState : uint8_t { Off, Unknown, Same, Ahead, Behind, Conflict, Sending };
    constexpr uint8_t FILE_STATE_COUNT = 7;
    inline const char* fileStateId(FileState s)
    {
        switch (s) {
            case FileState::Unknown:  return "unknown";
            case FileState::Same:     return "same";
            case FileState::Ahead:    return "ahead";
            case FileState::Behind:   return "behind";
            case FileState::Conflict: return "conflict";
            case FileState::Sending:  return "sending";
            default:                  return "off";
        }
    }
    inline FileState fileState(bool on, bool busy, CfgSync::Verdict v)
    {
        if (!on) return FileState::Off;
        if (busy) return FileState::Sending;
        switch (v) {
            case CfgSync::Verdict::Same:     return FileState::Same;
            case CfgSync::Verdict::Push:     return FileState::Ahead;
            case CfgSync::Verdict::Pull:     return FileState::Behind;
            case CfgSync::Verdict::Conflict: return FileState::Conflict;
            default:                         return FileState::Unknown;
        }
    }

    // The log's and the CAN recording's state (LogPush::State, CAN: today's
    // limit reached is still Waiting, with budget: true).
    enum class UpState : uint8_t { Off, Waiting, Sending, Stopped };
    constexpr uint8_t UP_STATE_COUNT = 4;
    inline const char* upStateId(UpState s)
    {
        switch (s) {
            case UpState::Waiting: return "waiting";
            case UpState::Sending: return "sending";
            case UpState::Stopped: return "stopped";
            default:               return "off";
        }
    }

    // ---- acts: the buttons the board takes now --------------------------
    // A bit each; acts[] lists them in this order. The board decides, the
    // screens draw a button for each and nothing else: «перевірити» while a
    // file is on and not sending, «взяти»/«надіслати» only when the sides
    // differ; the log's «зараз» while it is on. The CAN recording goes with
    // the log: no act of its own. Without a token, none.
    enum Act : uint8_t { ACT_CHECK = 1, ACT_PULL = 2, ACT_PUSH = 4 };
    constexpr uint8_t ACT_COUNT = 3;
    inline const char* actId(uint8_t bit)
    {
        return bit == ACT_CHECK ? "check" : bit == ACT_PULL ? "pull" : bit == ACT_PUSH ? "push" : "";
    }
    // "check|pull|push" to its bit, 0 when none.
    inline uint8_t actFromId(const char* id)
    {
        if (!id) return 0;
        for (uint8_t b = ACT_CHECK; b <= ACT_PUSH; b <<= 1)
            if (!strcmp(id, actId(b))) return b;
        return 0;
    }
    inline uint8_t fileActs(FileState s, bool hasToken)
    {
        if (!hasToken || s == FileState::Off || s == FileState::Sending) return 0;
        if (s == FileState::Ahead || s == FileState::Behind || s == FileState::Conflict)
            return ACT_CHECK | ACT_PULL | ACT_PUSH;
        return ACT_CHECK;
    }
    inline uint8_t upActs(Cat c, bool on, bool hasToken)
    {
        return c == Cat::Logs && on && hasToken ? ACT_PUSH : 0;
    }

    // ---- names and folders ----------------------------------------------
    // Characters in a UTF-8 string (code points; a broken sequence counts its bytes).
    inline size_t utf8Len(const char* s)
    {
        size_t n = 0;
        for (; s && *s; ++s)
            if (((uint8_t)*s & 0xC0) != 0x80) ++n;
        return n;
    }
    // A name the owner gave: nullptr when fine, else an error code. "" is
    // fine: the name goes back to the folder's id.
    inline const char* nameCheck(const char* s)
    {
        if (!s) return "cl_name";
        if (strlen(s) > NAME_BYTES || utf8Len(s) > NAME_CHARS) return "cl_name";
        for (const char* p = s; *p; ++p)
            if ((uint8_t)*p < 0x20 || *p == 0x7F) return "cl_name";
        return nullptr;
    }
    // A board's folder in the repository's root: "mo-" and four upper-case hex digits.
    inline bool isDeviceDir(const char* s)
    {
        if (!s || strncmp(s, DEVICE_PREFIX, 3) || strlen(s) != 7) return false;
        for (uint8_t i = 3; i < 7; ++i)
            if (!((s[i] >= '0' && s[i] <= '9') || (s[i] >= 'A' && s[i] <= 'F'))) return false;
        return true;
    }

    // Error codes this facade adds (words: e.<code>); the rest are LogPush's
    // (push_*) and CfgSync's (sync_*).
    constexpr const char* E_BODY    = "cl_body";      // the body is not the JSON the route takes
    constexpr const char* E_CAT     = "cl_cat";       // no such category, or it has no such switch
    constexpr const char* E_WHAT    = "cl_what";      // no such act, or not for this category
    constexpr const char* E_NAME    = "cl_name";      // the name: too long or a control character
    constexpr const char* E_APP_JSON = "cl_app_json"; // the app's file is not JSON
    constexpr const char* E_APP_BIG = "cl_app_big";   // the app's file is over APP_FILE_MAX
}

#if FEATURE_LOG_PUSH
#include <ArduinoJson.h>

namespace Cloud
{
    // GET /api/cloud: conn and the five cats, as the examples. httpd.
    void json(JsonObject out);

    // POST /api/cloud. Each part may be absent (unchanged); an empty token
    // keeps the stored one; an empty name goes back to the folder's id. All
    // of it is checked before any of it is saved. nullptr: saved; else an
    // error code (E_*, push_*, sync_*).
    const char* set(JsonObjectConst body);

    // POST /api/cloud/act. `cat` nullptr with what "sync": every category
    // that is on, at the next pass when online (the files checked, the log
    // pushed). Else a category and one of its acts. nullptr: queued.
    const char* act(const char* cat, const char* what);

    // GET /api/cloud/devices: {state: "idle|loading|ok|err", err, agoS, list:
    // [{id, name, env, fw, boots, seen, self}]} as devices.json. `refresh`
    // (the page's «оновити», or the list older than a minute when «Хмара»
    // opens) starts one read of the repository's root and each mo-* folder's
    // device.json on the network worker, DEVICES_MAX at most; the answer is
    // what is known now. Another board's folder is never read further than
    // its device.json and never written. httpd.
    void devices(JsonObject out, bool refresh);
}
#endif
