#!/usr/bin/env python3
"""The concurrency rules of docs/design/event-tasks.md, as greps.

Every rule here is one a reviewer cannot see from a diff: a call that is fine
on one task and a stuck key on another. So they are checked, not remembered.

    python tools/check_rules.py        # exit 1 and a list when a rule breaks

Rules, by where they bite:

  task files     (src/app/KeysTask.cpp, HuTask.cpp, KeyBus.cpp,
                 PanelOwner.cpp, LoopTask.cpp, UiPolicy.cpp
                 and diag/CanBench.cpp)
                 - no portMAX_DELAY : a hot-path task never waits for ever.
  the panel      the library object is reached through App::Panel::lib()
                 only from the panel task's files: PanelOwner.cpp, StockRadio.cpp
                 (the extension role's keys, stepped from loop), LoopTask.cpp
                 (the loop) and main.cpp (setup, never a keys or hu function). Every other task
                 renders through MegaOpen::PanelOps, which the library makes
                 safe from any task. No g_display / g_carminat globals.
  HuTask.cpp     - no readBytes() and no bare read(): the HAL UART mutex is
                   shared with the key writes, and both of those can wait on it
                   (§3.3). read(buf, n) after available() is the only form.
  the glue       (main.cpp and the app/ files it moved to: HuLink, KeyPath,
                 PanelKeys, RuleActions, LoopTask) functions that run on the car task (carTap, performAction,
                 onSignalsRenamed) never take the settings lock: a copy or
                 tryLock (Cfg::Config). Functions that run on the keys or hu task must not write the
                 render state (App::Ui's: they may only ask, through
                 armPopup, requestScene, stepDisplay, stepPicture, postHuClock and the key popup calls),
                 must not reach the panel (App::Panel::lib), must not touch the
                 emitter (the hu task's).
  WebUi*.cpp     httpd posts, stages and reads: it never writes the UART, never
                 runs the sink chain, never drives the emitter or the ladder,
                 and reads the matrix map only through its staged copy. It
                 never calls twai_* or reinstalls the driver, and never
                 calls the panel library except through PanelOps.

foreign        (R1, docs/design/stabilisation-1-12.md) code on a stack that is
contexts       not ours: a lambda given to .onEvent(, a tud_*_cb, an IRAM_ATTR
               body. It never logs except through LOGQ; `// ctx: task <name>`
               on its first line or the line above says it runs on our task.

GPIO           (2.0) no IDF GPIO ISR service in src/: attachInterrupt is
interrupts     src/board/GpioIrq.cpp's (no IPC on the 1 kB ipc task).

no radio       (2.0) no WiFi, Bluetooth, TLS, littlefs, mDNS or ElegantOTA
               header in src/ outside src/recovery/: the main image has none.

Config.cpp     reads only the NVS keys it writes: an old key is rewritten by a
               step in src/cfg/Migrations.cpp (the recipe is in Migrations.h).

Comments are stripped before matching, so a comment may name what it forbids.
Standard library only.
"""
import os
import re
import sys

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..'))


def read(rel):
    with open(os.path.join(ROOT, rel), encoding='utf-8') as f:
        return f.read()


def strip_comments(src):
    """Remove // and /* */ comments, keep strings and line numbers."""
    out, i, n = [], 0, len(src)
    while i < n:
        c = src[i]
        if c == '"' or c == "'":
            q = c
            j = i + 1
            while j < n and src[j] != q:
                j += 2 if src[j] == '\\' else 1
            out.append(src[i:j + 1])
            i = j + 1
        elif src.startswith('//', i):
            j = src.find('\n', i)
            i = n if j < 0 else j
        elif src.startswith('/*', i):
            j = src.find('*/', i + 2)
            j = n if j < 0 else j + 2
            out.append('\n' * src.count('\n', i, j))
            i = j
        else:
            out.append(c)
            i += 1
    return ''.join(out)


def line_of(src, pos):
    return src.count('\n', 0, pos) + 1


