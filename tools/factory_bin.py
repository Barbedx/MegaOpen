"""Post-build target: the images for a board's first USB flash.

    pio run -e t2can -t factory

THE 2.0 TABLE (partitions_16mb.csv: a `factory` recovery image and one ota_0,
docs/design/megaopen-2.0.md §14): the target builds env:recovery as well and
writes two parts that leave the nvs partition alone, so the car's odometers,
service counter and settings survive the flash:

    .pio/build/t2can/firmware-factory-boot.bin   at 0x0     bootloader + partition table
    .pio/build/t2can/firmware-factory-apps.bin   at 0xe000  otadata (boots ota_0) + recovery + main
    .pio/build/t2can/firmware-factory.json       the two, their offsets and SHA-256

    esptool.py --chip esp32s3 write_flash 0x0 firmware-factory-boot.bin 0xe000 firmware-factory-apps.bin

Nothing is written or erased between the end of the first part and 0xe000:
that is nvs (0x9000, 0x5000). check_layout() asserts it on every build, and
tools/check_partitions.py runs the same check on the table without a build.

A table without a `factory` partition (env:direct) keeps the old single file
for 0x0 (`firmware-factory.bin`), which covers nvs with 0xFF: a full wipe.

THE OFFSETS AND FLAGS ARE THE PLATFORM'S, not written here: FLASH_EXTRA_IMAGES
and ESP32_APP_OFFSET are the very list `pio run -t upload` hands esptool, and
the flash mode / frequency / size come from the same helpers its upload command
uses (platform-espressif32 builder/main.py). A partition table or board change
moves them in both places at once.

Also a module: tools/check_partitions.py imports parse_table() and
check_layout() from here (the SCons part runs only inside PlatformIO).
"""
import hashlib
import json
import os
import subprocess

# The nvs partition, fixed for good: the car's data lives there (CLAUDE.md,
# partitions_16mb.csv). A table that moves it fails.
NVS_OFFSET = 0x9000
NVS_SIZE = 0x5000
SECTOR = 0x1000


def _num(s):
    s = s.strip()
    if s.lower().endswith("k"):
        return int(s[:-1], 0) * 1024
    if s.lower().endswith("m"):
        return int(s[:-1], 0) * 1024 * 1024
    return int(s, 0)


def parse_table(path):
    """The CSV's rows as dicts: name, type, subtype, offset, size (ints)."""
    rows = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            t = [x.strip() for x in line.split(",")]
            if len(t) < 5 or not t[3]:
                raise SystemExit("%s: every row needs an explicit offset: %s" % (path, line))
            rows.append({"name": t[0], "type": t[1], "subtype": t[2],
                         "offset": _num(t[3]), "size": _num(t[4])})
    return rows


def find(rows, type_, subtype):
    for r in rows:
        if r["type"] == type_ and r["subtype"] == subtype:
            return r
    return None


def check_layout(rows, parts):
    """Problems (strings) with a table and the parts written at a first flash.

    parts: [(offset, length, what)]. Every part must stay off nvs (whole
    sectors: esptool erases those under what it writes), and nvs must sit at
    NVS_OFFSET / NVS_SIZE; no two partitions may overlap.
    """
    out = []
    nvs = [r for r in rows if r["type"] == "data" and r["subtype"] == "nvs"]
    if len(nvs) != 1:
        out.append("expected one nvs partition, found %d" % len(nvs))
        return out
    n = nvs[0]
    if (n["offset"], n["size"]) != (NVS_OFFSET, NVS_SIZE):
        out.append("nvs moved to 0x%x+0x%x: it must stay at 0x%x+0x%x (the car's data)"
                   % (n["offset"], n["size"], NVS_OFFSET, NVS_SIZE))
    lo, hi = NVS_OFFSET, NVS_OFFSET + NVS_SIZE
    for off, length, what in parts:
        a = off - off % SECTOR
        b = (off + length + SECTOR - 1) // SECTOR * SECTOR
        if a < hi and b > lo:
            out.append("%s at 0x%x+0x%x writes or erases nvs (0x%x..0x%x)" % (what, off, length, lo, hi))
    prev = None
    for r in sorted(rows, key=lambda r: r["offset"]):
        if prev and r["offset"] < prev["offset"] + prev["size"]:
            out.append("%s overlaps %s" % (r["name"], prev["name"]))
        prev = r
    return out


