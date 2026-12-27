"""Pictures and titles for cards: found by Jellyfin, or chosen on the web page

Everything's kept as files here rather than in Jellyfin, so other Jellyfin apps don't change.
"""

import base64
import binascii
import hashlib
import http.client
import ipaddress
import json
import os
import re
import socket
import struct
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import sizes
from common import VERSION, ApiError, Raw, check_id
from look import check_admin
from wanted import has_files, stable_id

FILE = re.compile(r"[0-9a-f]{32}\.(jpg|png)")
TMDB_FILE = re.compile(r"/[A-Za-z0-9]+\.(jpg|png)")
TMDB_URL = re.compile(r"https://image\.tmdb\.org/t/p/[a-z0-9_]+(/[A-Za-z0-9]+\.(?:jpg|png))")
TYPES = {"jpg": "image/jpeg", "png": "image/png"}
# Look again for things that had nothing
RECHECK = 30 * 24 * 3600
# Sooner if there was nothing at all, since that can mean something went wrong
RECHECK_EMPTY = 24 * 3600
LINK_TYPES = {"image/jpeg", "image/png", "image/webp", "image/gif", "image/avif"}
FLUSH = 60
RETRY = 60
KEEP_UNUSED = 24 * 3600
MAX_FILE = 25 * 1024 * 1024
OPTIONS = 60
# What to keep from TMDB, best first. Originals are only worth it if this can make smaller copies of them
BEST = {"title": "original", "picture": "original", "backdrop": "original"} if sizes.AVAILABLE else {}
USUAL = {"title": "w500", "picture": "w780", "backdrop": "w1280"}


def open_url(opener, url):
    request = urllib.request.Request(url, headers={"User-Agent": f"Freeatre/{VERSION}", "Accept": "image/*"})
    try:
        with opener.open(request, timeout=30) as response:
            return response.read(MAX_FILE + 1), response.headers.get_content_type()
    except urllib.error.HTTPError as ex:
        with ex:
            if ex.code == 404:
                raise ApiError(404, "That image isn't there any more") from ex
            raise ApiError(502, f"The website refused to send that image ({ex.code})") from ex
    except (urllib.error.URLError, OSError, http.client.HTTPException, ValueError) as ex:
        raise ApiError(502, "Can't reach the website that has that image") from ex


class Tmdb:
    """Jellyfin searches TMDB, so this only downloads what that finds. It doesn't need a key."""

    images = "https://image.tmdb.org/t/p"
    provider = "TheMovieDb"

    def __init__(self):
        self.opener = urllib.request.build_opener()

    def options(self, jellyfin, identity):
        """Every picture and title that could suit, best first"""
        # Only theirs, since others don't say reliably whether there's text on a poster
        found = jellyfin.call("GET", f"/Items/{identity}/RemoteImages", {"providerName": self.provider})
        kinds = {"Primary": [], "Backdrop": [], "Logo": []}
        for image in (found or {}).get("Images") or []:
            path = TMDB_URL.fullmatch(image.get("Url") or "")
            if path and image.get("Type") in kinds:
                width, height = image.get("Width"), image.get("Height")
                usual = {"Primary": 2 / 3, "Backdrop": 16 / 9, "Logo": 2.5}[image["Type"]]
                ratio = width / height if width and height else usual
                kinds[image["Type"]].append((image.get("Language") or "", {"path": path[1], "ratio": round(ratio, 3)}))

        def pick(kind, wanted):
            return [image for language, image in kinds[kind] if wanted(language, image)][:OPTIONS]

        def upright(image):
            return 0.6 < image["ratio"] < 0.75

        return {
            "clean": pick("Primary", lambda language, image: not language and upright(image)),
            "posters": pick("Primary", lambda language, image: language and upright(image)),
            "backdrops": pick("Backdrop", lambda language, _: not language),
            # Jellyfin only sends the library's language, English and those without one
            "titles": (pick("Logo", lambda language, _: language) + pick("Logo", lambda language, _: not language))[:OPTIONS],
        }

    def download(self, path, size):
        if not TMDB_FILE.fullmatch(path):
            raise ApiError(400, "That isn't one of TMDB's images")
        return open_url(self.opener, f"{self.images}/{size}{path}")[0]


