#include "ScreenStore.h"
#if FEATURE_DISPLAY_CAN
#include <LittleFS.h>
#include <new>
#include <string.h>
#include "../cfg/Settings.h"
#include "../utils/Locks.h"
#include "../utils/Log.h"
#include "../utils/PsHeap.h"
#include "../utils/PsramJson.h"
#if FEATURE_LOGFS
#include "../utils/LogFile.h"
#endif

namespace App
{
    namespace Screens
    {
        namespace
        {
            constexpr const char* DIR = "/cfg";
            constexpr const char* TMP = "/cfg/screens.tmp";
            constexpr const char* SEL = "/cfg/screen.sel";
            constexpr const char* SEL_TMP = "/cfg/screen.tmp";

            // docs/screen-profiles.default.json: the screens of a board with no file.
            const char kDefault[] =
#include "../display/ScreenDefaults.inc"
                ;
            const char kTestOffset[] =
#include "../display/ScreenTestOffset.inc"
                ;
            // Of the built-in file, the firmware's screens it redraws (#368's
            // table, docs/screen-profile-2.md); its other firmware-screen ids
            // (music, car ...) are references, and oem_* the OEM's, for the
            // previewer. An uploaded file redraws every screen it names.
            const char* const kBuiltinRedraws[] = {"street", "box", "box_climate", "box_fuel", "box_engine"};

            Staged<Active, true> g_staged;
            bool g_ready = false;
            bool g_placed = false;
            // The state below; httpd and net_svc write it, one at a time.
            Locks::Mutex g_lock;
            constexpr uint32_t LOCK_WAIT_MS = 500;
            bool    g_builtin = true;      // no /cfg/screens.json: kDefault
            Id      g_active = "";         // the owner's choice (/cfg/screen.sel)
            Id      g_mode = "";           // the firmware's screen on the glass (Cfg::screenModeId)
            Id      g_shown = "";          // the profile staged for the ui task
            Id      g_ids[LIST_MAX];       // the knob's displays: the file's own screens
            uint8_t g_nIds = 0;
            Id      g_redraw[LIST_MAX];    // the firmware's screens the file redraws
            uint8_t g_nRedraw = 0;
            // Asked from the ui task, made on net_svc.
            Locks::Spin g_reqLock;
            Id      g_req = "", g_modeReq = "";
            bool    g_reqSet = false, g_modeSet = false;

            bool isScreenMode(const char* id)
            {
                for (uint8_t m = 0; m < (uint8_t)Cfg::ScreenMode::_Count; ++m)
                    if (!strcmp(id, Cfg::screenModeId(m))) return true;
                return false;
            }
            bool builtinRedraws(const char* id)
            {
                for (const char* r : kBuiltinRedraws) if (!strcmp(r, id)) return true;
                return false;
            }

            void listFrom(JsonVariantConst doc)
            {
                g_nIds = g_nRedraw = 0;
                for (JsonObjectConst p : doc["profiles"].as<JsonArrayConst>()) {
                    const char* id = p["id"] | "";
                    if (isScreenMode(id)) {
                        if ((!g_builtin || builtinRedraws(id)) && g_nRedraw < LIST_MAX)
                            snprintf(g_redraw[g_nRedraw++], sizeof(Id), "%s", id);
                    } else if (!(g_builtin && !strncmp(id, "oem_", 4)) && g_nIds < LIST_MAX) {
                        snprintf(g_ids[g_nIds++], sizeof(Id), "%s", id);
                    }
                }
            }

            bool writeFile(const char* tmp, const char* path, const char* data, size_t n)
            {
                File f = LittleFS.open(tmp, "w");
                if (!f) return false;
                const bool ok = f.write((const uint8_t*)data, n) == n && !f.getWriteError();
                f.close();
                if (!ok || !LittleFS.rename(tmp, path)) {
                    LittleFS.remove(tmp);
                    return false;
                }
                return true;
            }

            // The file, or the built-in one when there is none, into `doc`
            // (its pools in PSRAM). False: it does not parse.
            bool readFile(JsonDocument& doc)
            {
                File f = g_ready && LittleFS.exists(PATH) ? LittleFS.open(PATH, "r") : File();
                g_builtin = !f;
                if (!f) {
                    const DeserializationError e = deserializeJson(doc, kDefault);
                    if (e) LOGW("screen", "the built-in screens do not parse (%s)", e.c_str());
                    return !e;
                }
                const DeserializationError e = deserializeJson(doc, f);
                f.close();
                if (e) LOGW("screen", "%s does not parse (%s)", PATH, e.c_str());
                return !e;
            }

