"""Asking Sonarr and Radarr to look for something now, and following what happens to it.

This is the only thing here that changes anything in them. It's the same as pressing their automatic
search buttons, so they choose what to download by their own rules.
"""

import re
import threading
import time

from common import ApiError

# A search has no more to say after this long, whatever it was doing
FORGET = 6 * 3600
# The download can take a moment to be listed after it's sent
STARTING = 120
SOURCE = re.compile(r"(film|show)/(\d{1,9})|(season|episode)/(\d{1,9})/(\d{1,9})")
GRABBED = re.compile(r"(\d+) reports? downloaded", re.IGNORECASE)
TIME_LEFT = re.compile(r"(?:(\d+)\.)?(\d+):(\d+):(\d+)")


def seconds_left(text):
    found = TIME_LEFT.match(text or "")
    if not found:
        return None
    days, hours, minutes, seconds = (int(n or 0) for n in found.groups())
    return ((days * 24 + hours) * 60 + minutes) * 60 + seconds


class Grabs:
    def __init__(self, wanted):
        self.wanted = wanted
        self.lock = threading.Lock()
        # By source: the search's id, when it was asked for, and when it ended with something
        self.jobs = {}

    # -- What it's about --

    def find(self, source):
        """Which of them has it, and its kind and ids"""
        found = SOURCE.fullmatch(source)
        if not found:
            raise ApiError(400, "That isn't something that can be looked for")
        kind, first, second = (found[1], int(found[2]), None) if found[1] else (found[3], int(found[4]), int(found[5]))
        items = self.wanted.films if kind == "film" else self.wanted.series
        if first not in items:
            raise ApiError(404, "That isn't in Sonarr or Radarr any more")
        return self.wanted.radarr if kind == "film" else self.wanted.sonarr, kind, first, second

    def command(self, kind, first, second):
        return {
            "film": {"name": "MoviesSearch", "movieIds": [first]},
            "show": {"name": "SeriesSearch", "seriesId": first},
            "season": {"name": "SeasonSearch", "seriesId": first, "seasonNumber": second},
            "episode": {"name": "EpisodeSearch", "episodeIds": [second]},
        }[kind]

    def downloads(self, arr, kind, first, second):
        """What's in the queue for it, without repeats for each episode in one download"""
        records = arr.get("queue/details", **{"movieId" if kind == "film" else "seriesId": first})
        if kind == "season":
            records = [r for r in records if r.get("seasonNumber") == second]
        elif kind == "episode":
            records = [r for r in records if r.get("episodeId") == second]
        return list({r.get("downloadId") or f"#{r.get('id')}": r for r in records}.values())

    def has_file(self, arr, kind, first, second):
        """Only for one film or episode, since the rest can be partly there"""
        if kind == "film":
            return bool(arr.get(f"movie/{first}").get("hasFile"))
        return kind == "episode" and bool(arr.get(f"episode/{second}").get("hasFile"))

    # -- Asking --

    def may(self, jellyfin):
        return bool((jellyfin.me().get("Policy") or {}).get("IsAdministrator"))

    def start(self, jellyfin, source):
        if not self.may(jellyfin):
            raise ApiError(403, "Only Jellyfin administrators can download things")
        arr, *what = self.find(source)
        now = self.state(arr, source, *what)
        if now["state"] in ("idle", "nothing", "failed"):
            command = arr.post("command", self.command(*what))
            with self.lock:
                self.jobs[source] = {"command": command["id"], "asked": time.time(), "grabbed": None}
            now = {"state": "searching"}
        return {"allowed": True, **now}

    def look(self, jellyfin, source):
        arr, *what = self.find(source)
        # Not worth asking about if there's nothing that they can do. Lists already say if it's downloading
        if not self.may(jellyfin):
            return {"allowed": False, "state": "idle"}
        return {"allowed": True, **self.state(arr, source, *what)}

    # -- How it's going --

    def state(self, arr, source, *what):
        downloads = self.downloads(arr, *what)
        if downloads:
            self.wanted.now_downloading(*what)
            return self.progress(downloads)
        if self.has_file(arr, *what):
            self.forget(source)
            return {"state": "done"}
        with self.lock:
            self.jobs = {k: v for k, v in self.jobs.items() if time.time() - v["asked"] < FORGET}
            job = self.jobs.get(source)
        if not job:
            return {"state": "idle"}
        if job["grabbed"]:
            # It was listed or about to be, so if it still isn't then it was removed or failed
            return {"state": "starting"} if time.time() - job["grabbed"] < STARTING else self.idle(source)
        try:
            command = arr.get(f"command/{job['command']}")
        except ApiError:
            # They forget old ones
            return self.idle(source)
        status = str(command.get("status")).lower()
        if status in ("queued", "started"):
            return {"state": "searching"}
        if status != "completed":
            return {"state": "failed"}
        grabbed = GRABBED.search(command.get("message") or "")
        if grabbed and int(grabbed[1]) > 0:
            job["grabbed"] = time.time()
            return {"state": "starting"}
        return {"state": "nothing"}

    def forget(self, source):
        with self.lock:
            self.jobs.pop(source, None)

    def idle(self, source):
        self.forget(source)
        return {"state": "idle"}

    @staticmethod
    def progress(downloads):
        size, left = (sum(d.get(name) or 0 for d in downloads) for name in ("size", "sizeleft"))
        result = {"state": "downloading"}
        if size > 0:
            result["percent"] = max(0, min(100, int((size - left) * 100 / size)))
        times = [t for t in (seconds_left(d.get("timeleft")) for d in downloads) if t]
        if times and left > 0:
            result["minutes"] = max(1, round(max(times) / 60))
        states = {str(d.get("trackedDownloadState")).lower() for d in downloads}
        if any(str(d.get("trackedDownloadStatus")).lower() in ("warning", "error") for d in downloads):
            result["state"] = "stuck"
        elif states <= {"importpending", "importing", "imported"}:
            result["state"] = "importing"
        return result
