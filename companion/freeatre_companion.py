#!/usr/bin/env python3
"""Freeatre companion: a small web page for editing watch orders on a phone or PC.

Needs only Python's standard library. People sign in with their own Jellyfin account and every
request is made as them, so Jellyfin decides what they can see and change. Nothing about them is
stored here.
"""

import argparse
import json
import re
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

VERSION = "0.1"
WEB = Path(__file__).resolve().parent / "web"
FILES = {
    "/": ("index.html", "text/html"),
    "/app.js": ("app.js", "text/javascript"),
    "/style.css": ("style.css", "text/css"),
    "/icon.svg": ("icon.svg", "image/svg+xml"),
}
MAX_BODY = 2 * 1024 * 1024
# Shared with the TV app, see WatchOrderService.kt
PREFS_CLIENT = "Freeatre"
PREFS_KEY = "watchOrders"


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status
        self.message = message


class Jellyfin:
    """The parts of the Jellyfin API used here, as one signed-in person"""

    # Jellyfin is on the local network, so ignore any proxy settings
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def __init__(self, url, token=None, user=None):
        self.url = url.rstrip("/")
        self.token = token
        self.user = user

    def call(self, method, path, query=None, body=None):
        params = {"Client": "Freeatre Companion", "Version": VERSION, "DeviceId": "freeatre-companion", "Device": "Web"}
        if self.token:
            params["Token"] = self.token
        header = "MediaBrowser " + ", ".join(f'{k}="{urllib.parse.quote(v, safe="")}"' for k, v in params.items())
        url = self.url + path
        if query:
            url += "?" + urllib.parse.urlencode(query)
        request = urllib.request.Request(
            url,
            method=method,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Authorization": header, "Content-Type": "application/json", "Accept": "application/json"},
        )
        try:
            with self.opener.open(request, timeout=60) as response:
                data = response.read()
        except urllib.error.HTTPError as ex:
            messages = {
                401: "Sign in again",
                403: "Your Jellyfin account isn't allowed to do that",
                404: "Jellyfin couldn't find that",
            }
            status = ex.code if ex.code in messages else 502
            raise ApiError(status, messages.get(ex.code, f"Jellyfin returned an error ({ex.code})")) from ex
        except (urllib.error.URLError, OSError) as ex:
            raise ApiError(502, "Can't reach Jellyfin. Check that it's running and that the companion has the right address") from ex
        return json.loads(data) if data else None

    def items(self, **query):
        return self.call("GET", "/Items", {"userId": self.user, **query})["Items"]

    def playlist_items(self, playlist):
        return self.call("GET", f"/Playlists/{playlist}/Items", {"userId": self.user, "enableImages": "false"})["Items"]

    def episodes(self, series):
        query = {"userId": self.user, "isMissing": "false", "enableImages": "false"}
        found = self.call("GET", f"/Shows/{series}/Episodes", query)["Items"]
        return [e for e in found if e.get("LocationType") != "Virtual"]

    def watch_order_prefs(self):
        query = {"userId": self.user, "client": PREFS_CLIENT}
        return self.call("GET", "/DisplayPreferences/default", query)

    def save_watch_order_prefs(self, prefs):
        query = {"userId": self.user, "client": PREFS_CLIENT}
        self.call("POST", "/DisplayPreferences/default", query, prefs)


def check_id(value):
    """Ids go into URLs, so only accept real ones"""
    try:
        return uuid.UUID(str(value)).hex
    except ValueError as ex:
        raise ApiError(400, "That isn't a valid id") from ex


def read_watch_orders(prefs):
    raw = (prefs.get("CustomPrefs") or {}).get(PREFS_KEY)
    return json.loads(raw)["value"] if raw else {}


def simplify(item):
    """Only what the page needs"""
    episode = item.get("Type") == "Episode"
    user_data = item.get("UserData") or {}
    return {
        "id": check_id(item["Id"]),
        "show": item.get("SeriesName") if episode else None,
        "season": item.get("ParentIndexNumber") if episode else None,
        "episode": item.get("IndexNumber") if episode else None,
        "episodeEnd": item.get("IndexNumberEnd") if episode else None,
        "title": item.get("Name") or "Untitled",
        "year": item.get("ProductionYear"),
        "aired": (item.get("PremiereDate") or "")[:10] or None,
        "watched": bool(user_data.get("Played")),
    }