            // The profile that belongs on the glass: the owner's choice, else
            // the one that redraws the firmware's screen up, else none.
            const char* effective()
            {
                if (g_active[0]) return g_active;
                for (uint8_t i = 0; i < g_nRedraw; ++i) if (!strcmp(g_redraw[i], g_mode)) return g_mode;
                return "";
            }

            // Under g_lock: the effective profile to the ui task, unless it is
            // there already. `docIn` null: read when needed.
            void refresh(JsonVariantConst docIn, bool force = false)
            {
                const char* id = effective();
                if (!force && !strcmp(id, g_shown)) return;
                JsonDocument mine(&PsramJson::instance());
                JsonVariantConst doc = docIn;
                if (!strcmp(id, TEST_ID)) {
                    if (deserializeJson(mine, kTestOffset)) return;
                    doc = mine.as<JsonVariantConst>();
                }
                if (*id && doc.isNull()) {
                    if (!readFile(mine)) return;
                    doc = mine.as<JsonVariantConst>();
                }
                const bool ok = g_staged.edit([&](Active& a) {
                    a.on = *id && MegaOpen::Screen::load(doc, id, a.p);
                    ++a.seq;
                }, LOCK_WAIT_MS);
                if (!ok) { LOGW("screen", "the ui task's copy is busy: %s not staged", *id ? id : "none"); return; }
                snprintf(g_shown, sizeof(g_shown), "%s", id);
                LOGI("screen", "on the glass: %s%s", *id ? id : "the firmware's screen",
                     *id && !g_active[0] ? " (redraws the firmware's)" : "");
            }
        }

        Staged<Active, true>& staged() { return g_staged; }
        bool ready() { return g_ready; }
        bool placed() { return g_placed; }
        bool builtin() { return g_builtin; }
        const char* defaultText() { return kDefault; }

        void begin()
        {
            auto* a = (Active*)PsHeap::malloc(sizeof(Active));
            auto* b = (Active*)PsHeap::malloc(sizeof(Active));
            if (!a || !b) {
                LOGW("screen", "no memory for the screen profiles (%u B): the firmware's screens only",
                     (unsigned)(2 * sizeof(Active)));
                PsHeap::free(a);
                PsHeap::free(b);
                return;
            }
            g_staged.place(new (a) Active(), new (b) Active());
            g_placed = true;
#if FEATURE_LOGFS
            if (LogFile::mounted()) {
                if (!LittleFS.exists(DIR)) LittleFS.mkdir(DIR);
                g_ready = true;
                File s = LittleFS.open(SEL, "r");
                if (s) {
                    const size_t n = s.readBytes(g_active, sizeof(g_active) - 1);
                    g_active[n] = 0;
                    s.close();
                }
            } else {
                LOGW("screen", "no file system: the built-in screens, nothing stored this boot");
            }
#endif
            JsonDocument doc(&PsramJson::instance());
            if (!readFile(doc)) return;
            listFrom(doc.as<JsonVariantConst>());
            LOGI("screen", "%s: %u display(s), %u screen(s) redrawn, choice %s", g_builtin ? "built-in screens" : PATH,
                 (unsigned)g_nIds, (unsigned)g_nRedraw, g_active[0] ? g_active : "none");
            refresh(doc.as<JsonVariantConst>(), true);
        }

        void active(char* out, size_t cap)
        {
            if (!cap) return;
            if (!g_lock.take(LOCK_WAIT_MS)) { out[0] = 0; return; }
            snprintf(out, cap, "%s", g_active);
            g_lock.give();
        }