def check_link(url):
    """Only the internet, so that a link can't be used to look around the network that this is on"""
    parts = urllib.parse.urlsplit(url)
    if parts.scheme not in ("http", "https") or not parts.hostname or parts.username is not None:
        raise ApiError(400, "Links start with http:// or https://")
    try:
        port = parts.port or (443 if parts.scheme == "https" else 80)
        addresses = {found[4][0] for found in socket.getaddrinfo(parts.hostname, port, type=socket.SOCK_STREAM)}
    except (OSError, ValueError) as ex:
        raise ApiError(400, "Can't find that website") from ex
    if not all(ipaddress.ip_address(address.partition("%")[0]).is_global for address in addresses):
        raise ApiError(400, "That link is to something on a private network. Upload the image instead")


class CheckedRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        check_link(newurl)
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def measure(data):
    """The type and size of a JPEG or PNG"""
    if data[:8] == b"\x89PNG\r\n\x1a\n" and data[12:16] == b"IHDR":
        width, height = struct.unpack(">II", data[16:24])
        return "png", width, height
    if data[:2] == b"\xff\xd8":
        at = 2
        while at + 9 < len(data) and data[at] == 0xFF:
            marker, length = data[at + 1], int.from_bytes(data[at + 2 : at + 4], "big")
            if marker == 0xFF:
                at += 1
                continue
            if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC):
                height, width = struct.unpack(">HH", data[at + 5 : at + 9])
                return "jpg", width, height
            at += 2 + length
    return None, 0, 0


def ids_of(item):
    return {k.lower(): str(v) for k, v in (item.get("ProviderIds") or {}).items() if v}


def key_of(kind, ids, fallback):
    """Stays the same if something is removed from Jellyfin and added again"""
    for provider in ("tmdb", "tvdb", "imdb"):
        if ids.get(provider):
            return f"{kind}-{provider}-{ids[provider]}"
    return f"{kind}-{fallback}"


def number(value, low, high):
    if type(value) not in (int, float) or not low <= value <= high:
        raise ApiError(400, "That position or size doesn't make sense")
    return round(value, 4)


