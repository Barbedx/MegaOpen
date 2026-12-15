#!/usr/bin/env python3
"""Companion in the Android emulator, on the board on this PC's USB
(docs/design/bench-avd.md).

    py -3 tools/avd_bench.py --fake                # no board: tools/fake_board.py on the port
    py -3 tools/avd_bench.py                       # the board: tools/link_bridge.py on the port
    py -3 tools/avd_bench.py --headless --wait 60  # no window; exit 0 once the app logs HELLO
    py -3 tools/avd_bench.py --build               # gradle assembleDebug first
    py -3 tools/avd_bench.py --off                 # the app back to plain USB (bench cleared)
    py -3 tools/avd_bench.py --fake --alert 15     # other arguments go to the bridge / fake board

Steps: start the AVD (unless one already runs), install the debug APK
(ua.megaopen.companion.dev), start the bridge (or the fake board) on
127.0.0.1:<port>, open the app with the debug extra `bench=10.0.2.2:<port>`
(kept by the app until `--off`), and print the app's MoBench log and the
bridge's lines. Ctrl-C stops the bridge it started; the emulator keeps running
(`--stop` shuts it down at the end).

Defaults are this PC's: SDK C:/Users/Andru/Android/sdk, AVD `mo_bench` in
D:/mo-build/avd (avdmanager create avd -n mo_bench -k
"system-images;android-34;google_apis;x86_64"), the APK from the bench's
gradle build dir. Override with --sdk, --avd, --avd-home, --apk.
"""
import argparse
import os
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(HERE)
PKG = "ua.megaopen.companion.dev"
ACTIVITY = PKG + "/ua.megaopen.companion.ui.MainActivity"
GRADLE = "C:/Users/Andru/Android/gradle-8.9/bin/gradle.bat"
JAVA_HOME = "C:/Program Files/Android/openjdk/jdk-21.0.8"
INIT = "D:/mo-build/gradle/init-avd.gradle"
APK = "D:/mo-build/gradle/out-avd/_app/outputs/apk/debug/app-debug.apk"


# The app's log and the tools' lines hold arrows and Cyrillic: never die on the console's code page.
sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def log(msg):
    print(time.strftime("%H:%M:%S"), "[avd]", msg, flush=True)


class Adb:
    def __init__(self, sdk, serial=None):
        self.exe = os.path.join(sdk, "platform-tools", "adb.exe" if os.name == "nt" else "adb")
        self.serial = serial

    def cmd(self, *a):
        return [self.exe] + (["-s", self.serial] if self.serial else []) + list(a)

    def run(self, *a, check=True, timeout=120):
        r = subprocess.run(self.cmd(*a), capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=timeout)
        if check and r.returncode != 0:
            raise RuntimeError("adb %s: %s" % (" ".join(a), (r.stderr or r.stdout).strip()))
        return r.stdout.strip()

    def emulators(self):
        out = subprocess.run([self.exe, "devices"], capture_output=True, text=True).stdout
        return [l.split()[0] for l in out.splitlines()[1:] if l.startswith("emulator-") and l.split()[-1] == "device"]


def pump(proc, prefix, hit=None, word=None):
    """A child's lines to our stdout; [hit] set once a line holds [word]."""
    for line in iter(proc.stdout.readline, ""):
        print(prefix + line.rstrip(), flush=True)
        if hit is not None and word in line:
            hit.set()


def start_emulator(args, adb):
    running = adb.emulators()
    if running:
        adb.serial = running[0]
        log("emulator already up: %s" % adb.serial)
        return None
    env = dict(os.environ, ANDROID_AVD_HOME=args.avd_home, ANDROID_SDK_ROOT=args.sdk)
    exe = os.path.join(args.sdk, "emulator", "emulator.exe" if os.name == "nt" else "emulator")
    cmd = [exe, "-avd", args.avd, "-no-boot-anim", "-no-snapshot-save", "-no-audio"]
    if args.headless:
        cmd += ["-no-window", "-gpu", "swiftshader_indirect"]
    log("starting " + " ".join(cmd[1:]))
    logf = open(os.path.join(args.avd_home, args.avd + "-emulator.log"), "w")
    # Its own process group, out of this script's job: it outlives the script (and a shell that kills the tree).
    flags = 0
    if os.name == "nt":
        flags = subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_BREAKAWAY_FROM_JOB
    try:
        proc = subprocess.Popen(cmd, env=env, stdout=logf, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, creationflags=flags)
    except OSError:
        # a job that forbids breaking away
        proc = subprocess.Popen(cmd, env=env, stdout=logf, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL,
                                creationflags=flags & ~getattr(subprocess, "CREATE_BREAKAWAY_FROM_JOB", 0))
    end = time.time() + args.boot_timeout
    while time.time() < end:
        if proc.poll() is not None:
            sys.exit("the emulator exited (%d); see %s" % (proc.returncode, logf.name))
        em = adb.emulators()
        if em:
            adb.serial = em[0]
            if adb.run("shell", "getprop", "sys.boot_completed", check=False) == "1":
                log("booted: %s" % adb.serial)
                return proc
        time.sleep(2)
    sys.exit("the emulator did not boot in %d s" % args.boot_timeout)


