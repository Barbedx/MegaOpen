# MegaOpen 2.0: diagrams

Companion to `megaopen-2.0.md`. Rates are approximate. An offline HTML of
these diagrams: `dist/megaopen-2.0-architecture.html` (not in git).

## 1. Components

### 1.1 The big picture

```mermaid
flowchart TB
  CANA[("CAN A, car")]
  AFFA["AFFA3 panel"]
  ENC["2 encoders + LED rings"]
  BOARD["Board<br/>T-2CAN"]
  MCU["HU MCU<br/>com.syu.ms"]
  APP["Companion<br/>on the HU"]
  OBD["pyren / RenScan /<br/>Car Scanner on the HU"]
  GH[("GitHub")]
  PHONE["phone / laptop"]

  CANA -- "CAN 500k<br/>~800 fps + ECU replies" --> BOARD
  BOARD -- "diag requests<br/>≤100 fps, firewall" --> CANA
  BOARD <-- "CAN 500k<br/>sync 1 Hz, renders, keys" --> AFFA
  ENC <-- "GPIO 1 kHz / WS2812" --> BOARD
  BOARD -- "UART 38400<br/>canbox frames, keys" --> MCU
  BOARD <== "USB: gs_usb + MO link" ==> APP
  OBD <-- "TCP 127.0.0.1:35000" --> APP
  APP <-- "HTTPS" --> GH
  PHONE -. "WiFi AP, OTA only" .-> BOARD
```

### 1.2 Inside the board

```mermaid
flowchart TB
  CANA[("CAN A")]
  AFFA["AFFA3"]
  ENC["encoders, rings"]
  bus["bus<br/>MCP2518 + TWAI"]
  panel["panel<br/>AFFA3 host"]
  knobs["knobs<br/>decode + rings"]
  gate["gate<br/>firewall + ElmEngine"]
  uart["uart<br/>emitter + config"]
  ring["rings, PSRAM<br/>CAN 4 MB, log 512 kB"]
  log["log<br/>coredump, last words"]
  boot["boot<br/>guard, safe, AP"]
  usb["usb<br/>gs_usb + MO link"]
  MCU["HU MCU"]
  APP["Companion"]

  CANA -- "~800 fps" --> bus
  AFFA <-- "TWAI" --> panel
  ENC --> knobs
  bus <-- "tx / replies" --> gate
  bus -- "decoded rows" --> uart
  knobs -- "default keys" --> uart
  bus -- "change-only" --> ring
  log -- "lines" --> ring
  uart -- "UART" --> MCU
  gate <-- "ELM, tx" --> usb
  ring -- "segments on pull" --> usb
  bus -- "live frames" --> usb
  panel <-- "render ops, keys" --> usb
  knobs -- "events" --> usb
  boot -- "HELLO" --> usb
  usb <== "USB" ==> APP
```

| arrow | carries | rate |
| --- | --- | --- |
| usb → app, gs_usb | CAN frames, 20 B each | ~800/s |
| app → usb, gs_usb | diag requests, flow control | ≤100/s |
| MO, both | HELLO / status | 1 Hz |
| MO, board → app | knob events, panel keys, delivery verdicts | on event |
| MO, app → board | leds, panel render ops, ELM lines, settings | on change, ~1-5/s for the panel |
| MO, board → app | ring segments (pull + ack), coredump | app-paced, ≤200 kB/s |
| MO, app → board | OTA chunks | during an update |

### 1.3 Inside Companion

