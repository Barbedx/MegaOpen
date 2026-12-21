"""webdiag_deploy.py - the diagnostic page (web/diag) to Cloudflare Pages, by hand from this PC.

    py -3 tools/webdiag_deploy.py                    stage and check only: nothing is sent
    py -3 tools/webdiag_deploy.py --logs CHECKOUT    the same, and prove no byte of that megaopen-logs checkout is in it
    py -3 tools/webdiag_deploy.py --deploy           stage, check, then `npx wrangler pages deploy`
    py -3 tools/webdiag_deploy.py --selftest         the check refuses a log, a capture, a token, a GPS row,
                                                     a file the page loads that is not in the list, no CSP

What goes: the page's own static files, by name (index.html, css/, js/, data/signals.json, data/ddt.json)
and a `_headers` file. Nothing else can: the stage is a new folder filled from that list, then
read back whole and refused if it holds any other kind of file, a GitHub token, a capture
(MOCAP / MOBB), a board or app log line, a GPS row, or (with --logs) a device's folder name
or a file of the logs checkout. The page holds no log and no token; it reads them in the
browser (docs/web-diag/PLAN.md).

Once, by the owner: `npx wrangler login` (a browser window), or the environment variables
CLOUDFLARE_API_TOKEN (permission "Cloudflare Pages: Edit") and CLOUDFLARE_ACCOUNT_ID.
"""
import argparse
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SITE = os.path.join(ROOT, "web", "diag")
STAGE = os.path.join(ROOT, "dist", "web-diag-site")
PROJECT = "megaopen-diag"

# What the page is. A new file of the page is added here by name or it does not go.
FILES = ["data/health-rules.json", "js/health.js", "js/healthui.js",
         "index.html", "css/app.css", "data/signals.json", "data/ddt.json",
         "js/app.js", "js/body.js", "js/chart.js", "js/decode.js", "js/diagring.js", "js/logs.js", "js/map.js", "js/mocap.js",
         "js/model.js", "js/settings.js", "js/settingsui.js", "js/signals.js", "js/source.js", "js/table.js", "js/trips.js"]
KINDS = {".html", ".css", ".js", ".json"}
SIZE_MAX = 2 * 1024 * 1024

CSP = ("default-src 'self'; connect-src 'self' https://api.github.com; "
       "img-src 'self' data: https://tile.openstreetmap.org; style-src 'self'; script-src 'self'; "
       "frame-ancestors 'none'; base-uri 'none'; form-action 'none'")
# Referrer-Policy: OpenStreetMap's tile policy wants a Referer; this one sends the origin only.
HEADERS = """/*
  Content-Security-Policy: %s
  Referrer-Policy: strict-origin-when-cross-origin
  X-Content-Type-Options: nosniff
  X-Frame-Options: DENY
  X-Robots-Tag: noindex, nofollow
  Permissions-Policy: geolocation=(), camera=(), microphone=(), usb=()
  Cache-Control: no-cache
""" % CSP

SECRETS = [
    (re.compile(rb"github_pat_[A-Za-z0-9_]{30,}"), "a GitHub fine-grained token"),
    (re.compile(rb"gh[pousr]_[A-Za-z0-9]{30,}"), "a GitHub token"),
    (re.compile(rb"(?i)authorization:\s*(bearer|token)\s+[A-Za-z0-9_\-.]{20,}"), "an Authorization header"),
    (re.compile(rb"MOCAP[12]\x50?\x00|MOBB1\x00"), "a capture (MOCAP / MOBB)"),
    (re.compile(rb"(?m)^\d{3,9} [EWIDT] \[[a-zA-Z0-9_-]+\] "), "a board log line"),
    (re.compile(rb"(?m)^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}[+-]\d{4} "), "a Companion log line"),
    (re.compile(rb"(?m)^\d{13},-?\d{1,2}\.\d{4,},-?\d{1,3}\.\d{4,}"), "a GPS row"),
]


def stage(out):
    """A new folder with the page's files and _headers; returns it."""
    if os.path.isdir(out):
        shutil.rmtree(out)
    for rel in FILES:
        src, dst = os.path.join(SITE, *rel.split("/")), os.path.join(out, *rel.split("/"))
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        shutil.copyfile(src, dst)
    with open(os.path.join(out, "_headers"), "w", encoding="utf-8", newline="\n") as f:
        f.write(HEADERS)
    return out


def walk(folder):
    for d, _, files in os.walk(folder):
        for f in files:
            p = os.path.join(d, f)
            yield os.path.relpath(p, folder).replace(os.sep, "/"), p


REFS = [re.compile(r'''(?:src|href)\s*=\s*["']([^"'#?]+)["']'''),                       # index.html
        re.compile(r'''(?:from|import)\s*\(?\s*["'](\.{1,2}/[^"']+)["']'''),                 # ES modules
        re.compile(r'''fetch\(\s*["']([^"':{}$]+\.[a-z]+)["']''')]                            # the page's own data


def references(folder):
    """(file, the file it names) for every local file index.html and the modules load."""
    out = []
    for rel, p in walk(folder):
        ext = os.path.splitext(rel)[1]
        if ext not in (".html", ".js"):
            continue
        text = open(p, encoding="utf-8").read()
        for rx in (REFS[:1] if ext == ".html" else REFS[1:]):
            for m in rx.finditer(text):
                ref = m.group(1)
                if re.match(r"^[a-z]+:", ref) or ref.startswith("//"):
                    continue                                 # another site: the CSP's business, not a file of ours
                # a module's ./x.js is beside the module; index.html's and fetch's paths are from the page's root
                base = os.path.dirname(rel) if ref.startswith(".") else ""
                out.append((rel, os.path.normpath(os.path.join(base, ref)).replace(os.sep, "/")))
    return out


