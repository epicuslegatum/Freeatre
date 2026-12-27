"""What Sonarr and Radarr are looking for but don't have yet. Only reads from them, see grab.py for the rest."""

import hashlib
import json
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from collections import Counter
from datetime import datetime, timedelta, timezone

from common import ApiError, Jellyfin, check_id
from grab import Grabs
from lists import normalise

REFRESH = 15 * 60
RETRY = 60
LIBRARY_CACHE = 5 * 60
SOON_DAYS = 365
SOON_LIMIT = 40
# Kept with each person's Jellyfin settings, alongside their watch orders
PREF_KEY = "wanted"
NAMESPACE = uuid.UUID("5a3e0f0c-9a83-4d0c-8a53-0b7c3d1f7a11")


class Arr:
    """Sonarr or Radarr"""

    def __init__(self, name, url, key):
        self.name = name
        self.url = (url or "").rstrip("/")
        self.key = key or ""

    @property
    def configured(self):
        return bool(self.url and self.key)

    def get(self, path, **query):
        return self.send(path + ("?" + urllib.parse.urlencode(query) if query else ""))

    def post(self, path, body):
        return self.send(path, json.dumps(body).encode())

    def send(self, path, data=None):
        headers = {"X-Api-Key": self.key, "Accept": "application/json", "Content-Type": "application/json"}
        request = urllib.request.Request(f"{self.url}/api/v3/{path}", data=data, headers=headers)
        try:
            with Jellyfin.opener.open(request, timeout=60) as response:
                return json.loads(response.read())
        except urllib.error.HTTPError as ex:
            reason = "The API key is wrong" if ex.code in (401, 403) else f"It returned an error ({ex.code})"
            raise ApiError(502, reason) from ex
        except (urllib.error.URLError, OSError) as ex:
            raise ApiError(502, "Can't reach it") from ex
        except ValueError as ex:
            raise ApiError(502, "It didn't answer as expected. Check the address") from ex

    def queued(self, field):
        """The ids of everything downloading now"""
        records = self.get("queue", page=1, pageSize=1000)["records"]
        return {r[field] for r in records if r.get(field)}


def is_limited(policy):
    """Ratings can't be checked for things that aren't in Jellyfin, so leave them out for
    anyone whose account is limited, such as a child's"""
    return policy.get("MaxParentalRating") is not None or bool(policy.get("AllowedTags") or policy.get("BlockUnratedItems"))


class Cached:
    """Remembers results for a while"""

    def __init__(self, seconds):
        self.seconds = seconds
        self.values = {}
        self.lock = threading.Lock()

    def get(self, key, create):
        now = time.monotonic()
        with self.lock:
            self.values = {k: v for k, v in self.values.items() if v[0] > now}
            if key in self.values:
                return self.values[key][1]
        value = create()
        with self.lock:
            self.values[key] = (now + self.seconds, value)
        return value

    def forget(self, key):
        with self.lock:
            self.values.pop(key, None)

    def clear(self):
        with self.lock:
            self.values.clear()


# ---- Turning their items into ours ----


def parse_time(text):
    if not text:
        return None
    try:
        parsed = datetime.fromisoformat(text)
    except ValueError:
        return None
    return parsed if parsed.tzinfo else parsed.replace(tzinfo=timezone.utc)


def status(release, downloading, out_without_date=False):
    if downloading:
        return "downloading"
    if release is None:
        return "missing" if out_without_date else "unknown"
    return "upcoming" if release > datetime.now(timezone.utc) else "missing"


def image(item, kind):
    for found in item.get("images") or []:
        url = found.get("remoteUrl") or ""
        if found.get("coverType") == kind and url.startswith("https://"):
            # TMDB's originals are needlessly large for a TV
            return url.replace("/t/p/original/", "/t/p/w500/" if kind == "poster" else "/t/p/w1280/")
    return None


def stable_id(*parts):
    return uuid.uuid5(NAMESPACE, "/".join(str(p) for p in parts)).hex


def entry(kind, source_id, title, release, state, source, **extra):
    return {
        # For asking about it later, see grab.py
        "source": f"{kind}/{source_id}",
        "id": stable_id(kind, source_id),
        "kind": kind,
        "title": title,
        "year": source.get("year") or None,
        "overview": source.get("overview") or None,
        "poster": image(source, "poster"),
        "backdrop": image(source, "fanart"),
        "status": state,
        # The day where the server is, rather than in UTC
        "date": release.astimezone().date().isoformat() if release else None,
        **extra,
    }


def film_release(film):
    """When it can be had at home, so not the cinema date"""
    dates = [parse_time(film.get(k)) for k in ("digitalRelease", "physicalRelease")]
    return min((d for d in dates if d), default=None)