def two_part_layout(rows, extra_images, recovery_bin, main_bin):
    """The 2.0 table's two parts: [(start, [(offset, file)])]. The first
    (bootloader, partition table) ends below nvs; the second starts at
    otadata (boot_app0.bin: ota_0 boots) and carries recovery and main."""
    otadata = find(rows, "data", "ota")
    factory = find(rows, "app", "factory")
    ota0 = find(rows, "app", "ota_0")
    if not (otadata and factory and ota0):
        raise SystemExit("factory: the table needs otadata, factory and ota_0")
    boot, apps = [], []
    for off, path in extra_images:
        o = int(off, 0)
        (boot if o < NVS_OFFSET else apps).append((o, path))
    if not any(o == otadata["offset"] for o, _ in apps):
        raise SystemExit("factory: no otadata image (boot_app0.bin) in FLASH_EXTRA_IMAGES")
    apps += [(factory["offset"], recovery_bin), (ota0["offset"], main_bin)]
    return [(0x0, sorted(boot)), (otadata["offset"], sorted(apps))]


def _sha(path):
    with open(path, "rb") as f:
        return hashlib.sha256(f.read()).hexdigest()


try:
    Import("env")  # noqa: F821  (SCons injects it inside PlatformIO)
except NameError:
    env = None


def _merge(env, out, target_offset, parts, flash_size):
    board = env.BoardConfig()
    cmd = [
        '"$PYTHONEXE"', '"$OBJCOPY"',
        "--chip", board.get("build.mcu"),
        "merge_bin", "-o", '"%s"' % out,
        "--target-offset", "0x%x" % target_offset,
        "--flash_mode", "${__get_board_flash_mode(__env__)}",
        "--flash_freq", "${__get_board_f_image(__env__)}",
        "--flash_size", flash_size,
    ]
    for off, path in parts:
        cmd += ["0x%x" % off, '"%s"' % path]
    print("factory: %s <- %s" % (os.path.basename(out),
                                 " ".join("0x%x %s" % (o, os.path.basename(p)) for o, p in parts)))
    return env.Execute(" ".join(cmd))


def _factory(target, source, env):
    board = env.BoardConfig()
    flash_size = board.get("upload.flash_size", "keep")
    if flash_size == "detect":          # a merged file has no board to ask
        flash_size = "keep"
    build = env.subst("$BUILD_DIR")
    prog = env.subst("${PROGNAME}")
    main_bin = os.path.join(build, prog + ".bin")
    extra = [(env.subst(o), env.subst(p)) for o, p in env.get("FLASH_EXTRA_IMAGES", [])]
    rows = parse_table(env.subst("$PARTITIONS_TABLE_CSV"))

    if not find(rows, "app", "factory"):
        # The old single file for 0x0 (it covers nvs: a full wipe).
        out = os.path.join(build, prog + "-factory.bin")
        parts = [(int(o, 0), p) for o, p in extra] + [(int(env.subst("$ESP32_APP_OFFSET"), 0), main_bin)]
        return _merge(env, out, 0, parts, flash_size)

    # The recovery image, from its own env (same platform, same table).
    proj = env.subst("$PROJECT_DIR")
    rc = subprocess.call([env.subst("$PYTHONEXE"), "-m", "platformio", "run", "-e", "recovery", "-d", proj])
    if rc:
        print("factory: env:recovery did not build")
        return rc
    # Next to this env's build dir: the same root, PLATFORMIO_BUILD_DIR or not
    # (the subprocess inherits it; <project>/.pio was wrong under it).
    recovery_bin = os.path.join(os.path.dirname(build), "recovery", "firmware.bin")

    manifest = {"chip": board.get("build.mcu"), "parts": []}
    written = []
    for (start, parts), name in zip(two_part_layout(rows, extra, recovery_bin, main_bin), ("boot", "apps")):
        out = os.path.join(build, "%s-factory-%s.bin" % (prog, name))
        rc = _merge(env, out, start, parts, flash_size)
        if rc:
            return rc
        length = os.path.getsize(out)
        written.append((start, length, os.path.basename(out)))
        manifest["parts"].append({"offset": "0x%x" % start, "file": os.path.basename(out),
                                  "size": length, "sha256": _sha(out)})
    problems = check_layout(rows, written)
    if problems:
        for p in problems:
            print("factory: " + p)
        for _, _, f in written:
            os.remove(os.path.join(build, f))
        return 1
    manifest["esptool"] = "esptool.py --chip %s write_flash %s" % (
        manifest["chip"], " ".join("%s %s" % (p["offset"], p["file"]) for p in manifest["parts"]))
    with open(os.path.join(build, prog + "-factory.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2)
        f.write("\n")
    print("factory: nvs 0x%x+0x%x untouched; flash with:\n  %s" % (NVS_OFFSET, NVS_SIZE, manifest["esptool"]))
    return 0


if env is not None:
    env.AddCustomTarget(
        name="factory",
        dependencies="$BUILD_DIR/${PROGNAME}.bin",
        actions=_factory,
        title="Factory image",
        description="Bootloader + partitions + otadata + recovery + main, in parts that leave nvs alone",
    )
