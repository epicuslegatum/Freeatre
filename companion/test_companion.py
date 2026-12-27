"""Run with: python3 -m unittest -v (from this folder)"""

import base64
import io
import json
import os
import socket
import struct
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import date, datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler
from pathlib import Path
from unittest import mock

from PIL import Image

import art
import colours
import common
import front
import hidden
import lists
import look
import sizes
import wanted
import worker


def new_id(n):
    return uuid.UUID(int=n).hex


def png(width, height, extra=b""):
    return b"\x89PNG\r\n\x1a\n" + struct.pack(">I", 13) + b"IHDR" + struct.pack(">II", width, height) + b"\x08\x06\0\0\0" + extra


def jpeg(width, height, extra=b""):
    return b"\xff\xd8\xff\xe0\0\x04ab\xff\xc0\0\x0b\x08" + struct.pack(">HH", height, width) + b"\x01\x01\x11\0" + extra


class FakeTmdb(BaseHTTPRequestHandler):
    asked = []

    def do_GET(self):
        path = self.path
        self.asked.append(path)
        if path.startswith("/t/p/"):
            return self.reply(200, png(500, 200, path.encode()) if path.endswith("png") else jpeg(500, 750, path.encode()))
        return self.reply(404)

    reply = None

    def log_message(self, *_):
        pass


class FakeJellyfin(BaseHTTPRequestHandler):
    """Just enough of Jellyfin to test against"""

    USER, PLAYLIST, SONGS = new_id(1), new_id(2), new_id(3)
    OTHER = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    other_prefs = {}
    folders, kid = [], {}
    # Items in a library that only the other person has
    apart = {}
    remote, posted = {}, []
    image = b"RIFF\x00\xff"

    @classmethod
    def reset(cls):
        cls.policy, cls.sees, cls.TV, cls.posted = {}, None, new_id(4), []
        cls.library, cls.prefs = {}, {"CustomPrefs": {"other": "kept"}, "SortBy": "SortName"}
        cls.playlists = {cls.PLAYLIST: ["Buffyverse", []], cls.SONGS: ["Songs", []]}
        shows = [
            (100, "Buffy the Vampire Slayer", 1997, date(1998, 9, 29), 3, {3: 3, 4: 3}),
            (200, "Angel", 1999, date(1999, 10, 5), 1, {1: 4}),
            (300, "Doctor Who", 1963, date(1963, 11, 23), 1, {1: 2}),
            (400, "Doctor Who", 2005, date(2005, 3, 26), 1, {1: 2}),
        ]
        for base, name, year, start, _, seasons in shows:
            series = new_id(base)
            cls.library[series] = {"Id": series, "Type": "Series", "Name": name, "ProductionYear": year, "ProviderIds": {"Tvdb": str(base)}}
            cls.add(series, name, base + 1, 0, 1, date(1996, 1, 1))
            n = base + 2
            for season, count in seasons.items():
                for episode in range(1, count + 1):
                    aired = start + timedelta(days=371 * (season - min(seasons)) + 7 * (episode - 1))
                    cls.add(series, name, n, season, episode, aired)
                    n += 1
        film = new_id(500)
        cls.library[film] = {"Id": film, "Type": "Movie", "Name": "Serenity", "ProductionYear": 2005, "ProviderIds": {"Tmdb": "500"}}

    @classmethod
    def add(cls, series, name, n, season, episode, aired):
        cls.library[new_id(n)] = {
            "Id": new_id(n),
            "Type": "Episode",
            "Name": f"{name} {season}x{episode}",
            "SeriesId": series,
            "SeriesName": name,
            "ParentIndexNumber": season,
            "IndexNumber": episode,
            "PremiereDate": f"{aired}T00:00:00.0000000Z",
            "UserData": {"Played": season == 3},
        }

    def handle_any(self):
        path, _, query = self.path.partition("?")
        query = dict(urllib.parse.parse_qsl(query))
        body = json.loads(self.rfile.read(int(self.headers.get("Content-Length") or 0)) or "null")
        if path == "/Users/AuthenticateByName":
            if body != {"Username": "ry", "Pw": "secret"}:
                return self.reply(401)
            return self.reply(200, {"AccessToken": "good", "User": {"Id": self.USER, "Name": "ry"}})
        if path.startswith("/Items/") and "/Images/" in path and "Token=" not in self.headers.get("Authorization", ""):
            return self.reply(200, png(300, 100) if "Logo" in path else jpeg(400, 600), "image/jpeg")
        if 'Token="good"' not in self.headers.get("Authorization", ""):
            return self.reply(401)
        parts = path.strip("/").split("/")
        if path == "/DisplayPreferences/default":
            assert query["client"] == "Freeatre"
            if query["userId"] != self.USER:
                if not self.policy.get("IsAdministrator"):
                    return self.reply(403)
                if self.command == "GET":
                    return self.reply(200, self.other_prefs)
                type(self).other_prefs = body
                return self.reply(204)
            if self.command == "GET":
                return self.reply(200, self.prefs)
            type(self).prefs = body
            return self.reply(204)
        if path == "/Users":
            others = [{"Id": self.OTHER, "Name": "kid", "Policy": self.kid}, {"Id": new_id(99), "Name": "gone", "Policy": {"IsDisabled": True}}]
            return self.reply(200, [{"Id": self.USER, "Name": "ry", "Policy": self.policy}, *others])
        if path == "/Library/VirtualFolders":
            return self.reply(200, self.folders)
        if path == "/Users/Me":
            return self.reply(200, {"Id": self.USER, "Name": "ry", "Policy": self.policy})
        if path == f"/Items/{self.TV}":
            return self.reply(200, {"Id": self.TV, "CollectionType": "tvshows"})
        if parts[0] == "Items" and len(parts) == 2 and parts[1] in self.library:
            if self.command == "POST":
                if not self.policy.get("IsAdministrator"):
                    return self.reply(403)
                self.library[parts[1]] = {**self.library[parts[1]], **body}
                self.posted.append(body)
                return self.reply(204)
            return self.reply(200, self.library[parts[1]])
        if parts[0] == "Items" and parts[2:3] == ["RemoteImages"]:
            assert query == {"providerName": "TheMovieDb"}
            return self.reply(200, {"Images": self.remote.get(parts[1], [])})
        if parts[0] == "Items" and parts[2:3] == ["Images"]:
            if "format" in query:
                return self.reply(200, png(300, 100) if parts[3] == "Logo" else jpeg(400, 600), "image/x")
            return self.reply(200, self.image, "image/webp" if parts[3] == "Logo" else "text/html")
        if parts[0] == "Items" and parts[1:2] and parts[1] in self.apart and 'Token="kid"' not in self.headers.get("Authorization", ""):
            return self.reply(404)
        if path == "/Items" and query.get("userId") == self.OTHER:
            assert self.policy.get("IsAdministrator")
            return self.reply(200, {"Items": list(self.apart.values())})
        if path == "/Items":
            if query["includeItemTypes"] == "Playlist":
                found = [
                    {"Id": k, "Name": v[0], "ChildCount": len(v[1]), "MediaType": "Audio" if k == self.SONGS else "Video"}
                    for k, v in self.playlists.items()
                ]
            else:
                term = query.get("searchTerm", "").lower()
                types = query["includeItemTypes"].split(",")
                found = [i for i in self.library.values() if i["Type"] in types and term in i["Name"].lower()]
                if self.sees is not None:
                    found = [i for i in found if i["Name"] in self.sees]
                if "parentId" in query:
                    found = sorted(found, key=lambda i: i["Name"].lower())
            return self.reply(200, {"Items": found})
        if parts[0] == "Items" and parts[1] in self.playlists:
            return self.reply(200, {"Id": parts[1], "Name": self.playlists[parts[1]][0]})
        if parts[0] == "Shows":
            found = [i for i in self.library.values() if i.get("SeriesId") == parts[1]]
            if parts[2] == "Seasons":
                numbers = sorted({i["ParentIndexNumber"] for i in found})
                return self.reply(200, {"Items": [{"Id": new_id(5000 + n), "IndexNumber": n} for n in numbers]})
            if "seasonId" in query:
                found = [i for i in found if new_id(5000 + i["ParentIndexNumber"]) == query["seasonId"]]
            return self.reply(200, {"Items": found})
        if path == "/Playlists":
            created = new_id(900 + len(self.playlists))
            self.playlists[created] = [body["Name"], []]
            return self.reply(200, {"Id": created})
        if parts[0] == "Playlists" and parts[1] in self.playlists:
            if self.command == "GET":
                return self.reply(200, {"Items": [self.library[i] for i in self.playlists[parts[1]][1]]})
            self.playlists[parts[1]][1] = body["Ids"]
            return self.reply(204)
        return self.reply(404)

    do_GET = do_POST = handle_any

    def reply(self, status, data=None, content_type="application/json"):
        content = b"" if data is None else data if isinstance(data, bytes) else json.dumps(data).encode()
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(content)))
        self.end_headers()
        self.wfile.write(content)

    def log_message(self, *_):
        pass


