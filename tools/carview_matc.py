#!/usr/bin/env python3
"""The car view's own Filament materials: android/carview/materials/*.mat -> assets/carview/mat/*.filamat.

A .filamat only loads in the Filament it was compiled for, so matc is taken from the release of exactly
the version android/carview/build.gradle.kts names. matc for Linux needs glibc 2.38+; elsewhere it is run
in Docker (debian:trixie-slim).

    python tools/carview_matc.py --filament D:/mo-build/filament-1.74/filament     # unpacked filament-vX-linux.tgz
    python tools/carview_matc.py --check        # no matc: is every .filamat built from its .mat, for this Filament?

The check reads mat/sources.json, written by the build: the sha256 of each source (line ends as LF) and
the Filament version. CI runs it, so a changed .mat, or a new Filament, without a rebuild fails.
"""
import argparse
import hashlib
import json
import pathlib
import re
import shutil
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
SRC = ROOT / "android/carview/materials"
OUT = ROOT / "android/carview/src/main/assets/carview/mat"
FLAGS = ["-p", "mobile", "-a", "opengl", "-a", "vulkan"]


def version():
    text = (ROOT / "android/carview/build.gradle.kts").read_text(encoding="utf-8")
    return re.search(r'val filament = "([\d.]+)"', text).group(1)


def sources():
    return {"filament": version(), "mat": {p.stem: hashlib.sha256(p.read_bytes().replace(b"\r\n", b"\n")).hexdigest()
                                           for p in sorted(SRC.glob("*.mat"))}}


def check():
    want = sources()
    have = json.loads((OUT / "sources.json").read_text(encoding="utf-8"))
    bad = [f"filament {have['filament']} -> {want['filament']}"] if have["filament"] != want["filament"] else []
    bad += [n for n, h in want["mat"].items() if have["mat"].get(n) != h or not (OUT / f"{n}.filamat").is_file()]
    if bad:
        sys.exit(f"carview materials are not built from their sources ({', '.join(bad)}): run tools/carview_matc.py --filament <dir>")
    print(f"carview materials: {len(want['mat'])} match their sources (Filament {want['filament']})")


def build(filament):
    OUT.mkdir(parents=True, exist_ok=True)
    native = sys.platform.startswith("linux") and shutil.which("docker") is None
    for p in sorted(SRC.glob("*.mat")):
        if native:
            cmd = [f"{filament}/bin/matc", *FLAGS, "-o", str(OUT / f"{p.stem}.filamat"), str(p)]
        else:
            cmd = ["docker", "run", "--rm", "--memory", "1g", "-v", f"{filament}:/f:ro", "-v", f"{SRC}:/src:ro", "-v", f"{OUT}:/out",
                   "debian:trixie-slim", "/f/bin/matc", *FLAGS, "-o", f"/out/{p.stem}.filamat", f"/src/{p.name}"]
        subprocess.run(cmd, check=True)
        print(f"{p.stem}.filamat {(OUT / (p.stem + '.filamat')).stat().st_size} bytes")
    (OUT / "sources.json").write_text(json.dumps(sources(), indent=2) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    a = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    a.add_argument("--filament", help="the unpacked Filament release (with bin/matc)")
    a.add_argument("--check", action="store_true")
    args = a.parse_args()
    if args.check:
        check()
    elif args.filament:
        build(args.filament)
    else:
        a.error("--filament <dir> or --check")