def function_body(src, name):
    """The body of a definition `<type> name(...) { ... }`, static or in an
    anonymous namespace, with its start offset."""
    m = re.search(r'^[ \t]*(?:static[ \t]+)?(?:inline[ \t]+)?[\w:<>]+[ \t*&]+'
                  + re.escape(name) + r'\s*\([^;{]*\)\s*\{', src, re.M)
    if not m:
        return None, 0
    i = m.end() - 1
    depth, j = 0, i
    while j < len(src):
        if src[j] == '{':
            depth += 1
        elif src[j] == '}':
            depth -= 1
            if depth == 0:
                return src[i:j + 1], i
        j += 1
    return None, 0


problems = []
warnings = []


def check(rel, text, pattern, why, base=0, whole=None, out=None):
    for m in re.finditer(pattern, text):
        ln = line_of(whole if whole is not None else text, base + m.start())
        (problems if out is None else out).append('%s:%d: %s  (%s)' % (rel, ln, m.group(0).strip(), why))


# ---- multi-line scans: blocks, argument lists, lambdas ----------------------------
# On comment-stripped text. String and character literals are blanked first
# (same length, so offsets and line numbers hold), so a brace or a paren in a
# format string never moves a block's end.
def mask_strings(src):
    out, i, n = [], 0, len(src)
    while i < n:
        c = src[i]
        if c == '"' or c == "'":
            j = i + 1
            while j < n and src[j] != c:
                j += 2 if src[j] == '\\' else 1
            out.append(c + re.sub(r'[^\n]', ' ', src[i + 1:j]) + (c if j < n else ''))
            i = j + 1
        else:
            out.append(c)
            i += 1
    return ''.join(out)


def matching(masked, i):
    """The offset of the bracket that closes the one at i ('{' or '('), or -1."""
    o = masked[i]
    c = {'{': '}', '(': ')', '[': ']'}[o]
    depth = 0
    for j in range(i, len(masked)):
        if masked[j] == o:
            depth += 1
        elif masked[j] == c:
            depth -= 1
            if depth == 0:
                return j
    return -1


def blocks_after(masked, pattern):
    """(start, end) of every `{...}` whose opening brace ends a match of
    pattern (the pattern must end in a literal \\{)."""
    for m in re.finditer(pattern, masked):
        i = m.end() - 1
        j = matching(masked, i)
        if j > 0:
            yield m.start(), i, j + 1


def lambdas_in_call(masked, call_pattern):
    """(start, body_start, body_end) of every lambda in the argument list of a
    call matching call_pattern (which must end in a literal \\()."""
    for m in re.finditer(call_pattern, masked):
        p = m.end() - 1
        q = matching(masked, p)
        if q < 0:
            continue
        args = masked[p:q]
        for lm in re.finditer(r'\[[^\[\]]*\]\s*(?:\([^()]*\))?\s*(?:mutable\s*)?(?:->\s*[\w:<>*&\s]+?)?\{', args):
            i = p + lm.end() - 1
            j = matching(masked, i)
            if j > 0:
                yield m.start(), i, j + 1


# `// ctx: task <name>` on a construct's first line or the line above it: the
# author says it runs on a task of ours (a callback called synchronously from
# that task), so the foreign-context rule does not apply to it.
CTX_ESCAPE = re.compile(r'//\s*ctx:\s*task\s+\w+')


def escaped(raw_lines, ln):
    return any(CTX_ESCAPE.search(raw_lines[k]) for k in (ln - 2, ln - 1) if 0 <= k < len(raw_lines))


# ---- task files ---------------------------------------------------------------
TASK_FILES = [
    'src/app/KeysTask.cpp',
    'src/app/HuTask.cpp',
    'src/app/KeyBus.cpp',
    'src/app/PanelOwner.cpp',        # the panel task
    'src/app/LoopTask.cpp',          # ...and its loop (main-split.md)
    'src/app/UiPolicy.cpp',
    'src/diag/CanBench.cpp',
]
for rel in TASK_FILES:
    if not os.path.exists(os.path.join(ROOT, rel)):
        continue
    src = strip_comments(read(rel))
    check(rel, src, r'\bportMAX_DELAY\b', 'a hot-path task never waits for ever')

