"""The MO link's shared vectors (docs/design/mo-protocol-2.0.md §18).

Writes test/fixtures/mo/vectors.txt: one whole frame per layout, read by the
board's test/test_movectors and the app's MoVectorsTest. Written from the
contract's tables, not from either side's code. Run: py -3 tools/gen_mo_vectors.py
"""
import os, struct, sys
def crc16(d):
    c = 0xFFFF
    for b in d:
        c ^= b << 8
        for _ in range(8):
            c = ((c << 1) ^ 0x1021) & 0xFFFF if c & 0x8000 else (c << 1) & 0xFFFF
    return c
def frame(t, chan, p, flags=1):
    h = bytes([0x4D, 0x4F, t, flags]) + struct.pack('<HH', chan, len(p))
    c = crc16(h[2:] + p)
    return h + p + struct.pack('<H', c)
V = []
def add(name, t, chan, p, what):
    V.append((name, what, frame(t, chan, p)))
u8=lambda v: struct.pack('<B', v); u16=lambda v: struct.pack('<H', v); u32=lambda v: struct.pack('<I', v)
# app -> board
add('reboot_recovery', 0x03, 1, u8(1), 'REBOOT to 1 (recovery), chan 1')
add('ota_begin', 0x50, 2, u32(0x123456) + bytes(range(32)), 'OTA_BEGIN size 0x123456, sha256 = 00 01 .. 1f, chan 2')
add('ota_chunk', 0x51, 3, u32(0x1000) + bytes([0xde,0xad,0xbe,0xef]), 'OTA_CHUNK offset 0x1000, data de ad be ef, chan 3')
add('can_start', 0x60, 4, u8(3)+u8(1)+u16(20), 'CAN_START buses 3 (CAN A + panel), flags 1 (with TX), batchMs 20, chan 4')
add('can_stop', 0x61, 5, b'', 'CAN_STOP, chan 5')
add('ring_stat', 0x62, 6, u8(1), 'RING_STAT ring 1 (log), chan 6')
add('ring_pull', 0x63, 7, u8(0)+u8(0)+u16(0)+u32(7)+u32(0x2000)+u32(0), 'RING_PULL ring 0, seg 7, offset 0x2000, maxBytes 0, chan 7')
add('ring_ack', 0x64, 8, u8(1)+u8(0)+u16(0)+u32(9), 'RING_ACK ring 1, seg 9, chan 8')
add('bb_list', 0x65, 9, b'', 'BB_LIST, chan 9')
add('bb_pull', 0x66, 10, u8(1)+u8(0)+u16(0)+u32(42)+u32(64)+u32(1016), 'BB_PULL slot 1, seq 42, offset 64, maxBytes 1016, chan 10')
add('bb_ack', 0x67, 11, u8(1)+u8(0)+u16(0)+u32(42), 'BB_ACK slot 1, seq 42, chan 11')
add('bb_save', 0x68, 12, b'', 'BB_SAVE, chan 12')
add('diag_req', 0x70, 13, u32(0x7E0)+u32(0)+u16(0)+u16(2)+bytes([0x21,0x81]), 'DIAG_REQ tx 0x7E0, rx 0, timeoutMs 0, request 21 81, chan 13')
add('diag_req_func', 0x70, 14, u32(0x7DF)+u32(0x7E8)+u16(2500)+u16(2)+bytes([0x01,0x0C]), 'DIAG_REQ tx 0x7DF, rx 0x7E8, timeoutMs 2500, request 01 0c, chan 14')
add('elm_open', 0x71, 15, b'', 'ELM_OPEN, chan 15')
add('elm_in', 0x72, 16, b'ATZ\r', 'ELM_IN "ATZ\\r", chan 16')
add('elm_close', 0x73, 17, b'', 'ELM_CLOSE, chan 17')
def sig(name, op, v): n = name.encode(); return u8(len(n)) + n + u8(op) + struct.pack('<i', v)
add('sig_set', 0x74, 7, sig('cabin_temp', 0, 215), 'SIG_SET cabin_temp set 215 (21.5 C), chan 7')
add('sig_set_two', 0x74, 18, sig('cabin_temp', 0, -55) + sig('eng_dtc_n', 1, 0), 'SIG_SET cabin_temp set -55, eng_dtc_n clear, chan 18')
add('leds_blink', 0x76, 19, u8(1)+u8(3)+u16(4000)+u8(1)+bytes([0xff,0x80,0x00]), 'LEDS knobs 1 (right), mode 3 (blink), 4000 ms, colour ff8000, chan 19')
add('leds_per_led', 0x76, 20, u8(2)+u8(2)+u16(1000)+u8(2)+bytes([1,2,3,4,5,6]), 'LEDS knobs 2 (left), mode 2 (per-LED), 1000 ms, colours 010203 040506, chan 20')
add('leds_hand_back', 0x76, 21, u8(3)+u8(0)+u16(0)+u8(0), 'LEDS knobs 3, mode 0 (hand back), chan 21')
# board -> app
add('result_reboot_ok', 0x8F, 1, u8(0x03)+u8(0)+u16(0)+u32(0), 'RESULT for REBOOT: ok, arg 0, chan 1')
add('result_ota_offset', 0x8F, 3, u8(0x51)+u8(7)+u16(0)+u32(4096), 'RESULT for OTA_CHUNK: ota_offset (7), arg 4096, chan 3')
add('result_sig_unknown', 0x8F, 18, u8(0x74)+u8(13)+u16(0)+u32(2), 'RESULT for SIG_SET: sig_unknown (13), arg 2 (entry 1 refused), chan 18')
base = 1_000_000_000_123
recs = (u32(0)+u32(0x181)+u8(8)+u8(0)+bytes([1,2,3,4,5,6,7,8])
      + u32(1500)+u32(0x18DAF110 | 1<<31)+u8(3)+u8(1)+bytes([0xaa,0xbb,0xcc,0,0,0,0,0])
      + u32(70000)+u32(0x3CF | 1<<29)+u8(0)+u8(2)+bytes(8))