FakeTmdb.reply = lambda self, status, data=None: FakeJellyfin.reply(self, status, data)


def serve(handler, port=0):
    server = common.Server(("127.0.0.1", port), handler)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    return server


class CompanionTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.jellyfin = serve(FakeJellyfin)
        url = f"http://127.0.0.1:{cls.jellyfin.server_port}"
        common.Handler.log_error = lambda *_: None
        worker.WorkerHandler.jellyfin_url = front.FrontHandler.jellyfin_url = url
        cls.worker = serve(worker.WorkerHandler)
        front.FrontHandler.worker_url = f"http://127.0.0.1:{cls.worker.server_port}"
        cls.server = serve(front.FrontHandler)

    @classmethod
    def tearDownClass(cls):
        for server in (cls.server, cls.worker, cls.jellyfin):
            server.shutdown()
            server.server_close()

    def setUp(self):
        FakeJellyfin.reset()
        self.headers = {"X-Freeatre-Token": "good", "X-Freeatre-User": FakeJellyfin.USER}

    def call(self, method, path, body=None):
        request = urllib.request.Request(
            f"http://127.0.0.1:{self.server.server_port}{path}",
            method=method,
            data=None if body is None else json.dumps(body).encode(),
            headers={**self.headers, "Content-Type": "application/json"},
        )
        try:
            with common.Jellyfin.opener.open(request) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as ex:
            with ex:
                return ex.code, json.loads(ex.read())

    def match(self, text):
        status, result = self.call("POST", "/api/match", {"text": text})
        self.assertEqual(200, status)
        return [f"{i['show'] or i['title']} {lists.code(i) or ''}".strip() for i in result["items"]], result["problems"]

    def test_sign_in(self):
        self.headers = {}
        status, result = self.call("POST", "/api/login", {"username": "ry", "password": "secret"})
        self.assertEqual((200, "good", FakeJellyfin.USER), (status, result["token"], result["user"]))
        status, result = self.call("POST", "/api/login", {"username": "ry", "password": "no"})
        self.assertEqual((401, "Wrong user name or password"), (status, result["error"]))

    def test_needs_sign_in(self):
        self.headers = {}
        self.assertEqual(401, self.call("GET", "/api/playlists")[0])
        self.headers = {"X-Freeatre-Token": "bad", "X-Freeatre-User": FakeJellyfin.USER}
        self.assertEqual(401, self.call("GET", "/api/playlists")[0])

    def test_rejects_unexpected_paths_and_ids(self):
        for path in ("/api/playlists/../Users", "/../front.py", "/api/shows/xyz"):
            self.assertEqual(404, self.call("GET", path)[0])
        self.headers["X-Freeatre-User"] = "../../System"
        self.assertEqual(400, self.call("GET", "/api/playlists")[0])

    def test_lists_leave_out_music(self):
        self.assertEqual(["Buffyverse"], [p["name"] for p in self.call("GET", "/api/playlists")[1]])

    def test_save(self):
        path = f"/api/playlists/{FakeJellyfin.PLAYLIST}"
        ids = [new_id(202), new_id(102)]
        self.assertEqual(200, self.call("PUT", path, {"ids": ids, "before": []})[0])
        self.assertEqual(ids, [i["id"] for i in self.call("GET", path)[1]["items"]])

    def test_save_does_not_overwrite_other_changes(self):
        FakeJellyfin.playlists[FakeJellyfin.PLAYLIST][1] = [new_id(102)]
        path = f"/api/playlists/{FakeJellyfin.PLAYLIST}"
        self.assertEqual(409, self.call("PUT", path, {"ids": [], "before": []})[0])
        self.assertEqual([new_id(102)], FakeJellyfin.playlists[FakeJellyfin.PLAYLIST][1])

    def test_watch_order_matches_the_tv_app(self):
        path = f"/api/playlists/{FakeJellyfin.PLAYLIST}"
        self.call("PUT", f"{path}/watch-order", {"enabled": True})
        stored = json.loads(FakeJellyfin.prefs["CustomPrefs"]["watchOrders"])
        # The app reads dashed ids and local times without a zone
        self.assertEqual([str(uuid.UUID(FakeJellyfin.PLAYLIST))], list(stored["value"]))
        self.assertRegex(list(stored["value"].values())[0], r"^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d$")
        self.assertEqual("kept", FakeJellyfin.prefs["CustomPrefs"]["other"])
        self.assertTrue(self.call("GET", path)[1]["watchOrder"])
        self.call("PUT", f"{path}/watch-order", {"enabled": False})
        self.assertFalse(self.call("GET", path)[1]["watchOrder"])

    def test_match_episodes(self):
        found, problems = self.match("Buffy the Vampire Slayer | S04E01\nAngel | s1e1 | City of\n\n# note\nbuffy the vampire slayer | S4 E2")
        self.assertEqual(["Buffy the Vampire Slayer S04E01", "Angel S01E01", "Buffy the Vampire Slayer S04E02"], found)
        self.assertEqual([], problems)

    def test_match_in_bulk(self):
        self.assertEqual(4, len(self.match("Angel | S01")[0]))
        self.assertEqual(["Angel S01E02", "Angel S01E03"], self.match("Angel | S01E02-E03")[0])
        self.assertEqual(["Angel S01E02", "Angel S01E03"], self.match("Angel | S01E02-03")[0])
        self.assertEqual(4, len(self.match("Buffy the Vampire Slayer | S03E02-S04E02")[0]))
        # A whole show leaves out specials, unless they're asked for
        self.assertEqual(6, len(self.match("Buffy the Vampire Slayer")[0]))
        self.assertEqual(["Angel S00E01"], self.match("Angel | S00")[0])

    def test_match_films_and_titles(self):
        self.assertEqual(["Serenity"], self.match("Serenity (2005)")[0])
        self.assertEqual(["Angel S01E02"], self.match("Angel | Angel 1x2")[0])

    def test_match_reports_problems(self):
        found, problems = self.match("Angle | S01E01\nAngel | S09E01\nDoctor Who | S01E01\nDoctor Who (2005) | S01E01\nDoctor Who (2005) | S01E01")
        self.assertEqual(["Doctor Who S01E01"], found)
        self.assertEqual([1, 2, 3, 5], [p["line"] for p in problems])
        self.assertIn("1963, 2005", problems[2]["reason"])
        self.assertEqual("Already earlier in the list", problems[3]["reason"])

    def test_export_can_be_imported(self):
        FakeJellyfin.playlists[FakeJellyfin.PLAYLIST][1] = [new_id(n) for n in (205, 102, 500, 201)]
        items = self.call("GET", f"/api/playlists/{FakeJellyfin.PLAYLIST}")[1]["items"]
        text = self.call("POST", "/api/export", {"name": "Buffyverse", "items": items})[1]["text"]
        result = self.call("POST", "/api/match", {"text": text})[1]
        self.assertEqual(([i["id"] for i in items], []), ([i["id"] for i in result["items"]], result["problems"]))

    def send_raw(self, length, body=b"", path="/api/search", token="bad"):
        """The answer to a request with exactly this for its length"""
        with socket.create_connection(("127.0.0.1", self.server.server_port), timeout=5) as sock:
            head = f"POST {path} HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\nX-Freeatre-User: {FakeJellyfin.USER}\r\n"
            sock.sendall(f"{head}X-Freeatre-Token: {token}\r\nContent-Length: {length}\r\n\r\n".encode() + body)
            return int(sock.recv(100).split()[1])

    def test_refuses_bad_lengths(self):
        # Without waiting for any of it
        for length in ("-1", "abc", "+5", "1.5", "²"):
            self.assertEqual(400, self.send_raw(length), length)
        self.assertEqual(413, self.send_raw("9" * 400))
        self.assertEqual(413, self.send_raw(common.MAX_BODY + 1))

    def test_checks_sign_in_before_reading_much(self):
        self.assertEqual(401, self.send_raw(common.MAX_UPLOAD, path="/api/art/upload"))
        self.assertEqual(401, self.send_raw(common.MAX_BODY))
        big = json.dumps({"term": "angel", "more": "x" * common.MAX_UNKNOWN}).encode()
        self.assertEqual(200, self.send_raw(len(big), big, token="good"))

    def test_limits_connections(self):
        with mock.patch.object(self.server, "most_each", 5):
            waiting = [socket.create_connection(("127.0.0.1", self.server.server_port), timeout=5) for _ in range(5)]
            for _ in range(100):
                if self.server.open.total() == 5:
                    break
                time.sleep(0.02)
            with socket.create_connection(("127.0.0.1", self.server.server_port), timeout=5) as extra:
                self.assertEqual(b"", extra.recv(10))
            for sock in waiting:
                sock.close()
            for _ in range(100):
                if not self.server.open:
                    break
                time.sleep(0.02)
        self.assertEqual({}, dict(self.server.open))
        self.assertEqual(200, self.call("GET", "/api/playlists")[0])

    def test_unreachable_jellyfin(self):
        with self.assertRaises(common.ApiError) as raised:
            common.Jellyfin("http://127.0.0.1:9").call("GET", "/")
        self.assertEqual(502, raised.exception.status)

    def test_restart(self):
        with tempfile.TemporaryDirectory() as folder:
            file = Path(folder) / "restart"
            with mock.patch.multiple(front.FrontHandler, restart_file=str(file), restarted=float("-inf")):
                good, self.headers = self.headers, {"X-Freeatre-Token": "bad", "X-Freeatre-User": FakeJellyfin.USER}
                self.assertEqual(401, self.call("POST", "/control/restart", {})[0])
                self.assertFalse(file.exists())
                self.headers = good
                self.assertEqual(200, self.call("POST", "/control/restart", {})[0])
                self.assertTrue(file.exists())
                self.assertEqual(429, self.call("POST", "/control/restart", {})[0])

    def test_front_works_without_the_worker(self):
        with mock.patch.object(front.FrontHandler, "worker_url", "http://127.0.0.1:9"):
            status, result = self.call("GET", "/api/playlists")
            self.assertEqual((503, True), (status, result["stopped"]))
            self.assertEqual({"running": False}, self.call("GET", "/control/status")[1])
            self.assertEqual(200, self.call("POST", "/api/login", {"username": "ry", "password": "secret"})[0])
        self.assertTrue(self.call("GET", "/control/status")[1]["running"])


