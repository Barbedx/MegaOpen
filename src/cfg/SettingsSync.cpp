#include "SettingsSync.h"
#include "SettingsJson.h"
#include <string.h>
#include <string>

namespace Cfg
{
    namespace SettingsSync
    {
        uint8_t risk(const char* id)
        {
            if (!strcmp(id, "can2Bitrate")) return BUS_CAN;
            if (!strcmp(id, "panelRole") || !strcmp(id, "displayType")) return BUS_PANEL;
            if (!strcmp(id, "huProtocol") || !strcmp(id, "uartBaud")) return BUS_HU;
            return BUS_NONE;
        }

        bool never(const char* id) { return !strcmp(id, "radioCode") || !strcmp(id, "wifiAuto"); }

        bool synced(const SEntry& e)
        {
            if (e.type == SType::Group || e.type == SType::Table) return false;
            if (!(e.flags & F_WEB) || (e.flags & (F_RO | F_VOLATILE))) return false;
            return !never(e.id);
        }

        void write(const Model& m, JsonObject out)
        {
            JsonDocument all;
            SettingsJson::write(m, all.to<JsonObject>(), true);
            for (JsonPair kv : all.as<JsonObject>()) {
                const SEntry* e = Registry::find(kv.key().c_str());
                if (e && synced(*e)) out[kv.key().c_str()] = kv.value();
            }
        }

        namespace
        {
            const char* typeId(SType t)
            {
                switch (t) {
                    case SType::Bool: return "bool";
                    case SType::Int:  return "int";
                    case SType::Enum: return "enum";
                    case SType::Str:  return "str";
                    default:          return "?";
                }
            }
        }

        void meta(JsonObject out)
        {
            JsonObject ent = out["entries"].to<JsonObject>();
            JsonObject enums = out["enums"].to<JsonObject>();
            for (size_t i = 0; i < Registry::count(); ++i) {
                const SEntry& e = Registry::at(i);
                if (!synced(e)) continue;
                JsonObject o = ent[e.id].to<JsonObject>();
                o["t"] = typeId(e.type);
                if (e.parent) o["g"] = e.parent;
                if (e.type == SType::Int) {
                    o["min"] = Registry::minOf(e);
                    o["max"] = Registry::maxOf(e);
                    if (e.step > 1) o["step"] = e.step;
                    if (e.unit) o["u"] = e.unit;
                } else if (e.type == SType::Enum && e.en) {
                    // The page's words for a row: k.<dom>.<id> (web/i18n).
                    const std::string dom = e.en->dom ? std::string(e.en->dom) : std::string("set.") + e.id;
                    o["dom"] = dom;
                    if (!enums[dom].is<JsonArray>()) {
                        JsonArray a = enums[dom].to<JsonArray>();
                        for (uint8_t r = 0; r < e.en->count(); ++r) a.add(e.en->id(r));
                    }
                } else if (e.type == SType::Str && e.str) {
                    o["max"] = e.str->maxLen;
                }
                if (const uint8_t b = risk(e.id)) { o["risk"] = true; (void)b; }
                if (e.apply & AP_REBOOT) o["rb"] = true;
            }
        }

        void keep(JsonObjectConst in, JsonObject out, uint8_t& dropped)
        {
            dropped = 0;
            for (JsonPairConst kv : in) {
                const SEntry* e = Registry::find(kv.key().c_str());
                if (e && synced(*e)) out[kv.key().c_str()] = kv.value();
                else if (dropped < 255) ++dropped;
            }
        }

        Trial trial(uint8_t buses, const Alive& a, uint32_t uptimeS, uint8_t boots)
        {
            if (!buses) return Trial::Confirm;
            if (uptimeS < TRIAL_S) return Trial::Wait;
            if (!(a.car || a.panel || a.hu)) return boots >= MAX_BOOTS ? Trial::Revert : Trial::Wait;
            if ((buses & BUS_CAN) && !a.car) return Trial::Revert;
            if ((buses & BUS_PANEL) && !a.panel) return Trial::Revert;
            if ((buses & BUS_HU) && !a.hu) return Trial::Revert;
            return Trial::Confirm;
        }
    }
}