hu = strip_comments(read('src/app/HuTask.cpp'))
check('src/app/HuTask.cpp', hu, r'\breadBytes\s*\(', 'readBytes waits on the HAL UART mutex')
check('src/app/HuTask.cpp', hu, r'\bread\s*\(\s*\)', 'a bare read() on an empty port waits 20 ms')

# ---- the glue: what runs on the keys, hu and car tasks ---------------------------
# main.cpp and the files its glue moved to (docs/design/main-split.md). Each
# function below is looked up in all of them, so a move needs no edit here.
main_rel = 'src/main.cpp'
main = strip_comments(read(main_rel))
GLUE_FILES = [main_rel, 'src/app/HuLink.cpp', 'src/app/Media.cpp', 'src/app/KeyPath.cpp',
              'src/app/PanelKeys.cpp', 'src/app/RuleActions.cpp', 'src/app/LoopTask.cpp']
GLUE = [(rel, strip_comments(read(rel))) for rel in GLUE_FILES
        if os.path.exists(os.path.join(ROOT, rel))]


def glue_function(name):
    """(file, its stripped source, the body, its offset) of a glue function."""
    for rel, src in GLUE:
        body, at = function_body(src, name)
        if body is not None:
            return rel, src, body, at
    problems.append('function %s not found in the glue files (rename? update tools/check_rules.py)' % name)
    return None, None, None, 0


KEYS_TASK_FUNCS = [
    'onAffaKeyReport', 'formatKeyLine', 'onKeyEvent', 'onGestureEmit', 'gestureFilter', 'onGestureFire',
    'keysApplyRouting', 'keysApply', 'keysDeadlines', 'keysNextDue', 'writeKeyFrame',
]
HU_TASK_FUNCS = [
    'onHuFrame', 'onHuClock', 'onHuJunk', 'huWake', 'huDrainSerial', 'uartTap', 'huRecord',
]
# Render state: App::Ui's (src/app/UiPolicy.cpp). The state is file-static there,
# so the compiler keeps other files out of it; what is left to check is which of
# its calls they make.
UI_ASKS = ('armPopup', 'releaseGlass', 'requestScene', 'stepDisplay', 'stepPicture', 'postHuClock', 'queueNotification',
           'mediaChanged', 'keyPopupWanted', 'keyPopupMs', 'keyPopupShown')
RENDER_WRITES = [
    (r'\bApp::Ui::(?!(?:%s)\b)\w+' % '|'.join(UI_ASKS),
     'the render state is App::Ui\'s: only its asking calls'),
    (r'\bApp::Panel::(lib|pump|wait)\b',
     'the library object is the panel task\'s: render through PanelOps'),
]
for fn in KEYS_TASK_FUNCS + HU_TASK_FUNCS:
    rel, src, body, at = glue_function(fn)
    if body is None:
        continue
    for pat, why in RENDER_WRITES:
        check(rel, body, pat, '%s: %s' % (fn, why), at, src)
    check(rel, body, r'\b(?:[gs]_emitter|emitter\(\))\s*(?:->|\.)\s*\w+',
          '%s: the emitter is the hu task\'s (App::Hu)' % fn, at, src)
    if fn in KEYS_TASK_FUNCS:
        check(rel, body, r'\b(?:[gs]_tx|tx\(\))\s*\.\s*write(Ack|Lane)\b',
              '%s: only the hu task writes acks and lane frames' % fn, at, src)

# What runs on the car task (CarTask's callbacks). The settings are httpd's
# (Cfg::Config: one lock for the writers). A function on the car task takes a
# copy (trySnapshot) or tryLock(), never the blocking lock: a route holds it
# for as long as a settings-file import takes.
CAR_TASK_FUNCS = ['carTap', 'perform', 'onSignalsRenamed']   # perform: RuleActions
for fn in CAR_TASK_FUNCS:
    rel, src, body, at = glue_function(fn)
    if body is None:
        continue
    check(rel, body, r'\b(?:g_cfg\s*\.|s_cfg\s*->)\s*(?!tryLock\b|unlock\b|trySnapshot\b|resolveCarSigs\b)\w+',
          '%s: the settings are httpd\'s: a copy (trySnapshot) or tryLock on the car task' % fn, at, src)
    check(rel, body, r'Config::Guard', '%s: never the blocking settings lock on the car task' % fn, at, src)