def when(days):
    return (datetime.now(timezone.utc) + timedelta(days=days)).strftime("%Y-%m-%dT%H:%M:%SZ")


class FakeArr(wanted.Arr):
    """Answers from memory, in the shapes that Sonarr and Radarr use"""

    def __init__(self, name, data):
        super().__init__(name, "http://arr", "key")
        self.asked = []
        self.data = data

    def get(self, path, **query):
        if self.data is None:
            raise common.ApiError(502, "Can't reach it")
        if path == "queue":
            return {"records": self.data.get("queue", [])}
        if path == "queue/details":
            (name, value), = query.items()
            return [q for q in self.data.get("queue", []) if q.get(name) == value]
        if path.startswith("command/"):
            if path not in self.data:
                raise common.ApiError(502, "It returned an error (404)")
            return self.data[path]
        if path.startswith(("movie/", "episode/")):
            kind, n = path.split("/")
            return next(i for i in self.data[kind] if i["id"] == int(n))
        found = self.data[path]
        return [e for e in found if e["seriesId"] == query["seriesId"]] if "seriesId" in query else found


    def post(self, path, body):
        assert path == "command"
        self.asked.append(body)
        self.data["command/900"] = {"id": 900, "status": "started"}
        return {"id": 900}


def series(n, title, files, tvdb=None, **extra):
    return {
        "id": n,
        "title": title,
        "tvdbId": tvdb or n * 1000,
        "monitored": True,
        "path": f"/tv/{title}",
        "statistics": {"episodeFileCount": files},
        "images": [{"coverType": "poster", "remoteUrl": "https://image.tmdb.org/t/p/original/x.jpg"}],
        "seasons": [],
        **extra,
    }


def episode(n, show, season, number, days, **extra):
    return {
        "id": n,
        "seriesId": show,
        "seasonNumber": season,
        "episodeNumber": number,
        "title": f"Episode {number}",
        "airDateUtc": when(days) if days is not None else None,
        "monitored": True,
        "hasFile": False,
        **extra,
    }


def film(n, title, **extra):
    return {"id": n, "title": title, "tmdbId": n, "year": 2027, "monitored": True, "hasFile": False, "path": f"/films/{title}", **extra}


