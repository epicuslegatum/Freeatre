"""Viewing, editing, importing and exporting watch orders"""

import json
import re
import unicodedata
import uuid
from datetime import datetime

from common import ApiError, check_id

PREFS_KEY = "watchOrders"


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
