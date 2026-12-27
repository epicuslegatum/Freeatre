"""How cards look on the TV, which administrators can change from the web page"""

import json
import os
import re
import tempfile
import threading
import time
from pathlib import Path

from common import ApiError, Jellyfin, Raw, check_id

# Each control: name, label, default, then the lowest & highest number, or the choices, or nothing for a colour.
# The TV app has the same names and defaults, see CardLook.kt
CONTROLS = [
    ("Card", [
        ("columns", "Cards across", 8, 4, 14, ""),
        ("spacing", "Space between cards", 28, 4, 80, "px"),
        ("corners", "Corner roundness", 4, 0, 20, "%"),
        ("picture", "Picture", "clean", {"clean": "Text-free poster", "backdrop": "Backdrop", "poster": "Usual poster, no floating title"}),
    ]),
    ("Colours", [
        ("gradient", "Gradient", "picture", {"picture": "A colour from each picture", "same": "The same for all"}),
        ("background", "If it's the same for all", "#000000"),
        ("fadeStart", "Fade starts at", 40, 0, 95, "% down"),
        ("border", "Border", "#8a7320"),
        ("borderSelected", "Border when selected", "#e0bc34"),
        ("borderWidth", "Border thickness", 3, 0, 10, "px"),
        ("glow", "Glow when selected", 40, 0, 100, "%"),
        ("glowColour", "Glow colour", "picture", {"picture": "A colour from each picture", "border": "The same as the border"}),
    ]),
    ("Movement", [
        ("cardGrow", "Card grows by", 8, 0, 30, "%"),
        ("titleGrow", "Title grows by", 55, 0, 120, "%"),
        ("speed", "Time to grow", 170, 0, 600, "ms"),
        ("glowPulse", "Glow breathes by", 50, 0, 100, "%"),
    ]),
    ("Title", [
        ("titleSize", "Size", 75, 30, 110, "%"),
        ("titlePosition", "Position", 75, 20, 95, "% down"),
        ("titleShadow", "Shadow when selected", 85, 0, 100, "%"),
        ("titleFade", "Fade the ones beside it", 65, 0, 100, "%"),
    ]),
    ("Tags", [
        ("tagSize", "Size", 9, 4, 20, "%"),
        ("tagPosition", "Space above and below", 4, 0, 30, "%"),
        ("tagSpacing", "Space between", 5, 0, 30, "%"),
    ]),
    ("Missing and upcoming", [
        ("missing", "Visible", 20, 5, 100, "%"),
    ]),
    ("Mist behind every page", [
        ("mist", "Strength", 50, 0, 100, "%"),
        ("mistSpeed", "Speed", 50, 0, 100, "%"),
    ]),
]
FLAT = {control[0]: control for _, controls in CONTROLS for control in controls}
DEFAULT = {name: control[2] for name, control in FLAT.items()}
# Pictures are this tall, as a percentage of the card's width
PICTURE = 150
# How long the TV keeps looking out for more changes after one
CHANGING_SECONDS = 600
MAX_SAVED = 30
IMAGE_TYPES = {"image/jpeg", "image/png", "image/webp", "image/gif"}


def check_admin(jellyfin):
    if not (jellyfin.me().get("Policy") or {}).get("IsAdministrator"):
        raise ApiError(403, "Only Jellyfin administrators can change how it looks")


