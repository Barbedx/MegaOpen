"""The car viewer on this machine only, a developer's tool (the CC model is paid: never publish it).

    py tools/ccview/serve.py [port]     ->  http://127.0.0.1:8817/view/?body=cc

The page (three.js, with its test panel) is tools/ccview/view/, at /view/; it is not in the app, which draws
the car with Filament. The rest comes from android/carview/src/main/assets/carview/ (models.json, the free .glb
files) at /. The paid megane_cc.glb comes from the private assets checkout when it is not beside them:
$MEGAOPEN_ASSETS, else <repo>/../megaopen-assets (its assets/carview/), as the Android build takes it.
"""
import functools
import http.server
import os
import sys

REPO = os.path.normpath(os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", ".."))
ROOT = os.path.join(REPO, "android", "carview", "src", "main", "assets", "carview")
VIEW = os.path.join(REPO, "tools", "ccview", "view")
PAID = os.path.join(os.environ.get("MEGAOPEN_ASSETS") or os.path.join(REPO, "..", "megaopen-assets"), "assets", "carview")


class Handler(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map,
                      ".glb": "model/gltf-binary", ".json": "application/json", ".js": "text/javascript"}

    def translate_path(self, path):
        if path.split("?", 1)[0].startswith("/view/"):
            rel = super().translate_path(path)[len(ROOT):].lstrip("/\\")
            return os.path.join(VIEW, rel[len("view"):].lstrip("/\\"))
        p = super().translate_path(path)
        if not os.path.exists(p):
            alt = os.path.join(PAID, os.path.basename(p))
            if os.path.exists(alt):
                return alt
        return p

    def end_headers(self):
        self.send_header("Cache-Control", "no-store")   # a rebuilt model or json shows on reload
        super().end_headers()


def main():
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8817
    if not any(os.path.exists(os.path.join(d, "megane_cc.glb")) for d in (ROOT, PAID)):
        print(f"megane_cc.glb not found (looked in {ROOT} and {PAID})")
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", port), functools.partial(Handler, directory=ROOT))
    print(f"car view: http://127.0.0.1:{port}/view/?body=cc   (Ctrl+C to stop)")
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
