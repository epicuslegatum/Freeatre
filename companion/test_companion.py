"""Run with: python3 -m unittest -v (from this folder)"""

import json
import threading
import unittest
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import date, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import freeatre_companion as companion


def new_id(n):
    return uuid.UUID(int=n).hex


class FakeJellyfin(BaseHTTPRequestHandler):
    """Just enough of Jellyfin to test against"""

    USER, PLAYLIST, SONGS = new_id(1), new_id(2), new_id(3)

    @classmethod
    def reset(cls):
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
            cls.library[series] = {"Id": series, "Type": "Series", "Name": name, "ProductionYear": year}
            cls.add(series, name, base + 1, 0, 1, date(1996, 1, 1))
            n = base + 2
            for season, count in seasons.items():
                for episode in range(1, count + 1):
                    aired = start + timedelta(days=371 * (season - min(seasons)) + 7 * (episode - 1))
                    cls.add(series, name, n, season, episode, aired)
                    n += 1
        film = new_id(500)
        cls.library[film] = {"Id": film, "Type": "Movie", "Name": "Serenity", "ProductionYear": 2005}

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
            if self.command == "GET":
                return self.reply(200, self.prefs)
            type(self).prefs = body
            return self.reply(204)
        if path == "/Items":
            if query["includeItemTypes"] == "Playlist":
                found = [
                    {"Id": k, "Name": v[0], "ChildCount": len(v[1]), "MediaType": "Audio" if k == self.SONGS else "Video"}
                    for k, v in self.playlists.items()
                ]
            else:
                term = query.get("searchTerm", "").lower()
                found = [i for i in self.library.values() if i["Type"] != "Episode" and term in i["Name"].lower()]
            return self.reply(200, {"Items": found})
        if parts[0] == "Items" and parts[1] in self.playlists:
            return self.reply(200, {"Id": parts[1], "Name": self.playlists[parts[1]][0]})
        if parts[0] == "Shows":
            return self.reply(200, {"Items": [i for i in self.library.values() if i.get("SeriesId") == parts[1]]})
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

    def reply(self, status, data=None):
        content = b"" if data is None else json.dumps(data).encode()
        self.send_response(status)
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
        companion.Handler.jellyfin_url = f"http://127.0.0.1:{cls.jellyfin.server_port}"
        companion.Handler.log_error = lambda *_: None
        cls.server = serve(companion.Handler)

    @classmethod
    def tearDownClass(cls):
        for server in (cls.server, cls.jellyfin):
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
            with companion.Jellyfin.opener.open(request) as response:
                return response.status, json.loads(response.read())
        except urllib.error.HTTPError as ex:
            with ex:
                return ex.code, json.loads(ex.read())

    def match(self, text):
        status, result = self.call("POST", "/api/match", {"text": text})
        self.assertEqual(200, status)
        return [f"{i['show'] or i['title']} {companion.code(i) or ''}".strip() for i in result["items"]], result["problems"]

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
        for path in ("/api/playlists/../Users", "/../freeatre_companion.py", "/api/shows/xyz"):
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
        with self.assertRaises(companion.ApiError) as raised:
            companion.Jellyfin("http://127.0.0.1:9").call("GET", "/")
        self.assertEqual(502, raised.exception.status)


if __name__ == "__main__":
    unittest.main()