def build():
    env = dict(os.environ, JAVA_HOME=JAVA_HOME, TMP="D:/mo-build/tmp", TEMP="D:/mo-build/tmp", MO_PYTHON="py")
    log("gradle assembleDebug ...")
    r = subprocess.run([GRADLE, "-p", os.path.join(REPO, "android"), "--console=plain", "-I", INIT, "assembleDebug"], env=env)
    if r.returncode:
        sys.exit("gradle failed")


def main():
    ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    ap.add_argument("--fake", action="store_true", help="tools/fake_board.py instead of the board's bridge")
    ap.add_argument("--no-bridge", action="store_true", help="start neither: one already listens on the port")
    ap.add_argument("--port", type=int, default=7780)
    ap.add_argument("--headless", action="store_true", help="the emulator without a window")
    ap.add_argument("--build", action="store_true", help="gradle assembleDebug first")
    ap.add_argument("--no-install", action="store_true")
    ap.add_argument("--wait", type=float, default=0, help="exit after N s: 0 once HELLO is logged, 1 if not (0: follow until ^C)")
    ap.add_argument("--off", action="store_true", help="clear the app's bench target and exit")
    ap.add_argument("--stop", action="store_true", help="shut the emulator down at the end")
    ap.add_argument("--sdk", default="C:/Users/Andru/Android/sdk")
    ap.add_argument("--avd", default="mo_bench")
    ap.add_argument("--avd-home", default="D:/mo-build/avd")
    ap.add_argument("--apk", default=APK)
    ap.add_argument("--boot-timeout", type=int, default=300)
    # Anything else goes to the bridge or the fake board (e.g. --alert 15, --pid 0x80C3).
    args, rest = ap.parse_known_args()

    adb = Adb(args.sdk)
    emu = start_emulator(args, adb)
    if args.off:
        adb.run("shell", "am", "start", "-n", ACTIVITY, "--es", "bench", "off")
        log("bench cleared")
        return 0
    if args.build:
        build()
    if not args.no_install:
        if not os.path.exists(args.apk):
            sys.exit("no APK at %s (--build, or --apk)" % args.apk)
        log("installing %s" % args.apk)
        adb.run("install", "-r", "-g", args.apk, timeout=300)

    child = None
    if not args.no_bridge:
        tool = "fake_board.py" if args.fake else "link_bridge.py"
        child = subprocess.Popen([sys.executable, "-u", os.path.join(HERE, tool), "--port", str(args.port)] + rest,
                                 stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        threading.Thread(target=pump, args=(child, "[%s] " % tool.split(".")[0]), daemon=True).start()
        time.sleep(1)
        if child.poll() is not None:
            sys.exit("%s exited (%d)" % (tool, child.returncode))

    adb.run("logcat", "-c", check=False)
    hello = threading.Event()
    cat = subprocess.Popen(adb.cmd("logcat", "-v", "time", "MoBench:V", "MegaOpen:V", "AndroidRuntime:E", "*:S"),
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    threading.Thread(target=pump, args=(cat, "[app] ", hello, "HELLO "), daemon=True).start()
    target = "10.0.2.2:%d" % args.port
    log("opening the app with bench=%s" % target)
    adb.run("shell", "am", "start", "-n", ACTIVITY, "--es", "bench", target)

    rc = 0
    try:
        if args.wait:
            rc = 0 if hello.wait(args.wait) else 1
            log("HELLO seen" if rc == 0 else "no HELLO in %.0f s" % args.wait)
            if rc:
                dump = os.path.join(args.avd_home, "logcat-nohello.txt")
                with open(dump, "w", encoding="utf-8") as f:
                    f.write(adb.run("logcat", "-d", "-v", "time", check=False, timeout=60))
                log("the whole logcat: %s" % dump)
        else:
            while child is None or child.poll() is None:
                time.sleep(0.5)
    except KeyboardInterrupt:
        pass
    finally:
        cat.terminate()
        if child is not None and child.poll() is None:
            child.terminate()
        if args.stop:
            adb.run("emu", "kill", check=False)
            log("emulator stopped")
        elif emu is not None:
            log("the emulator keeps running (adb -s %s emu kill to stop it)" % adb.serial)
    return rc


if __name__ == "__main__":
    sys.exit(main())