        const char* save(const char* json, size_t n, MegaOpen::Screen::Errors& e, uint16_t& count)
        {
            count = 0;
            if (!g_ready) return "no_fs";
            if (n > FILE_MAX) return "too_big";
            JsonDocument doc(&PsramJson::instance());
            if (deserializeJson(doc, json, n)) return "bad_json";
            if (doc.overflowed()) return "no_memory";
            if (!MegaOpen::Screen::check(doc.as<JsonVariantConst>(), e, &PsramJson::instance())) return "schema";
            count = (uint16_t)doc["profiles"].size();
            if (!g_lock.take(LOCK_WAIT_MS)) return "busy";
            const char* why = nullptr;
            if (!writeFile(TMP, PATH, json, n)) why = "file_failed";
            else {
                g_builtin = false;
                // The choice stays while its id is in the new file.
                bool still = !strcmp(g_active, TEST_ID);
                for (JsonObjectConst p : doc["profiles"].as<JsonArrayConst>())
                    still = still || !strcmp(p["id"] | "", g_active);
                if (g_active[0] && !still) {
                    LOGI("screen", "profile %s is not in the new file: the firmware's screens", g_active);
                    g_active[0] = 0;
                    LittleFS.remove(SEL);
                }
                listFrom(doc.as<JsonVariantConst>());
                LOGI("screen", "%s: %u B, %u profile(s)", PATH, (unsigned)n, (unsigned)count);
                refresh(doc.as<JsonVariantConst>(), true);
            }
            g_lock.give();
            return why;
        }

        const char* select(const char* id)
        {
            if (!id) id = "";
            JsonDocument doc(&PsramJson::instance());
            if (!g_lock.take(LOCK_WAIT_MS)) return "busy";
            const char* why = nullptr;
            if (*id && strcmp(id, TEST_ID)) {
                bool found = false;
                if (!readFile(doc)) why = "no_file";
                else for (JsonObjectConst p : doc["profiles"].as<JsonArrayConst>()) found = found || !strcmp(p["id"] | "", id);
                if (!why && !found) why = "no_profile";
            }
            if (!why && g_ready &&
                (*id ? !writeFile(SEL_TMP, SEL, id, strlen(id)) : (LittleFS.exists(SEL) && !LittleFS.remove(SEL))))
                why = "file_failed";
            if (!why) {
                // Without a file system the choice lives until the reboot.
                snprintf(g_active, sizeof(g_active), "%s", id);
                LOGI("screen", "choice: %s", *id ? id : "none (the firmware's screens)");
                refresh(doc.isNull() ? JsonVariantConst() : doc.as<JsonVariantConst>());
            }
            g_lock.give();
            return why;
        }

        bool list(Id* ids, uint8_t& n, Id& wanted)
        {
            n = 0;
            if (!g_lock.tryTake()) return false;
            n = g_nIds;
            memcpy(ids, g_ids, sizeof(Id) * n);
            memcpy(wanted, g_active, sizeof(Id));
            g_lock.give();
            g_reqLock.lock();
            if (g_reqSet) memcpy(wanted, g_req, sizeof(Id));
            g_reqLock.unlock();
            return true;
        }

        void requestSelect(const char* id)
        {
            g_reqLock.lock();
            snprintf(g_req, sizeof(g_req), "%s", id ? id : "");
            g_reqSet = true;
            g_reqLock.unlock();
        }

        bool toggleTest()
        {
            static Id ids[LIST_MAX];
            uint8_t n = 0;
            Id wanted = "";
            if (!list(ids, n, wanted)) return false;
            requestSelect(strcmp(wanted, TEST_ID) ? TEST_ID : "");
            return true;
        }

        void setMode(const char* id)
        {
            g_reqLock.lock();
            snprintf(g_modeReq, sizeof(g_modeReq), "%s", id ? id : "");
            g_modeSet = true;
            g_reqLock.unlock();
        }

        void applyPending()
        {
            if (!g_placed) return;
            Id id, mode;
            g_reqLock.lock();
            const bool set = g_reqSet, modeSet = g_modeSet;
            memcpy(id, g_req, sizeof(Id));
            memcpy(mode, g_modeReq, sizeof(Id));
            g_modeSet = false;
            g_reqLock.unlock();
            if (modeSet && g_lock.take(LOCK_WAIT_MS)) {
                snprintf(g_mode, sizeof(g_mode), "%s", mode);
                refresh(JsonVariantConst());
                g_lock.give();
            }
            if (!set) return;
            if (const char* why = select(id)) LOGW("screen", "the knob's profile %s: %s", *id ? id : "none", why);
            g_reqLock.lock();
            if (!strcmp(id, g_req)) g_reqSet = false;   // a newer ask stays owed
            g_reqLock.unlock();
        }
    }
}
#endif
