# MegaOpen 2.0: diagrams

Companion to `megaopen-2.0.md`. Rates are approximate. An offline HTML of
these diagrams: `dist/megaopen-2.0-architecture.html` (not in git).

## 1. Components

```mermaid
flowchart TB
  subgraph CAR["Car"]
    CANA[("CAN A<br/>500k")]
    AFFA["AFFA3 panel"]
    ENC["2 encoders<br/>+ LED rings"]
  end

  subgraph BOARD["Board: T-2CAN, ESP32-S3"]
    bus["bus<br/>MCP2518 + TWAI"]
    gate["gate<br/>firewall + ElmEngine"]
    panel["panel<br/>AFFA3 host"]
    uart["uart<br/>emitter + built-in config"]
    knobs["knobs<br/>decode + rings"]
    usb["usb<br/>gs_usb + MO link"]
    boot["boot<br/>guard, safe mode, AP OTA"]
    log["log<br/>RAM ring, coredump"]
  end

  subgraph HU["Head unit: DUDU, Android"]
    MCU["HU MCU<br/>com.syu.ms"]
    subgraph APP["Companion"]
      link["link<br/>USB, gs_usb, MO"]
      car["car<br/>decode, state, rules"]
      diag["diag<br/>poller, DDT, ELM pipe"]
      apanel["panel<br/>screens, menu"]
      cloud["cloud<br/>GitHub"]
      update["update<br/>board + app"]
    end
    OBDAPPS["pyren / RenScan /<br/>Car Scanner"]
  end

  GH[("GitHub")]
  PHONE["phone or laptop<br/>(safe mode only)"]

  CANA -- "broadcast ~800 fps<br/>ECU replies" --> bus
  gate -- "diag requests ≤100 fps<br/>only what passes" --> bus
  bus -- "frames" --> gate
  bus -- "decoded rows" --> uart
  bus -- "all frames" --> usb
  panel <-- "TWAI 500k: sync 1 Hz,<br/>renders, keys + ACK" --> AFFA
  ENC -- "GPIO 1 kHz" --> knobs
  knobs -- "WS2812 on change" --> ENC
  knobs -- "default keys, volume" --> uart
  uart -- "UART 38400: canbox frames<br/>0.25-5 s, keys on press" --> MCU
  MCU -- "ACK, 0x90 requests" --> uart
  knobs -- "events" --> usb
  panel <-- "render ops, keys" --> usb
  gate <-- "ELM lines, tx frames" --> usb
  log -- "log lines, coredump" --> usb
  boot -- "status" --> usb

  usb <== "USB FS<br/>gs_usb: 20 B frames ~800/s up, requests down<br/>MO: HELLO 1 Hz, knob, leds, panel,<br/>elm, log, ota, settings" ==> link

  link --> car
  link --> diag
  link <--> apanel
  car --> apanel
  diag -- "requests" --> link
  OBDAPPS <-- "TCP 127.0.0.1:35000<br/>ELM text" --> diag
  cloud <-- "HTTPS: logs, captures,<br/>journal, config, releases" --> GH
  link -- "log, coredump" --> cloud
  update -- "release image" --> link
  cloud -- "releases" --> update
  PHONE -. "WiFi AP + HTTP OTA" .-> boot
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
  participant B as boot
  participant PN as panel
  A->>L: open USB, claim gs_usb + MO
  A->>L: MO HELLO
  L-->>A: HELLO: build, boot no., reset reason, config sha
  B->>B: AP off if up
  A->>L: gs_usb start channel 0
  L-->>A: CAN frames stream
  A->>PN: first screen (render op)
  L-->>A: log ring, coredump if any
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
  Start --> NoApp: tasks up
  NoApp --> Normal: USB HELLO
  Normal --> NoApp: USB gone
  NoApp --> NoAppAP: 60 s without HELLO
  NoAppAP --> Normal: USB HELLO (AP off)
  NoAppAP --> NoApp: 10 min, no client (AP off)
  Normal --> OTA: MO ota begin
  NoAppAP --> OTA: HTTP OTA
  Safe --> OTA: USB or AP OTA
  OTA --> Start: image written, restart
  OTA --> Normal: failed (USB)
  OTA --> NoAppAP: failed (AP)

  state Normal {
    [*] --> Run
    Run: CAN to app, panel from app, knobs to app, UART own
  }
  state NoApp {
    [*] --> Alone
    Alone: UART own, fallback screen, default keys
  }
  state Safe {
    [*] --> Min
    Min: USB MO + AP OTA only
  }
```
