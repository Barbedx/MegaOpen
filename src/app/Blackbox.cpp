#include "Blackbox.h"
#if FEATURE_BLACKBOX
#include <Arduino.h>
#include <Preferences.h>
#include <esp_partition.h>
#include <string.h>
#include <time.h>
#include "../Version.h"
#include "../capture/CapFormat.h"
#include "../utils/FlashGate.h"
#include "../utils/Log.h"
#include "../utils/WallClock.h"
#include "CarTask.h"
#include "Rings.h"
#include "Rt.h"
#include "TaskPlan.h"
#include "TaskRegistry.h"

namespace App
{
    namespace Blackbox
    {
        namespace
        {
            namespace Bb = ::Rings::Bb;
            using ::Rings::Res;

            constexpr uint8_t PART_SUBTYPE = 0x40;   // partitions_16mb.csv
            const char* NVS_NS = "bb";
            const char* NVS_SEQ = "seq";              // the next event number, kept before a header is erased
            const char* NVS_CLEAN = "clean";          // bit a slot: its erase-ahead finished once (a blank header is ours)

            const esp_partition_t* s_part = nullptr;
            portMUX_TYPE s_mux = portMUX_INITIALIZER_UNLOCKED;
            Bb::Slots    s_slots;                     // under s_mux
            TaskHandle_t s_task = nullptr;
            int          s_id = -1;

            // An event save() started, for the bb task (under s_mux).
            struct Pending {
                bool     on = false;
                uint8_t  slot = 0;
                uint16_t stopLen = 0;
                uint8_t  stop[STOP_MAX];
            };
            Pending s_pend;

            // ---- the bb task only ----
            // The dump being written: the stop reply, then the ring's segments
            // first..last, each its header snapshot (with its length) and then
            // its bytes, into whole pages.
            struct Job {
                bool     on = false;
                uint8_t  slot = 0;
                uint32_t base = 0;                // the slot's offset in the partition
                uint16_t stopLen = 0, stopAt = 0;
                uint8_t  stop[STOP_MAX];
                uint32_t seg = 0, last = 0;
                bool     segOpen = false;
                uint32_t segLen = 0, segOff = 0, segHeadN = 0;
                uint32_t segStart = 0;            // data bytes before the open segment
                uint32_t dataEnd = 0;             // trunc: the data ends here (a segment's start)
                bool     cut = false, trunc = false;
                uint8_t  segHead[CapFormat::HEADER2_SIZE];
                uint32_t segs = 0, skipped = 0;
                uint32_t startMs = 0;
                uint32_t heldMs = 0;              // waited for a quiet link so far (DUMP_HOLD_MS at most)
                Bb::PageBuf pb;
            };
            Job      s_job;
            uint8_t  s_chunk[Bb::PAGE];
            uint32_t s_lastErase = 0;
            uint8_t  s_eraseBusy = 0;                 // sectors put off in a row: the link was busy
            uint32_t s_seqSaved = 0;
            uint32_t s_clean = 0;                     // NVS_CLEAN as stored
            uint32_t s_dumps = 0, s_failed = 0;

            uint32_t slotBase(uint8_t slot) { return (uint32_t)slot * s_slots.slotBytes(); }

            bool flashWrite(uint32_t off, const void* p, size_t n, const char* what)
            {
                // A dump waits DUMP_HOLD_MS in all, then goes on beside the
                // traffic: the car may cut the power soon after its event.
                if (!s_job.on) FlashGate::wait(FlashGate::PAGE_MS);
                else if (s_job.heldMs < DUMP_HOLD_MS) {
                    const uint32_t t0 = millis();
                    FlashGate::wait(FlashGate::PAGE_MS);
                    s_job.heldMs += millis() - t0;
                }
                const esp_err_t e = esp_partition_write(s_part, off, p, n);
                if (e != ESP_OK) LOGW("bb", "flash write (%s) at 0x%06lX failed: %s", what, (unsigned long)off, esp_err_to_name(e));
                return e == ESP_OK;
            }

