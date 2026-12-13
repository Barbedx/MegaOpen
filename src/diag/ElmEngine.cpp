#include "ElmEngine.h"
#include <ctype.h>
#include <stdio.h>
#include <string.h>

namespace Diag
{
    namespace Elm
    {
        namespace
        {
            int nib(char c)
            {
                if (c >= '0' && c <= '9') return c - '0';
                if (c >= 'A' && c <= 'F') return c - 'A' + 10;
                return -1;
            }
            bool allHex(const char* s)
            {
                if (!*s) return false;
                for (; *s; ++s) if (nib(*s) < 0) return false;
                return true;
            }
            // "7E0" -> 0x7E0; false unless exactly `digits` hex digits.
            bool hexN(const char* s, size_t digits, uint32_t& out)
            {
                if (strlen(s) != digits || !allHex(s)) return false;
                out = 0;
                for (; *s; ++s) out = out << 4 | (uint32_t)nib(*s);
                return true;
            }
            bool starts(const char* s, const char* p, const char** rest)
            {
                const size_t n = strlen(p);
                if (strncmp(s, p, n)) return false;
                *rest = s + n;
                return true;
            }
            // The reply id the ELM would print for a request to `tx`.
            uint32_t replyOf(uint32_t tx) { return tx == 0x7DF ? 0x7E8 : tx + (tx >= 0x7E0 ? 8 : 0x20); }
        }

        void Engine::reset()
        {
            _echo = true;
            _lf = false;
            _spaces = true;
            _headers = false;
            _caf = true;
            _auto = true;
            _k250 = false;
            _sh = 0x7DF;
            _st = 0x32;
            _pendWant = _pendHave = 0;
        }

        uint32_t Engine::timeoutMs() const { return (uint32_t)(_st ? _st : 0x32) * 4u; }

        void Engine::put(const char* s) { if (_wr) _wr(s, strlen(s), _ctx); }
        void Engine::eol() { put(_lf ? "\r\n" : "\r"); }

        void Engine::bytes(const uint8_t* b, uint16_t n)
        {
            static const char H[] = "0123456789ABCDEF";
            char buf[3 * 16 + 1];
            size_t k = 0;
            for (uint16_t i = 0; i < n; ++i) {
                if (_spaces && i) buf[k++] = ' ';
                buf[k++] = H[b[i] >> 4];
                buf[k++] = H[b[i] & 15];
                if (k > sizeof(buf) - 4) { buf[k] = 0; put(buf); k = 0; }
            }
            buf[k] = 0;
            put(buf);
        }

        void Engine::frameLine(uint32_t id, const uint8_t* f, uint8_t n)
        {
            if (_headers) {
                char h[8];
                snprintf(h, sizeof(h), _spaces ? "%03X " : "%03X", (unsigned)id);
                put(h);
            }
            bytes(f, n);
            eol();
        }

        void Engine::printReply(uint32_t id, const uint8_t* m, uint16_t n)
        {
            if (_caf && !_headers) {
                if (n <= 7) { bytes(m, n); eol(); return; }
                char h[8];
                snprintf(h, sizeof(h), "%03X", (unsigned)n);
                line(h);
                uint16_t off = 0;
                for (uint8_t idx = 0; off < n; ++idx) {
                    const uint16_t k = idx == 0 ? 6 : (n - off < 7 ? n - off : 7);
                    snprintf(h, sizeof(h), _spaces ? "%X: " : "%X:", (unsigned)(idx & 0x0F));
                    put(h);
                    bytes(m + off, k);
                    eol();
                    off = (uint16_t)(off + k);
                }
                return;
            }
            // Raw frames, as the ECU sent them (CAF0, or headers on).
            uint8_t f[8];
            if (n <= 7) {
                f[0] = (uint8_t)n;
                memcpy(f + 1, m, n);
                frameLine(id, f, (uint8_t)(n + 1));
                return;
            }
            f[0] = (uint8_t)(0x10 | (n >> 8));
            f[1] = (uint8_t)(n & 0xFF);
            memcpy(f + 2, m, 6);
            frameLine(id, f, 8);
            uint16_t off = 6;
            for (uint8_t sn = 1; off < n; ++sn) {
                const uint16_t k = n - off < 7 ? n - off : 7;
                f[0] = (uint8_t)(0x20 | (sn & 0x0F));
                memcpy(f + 1, m + off, k);
                frameLine(id, f, (uint8_t)(k + 1));
                off = (uint16_t)(off + k);
            }
        }

