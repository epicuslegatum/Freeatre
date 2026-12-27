#!/usr/bin/env python3
"""Freeatre companion's worker: does everything except show the page and restart things.

Only listens to this computer. The front (front.py) passes requests on to it.
"""

import argparse
import os
import re
import socket
import threading
import time
import urllib.request
from http.server import ThreadingHTTPServer

import art
import hidden
import lists
import look
from common import ApiError, Handler, as_user
from wanted import Arr, Wanted

ID = r"([0-9a-f]{32})"
ROUTES = [
    ("GET", re.compile(r"/api/playlists"), lists.list_playlists),
    ("POST", re.compile(r"/api/playlists"), lists.create_playlist),
    ("GET", re.compile(rf"/api/playlists/{ID}"), lists.get_playlist),
    ("PUT", re.compile(rf"/api/playlists/{ID}"), lists.save_playlist),
    ("PUT", re.compile(rf"/api/playlists/{ID}/watch-order"), lists.set_watch_order),
    ("GET", re.compile(rf"/api/shows/{ID}"), lists.list_episodes),
    ("POST", re.compile(r"/api/search"), lists.search),
    ("POST", re.compile(r"/api/match"), lambda jellyfin, body: lists.match_text(jellyfin, str(body.get("text", "")))),
    ("POST", re.compile(r"/api/export"), lists.export_playlist),
    ("GET", re.compile(rf"/api/look/image/{ID}/(Primary|Backdrop|Logo)"), look.image),
]


class WorkerHandler(Handler):
    jellyfin_url = ""
    wanted = Wanted(Arr("Sonarr", "", ""), Arr("Radarr", "", ""))
    looks = look.Looks()
    art = art.Art(wanted=wanted)
    hidden = hidden.Hidden()

    def route(self):
        body = self.read_body()
        if self.path == "/health":
            return self.wanted.status()
        found = re.fullmatch(r"/api/art/file/([0-9a-f]{32}\.(?:jpg|png))", self.path)
        if found and self.command == "GET":
            # Without signing in, since the names can't be guessed and they're mostly public posters
            return self.art.read(found[1])
        found = re.fullmatch(r"/api/art/file/([0-9a-f]{32}\.(?:jpg|png))/(\d{2,4})", self.path)
        if found and self.command == "GET":
            return self.art.read_sized(found[1], int(found[2]))
        jellyfin = as_user(self.jellyfin_url, self.headers)
        looks = {
            ("GET", "/api/look"): lambda: self.looks.for_tv(self.art.version),
            ("GET", "/api/look/edit"): lambda: self.looks.for_page(jellyfin),
            ("PUT", "/api/look"): lambda: self.looks.set_look(jellyfin, body),
            ("PUT", "/api/look/saved"): lambda: self.looks.set_saved(jellyfin, body),
            ("GET", "/api/art"): lambda: self.art.for_tv(jellyfin),
            ("GET", "/api/art/list"): lambda: self.art.for_page(jellyfin),
            ("PUT", "/api/art/libraries"): lambda: self.art.set_libraries(jellyfin, body),
            ("POST", "/api/art/fetch"): lambda: self.art.fetch(jellyfin, body),
            ("POST", "/api/art/link"): lambda: self.art.link(jellyfin, body),
            ("POST", "/api/art/upload"): lambda: self.art.upload(jellyfin, body),
            ("GET", "/api/hidden"): lambda: self.hidden.for_tv(jellyfin),
            ("GET", "/api/hidden/all"): lambda: self.hidden.for_page(jellyfin),
            ("POST", "/api/hidden/hide"): lambda: self.hidden.hide(jellyfin, body),
            ("POST", "/api/hidden/show"): lambda: self.hidden.show(jellyfin, body),
            ("POST", "/api/hidden/show-all"): lambda: self.hidden.show_to_all(jellyfin, body),
            ("POST", "/api/hidden/unlock"): lambda: self.hidden.unlock(jellyfin, body),
            ("PUT", "/api/hidden/pin"): lambda: self.hidden.set_pin(jellyfin, body),
        }.get((self.command, self.path))
        if looks:
            return looks()
        found = re.fullmatch(rf"/api/art/item/{ID}", self.path)
        if found and self.command in ("GET", "PUT"):
            return (self.art.one if self.command == "GET" else self.art.choose)(jellyfin, body, found[1])
        if self.path == "/api/look/examples" and self.command == "GET":
            entries = self.art.for_tv(jellyfin)["items"]
            return [{**item, "art": entries.get(item["id"], {})} for item in look.examples(jellyfin, body)]
        if self.command == "GET":
            if self.path == "/api/wanted/coming-soon":
                found = self.wanted.coming_soon(jellyfin)
                hidden_ids = self.hidden.ids(jellyfin) if found else ()
                return [item for item in found if item.get("seriesId") not in hidden_ids]
            found = re.fullmatch(r"/api/wanted/grab/([a-z]+(?:/\d+)+)", self.path)
            if found:
                return self.wanted.grabs.look(jellyfin, found[1])
            found = re.fullmatch(rf"/api/wanted/(library|show)/{ID}", self.path)
            if found:
                return getattr(self.wanted, found[1])(jellyfin, found[2])
            if self.path == "/api/wanted/people":
                return self.wanted.people_choices(jellyfin)
        found = re.fullmatch(r"/api/wanted/grab/([a-z]+(?:/\d+)+)", self.path)
        if found and self.command == "POST":
            return self.wanted.grabs.start(jellyfin, found[1])
        found = re.fullmatch(rf"/api/wanted/people/{ID}", self.path)
        if found and self.command == "GET":
            return self.wanted.get_choice(jellyfin, found[1])
        if found and self.command == "PUT":
            if not isinstance((body or {}).get("shown"), bool):
                raise ApiError(400, "Say whether to show them")
            return self.wanted.set_choice(jellyfin, found[1], body["shown"])
        for method, pattern, action in ROUTES:
            found = pattern.fullmatch(self.path)
            if found and method == self.command:
                return action(jellyfin, body, *found.groups())
        raise ApiError(404, "Nothing here")