def logs_facts(logs):
    """The device folder names of a megaopen-logs checkout and the sha256 of each of its files."""
    names = [d for d in os.listdir(logs) if re.match(r"^(mo|hu)-[0-9A-Za-z]+$", d) and os.path.isdir(os.path.join(logs, d))]
    hashes = set()
    for d, dirs, files in os.walk(logs):
        dirs[:] = [x for x in dirs if x != ".git"]
        for f in files:
            with open(os.path.join(d, f), "rb") as fh:
                hashes.add(hashlib.sha256(fh.read()).hexdigest())
    return names, hashes


def check(folder, logs=None):
    """Every reason the folder must not be sent; [] when it may."""
    bad, total, seen = [], 0, set()
    names, hashes = logs_facts(logs) if logs else ([], set())
    for rel, p in walk(folder):
        seen.add(rel)
        if rel != "_headers" and rel not in FILES:
            bad.append("%s: not a file of the page" % rel)
        if rel != "_headers" and os.path.splitext(rel)[1] not in KINDS:
            bad.append("%s: this kind of file never goes" % rel)
        with open(p, "rb") as f:
            b = f.read()
        total += len(b)
        for rx, what in SECRETS:
            if rx.search(b):
                bad.append("%s: holds %s" % (rel, what))
        if hashlib.sha256(b).hexdigest() in hashes:
            bad.append("%s: is a file of the logs checkout" % rel)
        for n in names:
            if n.encode() in b:
                bad.append("%s: names the device folder %s" % (rel, n))
    for rel in FILES + ["_headers"]:
        if rel not in seen:
            bad.append("%s: missing" % rel)
    for rel, ref in references(folder):
        if ref not in seen:
            bad.append("%s: loads %s, which does not go (add it to FILES)" % (rel, ref))
    hp = os.path.join(folder, "_headers")
    if os.path.exists(hp) and "Content-Security-Policy: default-src 'self'" not in open(hp, encoding="utf-8").read():
        bad.append("_headers: no Content-Security-Policy")
    if total > SIZE_MAX:
        bad.append("%d bytes in all: the page is about 150 kB, something else is in it" % total)
    return bad


def selftest():
    plants = [("logs/mo-0000/boot-00001/log-000000.txt", b"516 I [boot] build=x\n"),
              ("js/extra.js", b"// fine text, wrong file\n"),
              ("data/can.bin", b"MOCAP2\x50\x00" + bytes(80)),
              ("js/app.js", b"const t = 'github_pat_" + b"A1b2C3d4E5" * 4 + b"';\n"),
              ("data/signals.json", b"2026-12-16 16:03:53.530+0100 companion started\n"),
              ("js/map.js", b"t,lat,lon\n1765800000000,50.450123,30.523457,4.3\n"),
              ("js/logs.js", b"// from mo-9999 with love\n"),
              ("js/app.js", b'import { x } from "./ghost.js";\n'),
              ("index.html", b'<script type="module" src="js/late.js"></script>\n'),
              ("js/model.js", b'const t = await fetch("data/extra.json");\n'),
              ("_headers", None)]
    fails = 0
    for i, (rel, body) in enumerate(plants):
        tmp = tempfile.mkdtemp(prefix="webdiag-selftest-")
        try:
            stage(tmp)
            assert check(tmp) == [], check(tmp)
            logs = None
            if body and "mo-9999" in body.decode("latin1"):
                logs = tempfile.mkdtemp(prefix="webdiag-logs-")
                os.makedirs(os.path.join(logs, "mo-9999"))
            dst = os.path.join(tmp, *rel.split("/"))
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            if body is None:
                open(dst, "w").close()                       # emptied: no CSP in it
            else:
                with open(dst, "ab" if os.path.exists(dst) else "wb") as f:
                    f.write(body)
            got = check(tmp, logs)
            print("%s plant %d (%s): %s" % ("ok  " if got else "FAIL", i, rel, got[0] if got else "not refused"))
            fails += 0 if got else 1
            if logs:
                shutil.rmtree(logs)
        finally:
            shutil.rmtree(tmp)
    return 1 if fails else 0


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--deploy", action="store_true", help="send the checked folder with wrangler")
    ap.add_argument("--logs", help="a megaopen-logs checkout: prove nothing of it is in the folder")
    ap.add_argument("--project", default=PROJECT, help="the Cloudflare Pages project (default %s)" % PROJECT)
    ap.add_argument("--out", default=STAGE)
    ap.add_argument("--selftest", action="store_true")
    a = ap.parse_args(argv)
    if a.selftest:
        return selftest()
    out = stage(os.path.abspath(a.out))
    bad = check(out, a.logs)
    files = sorted(walk(out))
    for rel, p in files:
        print("  %7d  %s" % (os.path.getsize(p), rel))
    print("%d files, %d bytes in %s" % (len(files), sum(os.path.getsize(p) for _, p in files), out))
    if bad:
        print("NOT SENT:\n  " + "\n  ".join(bad))
        return 1
    print("checked: only the page's files; no token, capture, log line or GPS row"
          + ("; nothing of %s" % a.logs if a.logs else ""))
    if not a.deploy:
        print("nothing sent (add --deploy)")
        return 0
    cmd = ["npx", "--yes", "wrangler@4", "pages", "deploy", out, "--project-name", a.project, "--branch", "main",
           "--commit-dirty=true"]
    print(" ".join(cmd))
    # from the stage itself. With the stage inside this checkout (dist/), wrangler still names the
    # commit it was made from (the first deploy shows `0f28a6f` as its source): the public repo's hash.
    return subprocess.call(cmd, cwd=out, shell=(os.name == "nt"))


if __name__ == "__main__":
    sys.exit(main())