        void Engine::exchange(const uint8_t* req, uint16_t n)
        {
            if (_k250) { line("CAN ERROR"); return; }
            uint16_t len = 0;
            uint32_t rid = 0;
            const St st = _ex ? _ex(_sh, req, n, timeoutMs(), _reply, _cap, len, rid, _ctx) : St::BusError;
            if (!rid) rid = replyOf(_sh);
            switch (st) {
                case St::Ok:
                case St::Negative:
                    if (len) printReply(rid, _reply, len);
                    else line("NO DATA");
                    break;
                case St::Refused: {
                    const uint8_t neg[3] = {0x7F, req[0], 0x22};
                    printReply(rid, neg, 3);
                    break;
                }
                case St::Busy:     line("BUS BUSY"); break;
                case St::BusError: line("CAN ERROR"); break;
                case St::Param:    line("?"); break;
                default:           line("NO DATA"); break;   // Timeout, Bad, NoEcu
            }
        }

        void Engine::data(const char* hex)
        {
            uint8_t b[8];
            size_t digits = strlen(hex);
            if (digits % 2) --digits;                         // the trailing "responses expected" digit
            if (digits < 2 || digits / 2 > (_caf ? sizeof(b) - 1 : sizeof(b))) {
                // CAF1 takes a request up to 7 bytes (an ELM's limit), CAF0 one frame.
                line("?");
                return;
            }
            const uint8_t n = (uint8_t)(digits / 2);
            for (uint8_t i = 0; i < n; ++i) b[i] = (uint8_t)(nib(hex[2 * i]) << 4 | nib(hex[2 * i + 1]));
            if (_caf) { exchange(b, n); return; }

            const uint8_t pci = b[0] >> 4;
            if (pci == 0x0) {
                const uint8_t k = b[0] & 0x0F;
                _pendWant = 0;
                if (k < 1 || k > 7 || k + 1 > n) { line("?"); return; }
                exchange(b + 1, k);
            } else if (pci == 0x1) {
                const uint16_t total = (uint16_t)((b[0] & 0x0F) << 8 | b[1]);
                if (n != 8 || total < 8 || total > _cap) { _pendWant = 0; line("?"); return; }
                memcpy(_pend, b + 2, 6);
                _pendHave = 6;
                _pendWant = total;
                _pendSeq = 1;
                _pendTx = _sh;
                // Go on, all of it: the gate does the real flow control with the ECU.
                const uint8_t fc[3] = {0x30, 0x00, 0x00};
                if (_k250) { _pendWant = 0; line("CAN ERROR"); return; }
                frameLine(replyOf(_sh), fc, 3);
            } else if (pci == 0x2) {
                if (!_pendWant || _pendTx != _sh || (b[0] & 0x0F) != (_pendSeq & 0x0F)) {
                    _pendWant = 0;
                    line("NO DATA");
                    return;
                }
                ++_pendSeq;
                uint16_t k = (uint16_t)(n - 1);
                if (k > _pendWant - _pendHave) k = (uint16_t)(_pendWant - _pendHave);
                memcpy(_pend + _pendHave, b + 1, k);
                _pendHave = (uint16_t)(_pendHave + k);
                if (_pendHave < _pendWant) { line("NO DATA"); return; }
                const uint16_t total = _pendWant;
                _pendWant = 0;
                exchange(_pend, total);
            } else {
                line("NO DATA");                              // the app's own flow control: ours goes out
            }
        }

