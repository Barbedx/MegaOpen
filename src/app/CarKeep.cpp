#include "../Features.h"
#include "CarTask.h"
#include "CarTaskOwn.h"
#include <Preferences.h>
#include "../utils/FlashGate.h"
#include "../utils/LogBus.h"
#include "../utils/Snapshot.h"

// What the car task keeps across boots (App::Car, CarTask.cpp runs it): the
// odometers and the service edge, published by the task and written to NVS
// "odo" by net_svc (store()), so no frame waits for a flash write.
namespace App
{
    namespace Car
    {
        namespace Own
        {
            // The odometers come rarely (0x5FD, 0x5C5: at ignition, then per km):
            // a board that starts or reboots after that frame had none for the
            // drive. The last ones are kept in NVS ("odo": km, kmC), saved on a
            // change at most once a minute, and stand in after a boot until the
            // car sends its own.
            constexpr uint32_t ODO_SAVE_MS = 60000;
            int32_t  s_odoSaved = -1, s_odoCSaved = -1;
            uint32_t s_odoAt = 0;

            // What this task wants kept in NVS ("odo"). It only publishes:
            // net_svc writes it (Car::store), so no frame waits for a flash
            // write. `restored` = read from NVS at start, nothing to write.
            struct Keep {
                int32_t km = -1, kmC = -1;
                Vehicle::Derived::Service svc;
                bool restored = false;
            };
            Keep           s_keepNow;      // this task's
            Snapshot<Keep> s_keep;

            void svcRestore();
            extern Vehicle::Derived::Service s_svcSaved;

            // After the bus went silent (State::busSilent dropped every
            // decoded value): the last known odometers stand in again, as at
            // start, until the car sends its own. The head unit's odometer
            // was blank until the next km otherwise (audit 2026-12-12).
            void odoReseed(uint32_t now)
            {
                if (!s_s.state) return;
                if (s_odoSaved > 0 && !s_s.state->has(Vehicle::SIG_ODOMETER))
                    s_s.state->set(Vehicle::SIG_ODOMETER, s_odoSaved, now, Vehicle::Origin::of(Vehicle::Origin::Keep));
                if (s_odoCSaved > 0 && !s_s.state->has(Vehicle::SIG_ODO_CLUSTER))
                    s_s.state->set(Vehicle::SIG_ODO_CLUSTER, s_odoCSaved, now, Vehicle::Origin::of(Vehicle::Origin::Keep));
            }

            void odoRestore(uint32_t now)
            {
                if (!s_s.state) return;
                Preferences p;
                p.begin("odo", true);
                const int32_t km = (int32_t)p.getUInt("km", 0), kmC = (int32_t)p.getUInt("kmC", 0);
                p.end();
                s_odoSaved = km;
                s_odoCSaved = kmC;
                if (km && !s_s.state->has(Vehicle::SIG_ODOMETER)) s_s.state->set(Vehicle::SIG_ODOMETER, km, now, Vehicle::Origin::of(Vehicle::Origin::Keep));
                if (kmC && !s_s.state->has(Vehicle::SIG_ODO_CLUSTER)) s_s.state->set(Vehicle::SIG_ODO_CLUSTER, kmC, now, Vehicle::Origin::of(Vehicle::Origin::Keep));
                if (km || kmC)
                    LOGI("car", "odometer from NVS: %ld km (cluster %ld km), until the car sends it",
                                   (long)km, (long)kmC);
                svcRestore();
                s_keepNow.km = km;
                s_keepNow.kmC = kmC;
                s_keepNow.svc = s_svcSaved;
                s_keepNow.restored = true;
                s_keep.publish(s_keepNow);
            }

            // service_calc's edge (Derived::Service): saved when it moves, once
            // in 150 km; "odo" svB/svO/svS, svK = known.
            Vehicle::Derived::Service s_svcSaved;   // the last one published

            void svcRestore()
            {
                Preferences p;
                p.begin("odo", true);
                Vehicle::Derived::Service v;
                v.known = p.getBool("svK", false);
                v.base = p.getInt("svB", 0);
                v.odo = p.getInt("svO", 0);
                v.step = p.getInt("svS", 0);
                p.end();
                s_svcSaved = v;
                s_derived.setService(v);
                if (v.known)
                    LOGI("car", "service: edge %ld km at cluster %ld km (step %ld), from NVS",
                                   (long)v.base, (long)v.odo, (long)v.step);
            }

            void svcKeep()
            {
                const Vehicle::Derived::Service& v = s_derived.service();
                if (v == s_svcSaved) return;
                s_svcSaved = v;
                s_keepNow.svc = v;
                s_keepNow.restored = false;
                s_keep.publish(s_keepNow);
                LOGI("car", "service: %s %ld km at cluster %ld km (step %ld)", v.known ? "edge" : "edge lost,",
                               (long)v.base, (long)v.odo, (long)v.step);
            }


            void odoKeep(uint32_t now)
            {
                const Vehicle::State* st = s_s.state;
                if (!st || (uint32_t)(now - s_odoAt) < ODO_SAVE_MS) return;
                const int32_t km = st->has(Vehicle::SIG_ODOMETER) ? st->get(Vehicle::SIG_ODOMETER) : s_odoSaved;
                const int32_t kmC = st->has(Vehicle::SIG_ODO_CLUSTER) ? st->get(Vehicle::SIG_ODO_CLUSTER) : s_odoCSaved;
                if ((km == s_odoSaved || km <= 0) && (kmC == s_odoCSaved || kmC <= 0)) return;
                s_odoAt = now;
                if (km > 0) s_odoSaved = km;
                if (kmC > 0) s_odoCSaved = kmC;
                s_keepNow.km = s_odoSaved;
                s_keepNow.kmC = s_odoCSaved;
                s_keepNow.restored = false;
                s_keep.publish(s_keepNow);
            }
        }

        using namespace Own;

        void store()
        {
            static uint32_t seen = 0;
            static Keep     w;          // what NVS holds, as far as this task knows
            // The board's own tyre check is gone (the app's ItpmsAuto took it,
            // 2026-12-11): its calibration, "odo" tyK / ty0..ty3, goes once
            // (no leftovers, as src/cfg/Migrations.h asks of Config's keys).
            static bool tyresDropped = false;
            if (!tyresDropped) {
                tyresDropped = true;
                FlashGate::wait(FlashGate::SAVE_MS);
                Preferences p;
                p.begin("odo", false);
                uint8_t n = 0;
                static const char* const kOld[] = {"tyK", "ty0", "ty1", "ty2", "ty3"};
                for (const char* key : kOld)
                    if (p.isKey(key) && p.remove(key)) ++n;
                p.end();
                if (n) LOGI("car", "the old tyre check's calibration dropped from NVS (%u key(s))", (unsigned)n);
            }
            if (s_keep.seq() == seen) return;
            Keep k;
            seen = s_keep.read(k);
            if (k.restored) { w = k; return; }
            FlashGate::wait(FlashGate::SAVE_MS);
            Preferences p;
            p.begin("odo", false);
            if (k.km > 0 && k.km != w.km) p.putUInt("km", (uint32_t)k.km);
            if (k.kmC > 0 && k.kmC != w.kmC) p.putUInt("kmC", (uint32_t)k.kmC);
            if (!(k.svc == w.svc)) {
                p.putBool("svK", k.svc.known);
                p.putInt("svB", k.svc.base);
                p.putInt("svO", k.svc.odo);
                p.putInt("svS", k.svc.step);
            }
            p.end();
            w = k;
        }
    }
}