```mermaid
flowchart TB
  BOARD["Board"]
  GH[("GitHub")]
  OBD["pyren / RenScan /<br/>Car Scanner"]
  DUDU["DUDU screens<br/>(experiment §11)"]

  link["link<br/>USB, gs_usb, slcan, MO"]
  store["store<br/>captures, journal, logs"]
  car["car<br/>decode, state, rules"]
  diag["diag<br/>poller, DDT, ELM pipe"]
  apanel["panel<br/>screens, menu, popups"]
  cloud["cloud<br/>GitHub, token"]
  update["update<br/>board + app"]

  BOARD <== "USB" ==> link
  link -- "live frames" --> car
  link -- "live + backlog" --> store
  link -- "replies" --> diag
  diag -- "requests" --> link
  OBD <-- "TCP :35000" --> diag
  car --> apanel
  apanel -- "render ops" --> link
  link -- "knob events, keys" --> apanel
  store -- "logs, captures, journal" --> cloud
  cloud <-- "HTTPS" --> GH
  cloud -- "release" --> update
  update -- "OTA chunks" --> link
  car -.-> DUDU
```

## 2. Sequences

### 2.1 Board start, no app

```mermaid
sequenceDiagram
  participant P as Power
  participant B as boot
  participant BUS as bus
  participant PN as panel
  participant U as uart
  participant K as knobs
  P->>B: power on
  B->>B: guard: count fast boots (RTC)
  B->>BUS: start CAN A listen-only, TWAI
  B->>PN: start AFFA3 host
  B->>U: start emitter (built-in config)
  B->>K: start knobs
  PN->>PN: register panel, fallback screen
  BUS->>U: decoded rows
  U->>U: canbox frames to HU MCU
  K->>U: default keys / volume
  Note over B: no USB HELLO for 60 s
  B->>B: WiFi AP for OTA, off after 10 min alone
  Note over B: 60 s up: guard cleared, OTA image confirmed
```

### 2.2 App connects

```mermaid
sequenceDiagram
  participant A as Companion
  participant L as usb
  participant R as rings (PSRAM)
  participant B as boot
  participant PN as panel
  A->>L: open USB, claim gs_usb + MO
  A->>L: MO HELLO
  L-->>A: HELLO: build, boot, reset, rings, last words
  B->>B: AP off if up
  A->>L: gs_usb start channel 0
  L-->>A: live CAN frames
  A->>PN: first screen (render op)
  loop backlog, app-paced, lowest priority
    A->>L: pull(ring, seg, maxBytes)
    L->>R: read segment
    R-->>A: segment (v2 records / log lines)
    A->>A: store
    A->>L: ack(ring, seg)
  end
  Note over A: ack of the newest segment ends the catch-up
  L-->>A: coredump if any
```

### 2.3 A screen on the AFFA3

```mermaid
sequenceDiagram
  participant AP as Companion panel
  participant L as usb
  participant PN as board panel
  participant G as AFFA3
  AP->>L: MO panel: Text / Menu / Popup + args
  L->>PN: render op
  PN->>G: first frame
  loop every 8 bytes
    G-->>PN: flow control 30 01 00
    PN->>G: next frame
  end
  G-->>PN: done (74)
  PN-->>AP: delivered / failed
```

### 2.4 Encoder pressed

```mermaid
sequenceDiagram
  participant E as encoder
  participant K as knobs
  participant L as usb
  participant A as Companion
  participant U as uart
  E->>K: edge (1 kHz sampling)
  K->>K: decode detent / press
  alt app connected
    K->>L: MO knob event
    L->>A: event
    A->>A: action from config
    A->>L: leds / panel / ELM as needed
  else no app
    K->>U: default key or volume code
  end
```

### 2.5 Polling an ECU

```mermaid
sequenceDiagram
  participant D as Companion diag
  participant L as usb
  participant G as gate
  participant C as CAN A
  participant ECU as ECU 0x744
  D->>L: gs_usb tx 0x744 02 21 C1
  L->>G: frame
  G->>G: pair table, tier, bucket, lease
  G->>C: send (normal mode lease)
  C->>ECU: 21 C1
  ECU-->>C: 0x764 first frame
  C-->>L: rx
  L-->>D: frame
  D->>L: flow control 30 00 00
  L->>G: allowed: reply in progress
  G->>C: FC
  ECU-->>C: consecutive frames
  C-->>D: frames via gs_usb
  D->>D: ISO-TP, DDT decode, state
```