# ---- the panel library: one owner (§3.6) --------------------------------
for m in re.finditer(r'\bg_(display|carminat)\b', main):
    problems.append('%s:%d: g_%s  (the panel library is App::Panel\'s, not a global)'
                    % (main_rel, line_of(main, m.start()), m.group(1)))
PANEL_OWNERS = {'src/app/PanelOwner.cpp', 'src/app/StockRadio.cpp', 'src/app/LoopTask.cpp', main_rel}
for dirpath, _, files in os.walk(os.path.join(ROOT, 'src')):
    for fn in files:
        if not fn.endswith(('.cpp', '.h')):
            continue
        rel = os.path.relpath(os.path.join(dirpath, fn), ROOT).replace(os.sep, '/')
        if rel in PANEL_OWNERS or rel == 'src/app/PanelOwner.h':
            continue
        src = strip_comments(read(rel))
        check(rel, src, r'\bPanel::lib\s*\(',
              'only the panel task\'s files reach the library object: render through PanelOps')

# ---- httpd ------------------------------------------------------------------------
# Every route file: WebUi.cpp is the server and the core routes, the rest are
# its topics (settings, display, media, CAN, status, map, rules, ...).
for rel in sorted('src/net/' + f for f in os.listdir(os.path.join(ROOT, 'src', 'net'))
                  if f.startswith('WebUi') and f.endswith('.cpp')):
    src = strip_comments(read(rel))
    check(rel, src, r'\b_tx\s*->\s*write\w*', 'httpd never writes the UART: App::Hu::post')
    check(rel, src, r'\b_engine\s*->\s*dispatch\w*', 'httpd never runs the sink chain: App::KeyBus')
    check(rel, src, r'\b_keySink\s*->\s*sendKey', 'httpd never sends a key: App::KeyBus::postLiteral')
    check(rel, src, r'\b_emitter\s*->\s*(set\w+|send\w+|tick)', 'the emitter is the hu task\'s: stage it')
    check(rel, src, r'\b_macros\s*->\s*(run|reset|loadDefaults|fromBlob|setTable)\b',
          'the macro engine is the keys task\'s: stage or post')
    # The ladder: the keys task drives its pins and reads its map per key.
    check(rel, src, r'\b_res\s*->\s*(learnAction|learnAssert|learnCancel|allOff|setEnabled|setClasses|tick|onKey)\s*\(',
          'the resistive sink is the keys task\'s: resAllOff / resLearn')
    check(rel, src, r'\b_resMap\b', 'the ladder map is the keys task\'s: stage it (resMap)')
    check(rel, src, r'\b_map\s*->\s*\w+', 'the matrix map is the scan task\'s: _st.keymap->peek()')
    # The CAN controller and the panel are the loop's.
    check(rel, src, r'\btwai_\w+\s*\(', 'httpd never calls the TWAI driver: Diag::CanBench')
    check(rel, src, r'\b_disp\b', 'httpd reads the panel\'s snapshot (_panel), never the library')

# ---- the log: one leveled API (docs/design/logging.md) ---------------------------
# Every line goes through LOGE..LOGT: a level and a tag, gated before it is
# formatted. LogBus is the bus under it. LogBus::line stays only where a line is
# built in pieces.
# The glue builds its lines in pieces (the [hu] echo, [panelkey], [key]); the
# IDF tap (LogSetup) hands on a line the IDF formatted.
RAW_LINE_ALLOWED = set(GLUE_FILES) | {'src/app/LogSetup.cpp'}
for dirpath, _, files in os.walk(os.path.join(ROOT, 'src')):
    for fn in files:
        if not fn.endswith(('.cpp', '.h')):
            continue
        rel = os.path.relpath(os.path.join(dirpath, fn), ROOT).replace(os.sep, '/')
        if rel.startswith('src/utils/Log'):
            continue
        src = strip_comments(read(rel))
        check(rel, src, r'\bLogBus::printf\s*\(', 'log through LOGE..LOGT (a level and a tag), not LogBus::printf')
        if rel not in RAW_LINE_ALLOWED:
            check(rel, src, r'\bLogBus::line\s*\(', 'log through LOGE..LOGT (a level and a tag), not LogBus::line')