        bool Engine::at(const char* c)
        {
            const char* r = nullptr;
            uint32_t v = 0;
            if (!strcmp(c, "Z") || !strcmp(c, "WS")) { reset(); eol(); line(VERSION); return true; }
            if (!strcmp(c, "D")) { reset(); line("OK"); return true; }
            if (!strcmp(c, "I")) { line(VERSION); return true; }
            if (!strcmp(c, "@1")) { line("MegaOpen OBD (ELM327 emulation)"); return true; }
            if (!strcmp(c, "RV")) {
                const uint16_t x = _volts ? _volts(_ctx) : 0;
                char b[12];
                if (x) snprintf(b, sizeof(b), "%u.%uV", (unsigned)(x / 100), (unsigned)(x % 100 / 10));
                else snprintf(b, sizeof(b), "12.0V");
                line(b);
                return true;
            }
            if (!strcmp(c, "DP")) { line(_auto ? "AUTO, ISO 15765-4 (CAN 11/500)" : "ISO 15765-4 (CAN 11/500)"); return true; }
            if (!strcmp(c, "DPN")) { line(_auto ? "A6" : "6"); return true; }
            struct Flag { const char* name; bool* v; };
            const Flag flags[] = {{"E", &_echo}, {"L", &_lf}, {"S", &_spaces}, {"H", &_headers}, {"CAF", &_caf}};
            for (const Flag& f : flags) {
                if (starts(c, f.name, &r) && (!strcmp(r, "0") || !strcmp(r, "1"))) {
                    *f.v = r[0] == '1';
                    line("OK");
                    return true;
                }
            }
            if (starts(c, "SH", &r)) {
                if (!hexN(r, 3, v)) return false;             // 29-bit (6 or 8 digits): not on this car
                _sh = v;
                _pendWant = 0;
                line("OK");
                return true;
            }
            if (starts(c, "SP", &r) || starts(c, "TP", &r)) {
                if (r[0] == 'A' && r[1]) ++r;
                if (!strcmp(r, "0") || !strcmp(r, "6")) { _auto = r[0] == '0' || c[2] == 'A'; _k250 = false; line("OK"); return true; }
                if (!strcmp(r, "8")) { _auto = false; _k250 = true; line("OK"); return true; }
                return false;                                  // J1850, K-line, 29-bit
            }
            if (starts(c, "ST", &r)) {
                if (!hexN(r, 2, v)) return false;
                _st = (uint8_t)v;
                line("OK");
                return true;
            }
            if (starts(c, "CRA", &r)) {                        // the reply follows the pair table anyway
                if (*r && !hexN(r, 3, v)) return false;
                line("OK");
                return true;
            }
            // Accepted, no effect here: flow control (ours goes out), timing,
            // filters, memory, K-line keywords, wakeups.
            static const char* const OK_PREFIX[] = {
                "FCSH", "FCSD", "FCSM", "CFC", "AT", "AL", "NL", "M0", "M1", "PC", "CSM", "BI", "KW", "V", "R",
                "PP", "IB", "SW", "WM", "CF", "CM", "D0", "D1", "JE", "JS",
            };
            for (const char* p : OK_PREFIX) if (starts(c, p, &r)) { line("OK"); return true; }
            return false;                                      // MA, CS, SI, FI, IIA, CP, BD, ...
        }

        void Engine::command(const char* raw)
        {
            if (_echo) { put(raw); eol(); }
            char c[64];
            size_t k = 0;
            for (const char* p = raw; *p && k < sizeof(c) - 1; ++p) {
                if (*p == ' ' || *p == '\t' || *p == '\n' || *p == '\r') continue;
                c[k++] = (char)toupper((unsigned char)*p);
            }
            c[k] = 0;
            if (!k) {
                strcpy(c, _last);                              // an empty line repeats the last command
                if (!c[0]) { put(">"); return; }
            } else {
                strncpy(_last, c, sizeof(_last) - 1);
            }
            const char* r = nullptr;
            if (starts(c, "AT", &r)) {
                if (!at(r)) line("?");
            } else if (allHex(c)) {
                data(c);
            } else {
                line("?");                                     // ST* (OBDLink), anything else
            }
            eol();
            put(">");
        }
    }
}