# ---- Import & export ----


def code(item):
    if item["season"] is None or item["episode"] is None:
        return None
    end = f"-E{item['episodeEnd']:02d}" if item["episodeEnd"] else ""
    return f"S{item['season']:02d}E{item['episode']:02d}{end}"


def to_text(name, items):
    def clean(text):
        return text.replace("|", "/").replace("\n", " ").strip()

    lines = [f"# {clean(name)}", "# One per line: Show | S01E01, or Film (Year). Anything after a second | is ignored.", ""]
    for item in items:
        if item["show"]:
            parts = [item["show"], code(item), item["title"]]
            lines.append(" | ".join(clean(p) for p in parts if p))
        else:
            year = f" ({item['year']})" if item["year"] else ""
            lines.append(clean(item["title"]) + year)
    return "\n".join(lines) + "\n"


def normalise(name):
    """Ignore case, accents and punctuation when comparing names"""
    text = unicodedata.normalize("NFKD", name.replace("&", " and ")).casefold()
    text = "".join(c for c in text if not unicodedata.combining(c))
    text = re.sub(r"['\u2019]", "", text)
    return " ".join(re.sub(r"[\W_]+", " ", text).split())


CODE = re.compile(r"^S(\d+)(?:\s*E(\d+)(?:\s*-\s*(?:S(\d+))?\s*E?(\d+))?)?$", re.IGNORECASE)
YEAR = re.compile(r"^(.*\S)\s*\((\d{4})\)$")


class Matcher:
    """Finds the library items for each line of an imported list"""

    def __init__(self, jellyfin):
        self.jellyfin = jellyfin
        self.shows = {}
        self.films = {}
        self.cache = {}
        for item in jellyfin.items(recursive="true", includeItemTypes="Series,Movie", enableImages="false"):
            group = self.shows if item["Type"] == "Series" else self.films
            group.setdefault(normalise(item["Name"]), []).append(item)

    @staticmethod
    def pick(group, name, kind):
        found = group.get(normalise(name), [])
        year = YEAR.match(name)
        if not found and year:
            found = [i for i in group.get(normalise(year[1]), []) if i.get("ProductionYear") == int(year[2])]
        if len(found) > 1:
            years = ", ".join(str(i.get("ProductionYear") or "no year") for i in found)
            raise ValueError(f"More than one {kind} has this name. Add the year in brackets ({years})")
        return found[0] if found else None

    def episodes(self, show):
        if show["Id"] not in self.cache:
            self.cache[show["Id"]] = [simplify(e) for e in self.jellyfin.episodes(show["Id"])]
        return self.cache[show["Id"]]

    def match(self, line):
        """Returns the items for a line, or raises ValueError saying what's wrong with it"""
        fields = [f.strip() for f in line.split("|")]
        show = self.pick(self.shows, fields[0], "show")
        if len(fields) == 1 or not fields[1]:
            film = self.pick(self.films, fields[0], "film")
            if show and film:
                raise ValueError("This is both a show and a film. Add an episode, or the film's year in brackets")
            if film:
                return [simplify(film)]
            if show:
                return [e for e in self.episodes(show) if e["season"] != 0]
            raise ValueError("Not in your library")
        if not show:
            raise ValueError("Show not in your library")
        episodes = self.episodes(show)
        found = CODE.match(fields[1])
        if not found:
            matches = [e for e in episodes if normalise(e["title"]) == normalise(fields[1])]
            if len(matches) != 1:
                raise ValueError("No single episode has this title. Use a number, such as S01E01")
            return matches
        season, first, last_season, last = (int(g) if g else None for g in found.groups())
        if first is None:
            matches = [e for e in episodes if e["season"] == season]
        else:
            start = (season, first)
            end = (last_season if last_season is not None else season, last if last is not None else first)
            matches = [
                e
                for e in episodes
                if e["season"] is not None
                and e["episode"] is not None
                and (e["season"], e["episodeEnd"] or e["episode"]) >= start
                and (e["season"], e["episode"]) <= end
            ]
        if not matches:
            raise ValueError("Episode not in your library")
        return matches