# ---- R1: foreign contexts only count, flag, post or notify (stabilisation 1.12) --
# Code that runs on a stack that is not ours: lambdas handed to an
# `.onEvent(` (the core's event tasks), TinyUSB's tud_*_cb, and IRAM_ATTR
# bodies (ISRs, driver callbacks). Their log is LOGQ (utils/LogQ.h): numbers
# posted, formatted later on the logbus task. A LOGI there formats a 320 B line
# on a 2 kB stack (car boots 289/290). Escape: `// ctx: task <name>`.
FOREIGN_LOG = (r'\bLOG[EWIDTS]\s*\(|\bLog::(?:write|emit|printf)\s*\(|\bLogBus::(?:line|lineAt|printf)\s*\('
               r'|\bSerial\d?\s*\.\s*(?:print|printf|println|write)\b|(?<![\w.:])printf\s*\(|\bESP_LOG[EWIDV]\s*\(')
FOREIGN_SCANS = [
    ('a lambda given to onEvent: the core\'s event task', 'lambda', r'\.\s*onEvent\s*\('),
    ('a TinyUSB callback: the USB task', 'block', r'\btud_\w+_cb\s*\([^;{)]*\)\s*\{'),
    ('an IRAM_ATTR body: an ISR or a driver callback', 'block', r'\bIRAM_ATTR\b[^;{}]*?\([^;{)]*\)\s*\{'),
]
for dirpath, _, files in os.walk(os.path.join(ROOT, 'src')):
    for fn in files:
        if not fn.endswith(('.cpp', '.h')):
            continue
        rel = os.path.relpath(os.path.join(dirpath, fn), ROOT).replace(os.sep, '/')
        raw = read(rel)
        raw_lines = raw.split('\n')
        src = mask_strings(strip_comments(raw))
        for what, kind, pat in FOREIGN_SCANS:
            found = lambdas_in_call(src, pat) if kind == 'lambda' else blocks_after(src, pat)
            for start, i, j in found:
                if escaped(raw_lines, line_of(src, start)):
                    continue
                check(rel, src[i:j], FOREIGN_LOG, '%s: LOGQ, or count and log on a task of ours (R1)' % what,
                      i, src)

# ---- CAN A: listen-only, but for the app's requests and the stop-frame (2.0) -----------------------
# The car bus is written in one place: Mcp2518Source puts the chip in normal mode
# and sends, and only CarDiag asks it to, through the one scheduler (one
# ISO-TP): the app's requests checked by Diag::Obd::check (the firewall), the
# board's own stop-frame by Diag::allowed (src/diag/EngStop.h).
TX_OWNER = 'src/bus/Mcp2518Source.cpp'
TX_CALLERS = {'src/app/CarDiag.cpp'}
# Two exclusions, both bench-only images. src/benchsim/ is not MegaOpen: it is
# the bench emulator's own image (env:benchsim, docs/design/benchsim.md) for a
# second board that plays the car, so it transmits on CAN A by design.
# src/canprobe/ is the bench wire probe (env:t2can_canprobe, src/canprobe/CanProbe.h;
# env:benchsim takes it too), which floods both ports by design. That no other
# MegaOpen env compiles either is checked below (the build filters).
BENCHSIM = 'src/benchsim/'
CANPROBE = 'src/canprobe/'
for dirpath, _, files in os.walk(os.path.join(ROOT, 'src')):
    for fn in files:
        if not fn.endswith(('.cpp', '.h')):
            continue
        rel = os.path.relpath(os.path.join(dirpath, fn), ROOT).replace(os.sep, '/')
        if rel.startswith(BENCHSIM) or rel.startswith(CANPROBE):
            continue
        src = strip_comments(read(rel))
        if rel != TX_OWNER and not rel.startswith(CANPROBE):
            check(rel, src, r'\bNormal20B\b|\bg_can\s*\.\s*tryToSend\b',
                  'CAN A is listen-only: normal mode and sending live in Mcp2518Source only')
        if rel not in TX_CALLERS:
            check(rel, src, r'\bMcp2518Source\b[^;]*\.\s*(send|setTransmit)\s*\(',
                  'only CarDiag transmits on CAN A (the app through the firewall, src/diag/ObdGate.h; the stop-frame, src/diag/EngStop.h)')