class WantedTest(unittest.TestCase):
    setUpClass = classmethod(lambda cls: CompanionTest.setUpClass.__func__(cls))
    tearDownClass = classmethod(lambda cls: CompanionTest.tearDownClass.__func__(cls))
    call = CompanionTest.call

    def setUp(self):
        CompanionTest.setUp(self)
        self.sonarr = {
            "series": [
                series(1, "Angel", 4, tvdb=200),
                series(2, "Buffy the Vampire Slayer", 6, tvdb=100),
                series(3, "The Boys", 0, nextAiring=when(20), firstAired=when(20)),
                series(4, "Charmed", 0, firstAired=when(-900)),
                series(5, "Ignored", 0, monitored=False),
                series(6, "Secret Show", 9, nextAiring=when(3)),
                series(7, "Kids Show", 0, path="/kids/Kids Show"),
            ],
            "episode": [
                episode(11, 1, 1, 2, -90, hasFile=True),
                episode(12, 1, 1, 9, -80),
                episode(13, 1, 2, 1, 10),
                episode(14, 1, 2, 2, 17),
                episode(15, 1, 2, 3, None),
                episode(16, 1, 2, 4, 30, monitored=False),
                episode(21, 2, 3, 1, -200),
                episode(22, 2, 3, 0, -200),
            ],
            "calendar": [
                episode(14, 1, 2, 2, 17),
                episode(13, 1, 2, 1, 10),
                episode(61, 6, 1, 1, 3),
                episode(31, 3, 1, 1, 20),
            ],
            "queue": [{"seriesId": 1, "episodeId": 12}, {"seriesId": 4, "episodeId": 41}, {"title": "unknown"}],
        }
        self.radarr = {
            "movie": [
                film(71, "Soon", digitalRelease=when(5), physicalRelease=when(50), inCinemas=when(-60)),
                film(72, "Out", physicalRelease=when(-5), status="released"),
                film(73, "Only in cinemas", inCinemas=when(-5), status="inCinemas"),
                film(500, "Serenity", hasFile=True, digitalRelease=when(5)),
                film(74, "Got it", hasFile=True, digitalRelease=when(5)),
            ],
        }
        self.load()

    def load(self):
        worker.WorkerHandler.wanted = wanted.Wanted(FakeArr("Sonarr", self.sonarr), FakeArr("Radarr", self.radarr))
        return worker.WorkerHandler.wanted.refresh()

    def get(self, path):
        status, result = self.call("GET", f"/api/wanted/{path}")
        self.assertEqual(200, status, result)
        return result

    def test_needs_a_real_sign_in(self):
        self.headers["X-Freeatre-Token"] = "bad"
        self.assertEqual(401, self.call("GET", "/api/wanted/coming-soon")[0])

    def test_coming_soon(self):
        found = self.get("coming-soon")
        # One for each show, soonest first, and nothing about a show that Jellyfin hides from them
        self.assertEqual(["Soon", "Episode 1", "Episode 1"], [i["title"] for i in found])
        self.assertEqual([None, "Angel", "The Boys"], [i.get("show") for i in found])
        self.assertEqual(new_id(200), found[1]["seriesId"])
        self.assertIsNone(found[2]["seriesId"])
        self.assertEqual({"upcoming"}, {i["status"] for i in found})
        self.assertEqual("https://image.tmdb.org/t/p/w500/x.jpg", found[1]["poster"])

    def test_coming_soon_hides_what_they_can_not_see(self):
        FakeJellyfin.sees = ["Buffy the Vampire Slayer"]
        self.assertEqual([], self.get("coming-soon"))

    def test_limited_accounts_only_see_shows_they_have(self):
        FakeJellyfin.policy = {"MaxParentalRating": 7}
        self.assertEqual(["Angel"], [i.get("show") for i in self.get("coming-soon")])
        self.assertEqual([], self.get(f"library/{FakeJellyfin.TV}"))

    def test_library(self):
        found = self.get(f"library/{FakeJellyfin.TV}")
        # In Jellyfin: Angel, Buffy, Doctor Who, Doctor Who
        self.assertEqual(
            [("The Boys", 1, "upcoming"), ("Charmed", 2, "downloading")],
            [(i["title"], i["before"], i["status"]) for i in found],
        )

    def test_library_goes_by_folder(self):
        self.sonarr["series"].append(series(8, "Doctor Who", 2, tvdb=400, path="/kids/Doctor Who"))
        self.load()
        self.assertIn("Kids Show", [i["title"] for i in self.get(f"library/{FakeJellyfin.TV}")])
        # The same person's library, but this one has nothing from /kids
        jellyfin = common.Jellyfin(front.FrontHandler.jellyfin_url, "good", FakeJellyfin.USER)
        person = worker.WorkerHandler.wanted.person(jellyfin)
        FakeJellyfin.sees = ["Angel", "Buffy the Vampire Slayer"]
        titles = [i["title"] for i in worker.WorkerHandler.wanted.load_library(jellyfin, person, FakeJellyfin.TV)]
        self.assertEqual(["The Boys", "Charmed"], titles)

    def test_a_kids_account_sees_nothing_from_other_folders(self):
        # Including when they have a copy of something that's mostly in the other library
        kids = [film(80, "Kids film", path="/kids films/a", digitalRelease=when(5))]
        kids += [film(500, "Serenity", hasFile=True, path="/kids films/b")]
        self.radarr["movie"] = [f for f in self.radarr["movie"] if f["id"] != 500] + kids
        self.radarr["movie"] += [film(81, "New folder", path="/new/a", digitalRelease=when(5))]
        self.load()
        FakeJellyfin.sees = ["Serenity"]
        self.assertEqual(["Kids film"], [i["title"] for i in self.get("coming-soon")])

    def test_turning_it_off(self):
        me, other = (f"/api/wanted/people/{i}" for i in (FakeJellyfin.USER, FakeJellyfin.OTHER))
        FakeJellyfin.prefs = {"CustomPrefs": {"watchOrders": "kept"}}
        self.assertEqual({"shown": False}, self.call("PUT", me, {"shown": False})[1])
        self.assertEqual({"watchOrders": "kept", "wanted": "off"}, FakeJellyfin.prefs["CustomPrefs"])
        for path in ("coming-soon", f"library/{FakeJellyfin.TV}", f"show/{new_id(200)}"):
            self.assertEqual([], self.get(path))
        self.assertEqual([("ry", False)], [(p["name"], p["shown"]) for p in self.get("people")])
        self.call("PUT", me, {"shown": True})
        self.assertEqual({"watchOrders": "kept"}, FakeJellyfin.prefs["CustomPrefs"])
        self.assertEqual(3, len(self.get("coming-soon")))
        self.assertEqual(403, self.call("PUT", other, {"shown": False})[0])
        self.assertEqual(403, self.call("GET", other)[0])
        self.assertEqual(400, self.call("PUT", me, {"shown": "no"})[0])

    def test_administrators_choose_for_everyone(self):
        FakeJellyfin.policy = {"IsAdministrator": True}
        self.call("PUT", f"/api/wanted/people/{FakeJellyfin.OTHER}", {"shown": False})
        self.assertEqual([("ry", True), ("kid", False)], [(p["name"], p["shown"]) for p in self.get("people")])

    def test_show(self):
        first, second = self.get(f"show/{new_id(200)}")
        self.assertEqual((1, True, 4), (first["season"], first["existing"], first["episodes"][0]["before"]))
        self.assertEqual("downloading", first["episodes"][0]["status"])
        self.assertEqual((2, False), (second["season"], second["existing"]))
        self.assertEqual(["upcoming", "upcoming", "unknown"], [e["status"] for e in second["episodes"]])
        self.assertEqual(("Season 2", 2, "upcoming"), tuple(second["card"][k] for k in ("title", "before", "status")))

    def test_show_leaves_out_what_jellyfin_has(self):
        (season,) = self.get(f"show/{new_id(100)}")
        self.assertEqual([(0, 0, "missing")], [(e["episode"], e["before"], e["status"]) for e in season["episodes"]])

    def test_films(self):
        now = wanted.film_entry
        found = {f["title"]: now(f, {73}) for f in self.radarr["movie"]}
        self.assertEqual("upcoming", found["Soon"]["status"])
        self.assertEqual(wanted.parse_time(when(5)).astimezone().date().isoformat(), found["Soon"]["date"])
        self.assertEqual("missing", found["Out"]["status"])
        self.assertEqual(("downloading", None), (found["Only in cinemas"]["status"], found["Only in cinemas"]["date"]))
        self.assertEqual("unknown", now(self.radarr["movie"][2], set())["status"])

    def grab(self, source, method="GET"):
        return self.call(method, f"/api/wanted/grab/{source}", {} if method == "POST" else None)[1]

    def test_grab_needs_an_administrator(self):
        self.assertEqual({"allowed": False, "state": "idle"}, self.grab("film/72"))
        self.assertEqual(403, self.call("POST", "/api/wanted/grab/film/72", {})[0])
        self.headers["X-Freeatre-Token"] = "bad"
        self.assertEqual(401, self.call("POST", "/api/wanted/grab/film/72", {})[0])
        self.assertEqual([], worker.WorkerHandler.wanted.radarr.asked)

    def test_grab_asks_for_the_right_thing(self):
        FakeJellyfin.policy = {"IsAdministrator": True}
        current = worker.WorkerHandler.wanted
        (first, second), (charmed,) = self.get(f"show/{new_id(200)}"), [i for i in self.get(f"library/{FakeJellyfin.TV}") if i["title"] == "Charmed"]
        self.assertEqual("episode/1/12", first["episodes"][0]["source"])
        self.assertEqual(("season/1/2", "show/4"), (second["card"]["source"], charmed["source"]))
        for source in ("episode/2/21", "season/2/3", "show/2"):
            self.assertEqual({"allowed": True, "state": "searching"}, self.grab(source, "POST"))
            # Asking again while it's going doesn't start another
            self.assertEqual("searching", self.grab(source, "POST")["state"])
        self.grab("film/72", "POST")
        self.assertEqual(
            [{"name": "EpisodeSearch", "episodeIds": [21]}, {"name": "SeasonSearch", "seriesId": 2, "seasonNumber": 3}, {"name": "SeriesSearch", "seriesId": 2}],
            current.sonarr.asked,
        )
        self.assertEqual([{"name": "MoviesSearch", "movieIds": [72]}], current.radarr.asked)
        for bad in ("film/9999", "show/9999"):
            self.assertEqual(404, self.call("POST", f"/api/wanted/grab/{bad}", {})[0], bad)
        for bad in ("film/1/2", "season/1", "delete/1"):
            self.assertEqual(400, self.call("POST", f"/api/wanted/grab/{bad}", {})[0], bad)

    def test_grab_progress(self):
        FakeJellyfin.policy = {"IsAdministrator": True}
        current = worker.WorkerHandler.wanted
        self.assertEqual({"allowed": True, "state": "idle"}, self.grab("film/72"))
        self.grab("film/72", "POST")
        self.assertEqual("searching", self.grab("film/72")["state"])
        self.radarr["command/900"] = {"status": "completed", "message": "Movie search completed. 0 reports downloaded."}
        self.assertEqual("nothing", self.grab("film/72")["state"])
        # So it can be tried again
        self.assertEqual("searching", self.grab("film/72", "POST")["state"])
        self.radarr["command/900"] = {"status": "completed", "message": "Movie search completed. 1 reports downloaded."}
        self.assertEqual("starting", self.grab("film/72")["state"])
        download = {"movieId": 72, "downloadId": "a", "size": 1000, "sizeleft": 550, "timeleft": "01:10:20", "trackedDownloadState": "downloading"}
        self.radarr["queue"] = [download]
        self.assertEqual({"allowed": True, "state": "downloading", "percent": 45, "minutes": 70}, self.grab("film/72"))
        self.assertIn(72, current.film_queue)
        self.radarr["queue"] = [{**download, "trackedDownloadStatus": "warning"}]
        self.assertEqual("stuck", self.grab("film/72")["state"])
        self.radarr["queue"] = [{**download, "sizeleft": 0, "trackedDownloadState": "importing"}]
        self.assertEqual({"allowed": True, "state": "importing", "percent": 100}, self.grab("film/72"))
        self.radarr["queue"] = []
        self.radarr["movie"][1]["hasFile"] = True
        self.assertEqual("done", self.grab("film/72")["state"])
        self.assertEqual({}, current.grabs.jobs)

    def test_grab_season_in_one_download(self):
        FakeJellyfin.policy = {"IsAdministrator": True}
        pack = {"seriesId": 1, "downloadId": "b", "size": 100, "sizeleft": 25, "timeleft": "2.00:00:00"}
        self.sonarr["queue"] = [{**pack, "seasonNumber": 2, "episodeId": n} for n in (13, 14)] + [{**pack, "downloadId": "c", "seasonNumber": 1, "sizeleft": 100}]
        self.assertEqual({"allowed": True, "state": "downloading", "percent": 75, "minutes": 2880}, self.grab("season/1/2"))
        self.assertEqual("downloading", self.grab("episode/1/14")["state"])
        self.assertEqual("idle", self.grab("episode/1/15")["state"])

    def test_grab_that_goes_wrong(self):
        FakeJellyfin.policy = {"IsAdministrator": True}
        self.grab("film/72", "POST")
        self.radarr["command/900"] = {"status": "failed"}
        self.assertEqual("failed", self.grab("film/72")["state"])
        # They forget searches after a while
        self.grab("film/72", "POST")
        del self.radarr["command/900"]
        self.assertEqual("idle", self.grab("film/72")["state"])
        worker.WorkerHandler.wanted.radarr.data = None
        self.assertEqual(502, self.call("POST", "/api/wanted/grab/film/72", {})[0])

    def test_sort_names(self):
        self.assertEqual("boys", wanted.sort_name("The Boys"))
        self.assertEqual("0000000024", wanted.sort_name("24"))
        self.assertLess(wanted.sort_name("Alien 3"), wanted.sort_name("Alien 10"))

    def test_keeps_the_last_list_when_one_is_down(self):
        current = worker.WorkerHandler.wanted
        current.sonarr.data = None
        self.assertFalse(current.refresh())
        self.assertEqual(3, len(self.get("coming-soon")))
        status = self.call("GET", "/control/status")[1]
        self.assertEqual((False, True), (status["sonarr"]["ok"], status["radarr"]["ok"]))