            void keepSeq(uint32_t next)
            {
                if (next <= s_seqSaved) return;
                FlashGate::wait(FlashGate::PAGE_MS);
                Preferences p;
                if (!p.begin(NVS_NS, false)) return;
                p.putUInt(NVS_SEQ, next);
                p.end();
                s_seqSaved = next;
            }

            void keepClean(uint8_t slot)
            {
                const uint32_t bit = 1u << slot;
                if (s_clean & bit) return;
                FlashGate::wait(FlashGate::PAGE_MS);
                Preferences p;
                if (!p.begin(NVS_NS, false)) return;
                p.putUInt(NVS_CLEAN, s_clean | bit);
                p.end();
                s_clean |= bit;
            }

            // The header's whole sector reads 0xFF (a blank header is not
            // enough: a power cut in that sector's erase can leave the rest).
            bool sectorBlank(uint8_t slot)
            {
                for (uint32_t at = 0; at < Bb::SECTOR; at += sizeof(s_chunk)) {
                    if (esp_partition_read(s_part, slotBase(slot) + at, s_chunk, sizeof(s_chunk)) != ESP_OK) return false;
                    for (uint8_t b : s_chunk) if (b != 0xFF) return false;
                }
                return true;
            }

            void failJob(const char* why)
            {
                portENTER_CRITICAL(&s_mux);
                s_slots.failed(s_job.slot);
                portEXIT_CRITICAL(&s_mux);
                ++s_failed;
                LOGW("bb", "slot %u: dump failed (%s), erased again", (unsigned)s_job.slot, why);
                s_job.on = false;
            }

            // A pending event into a job: the header's first part on flash.
            void takePending()
            {
                portENTER_CRITICAL(&s_mux);
                if (!s_pend.on) { portEXIT_CRITICAL(&s_mux); return; }
                s_job.slot = s_pend.slot;
                s_job.stopLen = s_pend.stopLen;
                memcpy(s_job.stop, s_pend.stop, s_pend.stopLen);
                const Bb::Header h = s_slots.header(s_pend.slot);
                s_pend.on = false;
                portEXIT_CRITICAL(&s_mux);

                s_job.on = true;
                s_job.base = slotBase(s_job.slot);
                s_job.stopAt = 0;
                s_job.segOpen = false;
                s_job.cut = s_job.trunc = false;
                s_job.dataEnd = 0;
                s_job.segs = s_job.skipped = 0;
                s_job.startMs = millis();
                s_job.heldMs = 0;
                // The ring as it is now. The oldest segment is left out: it is
                // the next one the ring overwrites, and without it the rest
                // always fits the slot (ring size = slot size).
                Link::RingInfo ri{};
                App::Rings::info(App::Rings::CAN, ri);
                s_job.seg = ri.oldest + 1 <= ri.newest ? ri.oldest + 1 : ri.newest;
                s_job.last = ri.newest;
                if (!App::Rings::ringBytes(App::Rings::CAN)) { s_job.seg = 1; s_job.last = 0; }   // no ring: the stop reply alone

                uint8_t head[Bb::HDR];
                Bb::encodeHead(h, head);
                if (!flashWrite(s_job.base, head, Bb::HEAD_START, "header")) return failJob("header");
                // The first page covers the header: its bytes go as 0xFF (no change).
                s_job.pb.begin(s_job.base, Bb::HDR);
                LOGW("bb", "slot %u: event %s (seq %lu), copying the CAN ring's segments %lu..%lu%s", (unsigned)s_job.slot,
                     Bb::eventName((Bb::Event)h.event), (unsigned long)h.seq, (unsigned long)s_job.seg,
                     (unsigned long)s_job.last, s_job.stopLen ? " after the stop-frame reply" : "");
            }