class Art:
    def __init__(self, folder=None, tmdb=None, wanted=None):
        self.folder = Path(folder) / "art" if folder else None
        self.sized = Path(folder) / "art-sized" if folder else None
        self.file = Path(folder) / "art.json" if folder else None
        self.tmdb = tmdb or Tmdb()
        self.wanted = wanted
        self.lock = threading.RLock()
        self.wake = threading.Event()
        # What was found, and what someone chose instead, by key_of()
        self.found, self.chosen = {}, {}
        self.waiting = {}
        self.error = None
        # Goes up when the TV should ask again. Starts from the time so that it's new after a restart
        self.version = int(time.time())
        if self.file and self.file.exists():
            try:
                data = json.loads(self.file.read_text())
                self.found, self.chosen = dict(data["found"]), dict(data["chosen"])
            except (OSError, ValueError, KeyError, TypeError) as ex:
                # Keep it, since the choices in it took someone time
                print(f"Can't read {self.file}, so starting again and keeping it as art.json.broken: {ex!r}", flush=True)
                try:
                    os.replace(self.file, f"{self.file}.broken")
                except OSError:
                    pass

    # -- Files --

    def store(self):
        if not self.file:
            raise ApiError(501, "There's nowhere to keep it. Run the install script again")
        try:
            with self.lock:
                with tempfile.NamedTemporaryFile("w", dir=self.file.parent, delete=False) as temporary:
                    json.dump({"found": self.found, "chosen": self.chosen}, temporary)
                os.replace(temporary.name, self.file)
                self.version += 1
        except OSError as ex:
            print(f"Can't write {self.file}: {ex!r}", flush=True)
            raise ApiError(500, "Couldn't save it. The companion's log has the details") from ex

    def keep(self, data):
        """Save an image, named after what's in it"""
        if not self.folder:
            raise ApiError(501, "There's nowhere to keep it. Run the install script again")
        ending, width, height = measure(data)
        if not ending or not 0 < width <= 8000 or not 0 < height <= 8000 or len(data) > MAX_FILE:
            raise ApiError(400, "That isn't a JPEG or PNG that this can use")
        name = f"{hashlib.sha256(data).hexdigest()[:32]}.{ending}"
        try:
            self.folder.mkdir(exist_ok=True)
            path = self.folder / name
            if path.exists():
                os.utime(path)
            else:
                with tempfile.NamedTemporaryFile(dir=self.folder, delete=False) as temporary:
                    temporary.write(data)
                os.replace(temporary.name, path)
        except OSError as ex:
            print(f"Can't write to {self.folder}: {ex!r}", flush=True)
            raise ApiError(500, "Couldn't save the image. The companion's log has the details") from ex
        return {"file": name, "ratio": round(width / height, 4)}

    def read(self, name):
        try:
            return Raw((self.folder / name).read_bytes(), TYPES[name.rpartition(".")[2]], forever=True)
        except (OSError, TypeError) as ex:
            raise ApiError(404, "That image isn't here") from ex

    def read_sized(self, name, width):
        """A copy that's this wide, or less if the original is. Without Pillow it's the original"""
        if width not in sizes.WIDTHS:
            raise ApiError(404, "There aren't any of that size")
        if not sizes.AVAILABLE:
            return self.read(name)
        path = self.folder / name if self.folder else None
        if not path or not path.exists():
            raise ApiError(404, "That image isn't here")
        try:
            return Raw(sizes.get(self.sized, path, width), "image/webp", forever=True)
        except (OSError, ValueError, SyntaxError) as ex:
            print(f"Can't resize {name}: {ex!r}", flush=True)
            raise ApiError(404, "That image can't be resized") from ex

    def get_from_tmdb(self, path, kind):
        """The best version that this can use"""
        if kind in BEST:
            try:
                return self.keep(self.tmdb.download(path, BEST[kind]))
            except ApiError as ex:
                # Such as if it's enormous
                if ex.status != 400:
                    raise
        return self.keep(self.tmdb.download(path, USUAL[kind]))

    def tidy_up(self):
        """Delete images that nothing uses, other than recent ones that someone may be about to choose"""
        if not self.folder or not self.folder.exists():
            return
        with self.lock:
            used = {
                part["file"] for entry in (*self.found.values(), *self.chosen.values()) for part in entry.values() if isinstance(part, dict) and "file" in part
            }
        for path in self.folder.iterdir():
            try:
                if path.name not in used and time.time() - path.stat().st_mtime > KEEP_UNUSED:
                    path.unlink()
            except OSError as ex:
                print(f"Can't delete {path}: {ex!r}", flush=True)
        sizes.tidy_up(self.sized, self.folder)

    # -- Finding things by itself --

    def ask_for(self, key, jellyfin, identity, has_title):
        """Look for something later, unless that's been done"""
        found = self.found.get(key) or {}
        has_picture = found.get("picture") or time.time() - found.get("checked", 0) < (RECHECK_EMPTY if found.get("empty") else RECHECK)
        # From before this kept originals
        small = BEST and not found.get("best") and (found.get("picture") or found.get("title"))
        if not small and has_picture and (has_title or "title" in found or found.get("empty")):
            return
        if self.folder and key not in self.waiting:
            # Asks as whoever this was for, which is only kept in memory
            self.waiting[key] = (jellyfin, identity, has_title)
            self.wake.set()

    def look_for(self, key, jellyfin, identity, has_title):
        options = self.tmdb.options(jellyfin, identity)
        found = {"checked": int(time.time()), "picture": None}
        old = self.found.get(key) or {}
        if BEST:
            found["best"] = True
        if not any(options.values()):
            # Something is better than nothing, if there was something last time
            found = {**old, **found, "picture": old["picture"]} if old.get("picture") else {**found, "empty": True}
            with self.lock:
                self.found[key] = found
            return
        if options["clean"]:
            found["picture"] = self.get_from_tmdb(options["clean"][0]["path"], "picture")
        if not has_title:
            found["title"] = self.get_from_tmdb(options["titles"][0]["path"], "title") if options["titles"] else None
        with self.lock:
            self.found[key] = found

    def run(self):
        self.tidy_up()
        unsaved, saved = 0, time.monotonic()
        while True:
            with self.lock:
                key = next(iter(self.waiting), None)
                job = self.waiting.get(key)
                if key is None:
                    self.wake.clear()
            if unsaved and (key is None or time.monotonic() - saved > FLUSH):
                try:
                    self.store()
                except ApiError as ex:
                    self.error = ex.message
                unsaved, saved = 0, time.monotonic()
            if key is None:
                self.wake.wait()
                continue
            try:
                self.look_for(key, *job)
                self.error = None
                unsaved += 1
            except ApiError as ex:
                if ex.status in (401, 403):
                    # They've signed out, so leave it for the next person who's signed in
                    with self.lock:
                        self.waiting.pop(key, None)
                    continue
                if ex.status not in (400, 404):
                    # Not this one's fault, so try it again
                    self.error = ex.message
                    time.sleep(RETRY)
                    continue
                self.found[key] = {"checked": int(time.time()), "picture": None, "title": None}
                unsaved += 1
            except (KeyError, TypeError, ValueError, AttributeError) as ex:
                print(f"Unexpected answer about {key}: {ex!r}", flush=True)
                self.found[key] = {"checked": int(time.time()), "picture": None, "title": None}
                unsaved += 1
            with self.lock:
                self.waiting.pop(key, None)
            time.sleep(0.1)

    # -- What a person's library uses --

    def items(self, jellyfin):
        for item in self.wanted.person(jellyfin)["library"].items:
            kind = "show" if item["Type"] == "Series" else "film"
            identity = check_id(item["Id"])
            ids = ids_of(item)
            yield identity, key_of(kind, ids, identity), kind, "Logo" in (item.get("ImageTags") or {}), item

    def missing(self, jellyfin):
        """Sonarr's and Radarr's, by the ids that they have on the TV"""
        if self.wanted.person(jellyfin)["limited"] or not self.wanted.is_shown(jellyfin):
            return
        with self.wanted.lock:
            sources = [("show", s) for s in self.wanted.series.values()] + [("film", f) for f in self.wanted.films.values()]
        for kind, source in sources:
            if source.get("monitored") and not has_files(kind, source):
                ids = {p: str(source[f"{p}Id"]) for p in ("tmdb", "tvdb", "imdb") if source.get(f"{p}Id")}
                identity = stable_id(kind, source["id"])
                yield identity, key_of(kind, ids, identity)

    def entry(self, key):
        """What to use: p is the picture, t the title, and c lists which of those someone chose"""
        found, chosen = self.found.get(key) or {}, self.chosen.get(key) or {}
        picture, title = chosen.get("picture") or found.get("picture"), chosen.get("title") or found.get("title")
        result = {}
        if picture:
            result["p"] = picture
        if title:
            result["t"] = title
        if chosen:
            result["c"] = sorted(name[0] for name in chosen)
        return result

    def for_tv(self, jellyfin):
        # Before locking, since these can wait for Jellyfin
        items, missing = list(self.items(jellyfin)), list(self.missing(jellyfin))
        result = {}
        with self.lock:
            version = self.version
            for identity, key, _, has_title, _ in items:
                self.ask_for(key, jellyfin, identity, has_title)
                result[identity] = self.entry(key)
            for identity, key in missing:
                result[identity] = self.entry(key)
        return {"version": version, "sized": sizes.AVAILABLE, "items": {k: v for k, v in result.items() if v}}

    # -- The web page --

    def for_page(self, jellyfin):
        check_admin(jellyfin)
        items = list(self.items(jellyfin))
        with self.lock:
            found = []
            for identity, key, kind, has_title, item in items:
                self.ask_for(key, jellyfin, identity, has_title)
                entry = self.entry(key)
                found.append(
                    {
                        "id": identity,
                        "name": item["Name"],
                        "year": item.get("ProductionYear"),
                        "kind": kind,
                        "art": entry,
                        "looking": key in self.waiting,
                        "titled": has_title or "t" in entry,
                    }
                )
            waiting = len(self.waiting)
        return {"items": found, "waiting": waiting, "error": self.error}

    def find_item(self, jellyfin, wanted):
        check_admin(jellyfin)
        for identity, key, _, _, item in self.items(jellyfin):
            if identity == wanted:
                return key, item
        raise ApiError(404, "That isn't in your library")

    def one(self, jellyfin, _, identity):
        key, item = self.find_item(jellyfin, identity)
        options, problem = {"clean": [], "posters": [], "backdrops": [], "titles": []}, None
        try:
            options = self.tmdb.options(jellyfin, identity)
        except ApiError as ex:
            problem = ex.message
        mine = {}
        for name, image in (("poster", "Primary"), ("title", "Logo")):
            try:
                mine[name] = self.from_jellyfin(jellyfin, identity, image)
            except ApiError:
                mine[name] = None
        return {
            "id": identity,
            "name": item["Name"],
            "year": item.get("ProductionYear"),
            "art": self.entry(key),
            "found": {k: v for k, v in (self.found.get(key) or {}).items() if k in ("picture", "title")},
            "jellyfin": mine,
            "options": options,
            "problem": problem,
        }

    def from_jellyfin(self, jellyfin, identity, kind):
        # Jellyfin converts it if it was something else
        query = {"format": "Png", "maxWidth": 2000} if kind == "Logo" else {"format": "Jpg", "maxWidth": 2000, "quality": 95}
        return self.keep(jellyfin.download(f"/Items/{identity}/Images/{kind}", query)[0])

    def fetch(self, jellyfin, body):
        """Get one of TMDB's images, ready to be chosen"""
        check_admin(jellyfin)
        kind = body.get("kind")
        if kind not in USUAL:
            raise ApiError(400, "Say what it's for")
        return self.get_from_tmdb(str(body.get("path")), kind)

    def link(self, jellyfin, body):
        """The image at an address, for the page to convert and send back"""
        check_admin(jellyfin)
        url = str(body.get("url") or "").strip()
        check_link(url)
        # Without a proxy, which would look up the address for itself
        opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), CheckedRedirects)
        data, content_type = open_url(opener, url)
        if content_type not in LINK_TYPES:
            raise ApiError(400, "That link is to a page, not an image. Try right-clicking the image and copying its address")
        if len(data) > MAX_FILE:
            raise ApiError(400, "That image is too big")
        return Raw(data, content_type)

    def upload(self, jellyfin, body):
        check_admin(jellyfin)
        try:
            return self.keep(base64.b64decode(str(body.get("data")), validate=True))
        except binascii.Error as ex:
            raise ApiError(400, "That image didn't arrive in one piece") from ex

    def choose(self, jellyfin, body, identity):
        """Set the picture and the title, where nothing means to go back to finding it"""
        key, _ = self.find_item(jellyfin, identity)
        chosen = {}
        for name in ("picture", "title"):
            part = body.get(name)
            if part is None:
                continue
            if name == "title" and part.get("use") in ("words", "none"):
                chosen[name] = {"use": part["use"]}
            else:
                file = str(part.get("file"))
                if not FILE.fullmatch(file) or not self.folder or not (self.folder / file).exists():
                    raise ApiError(400, "Choose the image again")
                chosen[name] = {"file": file, "ratio": number(part.get("ratio"), 0.05, 50)}
            chosen[name].update(
                x=number(part.get("x", 0), -10, 10), y=number(part.get("y", 0), -10, 10), zoom=number(part.get("zoom", 1), 0.1, 10)
            )
        with self.lock:
            before = self.chosen.get(key)
            if chosen:
                self.chosen[key] = chosen
            else:
                self.chosen.pop(key, None)
            try:
                self.store()
            except ApiError:
                if before:
                    self.chosen[key] = before
                else:
                    self.chosen.pop(key, None)
                raise
        return self.entry(key)
