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

import colours
import sizes
from common import VERSION, ApiError, Jellyfin, Raw, check_id
from look import check_admin
from wanted import LIBRARY_CACHE, Cached, has_files, is_limited, stable_id

FILE = re.compile(r"[0-9a-f]{32}\.(jpg|png)")
TMDB_FILE = re.compile(r"/[A-Za-z0-9]+\.(jpg|png)")
TMDB_URL = re.compile(r"https://image\.tmdb\.org/t/p/[a-z0-9_]+(/[A-Za-z0-9]+\.(?:jpg|png))")
TYPES = {"jpg": "image/jpeg", "png": "image/png"}
# Look again for things that had nothing
RECHECK = 30 * 24 * 3600
# Sooner if there was nothing at all, since that can mean something went wrong
RECHECK_EMPTY = 24 * 3600
# Libraries that can have films and shows in them. Mixed ones have no type
LIBRARY_TYPES = {"movies", "tvshows", "mixed", "", None}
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


def can_see(policy, library):
    return bool(policy.get("EnableAllFolders")) or library in {check_id(folder) for folder in policy.get("EnabledFolders") or []}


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
        # The colour that goes with each picture, by file
        self.colours = {}
        # Which libraries each administrator wants to see on the web page, if not just their own
        self.shown = {}
        # Whoever's TV has asked for these, only kept in memory. Jellyfin won't look for images of
        # something on behalf of an administrator who doesn't have its library, so see asker()
        self.people = {}
        self.others = Cached(LIBRARY_CACHE)
        self.waiting = {}
        self.error = None
        # Goes up when the TV should ask again. Starts from the time so that it's new after a restart
        self.version = int(time.time())
        if self.file and self.file.exists():
            try:
                data = json.loads(self.file.read_text())
                self.found, self.chosen = dict(data["found"]), dict(data["chosen"])
                self.colours, self.shown = dict(data.get("colours") or {}), dict(data.get("shown") or {})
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
                    json.dump({"found": self.found, "chosen": self.chosen, "colours": self.colours, "shown": self.shown}, temporary)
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

    def coloured(self, image):
        """A picture with its colour. It's only worked out once"""
        name = image["file"]
        if name not in self.colours and self.folder:
            self.colours[name] = colours.of_file(self.folder / name)
        colour = self.colours.get(name)
        return {**image, "colour": colour} if colour else image

    def find_colours(self):
        """For pictures from before this did that"""
        with self.lock:
            pictures = [entry["picture"] for entry in (*self.found.values(), *self.chosen.values()) if entry.get("picture")]
        new = [picture for picture in pictures if picture["file"] not in self.colours]
        for picture in new:
            self.coloured(picture)
        if new:
            try:
                self.store()
            except ApiError as ex:
                self.error = ex.message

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
            self.colours = {name: colour for name, colour in self.colours.items() if name in used}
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
            self.coloured(found["picture"])
        if not has_title:
            found["title"] = self.get_from_tmdb(options["titles"][0]["path"], "title") if options["titles"] else None
        with self.lock:
            self.found[key] = found

    def run(self):
        self.tidy_up()
        self.find_colours()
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
        yield from self.keyed(self.wanted.person(jellyfin)["library"].items)

    @staticmethod
    def keyed(items):
        for item in items:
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

    def entry(self, key, item=None):
        """What to use: p is the picture, t the title, and c lists which of those someone chose.
        g has colours for Jellyfin's own images, in case those are used instead"""
        found, chosen = self.found.get(key) or {}, self.chosen.get(key) or {}
        picture, title = chosen.get("picture") or found.get("picture"), chosen.get("title") or found.get("title")
        result = {}
        if picture:
            colour = self.colours.get(picture["file"])
            result["p"] = {**picture, "colour": colour} if colour else picture
        if title:
            result["t"] = title
        if chosen:
            result["c"] = sorted(name[0] for name in chosen)
        own = colours.of_item(item) if item and "p" not in (result.get("c") or ()) else None
        if own:
            result["g"] = own
        return result

    def for_tv(self, jellyfin):
        # Before locking, since these can wait for Jellyfin
        items, missing = list(self.items(jellyfin)), list(self.missing(jellyfin))
        result = {}
        with self.lock:
            self.people[jellyfin.user] = jellyfin
            version = self.version
            for identity, key, _, has_title, item in items:
                self.ask_for(key, jellyfin, identity, has_title)
                result[identity] = self.entry(key, item)
            for identity, key in missing:
                result[identity] = self.entry(key)
        return {"version": version, "sized": sizes.AVAILABLE, "items": {k: v for k, v in result.items() if v}}

    # -- The web page --

    def libraries(self, jellyfin):
        """Everyone's libraries of films and shows, with who can see each one"""
        me = jellyfin.user

        def load():
            people = [u for u in jellyfin.call("GET", "/Users") if not (u.get("Policy") or {}).get("IsDisabled")]
            result = []
            for folder in jellyfin.call("GET", "/Library/VirtualFolders"):
                if folder.get("CollectionType") not in LIBRARY_TYPES or not folder.get("ItemId"):
                    continue
                identity = check_id(folder["ItemId"])
                able = [u for u in people if can_see(u.get("Policy") or {}, identity)]
                # Someone without limits sees all of it, otherwise put together what each of them can see
                free = [u for u in able if not is_limited(u.get("Policy") or {}) and not u["Policy"].get("BlockedTags")]
                viewers = {check_id(u["Id"]): u["Name"] for u in (free[:1] or able)}
                mine = any(check_id(u["Id"]) == me for u in able)
                result.append({"id": identity, "name": folder["Name"], "mine": mine, "viewers": viewers, "people": [u["Name"] for u in able]})
            return result

        return self.others.get(f"libraries/{self.secret(jellyfin)}", load)

    @staticmethod
    def secret(jellyfin):
        return hashlib.sha256(f"{jellyfin.user}/{jellyfin.token}".encode()).hexdigest()

    def chosen_libraries(self, jellyfin):
        """Those to show on the page, or None for just what's on their own account"""
        chosen = self.shown.get(jellyfin.user)
        return None if chosen is None else [library for library in self.libraries(jellyfin) if library["id"] in chosen]

    def set_libraries(self, jellyfin, body):
        check_admin(jellyfin)
        wanted, known = body.get("libraries"), self.libraries(jellyfin)
        if not isinstance(wanted, list) or not {library["id"] for library in known}.issuperset(map(str, wanted)):
            raise ApiError(400, "One of those libraries isn't there any more. Reload the page")
        with self.lock:
            before = self.shown
            shown = {k: v for k, v in before.items() if k != jellyfin.user}
            if set(wanted) != {library["id"] for library in known if library["mine"]}:
                shown[jellyfin.user] = wanted
            self.shown = shown
            try:
                self.store()
            except ApiError:
                self.shown = before
                raise
        return {}

    def page_items(self, jellyfin):
        """Like items(), but for the libraries they want on the page, with who has each one if they don't themselves"""
        libraries = self.chosen_libraries(jellyfin)
        if libraries is None:
            for found in self.items(jellyfin):
                yield *found, None
            return
        seen = set()
        # Their own first, since those can do more
        for library in sorted(libraries, key=lambda library: not library["mine"]):
            for viewer in [jellyfin.user] if library["mine"] else library["viewers"]:
                items = self.others.get(
                    f"items/{self.secret(jellyfin)}/{library['id']}/{viewer}",
                    lambda viewer=viewer, library=library: jellyfin.items(
                        userId=viewer,
                        parentId=library["id"],
                        recursive="true",
                        includeItemTypes="Series,Movie",
                        fields="ProviderIds",
                        enableImageTypes="Logo,Primary,Backdrop",
                        enableUserData="false",
                    ),
                )
                for found in self.keyed(items):
                    if found[0] not in seen:
                        seen.add(found[0])
                        yield *found, None if library["mine"] else library

    def asker(self, jellyfin, library):
        """Who can have Jellyfin look for images of something: them, or else someone who has it and has used it lately"""
        if library is None:
            return jellyfin
        return next((self.people[user] for user in library["viewers"] if user in self.people), None)

    def for_page(self, jellyfin):
        check_admin(jellyfin)
        items = list(self.page_items(jellyfin))
        on = self.shown.get(jellyfin.user)
        libraries = [
            {"id": v["id"], "name": v["name"], "mine": v["mine"], "people": v["people"], "on": v["mine"] if on is None else v["id"] in on}
            for v in self.libraries(jellyfin)
            if v["people"]
        ]
        with self.lock:
            found = []
            for identity, key, kind, has_title, item, library in items:
                asker = self.asker(jellyfin, library)
                if asker:
                    self.ask_for(key, asker, identity, has_title)
                entry = self.entry(key, item)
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
        return {"items": found, "waiting": waiting, "error": self.error, "libraries": libraries}

    def find_item(self, jellyfin, wanted):
        check_admin(jellyfin)
        for identity, key, _, _, item, library in self.page_items(jellyfin):
            if identity == wanted:
                return key, item, library
        raise ApiError(404, "That isn't in the libraries that you've chosen to show")

    def one(self, jellyfin, _, identity):
        key, item, library = self.find_item(jellyfin, identity)
        options, problem = {"clean": [], "posters": [], "backdrops": [], "titles": []}, None
        asker = self.asker(jellyfin, library)
        try:
            if asker:
                options = self.tmdb.options(asker, identity)
        except ApiError as ex:
            problem = ex.message
            if ex.status == 401 and library:
                # They've signed out since
                self.people.pop(asker.user, None)
                asker = None
        if not asker:
            names = " or ".join(library["people"][:3])
            problem = f"To see images to pick from, open Crow's Nest on the TV as {names} first. Uploading and links work now"
        # Jellyfin's own images don't need an account, and it would refuse this one if it doesn't have the library
        owner = jellyfin if library is None else Jellyfin(jellyfin.url)
        mine = {}
        for name, image in (("poster", "Primary"), ("title", "Logo")):
            try:
                mine[name] = self.from_jellyfin(owner, identity, image)
            except ApiError:
                mine[name] = None
        return {
            "id": identity,
            "name": item["Name"],
            "year": item.get("ProductionYear"),
            "art": self.entry(key, item),
            "found": {k: self.coloured(v) if v and k == "picture" else v for k, v in (self.found.get(key) or {}).items() if k in ("picture", "title")},
            "jellyfin": mine,
            "options": options,
            "problem": problem,
        }

    def from_jellyfin(self, jellyfin, identity, kind):
        # Jellyfin converts it if it was something else
        query = {"format": "Png", "maxWidth": 2000} if kind == "Logo" else {"format": "Jpg", "maxWidth": 2000, "quality": 95}
        image = self.keep(jellyfin.download(f"/Items/{identity}/Images/{kind}", query)[0])
        return image if kind == "Logo" else self.coloured(image)

    def fetch(self, jellyfin, body):
        """Get one of TMDB's images, ready to be chosen"""
        check_admin(jellyfin)
        kind = body.get("kind")
        if kind not in USUAL:
            raise ApiError(400, "Say what it's for")
        image = self.get_from_tmdb(str(body.get("path")), kind)
        return image if kind == "title" else self.coloured(image)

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
            return self.coloured(self.keep(base64.b64decode(str(body.get("data")), validate=True)))
        except binascii.Error as ex:
            raise ApiError(400, "That image didn't arrive in one piece") from ex

    def choose(self, jellyfin, body, identity):
        """Set the picture and the title, where nothing means to go back to finding it"""
        key, item, _ = self.find_item(jellyfin, identity)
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
                if name == "picture":
                    self.coloured(chosen[name])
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
        return self.entry(key, item)
