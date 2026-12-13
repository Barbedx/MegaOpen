#include "ScreenStore.h"
#if FEATURE_DISPLAY_CAN
#include <LittleFS.h>
#include <new>
#include <string.h>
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

            Staged<Active, true> g_staged;
            bool g_ready = false;
            bool g_placed = false;
            // One writer at a time (httpd serves one request, but the files and
            // the staged copy go together).
            Locks::Mutex g_lock;
            constexpr uint32_t LOCK_WAIT_MS = 500;
            char g_active[25] = "";
            // The file's ids (under g_lock) and a choice asked for (under g_reqLock).
            Id      g_ids[LIST_MAX];
            uint8_t g_nIds = 0;
            Locks::Spin g_reqLock;
            Id      g_req = "";
            bool    g_reqSet = false;

            void listFrom(JsonVariantConst doc)
            {
                g_nIds = 0;
                for (JsonObjectConst p : doc["profiles"].as<JsonArrayConst>())
                    if (g_nIds < LIST_MAX) snprintf(g_ids[g_nIds++], sizeof(Id), "%s", p["id"] | "");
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

            // The file into `doc` (its pools in PSRAM). False: none, or it does not parse.
            bool readFile(JsonDocument& doc)
            {
                File f = LittleFS.open(PATH, "r");
                if (!f) return false;
                const DeserializationError e = deserializeJson(doc, f);
                f.close();
                if (e) LOGW("screen", "%s does not parse (%s)", PATH, e.c_str());
                return !e;
            }

            // The chosen profile of `doc` to the ui task; `id` "" = none.
            void stageFrom(JsonVariantConst doc, const char* id)
            {
                const bool ok = g_staged.edit([&](Active& a) {
                    a.on = id && *id && MegaOpen::Screen::load(doc, id, a.p);
                    ++a.seq;
                }, LOCK_WAIT_MS);
                if (!ok) LOGW("screen", "the ui task's copy is busy: %s not staged", id && *id ? id : "none");
            }
        }

        Staged<Active, true>& staged() { return g_staged; }
        bool ready() { return g_ready; }
        bool placed() { return g_placed; }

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
            if (!LogFile::mounted()) {
                LOGW("screen", "no file system: screen profiles cannot be stored this boot");
                return;
            }
            if (!LittleFS.exists(DIR)) LittleFS.mkdir(DIR);
            g_ready = true;
            File s = LittleFS.open(SEL, "r");
            if (s) {
                const size_t n = s.readBytes(g_active, sizeof(g_active) - 1);
                g_active[n] = 0;
                s.close();
            }
            JsonDocument doc(&PsramJson::instance());
            if (!readFile(doc)) {
                if (g_active[0]) LOGW("screen", "profile %s chosen, but no file: the firmware's screens", g_active);
                return;
            }
            listFrom(doc.as<JsonVariantConst>());
            if (!g_active[0]) return;
            stageFrom(doc.as<JsonVariantConst>(), g_active);
            LOGI("screen", "profile %s %s", g_active, g_staged.dirty() ? "on the glass" : "not staged");
#else
            LOGI("screen", "no littlefs in this image: screen profiles off");
#endif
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
                // The choice stays while its id is in the new file.
                bool still = false;
                for (JsonObjectConst p : doc["profiles"].as<JsonArrayConst>())
                    still = still || !strcmp(p["id"] | "", g_active);
                if (g_active[0] && !still) {
                    LOGI("screen", "profile %s is not in the new file: the firmware's screens", g_active);
                    g_active[0] = 0;
                    LittleFS.remove(SEL);
                }
                listFrom(doc.as<JsonVariantConst>());
                stageFrom(doc.as<JsonVariantConst>(), g_active);
                LOGI("screen", "%s: %u B, %u profile(s)", PATH, (unsigned)n, (unsigned)count);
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

        void applyPending()
        {
            Id id;
            g_reqLock.lock();
            const bool set = g_reqSet;
            memcpy(id, g_req, sizeof(Id));
            g_reqLock.unlock();
            if (!set) return;
            if (const char* why = select(id)) LOGW("screen", "the knob's profile %s: %s", *id ? id : "none", why);
            g_reqLock.lock();
            if (!strcmp(id, g_req)) g_reqSet = false;   // a newer ask stays owed
            g_reqLock.unlock();
        }

        const char* select(const char* id)
        {
            if (!g_ready) return "no_fs";
            if (!id) id = "";
            JsonDocument doc(&PsramJson::instance());
            if (*id) {
                if (!readFile(doc)) return "no_file";
                bool found = false;
                for (JsonObjectConst p : doc["profiles"].as<JsonArrayConst>()) found = found || !strcmp(p["id"] | "", id);
                if (!found) return "no_profile";
            }
            if (!g_lock.take(LOCK_WAIT_MS)) return "busy";
            const char* why = nullptr;
            if (*id ? !writeFile(SEL_TMP, SEL, id, strlen(id)) : (LittleFS.exists(SEL) && !LittleFS.remove(SEL)))
                why = "file_failed";
            else {
                snprintf(g_active, sizeof(g_active), "%s", id);
                stageFrom(doc.as<JsonVariantConst>(), id);
                LOGI("screen", "profile: %s", *id ? id : "none (the firmware's screens)");
            }
            g_lock.give();
            return why;
        }
    }
}
#endif
