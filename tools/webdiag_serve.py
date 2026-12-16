"""webdiag_serve.py - the diagnostic page (web/diag) on this PC, over a megaopen-logs checkout.

    py -3 tools/webdiag_serve.py LOGS_CHECKOUT [--port 8377]

Serves web/diag at http://127.0.0.1:PORT/ and the checkout read-only under /logs/ (with
/logs/_tree.json, the list the page asks for). Binds to this computer only: the logs are private.
"""
import argparse
import http.server
import json
import os
import posixpath
import urllib.parse

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SITE = os.path.join(ROOT, "web", "diag")


def tree(logs):
    out = []
    for d, dirs, files in os.walk(logs):
        dirs[:] = [x for x in dirs if x != ".git"]
        for f in files:
            p = os.path.join(d, f)
            out.append({"path": os.path.relpath(p, logs).replace(os.sep, "/"), "size": os.path.getsize(p)})
    return out


def handler(logs):
    class H(http.server.SimpleHTTPRequestHandler):
        extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript", ".mjs": "text/javascript"}

        def translate_path(self, path):
            path = posixpath.normpath(urllib.parse.unquote(path.split("?", 1)[0].split("#", 1)[0]))
            parts = [p for p in path.split("/") if p and p not in (".", "..")]
            if parts[:1] == ["logs"]:
                return os.path.join(logs, *parts[1:])
            return os.path.join(SITE, *parts)

        def do_GET(self):
            if self.path.split("?", 1)[0] == "/logs/_tree.json":
                body = json.dumps(tree(logs)).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
                return
            super().do_GET()

        def end_headers(self):
            self.send_header("Cache-Control", "no-store")
            super().end_headers()

        def log_message(self, *a):
            pass
    return H


if __name__ == "__main__":
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("logs")
    ap.add_argument("--port", type=int, default=8377)
    a = ap.parse_args()
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", a.port), handler(os.path.abspath(a.logs)))
    print("http://127.0.0.1:%d/  (logs: %s)" % (a.port, os.path.abspath(a.logs)))
    srv.serve_forever()
