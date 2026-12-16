// Minimal Python pickle reader for the pyren cache files (*.p): plain dicts/lists of str/int/bytes/None/bool.
// Refuses anything that would need to construct Python objects (GLOBAL/REDUCE etc.).
export function unpickle(buf) {
  let p = 0;
  const stack = [];
  const marks = [];
  const memo = new Map();
  const utf8 = new TextDecoder('utf-8');
  const latin1 = new TextDecoder('latin1');
  const u8 = () => buf[p++];
  const u16 = () => { const v = buf[p] | (buf[p + 1] << 8); p += 2; return v; };
  const u32 = () => { const v = (buf[p] | (buf[p + 1] << 8) | (buf[p + 2] << 16) | (buf[p + 3] << 24)) >>> 0; p += 4; return v; };
  const u64 = () => { const lo = u32(), hi = u32(); return hi * 2 ** 32 + lo; };
  const take = (n) => { const s = buf.subarray(p, p + n); p += n; return s; };
  const line = () => { const e = buf.indexOf(10, p); const s = latin1.decode(buf.subarray(p, e)); p = e + 1; return s; };
  const popMark = () => stack.splice(marks.pop());
  const top = () => stack[stack.length - 1];
  for (;;) {
    const op = u8();
    switch (op) {
      case 0x80: p += 1; break;                                   // PROTO
      case 0x95: p += 8; break;                                   // FRAME
      case 0x2e: return stack.pop();                              // STOP
      case 0x7d: stack.push(new Map()); break;                    // EMPTY_DICT
      case 0x5d: stack.push([]); break;                           // EMPTY_LIST
      case 0x29: stack.push([]); break;                           // EMPTY_TUPLE
      case 0x28: marks.push(stack.length); break;                 // MARK
      case 0x4e: stack.push(null); break;                         // NONE
      case 0x88: stack.push(true); break;                         // NEWTRUE
      case 0x89: stack.push(false); break;                        // NEWFALSE
      case 0x4b: stack.push(u8()); break;                         // BININT1
      case 0x4d: stack.push(u16()); break;                        // BININT2
      case 0x4a: stack.push(u32() | 0); break;                    // BININT
      case 0x8c: stack.push(utf8.decode(take(u8()))); break;      // SHORT_BINUNICODE
      case 0x58: stack.push(utf8.decode(take(u32()))); break;     // BINUNICODE
      case 0x8d: stack.push(utf8.decode(take(u64()))); break;     // BINUNICODE8
      case 0x55: stack.push(latin1.decode(take(u8()))); break;    // SHORT_BINSTRING
      case 0x54: stack.push(latin1.decode(take(u32()))); break;   // BINSTRING
      case 0x43: stack.push(take(u8()).slice()); break;           // SHORT_BINBYTES
      case 0x42: stack.push(take(u32()).slice()); break;          // BINBYTES
      case 0x56: {                                                // UNICODE (protocol 0, raw-unicode-escape)
        const raw = line();
        stack.push(raw.replace(/\\u([0-9a-fA-F]{4})|\\U([0-9a-fA-F]{8})/g, (_, a, b) => String.fromCodePoint(parseInt(a ?? b, 16))));
        break;
      }
      case 0x49: { const t = line(); stack.push(t === '01' ? true : t === '00' ? false : Number(t)); break; } // INT
      case 0x71: memo.set(u8(), top()); break;                    // BINPUT
      case 0x72: memo.set(u32(), top()); break;                   // LONG_BINPUT
      case 0x94: memo.set(memo.size, top()); break;               // MEMOIZE
      case 0x68: stack.push(memo.get(u8())); break;               // BINGET
      case 0x6a: stack.push(memo.get(u32())); break;              // LONG_BINGET
      case 0x70: memo.set(Number(line()), top()); break;          // PUT
      case 0x67: stack.push(memo.get(Number(line()))); break;     // GET
      case 0x73: { const v = stack.pop(), k = stack.pop(); top().set(k, v); break; }           // SETITEM
      case 0x75: { const kv = popMark(); const d = top(); for (let i = 0; i < kv.length; i += 2) d.set(kv[i], kv[i + 1]); break; } // SETITEMS
      case 0x61: { const v = stack.pop(); top().push(v); break; }                                // APPEND
      case 0x65: { const it = popMark(); top().push(...it); break; }                             // APPENDS
      case 0x74: stack.push(popMark()); break;                                                   // TUPLE
      case 0x85: stack.push([stack.pop()]); break;                                               // TUPLE1
      case 0x86: { const b = stack.pop(), a = stack.pop(); stack.push([a, b]); break; }          // TUPLE2
      case 0x87: { const c = stack.pop(), b = stack.pop(), a = stack.pop(); stack.push([a, b, c]); break; } // TUPLE3
      case 0x6c: stack.push(popMark()); break;                                                   // LIST
      case 0x64: { const kv = popMark(); const d = new Map(); for (let i = 0; i < kv.length; i += 2) d.set(kv[i], kv[i + 1]); stack.push(d); break; } // DICT
      default:
        throw new Error(`unsupported pickle opcode 0x${op.toString(16)} at ${p - 1}`);
    }
  }
}