### 2.6 pyren on the HU through the ELM

```mermaid
sequenceDiagram
  participant PY as pyren on HU
  participant D as Companion diag
  participant L as usb
  participant G as board gate (ElmEngine)
  participant C as CAN A
  PY->>D: TCP 127.0.0.1:35000 "ATSH 7E0"
  D->>L: MO elm line
  L->>G: line
  G-->>D: "OK"
  D-->>PY: "OK>"
  PY->>D: "21 A0"
  D->>G: MO elm line
  G->>G: firewall: read tier
  G->>C: ISO-TP request
  C-->>G: reply frames
  G-->>D: "61 A0 ..."
  D-->>PY: text + ">"
```

### 2.7 Board update from the app

```mermaid
sequenceDiagram
  participant GH as GitHub
  participant A as Companion update
  participant L as usb
  participant B as board boot
  A->>GH: release asset + sha256
  GH-->>A: firmware.bin
  A->>L: MO ota begin (size, sha256)
  loop chunks
    A->>L: ota chunk
    L->>B: write other slot
  end
  A->>L: ota end
  B->>B: verify sha, set boot slot, restart
  Note over B: trial: confirmed at 60 s up
  B-->>A: HELLO: new build
```

### 2.8 OTA through the AP

```mermaid
sequenceDiagram
  participant U as owner
  participant B as board boot
  participant W as phone / laptop
  alt right knob held at power-up
    U->>B: power on, button held
    B->>B: safe mode: no CAN, no panel
  else no USB HELLO for 60 s
    B->>B: normal mode, no app
  end
  B->>B: WiFi AP MegaOpen-XXXX
  W->>B: join AP, POST /ota (X-MegaOpen, md5)
  B->>B: write other slot, restart
  Note over B: trial, confirmed at 60 s
```

### 2.9 Rollback after a boot loop

```mermaid
sequenceDiagram
  participant BL as bootloader
  participant B as boot guard
  participant IMG as image N
  BL->>IMG: start
  IMG->>IMG: crash / WDT before 60 s
  BL->>B: restart, fast boot 1
  IMG->>IMG: crash again
  BL->>B: fast boot 2
  IMG->>IMG: crash again
  BL->>B: fast boot 3
  B->>B: mark slot N invalid, set other slot
  BL->>BL: start image N-1
  B-->>B: flash-log line, HELLO says "reverted"
  Note over BL: an unconfirmed OTA image rolls back on its 1st crash
```

## 3. Board states

```mermaid
stateDiagram-v2
  [*] --> Start
  Start --> Safe: right knob held at power-up / 4th fast crash
  Start --> Revert: 3rd fast crash
  Revert --> Start: other slot
  Start --> NoApp: tasks up, rings empty
  NoApp --> CatchUp: USB HELLO
  CatchUp --> Normal: newest segment acked
  Normal --> NoApp: USB gone
  CatchUp --> NoApp: USB gone
  NoApp --> NoAppAP: 60 s without HELLO
  NoAppAP --> CatchUp: USB HELLO (AP off)
  NoAppAP --> NoApp: 10 min, no client (AP off)
  Normal --> OTA: MO ota begin
  NoAppAP --> OTA: HTTP OTA
  Safe --> OTA: USB or AP OTA
  OTA --> Start: image written, restart
  OTA --> Normal: failed (USB)
  OTA --> NoAppAP: failed (AP)

  state NoApp {
    [*] --> Alone
    Alone: UART own, fallback screen, default keys, rings record (oldest overwritten, lost counted)
  }
  state CatchUp {
    [*] --> Pull
    Pull: live stream + backlog pulled and acked
  }
  state Normal {
    [*] --> Run
    Run: CAN to app, panel from app, knobs to app, UART own, rings record
  }
  state Safe {
    [*] --> Min
    Min: USB MO + AP OTA only
  }
```

Power lost in any state: the rings are gone; the app records the gap from
the new boot number.
