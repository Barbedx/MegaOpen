# tools/canprobe: is the CAN wire right?

When a bench CAN link is silent (MegaOpen board, the DUT, against the bench
emulator `env:benchsim`, `docs/design/benchsim.md`), the controllers' own
counters cannot tell an open pair from a swapped one: both end in "nobody
ACKs" and TEC climbing. The probe looks at the wire itself. Bench only: the
probe image transmits on both of the DUT's ports. Never in a car.

## What it measures

The DUT runs `CanProbe::dutSequence` (`src/canprobe/CanProbe.cpp`,
`env:t2can_canprobe`) for ~35 s after boot, before the app owns the buses;
every result is a `[can2] [probe] ...` line in its log ring.

* **RX capture, own TX recessive** (`B rx capture`): the TWAI driver off, the
  CAN B transceiver's RXD (GPIO6) sampled every 150 ns with the CPU cycle
  counter for 3 x 35 ms while the emulator floods. Reported: the number of
  edges, the time low/high, the run widths, and every frame decoded
  (`src/canprobe/CanWire.h`) at 1, 2 and 4 us a bit and at both polarities
  (`dom=0`: dominant = low, as a transceiver gives it; `dom=1`: the
  inverted reading), with the CRC checked and the raw stuffed bits.
* **Contention, own TX dominant** (`B contention`): TX held low (our
  transceiver drives dominant) and RX sampled again. Alone on the pair RX
  reads dominant the whole time. If RX reads recessive for long stretches, a
  foreign node is driving the pair against ours: its dominant arrives with the
  opposite sign. That is the polarity test.
* **The control** (`B control`): our own TWAI sends `5C0 DEADBEEF` in NO_ACK
  mode while the pin is sampled; it must decode `CRC-OK` with `dom=0`. If it
  does not, the capture is broken, not the wire.
* **MCP2518FD clock and bit timing** (`MCP chip`, `MCP CiNBTCFG`, `MCP
  oscillator`): its id, its bit-timing registers (40 tq a bit at 500 kbit/s),
  and its SYSCLK measured against the S3's clock through its time-base counter
  (40 MHz expected; 20 MHz means a 20 MHz crystal and every rate is half).
  `BDIAG1` is printed in words: the flags are bits 16-31 (NBIT0, NBIT1, NACK,
  NFORM, NSTUFF, NCRC, TXBO, ...), bits 15:0 are the error-free message count
  (`CanWire::bdiag1Text`, test_canwire).
* **Who is wired to whom**: each port sends its own id, so a frame heard tells
  the port at the other end:

  | id | sent by |
  | --- | --- |
  | `5D1` | the DUT's TWAI (its CAN B, the panel port) |
  | `5D2` | the DUT's MCP2518FD (its CAN A, the car port) |
  | `5E1` | the emulator's TWAI (its CAN B) |
  | `5E2` | the emulator's MCP2518FD (its CAN A) |

  The DUT listens on both ports (`TWAI listen-only ... ids:`, `MCP ListenOnly
  listen ... ids:`) while the emulator floods `5E1`/`5E2`; from t+16 s the DUT
  floods `5D1` and `5D2` while the emulator listens (`wire listen`, `WIRE`
  lines on its side).

## How to run it

```
pio run -e t2can_canprobe                         # the probe image
py -3 tools/canprobe/drive.py ota --serial 80456B2CDAF8 --emu http://192.168.100.110
py -3 tools/usb_link.py ota .pio/build/t2can/firmware.bin   # the product image back
```

`drive.py ota` starts the emulator's flood, installs the probe image through
the recovery image (`usb_link.py ota`), switches the emulator to listening at
t+13.5 s, takes its capture at t+42 s, pulls the DUT's `[probe]` lines over the
USB link and writes everything with this PC's time to `--out`
(`canprobe-run.txt`), then prints `VERDICT` lines. `boot`: the probe image is
already on the board, only reboot it. `read`: only pull and judge. The
emulator needs `env:benchsim` with the `wire` commands (`wire flood
both|twai|mcp`, `wire listen`, `wire cap`, `wire contention`, `wire self`,
`wire echo`, `wire mcpinfo`, `wire mcplisten`, `wire off`).

## Reading the result

* **ok**: `B rx frame ... dom=0: id=5E1 ... CRC-OK`: the emulator's frames
  arrive with the right polarity and timing. The listens then name the port
  at the other end (`ids: 5E1` on the DUT's TWAI = straight to the
  emulator's CAN B; `5E2` there = crossed).
* **inverted signal**: no edges with our TX recessive, and in contention RX
  reads recessive most of the time. CANH and CANL are swapped: the far node's
  dominant is a negative differential at our transceiver, which it reads as
  recessive (so its frames make no edge at all), and while we drive dominant
  its dominant cancels ours. A frame that decodes only with `dom=1` says the
  same through a different path (an inverting adapter, a logic analyser on the
  wrong side). 60 ohm between H and L measures the same either way: a meter
  cannot find this.
* **no edges**: nothing in the RX capture and nothing fights our dominant in
  contention: an open pair, the wrong terminal pins, or the other side not
  sending (check the emulator's `WIRE flooding ... sent=` counts).
* **edges but no good CRC**: something arrives but not a 500 kbit/s CAN frame:
  the bit time (see the run widths), noise, missing termination.

### Today's example (2026-12-15, mo-4580 against mo-8428)

The two boards' terminals faced each other and were joined pin for pin
across: 1-4, 2-3. On these boards pin 2 is CANH and pin 3 is CANL, so CANH met
CANL. The probe said (run of 12:41):

```
B control ... edges=38 sof=1 frames=1 crcOK=1          the capture works
B rx capture GPIO6, TX(GPIO7) held recessive (high): ... edges=0, ... high=100.0%
B contention capture ..., TX(GPIO7) held DOMINANT (low): ... edges=3, ... time low=8.4% high=91.5%
MCP oscillator: ... SYSCLK = 40002266 Hz
VERDICT DUT CAN B (TWAI): inverted signal: ... CANH/CANL swapped
```

The emulator was flooding all the time, yet our RX never moved, and while we
held dominant it read recessive 91.5 % of the time. After the pair was
rewired H to H and L to L the emulator's own probe (`wiring`) said `crossed,
certain`: its CAN B (TWAI) faces the DUT's CAN A (the MCP2518FD, the car bus)
and its CAN A faces the DUT's CAN B. The emulator plays the car on whichever
port faces the DUT's CAN A, so a crossed pair is fine; a swapped H/L is not.
