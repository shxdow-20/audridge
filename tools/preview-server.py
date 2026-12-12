#!/usr/bin/env python3
"""Serve Audridge's web pages locally with the same routes the TV app uses.

The TV app (DirectWebServer.kt) serves these pages on port 8787. This server mirrors
its routes so the pages can be previewed on a computer. Audio and the remote need a
running TV, so the listener page's WebSocket will not connect here.

Usage: python3 tools/preview-server.py [port]
"""
import http.server
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WWW = os.path.join(ROOT, "tv-bridge", "app", "src", "main", "assets", "www")
APK = os.path.join(ROOT, "tv-bridge", "app", "build", "outputs", "apk", "debug", "app-debug.apk")

ROUTES = {
    "": "landing.html",
    "index.html": "index.html",
    "listen": "index.html",
    "audio": "index.html",
    "remote": "index.html",
    "landing": "landing.html",
    "guide": "guide.html",
    "robots.txt": "robots.txt",
    "kofi.js": "kofi.js",
    "jsqr.js": "jsqr.js",
}


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        path = self.path.split("?", 1)[0].split("#", 1)[0].strip("/")
        if path == "api/hello":
            body = b'{"app":"audridge","name":"Preview TV","port":8787}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Access-Control-Allow-Origin", "*")
            self.end_headers()
            self.wfile.write(body)
            return
        if path == "Audridge.apk":
            return self.send_file(APK, "application/vnd.android.package-archive", download="Audridge.apk")
        name = ROUTES.get(path)
        if name is None:
            return self.send_text(404, "Not found")
        content_type = {"txt": "text/plain", "js": "text/javascript"}.get(name.rsplit(".", 1)[-1], "text/html") + "; charset=utf-8"
        return self.send_file(os.path.join(WWW, name), content_type)

    def send_file(self, file_path, content_type, download=None):
        if not os.path.isfile(file_path):
            return self.send_text(404, "Build the TV app first (./gradlew :app:assembleDebug)." if download else "Not found")
        with open(file_path, "rb") as handle:
            body = handle.read()
        self.send_response(200)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        if download:
            self.send_header("Content-Disposition", f'attachment; filename="{download}"')
        self.end_headers()
        self.wfile.write(body)

    def send_text(self, status, text):
        body = text.encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "text/plain; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8787
    server = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
    print(f"Audridge preview on http://localhost:{port}/landing", flush=True)
    server.serve_forever()