# ... and the price of those exclusions: only env:t2can_canprobe and env:benchsim build src/canprobe/.
import configparser
_pio = configparser.ConfigParser(interpolation=None, strict=False)
_pio.read(os.path.join(ROOT, 'platformio.ini'), encoding='utf-8')
def _src_filter(sec, depth=0):
    if _pio.has_option(sec, 'build_src_filter'):
        return _pio.get(sec, 'build_src_filter')
    if depth < 5 and _pio.has_option(sec, 'extends'):
        for parent in _pio.get(sec, 'extends').split(','):
            f = _src_filter(parent.strip(), depth + 1)
            if f is not None:
                return f
    return None
for sec in _pio.sections():
    if not sec.startswith('env:') or sec in ('env:t2can_canprobe', 'env:benchsim'):
        continue
    items = re.findall(r'[+-]<[^>]*>', _src_filter(sec) or '+<*>')
    if ('+<*>' in items and '-<canprobe/>' not in items) or any(i.startswith('+<canprobe') for i in items):
        problems.append('platformio.ini [%s]: builds src/canprobe/ (the bench wire probe transmits on CAN A; '
                        'only env:t2can_canprobe and the emulator, env:benchsim, take it)' % sec)

# ... and every env that builds the USB link wraps the core's vendor control
# callback: src/link/UsbPipe.cpp's ClearFeature(HALT) toggle reset
# lives in __wrap_tud_vendor_control_xfer_cb, which nothing calls without it.
def _opt(sec, key, depth=0):
    if _pio.has_option(sec, key):
        return _pio.get(sec, key)
    if depth < 5 and _pio.has_option(sec, 'extends'):
        for parent in _pio.get(sec, 'extends').split(','):
            v = _opt(parent.strip(), key, depth + 1)
            if v is not None:
                return v
    return None
def _expand(v, depth=0):
    if depth > 8:
        return v
    return re.sub(r'\$\{([^}.]+)\.([^}]+)\}',
                  lambda m: _expand(_opt(m.group(1), m.group(2)) or '', depth + 1), v)
for sec in _pio.sections():
    if not sec.startswith('env:'):
        continue
    flags = _expand(_opt(sec, 'build_flags') or '')
    if re.search(r'-D\s*FEATURE_USB_LINK=1', flags) and '-Wl,--wrap=tud_vendor_control_xfer_cb' not in flags:
        problems.append('platformio.ini [%s]: FEATURE_USB_LINK=1 without -Wl,--wrap=tud_vendor_control_xfer_cb '
                        '(src/link/UsbPipe.cpp resets the link toggle on ClearFeature(HALT) through it)' % sec)

# ... and no MegaOpen env compiles src/benchsim/.
# Every env but env:benchsim filters it out (+<*> needs -<benchsim/>); the host
# tests take its pure core only (+<benchsim/core/>, which drives no controller).
for sec in _pio.sections():
    if not sec.startswith('env:') or sec == 'env:benchsim':
        continue
    flt = _src_filter(sec) or '+<*>'
    items = re.findall(r'[+-]<[^>]*>', flt)
    if '+<*>' in items and '-<benchsim/>' not in items:
        problems.append('platformio.ini [%s]: build_src_filter takes +<*> without -<benchsim/>  '
                        '(the bench emulator transmits on CAN A; it is never in a MegaOpen image)' % sec)
    for it in items:
        if it.startswith('+<benchsim') and it != '+<benchsim/core/>':
            problems.append('platformio.ini [%s]: %s  (only env:benchsim builds the emulator; the tests take +<benchsim/core/>)'
                            % (sec, it))
