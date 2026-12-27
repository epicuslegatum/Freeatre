#!/usr/bin/env python3
"""Freeatre companion's front: shows the page, signs people in and restarts the worker.

Kept small and separate so that it can still answer when the worker can't.
"""

import argparse
import json
import os
import threading
import time
import urllib.error
import urllib.request
from pathlib import Path

from common import FOREVER, ApiError, Handler, Jellyfin, Server, as_user, check_id

WEB = Path(__file__).resolve().parent / "web"
FILES = {
    "/": ("index.html", "text/html"),
    "/app.js": ("app.js", "text/javascript"),
    "/style.css": ("style.css", "text/css"),
    "/icon.svg": ("icon.svg", "image/svg+xml"),
    "/look.js": ("look.js", "text/javascript"),
    "/look.css": ("look.css", "text/css"),
    "/images.js": ("images.js", "text/javascript"),
    "/hidden.js": ("hidden.js", "text/javascript"),
    "/images.css": ("images.css", "text/css"),
    "/title.woff2": ("title.woff2", "font/woff2"),
    "/mist.webp": ("mist.webp", "image/webp"),
}
RESTART_GAP = 15
NOT_RUNNING = "The companion isn't responding"


class FrontHandler(Handler):
    jellyfin_url = ""
    worker_url = ""
    # Creating this file makes systemd restart the worker, see install.sh
    restart_file = None
    restarted = float("-inf")
    lock = threading.Lock()

    def do_GET(self):
        if self.path in FILES:
            name, content_type = FILES[self.path]
            self.reply(200, (WEB / name).read_bytes(), content_type)
        else:
            self.api()

    def api(self):
        if self.path.startswith("/api/") and self.path != "/api/login":
            try:
                status, data, content_type, forever = self.ask_worker(self.path, self.read_raw())
            except ApiError as ex:
                self.reply_json(ex.status, {"error": ex.message, "stopped": ex.message == NOT_RUNNING})
            else:
                self.reply(status, data, content_type, forever)
        else:
            super().api()

    def check_sender(self):
        as_user(self.jellyfin_url, self.headers).me()

    def route(self):
        body = self.read_body()
        action = {
            ("POST", "/api/login"): self.login,
            ("GET", "/control/status"): self.status,
            ("POST", "/control/restart"): self.restart,
        }.get((self.command, self.path))
        if not action:
            raise ApiError(404, "Nothing here")
        return action(body)

    def ask_worker(self, path, body=b"", timeout=120):
        headers = {k: self.headers[k] for k in ("Content-Type", "X-Freeatre-Token", "X-Freeatre-User") if self.headers[k]}
        request = urllib.request.Request(self.worker_url + path, method=self.command, data=body or None, headers=headers)
        try:
            with Jellyfin.opener.open(request, timeout=timeout) as response:
                return response.status, response.read(), response.headers.get_content_type(), response.headers["Cache-Control"] == FOREVER
        except urllib.error.HTTPError as ex:
            with ex:
                return ex.code, ex.read(), "application/json", False
        except OSError as ex:
            raise ApiError(503, NOT_RUNNING) from ex

    def login(self, body):
        try:
            result = Jellyfin(self.jellyfin_url).call(
                "POST",
                "/Users/AuthenticateByName",
                body={"Username": str(body.get("username", "")), "Pw": str(body.get("password", ""))},
            )
        except ApiError as ex:
            if ex.status == 401:
                raise ApiError(401, "Wrong user name or password") from ex
            raise
        return {"token": result["AccessToken"], "user": check_id(result["User"]["Id"]), "name": result["User"]["Name"]}

    def status(self, _):
        as_user(self.jellyfin_url, self.headers).me()
        try:
            code, data, *_ = self.ask_worker("/health", timeout=5)
        except ApiError:
            return {"running": False}
        return {"running": True, **json.loads(data)} if code == 200 else {"running": False}

    def restart(self, _):
        as_user(self.jellyfin_url, self.headers).me()
        cls = FrontHandler
        with cls.lock:
            if time.monotonic() - cls.restarted < RESTART_GAP:
                raise ApiError(429, "Already restarting. Give it a few seconds")
            if not cls.restart_file:
                raise ApiError(501, "Restarting isn't set up. Run the install script again")
            try:
                Path(cls.restart_file).touch()
            except OSError as ex:
                self.log_error("Can't ask for a restart: %r", ex)
                raise ApiError(500, "Couldn't ask for a restart. The companion's log has the details") from ex
            cls.restarted = time.monotonic()
        return {}


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--worker-port", type=int, default=8766)
    parser.add_argument("--restart-file")
    args = parser.parse_args()
    FrontHandler.jellyfin_url = os.environ.get("JELLYFIN_URL") or "http://localhost:8096"
    FrontHandler.worker_url = f"http://127.0.0.1:{args.worker_port}"
    FrontHandler.restart_file = args.restart_file
    server = Server(("0.0.0.0", args.port), FrontHandler)
    print(f"Freeatre companion on port {args.port}", flush=True)
    server.serve_forever()


if __name__ == "__main__":
    main()