class LookTest(CompanionTest):
    def setUp(self):
        super().setUp()
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.addCleanup(setattr, worker.WorkerHandler, "looks", worker.WorkerHandler.looks)
        worker.WorkerHandler.looks = look.Looks(self.folder.name)
        FakeJellyfin.policy = {"IsAdministrator": True}

    def test_changing_it(self):
        self.assertEqual(({**look.DEFAULT, "height": 169, "fadeEnd": 88}, False), tuple(self.call("GET", "/api/look")[1][k] for k in ("look", "changing")))
        self.assertEqual(200, self.call("PUT", "/api/look", {"look": {**look.DEFAULT, "columns": 12, "border": "#ffffff"}})[0])
        now = self.call("GET", "/api/look")[1]
        self.assertEqual((12, "#ffffff", True), (now["look"]["columns"], now["look"]["border"], now["changing"]))
        # After a restart
        self.assertEqual(12, look.Looks(self.folder.name).look["columns"])

    def test_only_administrators(self):
        FakeJellyfin.policy = {}
        self.assertEqual(200, self.call("GET", "/api/look")[0])
        self.assertEqual(403, self.call("GET", "/api/look/edit")[0])
        self.assertEqual(403, self.call("PUT", "/api/look", {"look": look.DEFAULT})[0])
        self.assertEqual(403, self.call("PUT", "/api/look/saved", {"name": "a", "look": look.DEFAULT})[0])

    def test_refuses_what_makes_no_sense(self):
        for bad in ({"columns": 0}, {"columns": "8"}, {"columns": True}, {"border": "red"}, {"border": "#ffffff;"}, {"picture": "x"}, {"new": 1}, None):
            self.assertEqual(400, self.call("PUT", "/api/look", {"look": bad})[0], bad)

    def test_saved_looks(self):
        self.assertEqual(["8 across", "12 across"], list(self.call("GET", "/api/look/edit")[1]["saved"]))
        saved = self.call("PUT", "/api/look/saved", {"name": " Gold ", "look": {**look.DEFAULT, "glow": 90}})[1]["saved"]
        self.assertEqual(90, saved["Gold"]["glow"])
        self.call("PUT", "/api/look/saved", {"name": "8 across"})
        self.assertEqual(["12 across", "Gold"], list(look.Looks(self.folder.name).saved))
        self.assertEqual(400, self.call("PUT", "/api/look/saved", {"name": " "})[0])

    def test_keeps_what_it_can_from_other_versions(self):
        Path(self.folder.name, "look.json").write_text(json.dumps({"look": {"columns": 10, "gone": 1, "glow": 999}, "saved": {}}))
        self.assertEqual({**look.DEFAULT, "columns": 10}, look.Looks(self.folder.name).look)
        Path(self.folder.name, "look.json").write_text("{")
        self.assertEqual(look.DEFAULT, look.Looks(self.folder.name).look)

    def test_images(self):
        request = urllib.request.Request(f"http://127.0.0.1:{self.server.server_port}/api/look/image/{new_id(500)}/Logo", headers=self.headers)
        with common.Jellyfin.opener.open(request) as response:
            self.assertEqual(("image/webp", FakeJellyfin.image), (response.headers["Content-Type"], response.read()))
        self.assertEqual(502, self.call("GET", f"/api/look/image/{new_id(500)}/Primary")[0])
        self.assertEqual(404, self.call("GET", f"/api/look/image/{new_id(500)}/Other")[0])