def shape(look):
    """With the card's height, which is the picture and just enough for the tags, where it's solid. The same as in look.js"""
    height = PICTURE + (look["tagSize"] * 12 + look["tagPosition"] * 20 + 5) // 10
    return {**look, "height": height, "fadeEnd": PICTURE * 100 // height}


def clean(look):
    """The whole look, checked and with anything that's left out as usual"""
    if not isinstance(look, dict) or not look.keys() <= FLAT.keys():
        raise ApiError(400, "That isn't a look this version knows")
    for name, value in look.items():
        _, label, default, *limits = FLAT[name]
        if not limits:
            good = isinstance(value, str) and re.fullmatch(r"#[0-9a-f]{6}", value)
        elif isinstance(limits[0], dict):
            good = isinstance(value, str) and value in limits[0]
        else:
            good = type(value) is int and limits[0] <= value <= limits[1]
        if not good:
            raise ApiError(400, f"{label} can't be {value!r}")
    return {**DEFAULT, **look}


class Looks:
    def __init__(self, folder=None):
        self.file = Path(folder) / "look.json" if folder else None
        self.lock = threading.Lock()
        self.changed = float("-inf")
        self.look, self.saved = dict(DEFAULT), {"8 across": dict(DEFAULT), "12 across": {**DEFAULT, "columns": 12, "spacing": 16}}
        if self.file and self.file.exists():
            try:
                data = json.loads(self.file.read_text())
                self.look = self.upgrade(data["look"])
                self.saved = {str(name): self.upgrade(look) for name, look in data["saved"].items()}
            except (OSError, ValueError, KeyError, TypeError, AttributeError) as ex:
                print(f"Can't read {self.file}, so using the usual look: {ex!r}", flush=True)

    @staticmethod
    def upgrade(look):
        """Keep what still makes sense from an older or newer version"""
        kept = {}
        for name, value in look.items():
            try:
                clean({name: value})
                kept[name] = value
            except ApiError:
                pass
        return {**DEFAULT, **kept}

    def store(self, look, saved):
        if not self.file:
            raise ApiError(501, "There's nowhere to keep it. Run the install script again")
        try:
            # So that it's never left half written
            with tempfile.NamedTemporaryFile("w", dir=self.file.parent, delete=False) as temporary:
                json.dump({"look": look, "saved": saved}, temporary)
            os.replace(temporary.name, self.file)
        except OSError as ex:
            print(f"Can't write {self.file}: {ex!r}", flush=True)
            raise ApiError(500, "Couldn't save it. The companion's log has the details") from ex
        self.look, self.saved = look, saved

    def for_tv(self, art_version):
        return {"look": shape(self.look), "art": art_version, "changing": time.monotonic() - self.changed < CHANGING_SECONDS}

    def for_page(self, jellyfin):
        check_admin(jellyfin)
        return {"look": self.look, "default": DEFAULT, "saved": self.saved, "controls": CONTROLS}

    def set_look(self, jellyfin, body):
        check_admin(jellyfin)
        look = clean(body.get("look"))
        with self.lock:
            self.store(look, self.saved)
            self.changed = time.monotonic()
        return {}

    def set_saved(self, jellyfin, body):
        """Keep a look under a name, or forget it if there's no look"""
        check_admin(jellyfin)
        name = str(body.get("name") or "").strip()[:40]
        if not name:
            raise ApiError(400, "Give it a name")
        with self.lock:
            saved = {k: v for k, v in self.saved.items() if k != name}
            if body.get("look") is not None:
                if len(saved) >= MAX_SAVED:
                    raise ApiError(400, "That's a lot of looks. Delete one first")
                saved[name] = clean(body["look"])
            self.store(self.look, saved)
            return {"saved": self.saved}

def examples(jellyfin, _):
    """A few things from Jellyfin to try a look on, that have all of their images"""
    items = jellyfin.items(
        recursive="true",
        includeItemTypes="Movie,Series",
        imageTypes="Primary,Backdrop,Logo",
        sortBy="Random",
        limit=42,
    )
    return [
        {
            "id": check_id(i["Id"]),
            "name": i["Name"],
            "year": i.get("ProductionYear"),
            "watched": (i.get("UserData") or {}).get("Played", False),
            "favourite": (i.get("UserData") or {}).get("IsFavorite", False),
            "left": (i.get("UserData") or {}).get("UnplayedItemCount") or 0,
        }
        for i in items
    ]


def image(jellyfin, _, item, kind):
    size = {"fillWidth": 500} if kind == "Logo" else {"fillWidth": 400, "fillHeight": 600}
    path, query = f"/Items/{item}/Images/{kind}", {**size, "quality": 90}
    try:
        data, content_type = jellyfin.download(path, query)
    except ApiError as ex:
        # It might be in a library that they don't have, which only administrators can work on
        if ex.status != 404 or not (jellyfin.me().get("Policy") or {}).get("IsAdministrator"):
            raise
        data, content_type = Jellyfin(jellyfin.url).download(path, query)
    if content_type not in IMAGE_TYPES:
        raise ApiError(502, "Jellyfin didn't send an image")
    return Raw(data, content_type)