def film_entry(film, queue):
    release = film_release(film)
    state = status(release, film["id"] in queue, film.get("status") == "released")
    return entry("film", film["id"], film["title"], release, state, film)


def episode_entry(series, episode, queue, **extra):
    release = parse_time(episode.get("airDateUtc"))
    result = entry(
        "episode",
        episode["id"],
        episode.get("title") or "TBA",
        release,
        status(release, episode["id"] in queue),
        series,
        show=series["title"],
        season=episode["seasonNumber"],
        episode=episode["episodeNumber"],
        **extra,
    )
    result["overview"] = episode.get("overview") or None
    result["source"] = f"episode/{series['id']}/{episode['id']}"
    return result


def show_entry(series, series_queue):
    """A show with nothing downloaded yet"""
    first, following = parse_time(series.get("firstAired")), parse_time(series.get("nextAiring"))
    out = first is not None and first <= datetime.now(timezone.utc)
    release = first if out else (following or first)
    return entry("show", series["id"], series["title"], release, status(release, series["id"] in series_queue), series)


def file_count(series):
    return (series.get("statistics") or {}).get("episodeFileCount", 0)


def has_files(kind, source):
    return file_count(source) > 0 if kind == "show" else bool(source.get("hasFile"))


def folder(source):
    """The folder that a film's or show's own folder is in. Radarr doesn't always give rootFolderPath"""
    path = (source.get("path") or "").replace("\\", "/").rstrip("/")
    return path.rpartition("/")[0]


def folders_of(kind, library, sources):
    """The folders that a library is made from, going by which films or shows it has

    Needs most of what was downloaded to a folder, because one library can have its own copy of a
    few things from another. Folders with nothing downloaded can't be placed, so are left out.
    """
    downloaded, here = Counter(), Counter()
    for source in sources:
        if has_files(kind, source):
            downloaded[folder(source)] += 1
            here[folder(source)] += library.find(kind, source) is not None
    return {f for f, total in downloaded.items() if f and here[f] * 2 >= total}


# ---- Matching with Jellyfin ----


class Library:
    """Finds a person's Jellyfin items from Sonarr's and Radarr's"""

    def __init__(self, items):
        self.items = items
        self.by_key = {}
        for item in items:
            kind = "show" if item["Type"] == "Series" else "film"
            for provider, value in (item.get("ProviderIds") or {}).items():
                self.by_key[(kind, provider.lower(), str(value))] = item
            self.by_key[(kind, normalise(item["Name"]), item.get("ProductionYear"))] = item

    def find(self, kind, source):
        for provider in ("tvdb", "tmdb", "imdb"):
            value = source.get(f"{provider}Id")
            found = value and self.by_key.get((kind, provider, str(value)))
            if found:
                return found
        return self.by_key.get((kind, normalise(source["title"]), source.get("year")))


def sort_name(title):
    """Close to how Jellyfin sorts titles"""
    name = title.lower().strip()
    for article in ("the ", "a ", "an "):
        if name.startswith(article):
            name = name[len(article) :]
            break
    name = "".join(" " if c in ".+%" else c for c in name if c not in ",&-{}'")
    result, digits = "", ""
    for char in name + "\0":
        if char.isdigit():
            digits += char
            continue
        if digits:
            result += digits.zfill(10)
            digits = ""
        result += char
    return " ".join(result.rstrip("\0").split())