class HiddenTest(CompanionTest):
    FILM, BUFFY = new_id(500), new_id(100)

    def setUp(self):
        super().setUp()
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        self.addCleanup(setattr, worker.WorkerHandler, "hidden", worker.WorkerHandler.hidden)
        self.restart()

    def restart(self):
        self.hidden = worker.WorkerHandler.hidden = hidden.Hidden(self.folder.name)

    def admin(self, yes=True):
        FakeJellyfin.policy = {"IsAdministrator": yes}

    def set_pin(self):
        self.admin()
        self.assertEqual(200, self.call("PUT", "/api/hidden/pin", {"pin": "UDLR"})[0])
        self.admin(False)

    def ids(self):
        self.hidden.libraries.clear()
        return set(self.call("GET", "/api/hidden")[1]["items"])

    def write(self):
        self.call("GET", "/api/hidden")
        self.hidden.write_all()

    def tags(self, identity):
        return FakeJellyfin.library[identity].get("Tags")

    def test_hide_for_me(self):
        self.assertEqual(200, self.call("POST", "/api/hidden/hide", {"id": self.FILM})[0])
        self.assertEqual({"items": {self.FILM: "Movie"}, "pin": False, "admin": False}, self.call("GET", "/api/hidden")[1])
        self.restart()
        self.assertEqual({self.FILM}, self.ids())
        # Tagged once an administrator turns up, without touching the rest
        self.write()
        self.assertIsNone(self.tags(self.FILM))
        self.admin()
        self.write()
        self.assertEqual(["hidden-ry"], self.tags(self.FILM))
        self.assertNotIn("ProviderIds", FakeJellyfin.posted[0])
        self.write()
        self.assertEqual(1, len(FakeJellyfin.posted))

    def test_hide_for_everyone_needs_the_pin(self):
        body = {"id": self.BUFFY, "everyone": True}
        self.assertEqual(409, self.call("POST", "/api/hidden/hide", body)[0])
        self.set_pin()
        self.assertEqual(403, self.call("POST", "/api/hidden/hide", body)[0])
        self.assertEqual(403, self.call("POST", "/api/hidden/hide", {**body, "pin": "UUUU"})[0])
        self.assertEqual(set(), self.ids())
        self.assertEqual(200, self.call("POST", "/api/hidden/hide", {**body, "pin": "UDLR"})[0])
        self.assertEqual({self.BUFFY}, self.ids())
        self.assertEqual([{"id": self.BUFFY, "everyone": True}], self.call("POST", "/api/hidden/unlock", {"pin": "UDLR"})[1])
        self.admin()
        self.write()
        self.assertEqual(["hidden"], self.tags(self.BUFFY))

    def test_show_again(self):
        self.set_pin()
        FakeJellyfin.library[self.FILM]["Tags"] = ["space", "Hidden", "hidden-kid"]
        self.assertEqual({self.FILM}, self.ids())
        self.assertEqual(403, self.call("POST", "/api/hidden/show", {"id": self.FILM, "pin": "no"})[0])
        self.assertEqual(200, self.call("POST", "/api/hidden/show", {"id": self.FILM, "pin": "UDLR"})[0])
        # Even while the tag is still there
        self.assertEqual(set(), self.ids())
        self.restart()
        self.assertEqual(set(), self.ids())
        self.admin()
        self.write()
        self.assertEqual(["space", "hidden-kid"], self.tags(self.FILM))
        self.assertEqual(set(), self.ids())
        self.assertEqual({}, self.hidden.undo)
        # So a new tag counts
        FakeJellyfin.library[self.FILM]["Tags"] = ["hidden"]
        self.assertEqual({self.FILM}, self.ids())

    def test_puts_back_lost_tags(self):
        FakeJellyfin.library[self.FILM]["Tags"] = ["hidden", "hidden-kid"]
        self.assertEqual({self.FILM}, self.ids())
        # Such as after being replaced by a better copy
        old = FakeJellyfin.library.pop(self.FILM)
        new = new_id(501)
        FakeJellyfin.library[new] = {**old, "Id": new, "Tags": []}
        self.assertEqual({new}, self.ids())
        self.admin()
        self.write()
        self.assertEqual(["hidden"], self.tags(new))

    def test_only_for_that_person(self):
        FakeJellyfin.library[self.FILM]["Tags"] = ["hidden-kid"]
        self.assertEqual(set(), self.ids())
        self.assertEqual(403, self.call("GET", "/api/hidden/all")[0])
        self.assertEqual(403, self.call("POST", "/api/hidden/show-all", {"id": self.FILM})[0])
        self.admin()
        self.assertEqual([{"id": self.FILM, "name": "Serenity", "who": ["kid"]}], self.call("GET", "/api/hidden/all")[1]["items"])
        self.assertEqual(200, self.call("POST", "/api/hidden/show-all", {"id": self.FILM})[0])
        self.hidden.write_all()
        self.assertEqual([], self.tags(self.FILM))
        self.assertEqual([], self.call("GET", "/api/hidden/all")[1]["items"])

    def test_pin(self):
        self.assertEqual(403, self.call("PUT", "/api/hidden/pin", {"pin": "1234"})[0])
        self.set_pin()
        self.admin()
        for bad in ("123", "", "abcd", 1234, None):
            self.assertEqual(400, self.call("PUT", "/api/hidden/pin", {"pin": bad, "replace": True})[0])
        self.assertEqual(409, self.call("PUT", "/api/hidden/pin", {"pin": "1234"})[0])
        self.assertEqual(200, self.call("PUT", "/api/hidden/pin", {"pin": "1234", "replace": True})[0])
        self.restart()
        self.assertEqual(200, self.call("POST", "/api/hidden/unlock", {"pin": "1234"})[0])
        self.assertEqual([403] * 5 + [429] * 2, [self.call("POST", "/api/hidden/unlock", {"pin": "0000"})[0] for _ in range(7)])
        # The right one has to wait too
        self.assertEqual(429, self.call("POST", "/api/hidden/unlock", {"pin": "1234"})[0])

    def test_wrong_things(self):
        episode = new_id(102)
        self.assertEqual(400, self.call("POST", "/api/hidden/hide", {"id": episode})[0])
        self.assertEqual(400, self.call("POST", "/api/hidden/hide", {"id": "../x"})[0])
        self.assertEqual(404, self.call("POST", "/api/hidden/hide", {"id": new_id(9999)})[0])
        self.headers["X-Freeatre-Token"] = "bad"
        self.assertEqual(401, self.call("GET", "/api/hidden")[0])

    def test_unreadable_record(self):
        Path(self.folder.name, "hidden.json").write_text("{")
        self.restart()
        self.assertEqual(500, self.call("GET", "/api/hidden")[0])