for dirpath, _, files in os.walk(os.path.join(ROOT, BENCHSIM, 'core')):
    for fn in files:
        if fn.endswith(('.cpp', '.h')):
            rel = os.path.relpath(os.path.join(dirpath, fn), ROOT).replace(os.sep, '/')
            check(rel, strip_comments(read(rel)), r'\bNormal20B\b|\btryToSend\b|\btwai_transmit\b|#include\s*<Arduino\.h>',
                  'src/benchsim/core is pure (the host tests link it): no controller, no Arduino')

# CarDiag's one send() is sendFrame, and sendFrame goes only to the scheduler:
# no frame of CarDiag's reaches the bus beside the ISO-TP and its checks.
cd_src = strip_comments(read('src/app/CarDiag.cpp'))
if len(re.findall(r'\.\s*send\s*\(', cd_src)) != 1:
    problems.append('src/app/CarDiag.cpp: one Mcp2518Source send(), in sendFrame (the scheduler\'s and the fog test\'s)')
if (len(re.findall(r'\bsendFrame\b', cd_src)) != 3 or not re.search(r'Diag::Scheduler\s+\w+\s*\(\s*sendFrame\b', cd_src)
        or not re.search(r'Diag::FogTest\s+\w+\s*\(\s*sendFrame\b', cd_src)):
    problems.append('src/app/CarDiag.cpp: sendFrame is handed to Diag::Scheduler and Diag::FogTest only, never called')
# The fog test (the owner's exception, 2026-12-28, form #688) sends one id, 0x60D, and nothing else.
fog_src = strip_comments(read('src/diag/FogTest.cpp'))
if len(re.findall(r'\b_send\s*\(', fog_src)) != 1 or not re.search(r'\b_send\s*\(\s*ID\s*,\s*out\s*,', fog_src) \
        or not re.search(r'\bID\s*=\s*0x60D\b', strip_comments(read('src/diag/FogTest.h'))):
    problems.append('src/diag/FogTest.cpp: one send, of 0x60D made by compose() from the UCH\'s own (form #688)')
# Every request of the app's port passes the firewall before it is queued.
sch_body, _ = function_body(strip_comments(read('src/diag/Scheduler.cpp')), 'Port::startObd')
if not sch_body or not re.search(r'\bObd::check\s*\(', sch_body):
    problems.append('src/diag/Scheduler.cpp: Port::startObd() must ask Obd::check() (the firewall)')
sch_body, _ = function_body(strip_comments(read('src/diag/Scheduler.cpp')), 'Port::start')
if not sch_body or not re.search(r'\ballowed\s*\(', sch_body):
    problems.append('src/diag/Scheduler.cpp: Port::start() must ask Diag::allowed() (the board\'s own reads)')
# Normal mode only through the gate (bus/TxGate.h, 2.0): a heard bus, no latched fault.
tx_src = strip_comments(read(TX_OWNER))
body, _ = function_body(tx_src, 'Mcp2518Source::setTransmit')
if not body or not re.search(r'\bBus::TxGate::check\s*\(', body):
    problems.append('%s: setTransmit() must ask Bus::TxGate::check() before normal mode' % TX_OWNER)

# ---- the main image has no radio and no file system (2.0, megaopen-2.0.md §14) ----
# Decisions 3 and 7: no WiFi (station or AP), no Bluetooth, no TLS / GitHub
# client, no littlefs, no ElegantOTA in the main image; the app over USB is the
# only way in, and the recovery image (src/recovery/) alone has the AP. A
# header of one of them in src/ outside src/recovery/ brings it back.
NO_RADIO = (r'#\s*include\s*[<"](?:WiFi\w*\.h|esp_wifi\w*\.h|LittleFS\.h|esp_littlefs\.h|NimBLE\w*\.h'
            r'|esp_bt\w*\.h|ElegantOTA\.h|HTTPClient\.h|esp_http_client\.h|esp_crt_bundle\.h'
            r'|mbedtls/(?:ssl|x509\w*)\.h|ESPmDNS\.h|mdns\.h)[>"]')