add('can_frames', 0xE0, 5, struct.pack('<Q', base)+u32(2)+u16(3)+u16(0)+recs,
    'CAN_FRAMES seq 5, baseUs 1000000000123, dropped 2, 3 records: (dt 0, 0x181 bus 0 std, len 8, 01..08), (dt 1500, 0x18daf110 bus 0 ext, TX, len 3, aa bb cc), (dt 70000, 0x3cf bus 1 std, RTR, len 0)')
add('can_frames_empty', 0xE0, 6, struct.pack('<Q', 5_000_000)+u32(0)+u16(0)+u16(0), 'CAN_FRAMES seq 6, baseUs 5000000, dropped 0, no records')
add('ring_info', 0xE2, 6, u8(0)+u8(1)+u16(0)+u32(3)+u32(10)+u32(1234)+u32(2)+u32(500)+u32(5),
    'RING_INFO ring 0, small, oldest 3, newest 10, newestLen 1234, lost 2, lostFrames 500, ackedUpTo 5, chan 6')
add('ring_data', 0xE3, 7, u8(1)+u8(1)+u16(0)+u32(7)+u32(0x2000)+b'MOLG', 'RING_DATA ring 1, closed, seg 7, offset 0x2000, bytes "MOLG", chan 7')
add('bb_info', 0xE5, 9, u8(2)+u8(0)+u16(0)
    + u8(0)+u8(3)+u8(1)+u8(0)+u32(42)+u32(17)+u32(1765700000)+u32(123456)+u32(4194304)+u32(0xDEADBEEF)
    + u8(1)+u8(0)+u8(0)+u8(0)+u32(0)*6,
    'BB_INFO 2 slots: (slot 0, dumped, eng181, seq 42, boot 17, wall 1765700000, upMs 123456, dataLen 4194304, crc32 deadbeef), (slot 1, empty, all 0), chan 9')
add('bb_data', 0xE6, 10, u8(1)+u8(0)+u16(0)+u32(64)+bytes([1,2,3]), 'BB_DATA slot 1, offset 64, bytes 01 02 03, chan 10')
add('diag_resp_ok', 0xF0, 13, u8(0)+u8(0)+u16(4)+u16(0)+u16(0)+u32(0x7E8)+bytes([0x61,0x81,0xaa,0xbb]), 'DIAG_RESP ok, total 4, offset 0, respId 0x7E8, reply 61 81 aa bb, chan 13')
add('diag_resp_refused', 0xF0, 14, u8(3)+u8(11)+u16(0)+u16(0)+u16(0)+u32(0), 'DIAG_RESP refused obd_off (11), no bytes, chan 14')
add('knob', 0xF5, 0, u8(0)+u8(0)+struct.pack('<b',-3)+u8(5)+u32(100000) + u8(1)+u8(4)+u8(0)+u8(0)+u32(0x01020304),
    'KNOB 2 records: (right, turn, -3, action 5, tMs 100000), (left, hold, 0, action 0, tMs 0x01020304), chan 0')
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "test", "fixtures", "mo", "vectors.txt")
with open(OUT, "w", newline="\n", encoding="utf-8") as f:
    f.write('# MO link protocol 3 vectors (docs/design/mo-protocol-2.0.md §18): whole frames, FIN set.\n')
    f.write('# One per line: name, the bytes in hex, then "# what". Read by test/test_movectors (board)\n')
    f.write('# and android MoVectorsTest (app); both encode their side\'s messages and decode the other\'s.\n')
    for n, w, b in V:
        f.write('%s %s # %s\n' % (n, b.hex(' '), w))