def match_text(jellyfin, text):
    lines = [(n, line.strip()) for n, line in enumerate(text.lstrip("\ufeff").splitlines(), 1)]
    lines = [(n, line) for n, line in lines if line and not line.startswith("#")]
    items, problems, seen = [], [], set()
    if not lines:
        return {"items": items, "problems": problems}
    matcher = Matcher(jellyfin)
    for number, line in lines:
        try:
            matches = matcher.match(line)
        except ValueError as ex:
            problems.append({"line": number, "text": line, "reason": str(ex)})
            continue
        new = [m for m in matches if m["id"] not in seen]
        if not new:
            problems.append({"line": number, "text": line, "reason": "Already earlier in the list"})
        seen.update(m["id"] for m in new)
        items.extend(new)
    return {"items": items, "problems": problems}


# ---- Web server ----


def login(jellyfin, body):
    try:
        result = jellyfin.call(
            "POST",
            "/Users/AuthenticateByName",
            body={"Username": str(body.get("username", "")), "Pw": str(body.get("password", ""))},
        )
    except ApiError as ex:
        if ex.status == 401:
            raise ApiError(401, "Wrong user name or password") from ex
        raise
    return {"token": result["AccessToken"], "user": check_id(result["User"]["Id"]), "name": result["User"]["Name"]}


def list_playlists(jellyfin, _):
    active = {check_id(i) for i in read_watch_orders(jellyfin.watch_order_prefs())}
    found = jellyfin.items(recursive="true", includeItemTypes="Playlist", sortBy="SortName", enableImages="false", fields="ChildCount")
    return [
        {
            "id": check_id(p["Id"]),
            "name": p["Name"],
            "count": p.get("ChildCount"),
            "watchOrder": check_id(p["Id"]) in active,
        }
        for p in found
        if p.get("MediaType") != "Audio"
    ]


def create_playlist(jellyfin, body):
    name = str(body.get("name", "")).strip()
    if not name:
        raise ApiError(400, "Give the list a name")
    result = jellyfin.call(
        "POST",
        "/Playlists",
        body={
            "Name": name,
            "Ids": [],
            "UserId": jellyfin.user,
            "MediaType": "Video",
            "Users": [{"UserId": jellyfin.user, "CanEdit": True}],
            "IsPublic": False,
        },
    )
    return {"id": check_id(result["Id"])}


def get_playlist(jellyfin, _, playlist):
    details = jellyfin.call("GET", f"/Items/{playlist}", {"userId": jellyfin.user})
    active = {check_id(i) for i in read_watch_orders(jellyfin.watch_order_prefs())}
    return {
        "id": playlist,
        "name": details["Name"],
        "watchOrder": playlist in active,
        "items": [simplify(i) for i in jellyfin.playlist_items(playlist)],
    }


def save_playlist(jellyfin, body, playlist):
    ids = [check_id(i) for i in body["ids"]]
    before = [check_id(i) for i in body["before"]]
    current = [check_id(i["Id"]) for i in jellyfin.playlist_items(playlist)]
    if current != before:
        raise ApiError(409, "This list was changed somewhere else since you opened it. Export your version, then reload")
    jellyfin.call("POST", f"/Playlists/{playlist}", body={"Ids": ids})
    saved = [check_id(i["Id"]) for i in jellyfin.playlist_items(playlist)]
    if saved != ids:
        raise ApiError(502, "Jellyfin didn't save the list exactly as asked. Reload to see what it has")
    return {}


def set_watch_order(jellyfin, body, playlist):
    prefs = jellyfin.watch_order_prefs()
    orders = {k: v for k, v in read_watch_orders(prefs).items() if check_id(k) != playlist}
    if body.get("enabled"):
        orders[str(uuid.UUID(playlist))] = datetime.now().isoformat(timespec="seconds")
    prefs["CustomPrefs"] = {**(prefs.get("CustomPrefs") or {}), PREFS_KEY: json.dumps({"value": orders})}
    jellyfin.save_watch_order_prefs(prefs)
    return {}