def notify(message):
    """Tell systemd how things are going, if it started this"""
    address = os.environ.get("NOTIFY_SOCKET")
    if address:
        with socket.socket(socket.AF_UNIX, socket.SOCK_DGRAM) as sock:
            sock.sendto(message.encode(), "\0" + address[1:] if address[0] == "@" else address)


def watchdog(port):
    """While requests are being answered, keep telling systemd. It restarts this if that stops"""
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    while True:
        try:
            with opener.open(f"http://127.0.0.1:{port}/health", timeout=10):
                notify("WATCHDOG=1")
        except OSError as ex:
            print(f"Health check failed: {ex!r}", flush=True)
        time.sleep(20)


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--port", type=int, default=8766)
    args = parser.parse_args()
    env = os.environ
    WorkerHandler.jellyfin_url = env.get("JELLYFIN_URL") or "http://localhost:8096"
    WorkerHandler.wanted = Wanted(
        Arr("Sonarr", env.get("SONARR_URL"), env.get("SONARR_KEY")),
        Arr("Radarr", env.get("RADARR_URL"), env.get("RADARR_KEY")),
    )
    # Set by systemd, see StateDirectory in install.sh
    WorkerHandler.looks = look.Looks(env.get("STATE_DIRECTORY"))
    WorkerHandler.art = art.Art(env.get("STATE_DIRECTORY"), wanted=WorkerHandler.wanted)
    WorkerHandler.hidden = hidden.Hidden(env.get("STATE_DIRECTORY"))
    server = ThreadingHTTPServer(("127.0.0.1", args.port), WorkerHandler)
    server.daemon_threads = True
    threading.Thread(target=WorkerHandler.wanted.run, daemon=True).start()
    threading.Thread(target=WorkerHandler.art.run, daemon=True).start()
    threading.Thread(target=WorkerHandler.hidden.run, daemon=True).start()
    threading.Thread(target=watchdog, args=(args.port,), daemon=True).start()
    notify("READY=1")
    server.serve_forever()


if __name__ == "__main__":
    main()