            // More data into the page; false when the source is done.
            bool fillPage()
            {
                Job& j = s_job;
                while (!j.pb.full()) {
                    if (j.cut) return false;
                    if (j.stopAt < j.stopLen) {
                        j.stopAt = (uint16_t)(j.stopAt + j.pb.put(j.stop + j.stopAt, j.stopLen - j.stopAt));
                        continue;
                    }
                    if (!j.segOpen) {
                        if (j.seg > j.last) return false;
                        uint32_t n = 0, len = 0;
                        const Res r = App::Rings::head(App::Rings::CAN, j.seg, j.segHead, sizeof(j.segHead), n, len);
                        if (r != Res::Ok || len < sizeof(j.segHead) || n < sizeof(j.segHead)) { ++j.skipped; ++j.seg; continue; }
                        const uint32_t room = s_slots.slotBytes() - Bb::HDR;
                        if (j.pb.total() + len > room) { j.cut = true; return false; }
                        j.segOpen = true;
                        j.segLen = len;
                        j.segOff = 0;
                        j.segStart = j.pb.total();
                        continue;
                    }
                    if (j.segOff < sizeof(j.segHead)) {
                        j.segOff += (uint32_t)j.pb.put(j.segHead + j.segOff, sizeof(j.segHead) - j.segOff);
                        continue;
                    }
                    if (j.segOff >= j.segLen) { j.segOpen = false; ++j.segs; ++j.seg; continue; }
                    uint32_t want = j.segLen - j.segOff, n = 0;
                    const uint32_t room = Bb::PAGE;   // s_chunk; put() takes what the page has room for
                    if (want > room) want = room;
                    bool closed = false;
                    const Res r = App::Rings::read(App::Rings::CAN, j.seg, j.segOff, s_chunk, want, n, closed);
                    if (r != Res::Ok || n == 0) {
                        // Overwritten under the copy (never seen: one segment of
                        // margin): the data ends before this segment.
                        j.dataEnd = j.segStart;
                        j.cut = j.trunc = true;
                        LOGW("bb", "slot %u: segment %lu went under the copy; the dump ends before it", (unsigned)j.slot,
                             (unsigned long)j.seg);
                        return false;
                    }
                    // put() may take less than n: the rest is read again next time.
                    j.segOff += (uint32_t)j.pb.put(s_chunk, n);
                }
                return true;
            }

            // One page program at most.
            void writeStep()
            {
                Job& j = s_job;
                const bool more = fillPage();
                if (!more) j.pb.flush();
                if (!j.pb.empty()) {
                    if (!flashWrite(j.pb.at(), j.pb.page(), Bb::PAGE, "data")) return failJob("data");
                    j.pb.programmed();
                    if (more) return;
                }
                // Done: the header's end part.
                uint32_t dataLen = j.pb.total(), crc = j.pb.crc();
                if (j.trunc && j.dataEnd < dataLen) {
                    // A segment went under the copy: the data ends at its start,
                    // and the CRC is of [0, dataEnd), read back from flash.
                    dataLen = j.dataEnd;
                    crc = 0;
                    for (uint32_t at = 0; at < dataLen;) {
                        const uint32_t k = dataLen - at < sizeof(s_chunk) ? dataLen - at : (uint32_t)sizeof(s_chunk);
                        if (esp_partition_read(s_part, j.base + Bb::HDR + at, s_chunk, k) != ESP_OK) return failJob("read back");
                        crc = Bb::crc32(s_chunk, k, crc);
                        at += k;
                    }
                }
                Bb::Header h;
                portENTER_CRITICAL(&s_mux);
                h = s_slots.header(j.slot);
                portEXIT_CRITICAL(&s_mux);
                h.dataLen = dataLen;
                h.crc32 = crc;
                h.stopLen = j.stopLen;
                uint8_t head[Bb::HDR];
                Bb::encodeHead(h, head);
                if (!flashWrite(j.base + Bb::HEAD_START, head + Bb::HEAD_START, Bb::ACK_OFF - Bb::HEAD_START, "header end"))
                    return failJob("header end");
                portENTER_CRITICAL(&s_mux);
                s_slots.written(j.slot, dataLen, crc, j.stopLen);
                portEXIT_CRITICAL(&s_mux);
                ++s_dumps;
                j.on = false;
                LOGW("bb", "slot %u: dumped seq %lu: %lu bytes (%u stop, %lu segments, %lu skipped%s) in %lu ms (%lu waiting for a quiet link), crc %08lX",
                     (unsigned)j.slot, (unsigned long)h.seq, (unsigned long)dataLen, (unsigned)j.stopLen,
                     (unsigned long)j.segs, (unsigned long)j.skipped, j.cut ? ", cut" : "",
                     (unsigned long)(millis() - j.startMs), (unsigned long)j.heldMs, (unsigned long)crc);
            }

