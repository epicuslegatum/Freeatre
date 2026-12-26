"""Run with: python3 -m unittest -v (from this folder)"""

import json
import tempfile
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import date, datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import common
import front
import lists
import look
import wanted
import worker


def new_id(n):
    return uuid.UUID(int=n).hex


class FakeJellyfin(BaseHTTPRequestHandler):
    """Just enough of Jellyfin to test against"""

    USER, PLAYLIST, SONGS = new_id(1), new_id(2), new_id(3)
    OTHER = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
    other_prefs = {}
    image = b"RIFF\x00\xff"

    @classmethod
    def reset(cls):
        cls.policy, cls.sees, cls.TV = {}, None, new_id(4)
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
            others = [{"Id": self.OTHER, "Name": "kid"}, {"Id": new_id(99), "Name": "gone", "Policy": {"IsDisabled": True}}]
            return self.reply(200, [{"Id": self.USER, "Name": "ry"}, *others])
        if path == "/Users/Me":
            return self.reply(200, {"Id": self.USER, "Name": "ry", "Policy": self.policy})
        if path == f"/Items/{self.TV}":
            return self.reply(200, {"Id": self.TV, "CollectionType": "tvshows"})
        if parts[0] == "Items" and len(parts) == 2 and parts[1] in self.library:
            return self.reply(200, self.library[parts[1]])
        if parts[0] == "Items" and parts[2:3] == ["Images"]:
            return self.reply(200, self.image, "image/webp" if parts[3] == "Logo" else "text/html")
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


def serve(handler, port=0):
    server = ThreadingHTTPServer(("127.0.0.1", port), handler)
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
        self.data = data

    def get(self, path, **query):
        if self.data is None:
            raise common.ApiError(502, "Can't reach it")
        if path == "queue":
            return {"records": self.data.get("queue", [])}
        found = self.data[path]
        return [e for e in found if e["seriesId"] == query["seriesId"]] if "seriesId" in query else found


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
        self.assertEqual({"look": look.DEFAULT, "changing": False}, self.call("GET", "/api/look")[1])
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
        for bad in ({"columns": 0}, {"columns": "8"}, {"columns": True}, {"border": "red"}, {"border": "#ffffff;"}, {"art": "x"}, {"new": 1}, None):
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


if __name__ == "__main__":
    unittest.main()