class Wanted:
    def __init__(self, sonarr, radarr):
        self.sonarr = sonarr
        self.radarr = radarr
        self.lock = threading.Lock()
        self.grabs = Grabs(self)
        self.series, self.episode_queue, self.series_queue, self.calendar = {}, set(), set(), []
        self.films, self.film_queue = {}, set()
        self.state = {"sonarr": {"ok": None, "error": None}, "radarr": {"ok": None, "error": None}}
        self.people = Cached(LIBRARY_CACHE)
        self.libraries = Cached(LIBRARY_CACHE)
        self.episodes = Cached(REFRESH)
        self.choices = Cached(LIBRARY_CACHE)

    # -- Keeping up to date --

    def run(self):
        while True:
            time.sleep(REFRESH if self.refresh() else RETRY)

    def refresh(self):
        """Whatever fails keeps what it had before"""
        good = True
        for name, arr, load in (("sonarr", self.sonarr, self.load_sonarr), ("radarr", self.radarr, self.load_radarr)):
            if not arr.configured:
                continue
            try:
                load()
                self.state[name] = {"ok": True, "error": None}
            except ApiError as ex:
                self.state[name] = {"ok": False, "error": ex.message}
                good = False
            except (KeyError, TypeError, ValueError, AttributeError) as ex:
                self.state[name] = {"ok": False, "error": f"Unexpected answer: {ex!r}"}
                good = False
        return good

    def load_sonarr(self):
        now = datetime.now(timezone.utc)
        series = {s["id"]: s for s in self.sonarr.get("series", includeSeasonImages="true")}
        calendar = self.sonarr.get(
            "calendar",
            start=now.strftime("%Y-%m-%dT%H:%M:%SZ"),
            end=(now + timedelta(days=SOON_DAYS)).strftime("%Y-%m-%dT%H:%M:%SZ"),
            unmonitored="false",
        )
        episodes, shows = self.sonarr.queued("episodeId"), self.sonarr.queued("seriesId")
        with self.lock:
            self.series, self.calendar = series, calendar
            self.episode_queue, self.series_queue = episodes, shows
        self.episodes.clear()

    def load_radarr(self):
        films = {f["id"]: f for f in self.radarr.get("movie")}
        queue = self.radarr.queued("movieId")
        with self.lock:
            self.films, self.film_queue = films, queue

    def now_downloading(self, kind, first, second):
        """So that lists say so without waiting for the next refresh"""
        with self.lock:
            known, new = {
                "film": (self.film_queue, first),
                "episode": (self.episode_queue, second),
            }.get(kind, (self.series_queue, first))
            if new in known:
                return
            known.add(new)
        self.libraries.clear()

    def status(self):
        return {
            name: {"configured": arr.configured, **self.state[name]}
            for name, arr in (("sonarr", self.sonarr), ("radarr", self.radarr))
        }

    # -- What one person can see --

    def person(self, jellyfin):
        """Their account and library. Asking Jellyfin also proves that they're signed in"""

        def load():
            me = jellyfin.me()
            if check_id(me["Id"]) != jellyfin.user:
                raise ApiError(401, "Sign in again")
            policy = me.get("Policy") or {}
            limited = is_limited(policy)
            items = jellyfin.items(
                recursive="true", includeItemTypes="Series,Movie", fields="ProviderIds", enableImageTypes="Logo,Primary,Backdrop", enableUserData="false"
            )
            return {"limited": limited, "library": Library(items)}

        key = hashlib.sha256(f"{jellyfin.user}/{jellyfin.token}".encode()).hexdigest()
        return self.people.get(key, load)

    def may_see(self, person, kind, source, folders):
        """Something downloaded but not in their Jellyfin is hidden from them, so don't give it away"""
        if person["library"].find(kind, source):
            return True
        return not has_files(kind, source) and not person["limited"] and folder(source) in folders

    def is_shown(self, jellyfin, user=None):
        """Whether someone wants to see any of this. Only use after checking that they're signed in"""
        user = user or jellyfin.user
        return self.choices.get(user, lambda: (jellyfin.freeatre_prefs(user).get("CustomPrefs") or {}).get(PREF_KEY) != "off")

    def get_choice(self, jellyfin, user):
        # Not from the cache, since Jellyfin checks whether they may ask about this person
        self.choices.forget(user)
        return {"shown": self.is_shown(jellyfin, user)}

    def set_choice(self, jellyfin, user, shown):
        prefs = jellyfin.freeatre_prefs(user)
        custom = {k: v for k, v in (prefs.get("CustomPrefs") or {}).items() if k != PREF_KEY}
        prefs["CustomPrefs"] = custom if shown else {**custom, PREF_KEY: "off"}
        jellyfin.save_freeatre_prefs(prefs, user)
        self.choices.forget(user)
        return {"shown": shown}

    def people_choices(self, jellyfin):
        """Everyone, for an administrator, or else just themselves"""
        me = jellyfin.me()
        users = jellyfin.call("GET", "/Users") if (me.get("Policy") or {}).get("IsAdministrator") else [me]
        return [
            {"id": check_id(u["Id"]), "name": u["Name"], **self.get_choice(jellyfin, check_id(u["Id"]))}
            for u in users
            if not (u.get("Policy") or {}).get("IsDisabled")
        ]

    def coming_soon(self, jellyfin):
        person = self.person(jellyfin)
        if not self.is_shown(jellyfin):
            return []
        found, seen = [], set()
        with self.lock:
            show_folders = folders_of("show", person["library"], self.series.values())
            film_folders = folders_of("film", person["library"], self.films.values())
            for episode in sorted(self.calendar, key=lambda e: e.get("airDateUtc") or "9"):
                series = self.series.get(episode["seriesId"])
                # Only the next episode of each show
                if not series or series["id"] in seen or episode.get("hasFile") or not series.get("monitored"):
                    continue
                if not self.may_see(person, "show", series, show_folders):
                    continue
                item = person["library"].find("show", series)
                new = episode_entry(series, episode, self.episode_queue, seriesId=item and check_id(item["Id"]))
                if new["status"] == "upcoming":
                    seen.add(series["id"])
                    found.append((parse_time(episode["airDateUtc"]), new))
            for film in self.films.values():
                if film.get("hasFile") or not film.get("monitored") or not self.may_see(person, "film", film, film_folders):
                    continue
                new = film_entry(film, self.film_queue)
                if new["status"] == "upcoming" and not person["library"].find("film", film):
                    found.append((film_release(film), new))
        return [new for _, new in sorted(found, key=lambda f: f[0])][:SOON_LIMIT]

    def library(self, jellyfin, library):
        person = self.person(jellyfin)
        if person["limited"] or not self.is_shown(jellyfin):
            return []
        key = f"{jellyfin.user}/{jellyfin.token}/{library}"
        return self.libraries.get(hashlib.sha256(key.encode()).hexdigest(), lambda: self.load_library(jellyfin, person, library))

    def load_library(self, jellyfin, person, library):
        details = jellyfin.call("GET", f"/Items/{library}", {"userId": jellyfin.user})
        kind = {"tvshows": "show", "movies": "film"}.get(details.get("CollectionType"))
        if not kind:
            return []
        items = jellyfin.items(
            parentId=library,
            recursive="true",
            includeItemTypes="Series" if kind == "show" else "Movie",
            fields="ProviderIds,SortName",
            enableImages="false",
            enableUserData="false",
        )
        here = Library(items)
        names = [i.get("SortName") or sort_name(i["Name"]) for i in items]
        with self.lock:
            sources = list((self.series if kind == "show" else self.films).values())
            queue = self.series_queue if kind == "show" else self.film_queue
        folders = folders_of(kind, here, sources)
        found = []
        for source in sources:
            if has_files(kind, source) or not source.get("monitored") or person["library"].find(kind, source):
                continue
            if folder(source) not in folders:
                continue
            name = sort_name(source["title"])
            new = show_entry(source, queue) if kind == "show" else film_entry(source, queue)
            new["before"] = sum(n.lower() < name for n in names)
            found.append((name, new))
        return [new for _, new in sorted(found, key=lambda f: (f[1]["before"], f[0]))]

    def show(self, jellyfin, item):
        """Missing and upcoming episodes for a show in Jellyfin, by season"""
        self.person(jellyfin)
        if not self.is_shown(jellyfin):
            return []
        details = jellyfin.call("GET", f"/Items/{item}", {"userId": jellyfin.user})
        if details.get("Type") != "Series":
            return []
        this = Library([details])
        with self.lock:
            series = next((s for s in self.series.values() if s.get("monitored") and this.find("show", s)), None)
            queue = self.episode_queue
        if not series:
            return []
        episodes = self.episodes.get(series["id"], lambda: self.sonarr.get("episode", seriesId=series["id"]))
        by_season = {}
        for episode in sorted(episodes, key=lambda e: (e["seasonNumber"], e["episodeNumber"])):
            if episode.get("monitored") and not episode.get("hasFile"):
                by_season.setdefault(episode["seasonNumber"], []).append(episode)
        if not by_season:
            return []
        seasons = jellyfin.call("GET", f"/Shows/{item}/Seasons", {"userId": jellyfin.user, "isMissing": "false"})["Items"]
        seasons = [s for s in seasons if s.get("LocationType") != "Virtual"]
        return [self.season(jellyfin, item, series, number, wanted, seasons, queue) for number, wanted in by_season.items()]

    def season(self, jellyfin, item, series, number, wanted, seasons, queue):
        existing = next((s for s in seasons if s.get("IndexNumber") == number), None)
        owned = []
        if existing:
            # The same request as the TV app makes, so that the positions match
            query = {"userId": jellyfin.user, "seasonId": existing["Id"], "sortBy": "IndexNumber", "isMissing": "false"}
            owned = jellyfin.call("GET", f"/Shows/{item}/Episodes", query)["Items"]
        numbers = {e.get("IndexNumber") for e in owned if e.get("ParentIndexNumber") == number}
        found = []
        for episode in wanted:
            if episode["episodeNumber"] in numbers:
                continue
            later = (
                i
                for i, e in enumerate(owned)
                if e.get("ParentIndexNumber") == number and (e.get("IndexNumber") or 0) > episode["episodeNumber"]
            )
            found.append(episode_entry(series, episode, queue, seriesId=item, before=next(later, len(owned))))
        result = {"season": number, "existing": existing is not None, "episodes": found}
        if not existing and found:
            # Downloading or already out matters more than when the last episode airs
            first = found[0]
            source = next((s for s in series.get("seasons") or [] if s["seasonNumber"] == number), {})
            result["card"] = {
                **first,
                "id": stable_id("season", series["id"], number),
                "source": f"season/{series['id']}/{number}",
                "kind": "season",
                "title": f"Season {number}" if number else "Specials",
                "overview": series.get("overview") or None,
                "poster": image(source, "poster") or first["poster"],
                "episode": None,
                "before": sum((s.get("IndexNumber") or 0) < number for s in seasons),
            }
        return result