            // The ack mark, then one sector of the erase-ahead when due. True: did one.
            bool eraseStep(uint32_t now)
            {
                int mark;
                portENTER_CRITICAL(&s_mux);
                mark = s_slots.markDue();
                portEXIT_CRITICAL(&s_mux);
                if (mark >= 0) {
                    static const uint8_t ZERO[4] = {0, 0, 0, 0};
                    flashWrite(slotBase((uint8_t)mark) + Bb::ACK_OFF, ZERO, sizeof(ZERO), "ack mark");
                    // Failed or not, the slot is erased next: its data is the app's.
                    portENTER_CRITICAL(&s_mux);
                    s_slots.marked((uint8_t)mark);
                    portEXIT_CRITICAL(&s_mux);
                    return true;
                }
                if (now - s_lastErase < ERASE_GAP_MS) return false;
                uint8_t slot = 0;
                uint32_t off = 0, next = 0;
                bool due;
                const bool busBusy = App::Car::stats().fps > 0;
                portENTER_CRITICAL(&s_mux);
                due = s_slots.eraseNow(busBusy) && s_slots.eraseDue(slot, off);
                next = s_slots.nextSeq();
                portEXIT_CRITICAL(&s_mux);
                if (!due) return false;
                // An erase is the longest stop (~45 ms): put off while the link is
                // busy, ERASE_PUT_OFF times at most, so the slot gets free.
                if (!FlashGate::wait(FlashGate::PAGE_MS) && ++s_eraseBusy < ERASE_PUT_OFF) return false;
                s_eraseBusy = 0;
                // The header goes with sector 0: its seq is kept first.
                if (off == 0) keepSeq(next);
                s_lastErase = now;
                // Gone for BB_PULL from here: a read waiting on the flash lock
                // must not take the erased bytes as the slot's.
                portENTER_CRITICAL(&s_mux);
                s_slots.eraseBegins(slot);
                portEXIT_CRITICAL(&s_mux);
                const esp_err_t e = esp_partition_erase_range(s_part, slotBase(slot) + off, Bb::SECTOR);
                if (e != ESP_OK) {
                    LOGW("bb", "slot %u: erase at 0x%06lX failed: %s", (unsigned)slot, (unsigned long)off, esp_err_to_name(e));
                    return true;   // tried again in a second
                }
                portENTER_CRITICAL(&s_mux);
                s_slots.erased(slot);
                const Bb::State st = s_slots.state(slot);
                portEXIT_CRITICAL(&s_mux);
                if (st == Bb::State::Empty) {
                    keepClean(slot);
                    LOGI("bb", "slot %u: erased, ready for the next event", (unsigned)slot);
                }
                return true;
            }

            void taskBody(void*)
            {
                for (;;) {
                    const uint32_t t0 = micros();
                    const uint32_t now = millis();
                    if (!s_job.on) takePending();
                    if (s_job.on) {
                        writeStep();
                        Tasks::beat(s_id, micros() - t0);
                        vTaskDelay(pdMS_TO_TICKS(PAGE_GAP_MS));
                        continue;
                    }
                    const bool did = eraseStep(now);
                    Tasks::beat(s_id, micros() - t0);
                    if (did) continue;
                    // Woken by save(), else the next erase.
                    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(ERASE_GAP_MS));
                }
            }
        }