for dirpath, _, files in os.walk(os.path.join(ROOT, 'src')):
    for fn in files:
        if not fn.endswith(('.cpp', '.h', '.inc')):
            continue
        rel = os.path.relpath(os.path.join(dirpath, fn), ROOT).replace(os.sep, '/')
        if rel.startswith(('src/recovery/', BENCHSIM)):   # the AP's image; the emulator (not MegaOpen)
            continue
        check(rel, strip_comments(read(rel)), NO_RADIO,
              'no WiFi, Bluetooth, TLS, littlefs or ElegantOTA in the main image (2.0: the recovery image has the AP)')

# ---- GPIO interrupts: one path, no IPC (src/board/GpioIrq.cpp, 2.0) ----------------
# IDF 4.4 installs its GPIO ISR service through esp_ipc on the 1 kB ipc task:
# mo-4580's ipc0 overflows (1.23.4 coredumps, 2.0.0-rc1 boot 1979). The image's
# attachInterrupt allocates the GPIO interrupt on the caller's stack instead;
# IDF's service beside it would take the GPIO source away from it.
for dirpath, _, files in os.walk(os.path.join(ROOT, 'src')):
    for fn in files:
        if not fn.endswith(('.cpp', '.h')):
            continue
        rel = os.path.relpath(os.path.join(dirpath, fn), ROOT).replace(os.sep, '/')
        check(rel, strip_comments(read(rel)),
              r'\bgpio_(?:install_isr_service|isr_handler_add|isr_register)\s*\(|\b__attachInterrupt\w*\s*\(',
              'GPIO interrupts through attachInterrupt only (src/board/GpioIrq.cpp): IDF\'s ISR service runs on the 1 kB ipc task')

# ---- settings: one format, migrations in one place (src/cfg/Migrations.h) --------
# Config.cpp reads only the NVS keys it writes. An old key is rewritten into the
# new one by a step in Migrations.cpp before Config reads anything, never read
# "if the new one is missing" in Config.
cfg_rel = 'src/cfg/Config.cpp'
cfg_src = strip_comments(read(cfg_rel))
cfg_puts = set(re.findall(r'_p\.put\w+\s*\(\s*"([^"]+)"', cfg_src))
# The settings table (field<&Settings::x>("key")): load and save both walk it.
cfg_puts |= set(re.findall(r'field<&Settings::\w+>\(\s*"([^"]+)"', cfg_src))
for m in re.finditer(r'(?:_p\.(?:get\w+|isKey|remove)\s*\(|\bget\(\s*_p\s*,)\s*"([^"]+)"', cfg_src):
    if m.group(1) not in cfg_puts:
        problems.append('%s:%d: NVS key "%s" read or removed but never written  '
                        '(an old key: a step in src/cfg/Migrations.cpp, not Config)'
                        % (cfg_rel, line_of(cfg_src, m.start()), m.group(1)))

# ---- partition tables: nvs stays where the car's data is (tools/check_partitions.py)
import check_partitions  # noqa: E402  (tools/ is this script's directory)
if check_partitions.main():
    problems.append('tools/check_partitions.py: see above (nvs must stay at 0x9000+0x5000, the first flash off it)')

# ---- the car view's own materials: every .filamat is its .mat's build, for the Filament in use
import carview_matc  # noqa: E402
try:
    carview_matc.check()
except SystemExit as e:
    problems.append(str(e))

if warnings:
    print('check_rules: %d warning(s), not errors' % len(warnings))
    for w in warnings:
        print('  ' + w)
if problems:
    print('check_rules: %d problem(s)' % len(problems))
    for p in problems:
        print('  ' + p)
    sys.exit(1)
print('check_rules: ok')