def export_playlist(jellyfin, body):
    items = [i for i in body["items"] if isinstance(i, dict)]
    return {"text": to_text(str(body.get("name", "")), items)}


def search(jellyfin, body):
    term = str(body.get("term", "")).strip()
    if not term:
        return []
    found = jellyfin.items(recursive="true", includeItemTypes="Series,Movie", searchTerm=term, limit=20, enableImages="false")
    return [{**simplify(i), "type": "show" if i["Type"] == "Series" else "film"} for i in found]


def list_episodes(jellyfin, _, series):
    return [simplify(e) for e in jellyfin.episodes(series)]


ID = r"([0-9a-f]{32})"
ROUTES = [
    ("GET", re.compile(r"/api/playlists"), list_playlists),
    ("POST", re.compile(r"/api/playlists"), create_playlist),
    ("GET", re.compile(rf"/api/playlists/{ID}"), get_playlist),
    ("PUT", re.compile(rf"/api/playlists/{ID}"), save_playlist),
    ("PUT", re.compile(rf"/api/playlists/{ID}/watch-order"), set_watch_order),
    ("GET", re.compile(rf"/api/shows/{ID}"), list_episodes),
    ("POST", re.compile(r"/api/search"), search),
    ("POST", re.compile(r"/api/match"), lambda jellyfin, body: match_text(jellyfin, str(body.get("text", "")))),
    ("POST", re.compile(r"/api/export"), export_playlist),
]


class Handler(BaseHTTPRequestHandler):
    server_version = "FreeatreCompanion"
    sys_version = ""
    jellyfin_url = ""

    def do_GET(self):
        if self.path in FILES:
            name, content_type = FILES[self.path]
            self.reply(200, (WEB / name).read_bytes(), content_type)
        else:
            self.api()

    def do_POST(self):
        self.api()

    def do_PUT(self):
        self.api()

    def api(self):
        try:
            result = self.route()
            self.reply_json(200, result)
        except ApiError as ex:
            self.reply_json(ex.status, {"error": ex.message})
        except (KeyError, TypeError, ValueError, AttributeError) as ex:
            self.log_error("%s %s: %r", self.command, self.path, ex)
            self.reply_json(500, {"error": "Something unexpected went wrong. The companion's log has the details"})

    def read_body(self):
        if self.command == "GET":
            return {}
        # Browsers can't send this type from another website without permission
        if self.headers.get_content_type() != "application/json":
            raise ApiError(415, "Expected JSON")
        length = int(self.headers.get("Content-Length") or 0)
        if length > MAX_BODY:
            self.close_connection = True
            raise ApiError(413, "That's too large")
        try:
            body = json.loads(self.rfile.read(length))
        except ValueError as ex:
            raise ApiError(400, "Expected JSON") from ex
        if not isinstance(body, dict):
            raise ApiError(400, "Expected a JSON object")
        return body

    def route(self):
        body = self.read_body()
        if (self.command, self.path) == ("POST", "/api/login"):
            return login(Jellyfin(self.jellyfin_url), body)
        for method, pattern, action in ROUTES:
            found = pattern.fullmatch(self.path)
            if found and method == self.command:
                token, user = self.headers.get("X-Freeatre-Token"), self.headers.get("X-Freeatre-User")
                if not token or not user:
                    raise ApiError(401, "Sign in again")
                return action(Jellyfin(self.jellyfin_url, token, check_id(user)), body, *found.groups())
        raise ApiError(404, "Nothing here")

    def reply_json(self, status, data):
        self.reply(status, json.dumps(data).encode(), "application/json")

    def reply(self, status, data, content_type):
        self.send_response(status)
        self.send_header("Content-Type", f"{content_type}; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Security-Policy", "default-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.end_headers()
        self.wfile.write(data)

    def log_request(self, code="-", size="-"):
        pass


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--jellyfin", default="http://localhost:8096", help="address of the Jellyfin server")
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--host", default="0.0.0.0", help="address to listen on")
    args = parser.parse_args()
    Handler.jellyfin_url = args.jellyfin
    server = ThreadingHTTPServer((args.host, args.port), Handler)
    print(f"Freeatre companion on port {args.port}, using Jellyfin at {args.jellyfin}", flush=True)
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