        void begin()
        {
            s_part = esp_partition_find_first(ESP_PARTITION_TYPE_DATA, (esp_partition_subtype_t)PART_SUBTYPE, "blackbox");
            if (!s_part || s_part->size < (uint32_t)SLOTS * Bb::SECTOR * 16) {
                s_part = nullptr;
                LOGW("bb", "no blackbox partition: events are not kept");
                return;
            }
            s_slots.begin(SLOTS, s_part->size / SLOTS);
            Preferences p;
            if (p.begin(NVS_NS, true)) {
                s_seqSaved = p.getUInt(NVS_SEQ, 0);
                s_clean = p.getUInt(NVS_CLEAN, 0);
                p.end();
            }
            // The headers only: one read a slot.
            for (uint8_t i = 0; i < SLOTS; ++i) {
                uint8_t head[Bb::HDR];
                Bb::Header h;
                Bb::Head k = Bb::Head::Garbage;
                if (esp_partition_read(s_part, slotBase(i), head, sizeof(head)) == ESP_OK) k = Bb::parseHead(head, h);
                if (k == Bb::Head::Blank) k = Bb::blankTrust(k, (s_clean >> i) & 1u, sectorBlank(i));
                s_slots.load(i, k, h);
                const Bb::State st = s_slots.state(i);
                if (k == Bb::Head::Partial) LOGW("bb", "slot %u: a dump a power cut stopped (seq %lu): erased again", (unsigned)i, (unsigned long)h.seq);
                else if (k == Bb::Head::Garbage) LOGI("bb", "slot %u: not a blackbox slot yet: erased", (unsigned)i);
                else if (st == Bb::State::Dumped)
                    LOGI("bb", "slot %u: seq %lu (%s, boot %lu) waits for the app: %lu bytes", (unsigned)i, (unsigned long)h.seq,
                         Bb::eventName((Bb::Event)h.event), (unsigned long)h.boot, (unsigned long)h.dataLen);
            }
            s_slots.seqFloor(s_seqSaved);
            TaskSpec spec;
            spec.name  = "bb";
            spec.fn    = taskBody;
            spec.stack = Plan::BB_STACK;
            spec.prio  = Plan::BB_PRIO;
            spec.core  = Plan::BB_CORE;
            spec.idOut = &s_id;
            s_task = spawn(spec);
            if (!s_task) s_part = nullptr;
            LOGI("bb", "blackbox: %u slots of %lu kB, next seq %lu", (unsigned)SLOTS,
                 (unsigned long)(s_slots.slotBytes() / 1024), (unsigned long)s_slots.nextSeq());
        }

        bool on() { return s_part != nullptr; }

        Save save(Bb::Event e, uint32_t& seq, const uint8_t* stop, uint16_t stopLen)
        {
            seq = 0;
            if (!s_part) return Save::Off;
            const uint32_t wall = WallClock::known() ? (uint32_t)time(nullptr) : 0;
            const uint32_t boot = MegaOpen::bootNo();
            const uint32_t up = millis();
            if (stopLen > STOP_MAX) stopLen = STOP_MAX;
            uint8_t slot = 0;
            Bb::Slots::Start r;
            portENTER_CRITICAL(&s_mux);
            r = s_pend.on ? Bb::Slots::Start::Busy : s_slots.start(e, boot, wall, up, slot, seq);
            if (r == Bb::Slots::Start::Ok) {
                s_pend.on = true;
                s_pend.slot = slot;
                s_pend.stopLen = stop ? stopLen : 0;
                if (stop && stopLen) memcpy(s_pend.stop, stop, stopLen);
            }
            const uint32_t noSlot = s_slots.noSlot();
            portEXIT_CRITICAL(&s_mux);
            switch (r) {
                case Bb::Slots::Start::Ok:
                    xTaskNotifyGive(s_task);
                    return Save::Ok;
                case Bb::Slots::Start::Busy:
                    LOGW("bb", "event %s: a dump is being written, not kept", Bb::eventName(e));
                    return Save::Busy;
                case Bb::Slots::Start::NoSlot:
                    LOGW("bb", "event %s: no empty slot (the app has not taken them), not kept; %lu so far",
                         Bb::eventName(e), (unsigned long)noSlot);
                    return Save::NoSlot;
            }
            return Save::Off;
        }