class ArtTest(CompanionTest):
    def setUp(self):
        super().setUp()
        self.folder = tempfile.TemporaryDirectory()
        self.addCleanup(self.folder.cleanup)
        for name in ("art", "wanted"):
            self.addCleanup(setattr, worker.WorkerHandler, name, getattr(worker.WorkerHandler, name))
        self.tmdb = serve(FakeTmdb)
        self.addCleanup(self.tmdb.server_close)
        self.addCleanup(self.tmdb.shutdown)
        FakeTmdb.asked = []
        def remote(kind, path, language="", size=(1000, 1500), host="https://image.tmdb.org/t/p/original"):
            return {"Type": kind, "Url": host + path, "Language": language, "Width": size[0], "Height": size[1]}

        self.film = new_id(500)
        FakeJellyfin.remote = {
            self.film: [
                remote("Primary", "/text.jpg", "en"),
                remote("Primary", "/clean.jpg", size=(None, None)),
                remote("Primary", "/square.jpg", size=(500, 500)),
                remote("Primary", "/../x.jpg"),
                remote("Primary", "/other.jpg", host="https://example.com"),
                remote("Logo", "/any.png"),
                remote("Logo", "/logo.svg", "en"),
                remote("Logo", "/logo.png", "en", (500, 200)),
                remote("Backdrop", "/wide.jpg", size=(1920, 1080)),
                remote("Thumb", "/thumb.jpg", "en", (1920, 1080)),
            ],
        }
        worker.WorkerHandler.wanted = wanted.Wanted(wanted.Arr("Sonarr", "", ""), wanted.Arr("Radarr", "", ""))
        worker.WorkerHandler.art = self.art = self.create()
        FakeJellyfin.policy = {"IsAdministrator": True}

    def create(self):
        tmdb = art.Tmdb()
        tmdb.opener = common.Jellyfin.opener
        tmdb.images = f"http://127.0.0.1:{self.tmdb.server_port}/t/p"
        return art.Art(self.folder.name, tmdb, worker.WorkerHandler.wanted)

    def find_all(self):
        self.call("GET", "/api/art")
        for key, job in list(self.art.waiting.items()):
            self.art.look_for(key, *job)
        self.art.waiting.clear()

    def test_finds_them(self):
        self.find_all()
        items = self.call("GET", "/api/art")[1]["items"]
        self.assertEqual([self.film], list(items))
        self.assertEqual({"p", "t"}, set(items[self.film]))
        self.assertIn("/t/p/original/clean.jpg", FakeTmdb.asked)
        self.assertIn("/t/p/original/logo.png", FakeTmdb.asked)
        # Including the shows that had nothing
        self.assertEqual({}, self.art.waiting)
        # Anyone can load the image
        self.headers = {}
        request = f"http://127.0.0.1:{self.server.server_port}/api/art/file/{items[self.film]['p']['file']}"
        with common.Jellyfin.opener.open(request) as response:
            self.assertEqual(jpeg(500, 750, b"/t/p/original/clean.jpg"), response.read())
            self.assertEqual(("image/jpeg", common.FOREVER), (response.headers["Content-Type"], response.headers["Cache-Control"]))

    def test_sizes(self):
        self.assertTrue(self.call("GET", "/api/art")[1]["sized"])

        def picture(kind, mode, size):
            file = io.BytesIO()
            image = Image.effect_noise(size, 90).convert(mode)
            if mode == "RGBA":
                image.putpixel((0, 0), (0, 0, 0, 0))
            image.save(file, kind)
            return self.art.keep(file.getvalue())["file"]

        photo, title = picture("JPEG", "RGB", (2000, 3000)), picture("PNG", "RGBA", (300, 100))
        self.headers = {}

        def get(name, width):
            with common.Jellyfin.opener.open(f"http://127.0.0.1:{self.server.server_port}/api/art/file/{name}/{width}") as response:
                self.assertEqual(("image/webp", common.FOREVER), (response.headers["Content-Type"], response.headers["Cache-Control"]))
                with Image.open(io.BytesIO(response.read())) as image:
                    return image.size, image.mode

        self.assertEqual(((208, 312), "RGB"), get(photo, 208))
        self.assertEqual(((208, 312), "RGB"), get(photo, 208))
        # Never bigger than it was
        self.assertEqual(((300, 100), "RGBA"), get(title, 640))
        self.assertEqual({f"{photo}-208.webp", f"{title}-640.webp"}, {p.name for p in self.art.sized.iterdir()})
        for bad in (f"{photo}/200", f"{photo}/9999", f"{photo}/00", f"{'0' * 32}.jpg/208", f"{self.art.keep(jpeg(500, 750))['file']}/208"):
            self.assertEqual(404, self.call("GET", f"/api/art/file/{bad}")[0], bad)
        for path in (*self.art.folder.iterdir(), *self.art.sized.iterdir()):
            os.utime(path, (time.time() - 2 * 24 * 3600,) * 2)
        self.art.tidy_up()
        self.assertEqual([], [*self.art.folder.iterdir(), *self.art.sized.iterdir()])

    def test_replaces_smaller_ones(self):
        self.find_all()
        FakeTmdb.asked.clear()
        self.find_all()
        self.assertEqual([], FakeTmdb.asked)
        key = next(k for k, v in self.art.found.items() if v.get("picture"))
        del self.art.found[key]["best"]
        self.find_all()
        self.assertIn("/t/p/original/clean.jpg", FakeTmdb.asked)
        # But not with nothing
        del self.art.found[key]["best"]
        before = self.art.found[key]
        FakeJellyfin.remote = {}
        self.find_all()
        self.assertEqual((before["picture"], before["title"]), (self.art.found[key]["picture"], self.art.found[key]["title"]))
        self.assertEqual({}, self.art.waiting)

    def test_without_pillow(self):
        with mock.patch.object(sizes, "AVAILABLE", False), mock.patch.object(art, "BEST", {}):
            self.find_all()
            self.assertFalse(self.call("GET", "/api/art")[1]["sized"])
            self.assertIn("/t/p/w780/clean.jpg", FakeTmdb.asked)
            self.assertEqual(404, self.call("GET", f"/api/art/file/{'0' * 32}.jpg/208")[0])

    def test_runs_by_itself(self):
        threading.Thread(target=self.art.run, daemon=True).start()
        version = self.call("GET", "/api/look")[1]["art"]
        self.call("GET", "/api/art")
        for _ in range(100):
            if self.call("GET", "/api/look")[1]["art"] != version:
                break
            time.sleep(0.05)
        self.assertIn("p", self.call("GET", "/api/art")[1]["items"][self.film])
        self.assertEqual(self.art.found, self.create().found)

    def test_someone_signs_out(self):
        self.call("GET", "/api/art")
        for key, (_, *job) in self.art.waiting.items():
            self.art.waiting[key] = (common.Jellyfin(worker.WorkerHandler.jellyfin_url, "old", FakeJellyfin.USER), *job)
        threading.Thread(target=self.art.run, daemon=True).start()
        for _ in range(100):
            if not self.art.waiting:
                break
            time.sleep(0.05)
        self.assertEqual(({}, {}), (self.art.waiting, self.art.found))

    def test_missing_films(self):
        # They can't be looked up until they're in Jellyfin, but use anything that's already known
        self.find_all()
        source = {**film(90, "Later"), "tmdbId": 500}
        worker.WorkerHandler.wanted.films = {90: source}
        FakeJellyfin.library.pop(self.film)
        worker.WorkerHandler.wanted.people.clear()
        self.assertEqual([wanted.stable_id("film", 90)], list(self.call("GET", "/api/art")[1]["items"]))
        FakeJellyfin.policy = {"MaxParentalRating": 12}
        worker.WorkerHandler.wanted.people.clear()
        self.assertEqual({}, self.call("GET", "/api/art")[1]["items"])

    def test_choosing(self):
        details = self.call("GET", f"/api/art/item/{self.film}")[1]
        self.assertEqual(["/clean.jpg"], [i["path"] for i in details["options"]["clean"]])
        self.assertEqual(["/logo.png", "/any.png"], [i["path"] for i in details["options"]["titles"]])
        self.assertEqual((0.6667, 3), (details["jellyfin"]["poster"]["ratio"], details["jellyfin"]["title"]["ratio"]))
        picture = self.call("POST", "/api/art/fetch", {"kind": "backdrop", "path": "/wide.jpg"})[1]
        picture |= {"x": 0.25, "y": -0.1, "zoom": 1.5}
        result = self.call("PUT", f"/api/art/item/{self.film}", {"picture": picture, "title": {"use": "words"}})
        self.assertEqual((200, picture, "words", ["p", "t"]), (result[0], result[1]["p"], result[1]["t"]["use"], result[1]["c"]))
        # Kept, and more important than what's found
        self.art = worker.WorkerHandler.art = self.create()
        self.find_all()
        self.assertEqual(picture, self.call("GET", "/api/art")[1]["items"][self.film]["p"])
        self.call("PUT", f"/api/art/item/{self.film}", {})
        self.assertNotIn("c", self.call("GET", "/api/art")[1]["items"][self.film])

    def test_uploading(self):
        data = base64.b64encode(png(100, 50)).decode()
        self.assertEqual(2, self.call("POST", "/api/art/upload", {"data": data})[1]["ratio"])
        for bad in ("!", base64.b64encode(b"<svg/>").decode(), base64.b64encode(png(0, 5)).decode()):
            self.assertEqual(400, self.call("POST", "/api/art/upload", {"data": bad})[0])

    def test_refuses_what_makes_no_sense(self):
        for path in ("/../x.jpg", "http://x/y.jpg", "/a.svg", None):
            self.assertEqual(400, self.call("POST", "/api/art/fetch", {"kind": "picture", "path": path})[0])
        good = self.call("POST", "/api/art/fetch", {"kind": "picture", "path": "/clean.jpg"})[1]
        for change in ({"file": "../art.json"}, {"file": "a" * 32 + ".jpg"}, {"zoom": 0}, {"x": "1"}, {"x": True}):
            self.assertEqual(400, self.call("PUT", f"/api/art/item/{self.film}", {"picture": {**good, **change}})[0], change)
        self.assertEqual(404, self.call("PUT", f"/api/art/item/{new_id(77)}", {"picture": good})[0])
        self.assertEqual(404, self.call("GET", "/api/art/file/" + "a" * 32 + ".jpg")[0])

    def test_libraries_that_only_others_have(self):
        kids, own = new_id(60), new_id(61)
        cartoon = new_id(600)
        FakeJellyfin.policy = {"IsAdministrator": True, "EnabledFolders": [own]}
        self.addCleanup(setattr, FakeJellyfin, "folders", [])
        self.addCleanup(setattr, FakeJellyfin, "kid", {})
        self.addCleanup(setattr, FakeJellyfin, "apart", {})
        FakeJellyfin.folders = [
            {"Name": "Films", "ItemId": own, "CollectionType": "movies"},
            {"Name": "Kids", "ItemId": kids, "CollectionType": "movies"},
            {"Name": "Songs", "ItemId": new_id(62), "CollectionType": "music"},
        ]
        FakeJellyfin.kid = {"EnabledFolders": [kids], "MaxParentalRating": 7}
        FakeJellyfin.apart = {cartoon: {"Id": cartoon, "Type": "Movie", "Name": "Cartoon", "ProviderIds": {"Tmdb": "600"}}}
        page = self.call("GET", "/api/art/list")[1]
        self.assertEqual([("Films", True, True, ["ry"]), ("Kids", False, False, ["kid"])], [(v["name"], v["mine"], v["on"], v["people"]) for v in page["libraries"]])
        self.assertNotIn(cartoon, [i["id"] for i in page["items"]])
        self.assertEqual(404, self.call("GET", f"/api/art/item/{cartoon}")[0])
        self.assertEqual(400, self.call("PUT", "/api/art/libraries", {"libraries": [new_id(62)]})[0])
        self.assertEqual(200, self.call("PUT", "/api/art/libraries", {"libraries": [kids]})[0])
        self.assertEqual([cartoon], [i["id"] for i in self.call("GET", "/api/art/list")[1]["items"]])
        # Jellyfin won't look for images of it for someone who doesn't have it, so that isn't tried
        self.assertNotIn("film-tmdb-600", self.art.waiting)
        details = self.call("GET", f"/api/art/item/{cartoon}")[1]
        self.assertIn("as kid first", details["problem"])
        self.assertEqual(0.6667, details["jellyfin"]["poster"]["ratio"])
        self.assertEqual(200, self.call("PUT", f"/api/art/item/{cartoon}", {"picture": details["jellyfin"]["poster"]})[0])
        self.assertEqual([kids], self.create().shown[FakeJellyfin.USER])
        # Everyone's TV still only gets what they have
        self.assertNotIn(cartoon, self.call("GET", "/api/art")[1]["items"])
        # Someone who has it can, until they sign out
        self.art.people[FakeJellyfin.OTHER] = common.Jellyfin(worker.WorkerHandler.jellyfin_url, "gone", FakeJellyfin.OTHER)
        self.assertIn("as kid first", self.call("GET", f"/api/art/item/{cartoon}")[1]["problem"])
        self.assertNotIn(FakeJellyfin.OTHER, self.art.people)
        # Back to their own
        self.call("PUT", "/api/art/libraries", {"libraries": [own]})
        self.assertEqual({}, self.art.shown)
        self.assertIn(self.film, [i["id"] for i in self.call("GET", "/api/art/list")[1]["items"]])

    @unittest.skipUnless(sizes.AVAILABLE, "Needs Pillow")
    def test_colours(self):
        def file(color):
            out = io.BytesIO()
            sizes.Image.new("RGB", (200, 300), color).save(out, "JPEG", quality=95)
            return base64.b64encode(out.getvalue()).decode()

        picture = self.call("POST", "/api/art/upload", {"data": file("#e08020")})[1]
        red, green, blue = bytes.fromhex(picture["colour"][1:])
        self.assertTrue(red > green > blue and red < 110, picture)
        self.call("PUT", f"/api/art/item/{self.film}", {"picture": picture})
        self.assertEqual(picture["colour"], self.call("GET", "/api/art")[1]["items"][self.film]["p"]["colour"])
        # Also for those from before there were any
        self.art.colours = {}
        self.art.find_colours()
        self.assertEqual({picture["file"]: picture["colour"]}, self.create().colours)
        # Jellyfin's own come from what it already knows
        self.call("PUT", f"/api/art/item/{self.film}", {})
        FakeJellyfin.library[self.film]["ImageBlurHashes"] = {"Primary": {"tag": "LEHV6nWB2yk8pyo0adR*.7kCMdnj"}, "Backdrop": {"tag": "bad"}}
        worker.WorkerHandler.wanted.people.clear()
        self.assertEqual(["Primary"], list(self.call("GET", "/api/art")[1]["items"][self.film]["g"]))
        for color in ((1, 1, 1), (0, 0, 1), (1, 0.9, 0), (0, 0, 0)):
            self.assertLessEqual(max(bytes.fromhex(colours.dark(*color)[1:])), 105)

    def test_only_administrators(self):
        FakeJellyfin.policy = {}
        self.assertEqual(200, self.call("GET", "/api/art")[0])
        for call in (("GET", "/api/art/list"), ("PUT", "/api/art/libraries", {}), ("GET", f"/api/art/item/{self.film}"), ("PUT", f"/api/art/item/{self.film}", {}),
                     ("POST", "/api/art/fetch", {}), ("POST", "/api/art/upload", {}), ("POST", "/api/art/link", {})):  # fmt: skip
            self.assertEqual(403, self.call(*call)[0], call)

    def test_links(self):
        for bad in ("", "x", "ftp://example.com/a.jpg", "file:///etc/passwd", "http://127.0.0.1/a.jpg", "http://localhost:8766/api/look",
                    "http://192.168.1.1/a.png", "http://[::1]/a.png", "http://169.254.169.254/", "http://a:b@example.com/a.png"):  # fmt: skip
            self.assertEqual(400, self.call("POST", "/api/art/link", {"url": bad})[0], bad)
        # Nor by being sent there from somewhere else
        with self.assertRaises(common.ApiError):
            art.CheckedRedirects().redirect_request(None, None, 302, "", {}, "http://10.0.0.1/a.png")
        with mock.patch("art.check_link"):
            base = f"http://127.0.0.1:{self.tmdb.server_port}"
            self.assertEqual(502, self.call("POST", "/api/art/link", {"url": "http://127.0.0.1:1/a.png"})[0])
            self.assertEqual(404, self.call("POST", "/api/art/link", {"url": f"{base}/nothing"})[0])
            # The test server says that everything is JSON
            self.assertEqual(400, self.call("POST", "/api/art/link", {"url": f"{base}/t/p/a.png"})[0])

    def test_deletes_what_nothing_uses(self):
        self.find_all()
        old = self.art.keep(png(7, 7))["file"]
        new = self.art.keep(png(8, 8))["file"]
        for path in self.art.folder.iterdir():
            if path.name != new:
                os.utime(path, (1, 1))
        self.art.tidy_up()
        left = {p.name for p in self.art.folder.iterdir()}
        self.assertNotIn(old, left)
        self.assertEqual(3, len(left))

    def test_keeps_a_broken_file(self):
        Path(self.folder.name, "art.json").write_text("{")
        self.assertEqual({}, self.create().chosen)
        self.assertTrue(Path(self.folder.name, "art.json.broken").exists())


if __name__ == "__main__":
    unittest.main()
