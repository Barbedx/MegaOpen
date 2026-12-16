# HANDOFF #419 — engine diagnostics, block polling (Companion)

Written 2026-12-17 by the session 5b18c8f4 (context full). Start the next session here.

## Branch

- `feat/misfire-rate`, worktree `D:/mo-wt/misfire-rate`, on master 2.0.4 `7f048f8b`
  (misfire-watch merged there). Not pushed. Second review (⚠) fixed in the last commit;
  `testDebugUnitTest` 815/0, `lintRelease`, `assembleRelease` green. Ready to merge into 2.0.4.
- Commits: `ac94986a` (engine params to the app's log), `577b991c` (climate, UCH rotations,
  ParamLog escaping / 400-char parts), `fb267dad`, `eed3ef52` («Опитування блоків»),
  `49ce1ac2` (review: migration, live ids switch, key badge never read, content filter),
  `61b236fc` (this file), then the second review's commit:
  - a refusal / silence of a read: a line when new (or another word, or answered since), then
    at most every 5 min with the count (`ParamLog.note`, `NOTE_MS`); the read is still asked;
  - requests matched in any case (`ParamLog.isSecret/isPrivate`, the engine's pick/HEAD/A6,
    `ReadRotation.list/next/own`);
  - the identity filter checked on the DDT names: now also the APV code, the transponder id,
    the steering-lock code, `Code_IDE`, the tyre valves' ids (BACKLOG Findings, owner's call
    owed: should the APV-code reads be never-read like the key badge?);
  - poll.json's old «on» is dropped only once the settings show every moved switch
    (`Poller.dropMovedOn`); a stop in between moves them again;
  - AppSync checked: a GitHub copy without «poll» / «ids» keeps the device's switches
    (`SettingsFileTest.aCopyWithoutTheBlocksSwitchesKeepsTheDevices`); one with them is the
    synced choice, by design.
  - then (form #425): `210A` and `216F` joined `ParamLog.SECRET` (never asked, never written);
    `ParamLogTest.theApvCodeIsNeverRead`; `testDebugUnitTest` 816/0.
  - then: 2108's «Code APV» value never written either (`ParamLog.isSecretItem`; its flags
    «Code APV_Reconnu» / «CodeAPVDisponible» stay); 2108's «VSC PSWTag» (transponder password
    tag, found then) now under the ids switch, owner's call owed (BACKLOG Findings).
    `testDebugUnitTest` 816/0, `lintRelease`, `assembleRelease` green.
  - then (orchestrator: PSWTag = a key secret, any other key / immobiliser secret too):
    `ParamLog.SECRET_ITEMS`, exact DDT names, never written whatever the switches: «Code APV»,
    «VSC PSWTag», «Code verrou _84» (21AA, the steering lock's code), «SSPP Code apprentissage
    APV». Every UCH / climate / S3000 item wider than a flag was checked; the transponder ids
    (2108 «Code_IDE», 21A9) stay identities (ids switch). `testDebugUnitTest` 816/0.

## What it does

- Engine watch (S3000, `10 C0` session from `fix/engine-session`, merged in 2.0.3): `21 A0/A1/A2`
  every cycle, `21 A6` (misfire flags) every third (every cycle a minute after a detection), one of
  the file's other `21 xx` each cycle. Climate: one of its other reads a pass (default session).
  UCH: one other read a pass inside the indicators' own session (standing only).
- `ParamLog`: every decoded read to the app's own log (HuLog -> GitHub `megaopen-logs`), a line
  per request at most every 10 s, changes only, full every 5 min, parts <= 400 chars, `; = \`
  escaped. Idle ~175 kB/h, worst ~5.3 MB/h.
- «Моніторинг» shows the trip's misfire detections by cylinder (+ the flag-not-counter hint).

## The owner's decisions (do not reopen)

- One plain config, Settings › «Опитування блоків»: per source «Читати» (Settings.pollOn;
  defaults: engine watch, engine codes, climate on; the rest off) and per block «Ідентифікатори
  (VIN, номери деталей)» (Settings.ids, **off by default**). Changes go to the settings log
  (was -> now) and the app's file. «Моніторинг» switches the same. poll.json keeps intervals only;
  its old «on» moves to the settings once (PollConfig.moveOn).
- **No auto-drop**: no read leaves a rotation by itself (no "3 timeouts" / "7F" logic). A
  silence or a refusal is a log line; the owner switches the block off.
- Never read (whatever the switches): the UCH's key badge `210B`/`210C` and its APV code
  `210A` «Code APV» / `216F` «SSPP Code apprentissage APV» (owner's call via the orchestrator,
  2026-12-17, form #425 unanswered -> the recommendation); the values `ParamLog.SECRET_ITEMS`
  (APV code, PSWTag, the steering lock's code) inside reads that are asked. Identity-like values in other reads
  (badge numbers, SkId, VIN, série, traçabilité, transponder id
  21A9, `Code_IDE`, tyre valve ids 2161) follow the ids switch.
- A refused or silent read stays in its rotation; only its log line is rate-limited.
- Engine `10 C0`: always, driving too, reads only, `3E 01`, its own stop/back-off (#412).

## Facts found (car mo-4580)

- The S3000 answers its reads only in `10 C0` (boot 2155, `7F 21 80` / `7F 17 80` outside).
- No misfire counter in pyren 10088 or DDT S3000_A791: only the cylinder flags of `21 A6`
  (byte 4, MSB-first). `21 A7` «Taux misfire» stayed 0, its TDC counter climbs (~22.5/s idle).
- `0x551` byte 4 bits 6-5 = the ECU's MIL (2 = blinking): blinked 16:25:16 and 16:26:29 on
  2026-12-16 at idle with P0300/P0301 stored (likely a real cylinder-1 misfire: coil/plug first).
- `oil_level` (0x715 b4.2/4) 1 -> 0 at 16:09:41 on 16.12; the cluster agrees. Check after the
  owner tops up, write item 12 of `docs/car-test-can-signals.md` (memory note
  megaopen-oil-level-check-pending).
- HuLog goes to the configured repo (default private `Barbedx/megaopen-logs`); only files with
  positions check that it is private (Outbox.kt `anyPos`), logs do not. Checked 2026-12-17:
  `megaopen-logs` is private (`private: true`).

## Left

1. Other blocks for «Опитування блоків»: ABS (0x740), steering (0x742), airbag (0x752) answer
   `7F 80` without a session; sessions there only with the owner's word. Cluster (0x743): do not
   poll (it reboots the cluster). No automatic gearbox on this car (manual; not in the 16.12 scan).
   Estimate what each would give before asking.
2. In the car: `[app] poll: engine_watch` lines (session opens, boost), the first misfire flags
   by cylinder, the log volume in `megaopen-logs/hu-*`.
3. A public repo chosen in «Хмара» would get the identities if switched on (no privacy check on
   logs): tell the owner if that matters.