        uint8_t list(Link::BbEntry* out, uint8_t cap)
        {
            if (!s_part) return 0;
            uint8_t n = 0;
            portENTER_CRITICAL(&s_mux);
            for (uint8_t i = 0; i < s_slots.count() && n < cap; ++i, ++n) {
                const Bb::State st = s_slots.state(i);
                const Bb::Header& h = s_slots.header(i);
                Link::BbEntry& e = out[n];
                e = Link::BbEntry();
                e.slot = i;
                e.state = (uint8_t)st;
                if (st == Bb::State::Empty || st == Bb::State::Erasing) continue;
                e.event = h.event;
                e.seq = h.seq;
                e.boot = h.boot;
                e.wall = h.wall;
                e.upMs = h.upMs;
                if (st == Bb::State::Writing) continue;
                e.dataLen = h.dataLen;
                e.crc32 = h.crc32;
            }
            portEXIT_CRITICAL(&s_mux);
            return n;
        }

        Res read(uint8_t slot, uint32_t seq, uint32_t off, uint8_t* out, uint32_t max, uint32_t& n, uint32_t& total)
        {
            n = total = 0;
            if (!s_part) return Res::Gone;
            portENTER_CRITICAL(&s_mux);
            const bool ok = s_slots.pullable(slot, seq);
            if (ok) total = Bb::HDR + s_slots.header(slot).dataLen;
            portEXIT_CRITICAL(&s_mux);
            if (!ok) return Res::Gone;
            if (off > total) return Res::Range;
            n = total - off < max ? total - off : max;
            if (n && esp_partition_read(s_part, slotBase(slot) + off, out, n) != ESP_OK) { n = 0; return Res::Gone; }
            // Acked and erased under the read: what was read is not the slot's.
            portENTER_CRITICAL(&s_mux);
            const bool still = s_slots.pullable(slot, seq);
            portEXIT_CRITICAL(&s_mux);
            if (!still) { n = 0; return Res::Gone; }
            return Res::Ok;
        }

        bool ack(uint8_t slot, uint32_t seq)
        {
            if (!s_part) return false;
            portENTER_CRITICAL(&s_mux);
            const bool ok = s_slots.ack(slot, seq);
            portEXIT_CRITICAL(&s_mux);
            if (ok) {
                LOGI("bb", "slot %u: seq %lu taken by the app, erased ahead", (unsigned)slot, (unsigned long)seq);
                xTaskNotifyGive(s_task);
            }
            return ok;
        }

        void statusLine(char* buf, size_t n)
        {
            if (!s_part) { snprintf(buf, n, "[bb] off (no partition)"); return; }
            Bb::State st[SLOTS];
            uint32_t seq[SLOTS], noSlot, erased;
            portENTER_CRITICAL(&s_mux);
            for (uint8_t i = 0; i < SLOTS; ++i) { st[i] = s_slots.state(i); seq[i] = s_slots.header(i).seq; }
            noSlot = s_slots.noSlot();
            erased = s_slots.erasedSectors();
            portEXIT_CRITICAL(&s_mux);
            snprintf(buf, n, "[bb] slot0=%s/%lu slot1=%s/%lu dumps=%lu failed=%lu noSlot=%lu erased=%lu",
                     Bb::stateName(st[0]), (unsigned long)seq[0], Bb::stateName(st[1]), (unsigned long)seq[1],
                     (unsigned long)s_dumps, (unsigned long)s_failed, (unsigned long)noSlot, (unsigned long)erased);
        }
    }
}
#endif
