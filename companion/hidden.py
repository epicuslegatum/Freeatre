"""Films, shows and collections that people don't want to see in Freeatre.

Kept as tags in Jellyfin, "hidden" for everyone or "hidden-<name>" for one person, so that they can
also be added there. Only administrators can change tags, and this has no sign-in of its own, so
changes made by anyone else are written the next time an administrator uses Freeatre. This keeps its
own record as well, so they work straight away and survive Jellyfin replacing an item's details.
"""

import hashlib
import hmac
import json
import os
import re
import secrets
import threading
import time
from pathlib import Path

from art import ids_of, key_of
from common import ApiError, check_id
from wanted import Cached

KINDS = "Movie,Series,BoxSet"
EVERYONE = "everyone"
TAG = "hidden"
# How soon tags that were added in Jellyfin are noticed
CACHE = 3 * 60
# The TV app's arrow keys and numbers
PIN = re.compile(r"[0-9UDLR]{4,12}")
TRIES = 5
LOCK_SECONDS = 60
# Only what saving an item in Jellyfin would otherwise blank. It leaves anything else alone
KEEP = (
    "Id Name Type ForcedSortName OriginalTitle OriginalLanguage CriticRating CommunityRating IndexNumber ParentIndexNumber "
    "Overview EndDate PremiereDate ProductionYear OfficialRating CustomRating PreferredMetadataCountryCode "
    "PreferredMetadataLanguage DisplayOrder AspectRatio LockData RunTimeTicks Video3DFormat Status"
).split()


def digest(pin, salt):
    return hashlib.scrypt(pin.encode(), salt=bytes.fromhex(salt), n=2**14, r=8, p=1).hex()


class Hidden:
    def __init__(self, folder=None):
        self.file = Path(folder, "hidden.json") if folder else None
        # Never held while asking Jellyfin for something
        self.lock = threading.RLock()
        self.pin, self.broken = None, False
        # key: {"name", "kind", "who": [EVERYONE or a user's id]}
        self.items = {}
        # key: who no longer wants it hidden, until the tag has gone
        self.undo = {}
        # User id: name, for their tag
        self.names = {}
        self.wrong, self.locked_until = 0, 0
        self.libraries = Cached(CACHE)
        self.waiting, self.wake = {}, threading.Event()
        if self.file and self.file.exists():
            try:
                saved = json.loads(self.file.read_text())
                self.pin, self.items = saved["pin"], dict(saved["items"])
                self.undo, self.names = dict(saved["undo"]), dict(saved["names"])
            except (OSError, ValueError, KeyError, TypeError) as ex:
                # Starting again would show everything that was hidden, so TVs keep what they last had
                print(f"Can't read {self.file}: {ex!r}. Fix or delete it, then restart this", flush=True)
                self.broken = True

    def save(self):
        if not self.file:
            return
        temporary = self.file.with_suffix(".tmp")
        try:
            descriptor = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(descriptor, "w") as file:
                json.dump({"pin": self.pin, "items": self.items, "undo": self.undo, "names": self.names}, file)
            temporary.replace(self.file)
        except OSError as ex:
            raise ApiError(500, "The companion couldn't save that. Its log has the details") from ex

    # -- Who's asking --

    def person(self, jellyfin):
        """Asking Jellyfin also proves that they're signed in"""
        if self.broken:
            raise ApiError(500, "The companion can't read what's hidden. Its log has the details")
        me = jellyfin.me()
        if check_id(me["Id"]) != jellyfin.user:
            raise ApiError(401, "Sign in again")
        self.learn_names([me])
        return bool((me.get("Policy") or {}).get("IsAdministrator"))

    def learn_names(self, users):
        with self.lock:
            new = {check_id(u["Id"]): u["Name"] for u in users}
            if not new.items() <= self.names.items():
                self.names.update(new)
                self.save()

    def tag(self, who):
        """None if their name isn't known yet"""
        if who == EVERYONE:
            return TAG
        name = self.names.get(who)
        return f"{TAG}-{name.strip().lower()}" if name else None

    # -- What's hidden --

    def library(self, jellyfin):
        def load():
            items = jellyfin.items(
                recursive="true",
                includeItemTypes=KINDS,
                fields="Tags,ProviderIds",
                enableImages="false",
                enableUserData="false",
                # Otherwise films that are in a collection might be left out
                collapseBoxSetItems="false",
            )
            return [
                {
                    "id": check_id(i["Id"]),
                    "name": i["Name"],
                    "kind": i["Type"],
                    "key": key_of(i["Type"], ids_of(i), check_id(i["Id"])),
                    "tags": {t.strip().lower() for t in i.get("Tags") or []},
                }
                for i in items
            ]

        return self.libraries.get(jellyfin.user, load)

    def is_wanted(self, key, tags, who):
        """Whether it should be hidden from who, or for everyone"""
        return who not in self.undo.get(key, []) and (who in self.items.get(key, {}).get("who", []) or self.tag(who) in tags)

    def look(self, jellyfin, users):
        """What's hidden from any of these, adding new tags to the record and dropping finished changes"""
        library, found, changed = self.library(jellyfin), [], False
        with self.lock:
            for item in library:
                key, tags = item["key"], item["tags"]
                gone = [who for who in users if who in self.undo.get(key, []) and self.tag(who) not in tags]
                for who in gone:
                    self.undo[key].remove(who)
                    changed = True
                if key in self.undo and not self.undo[key]:
                    del self.undo[key]
                who = [w for w in users if self.is_wanted(key, tags, w)]
                if not who:
                    continue
                found.append({**item, "who": who})
                record = self.items.setdefault(key, {"name": item["name"], "kind": item["kind"], "who": []})
                new = [w for w in who if w not in record["who"]]
                if new:
                    record["who"] += new
                    changed = True
            if changed:
                self.save()
        return found

    def for_person(self, jellyfin):
        admin = self.person(jellyfin)
        found = self.look(jellyfin, [EVERYONE, jellyfin.user])
        if admin:
            self.ask_to_write(jellyfin)
        return admin, found

    def for_tv(self, jellyfin):
        admin, found = self.for_person(jellyfin)
        return {"items": {i["id"]: i["kind"] for i in found}, "pin": self.pin is not None, "admin": admin}

    def ids(self, jellyfin):
        """For leaving things out of other answers. They have already been checked"""
        return set() if self.broken else {i["id"] for i in self.look(jellyfin, [EVERYONE, jellyfin.user])}

    # -- The PIN --

    def check_pin(self, pin):
        with self.lock:
            if not self.pin:
                raise ApiError(409, "No PIN has been set yet")
            wait = self.locked_until - time.monotonic()
            if wait > 0:
                raise ApiError(429, f"Too many wrong PINs. Try again in {int(wait) + 1} seconds")
            if isinstance(pin, str) and hmac.compare_digest(digest(pin, self.pin["salt"]), self.pin["hash"]):
                self.wrong = 0
                return
            self.wrong += 1
            if self.wrong >= TRIES:
                self.wrong, self.locked_until = 0, time.monotonic() + LOCK_SECONDS
        raise ApiError(403, "Wrong PIN")

    def set_pin(self, jellyfin, body):
        if not self.person(jellyfin):
            raise ApiError(403, "Only Jellyfin administrators can set the PIN")
        pin = body.get("pin")
        if not isinstance(pin, str) or not PIN.fullmatch(pin):
            raise ApiError(400, "Use 4 to 12 numbers")
        with self.lock:
            # The TV app only ever sets the first one, so that nobody can change it from the sofa
            if self.pin and not body.get("replace"):
                raise ApiError(409, "There's already a PIN. Change it on the companion's web page")
            salt = secrets.token_hex(16)
            self.pin = {"salt": salt, "hash": digest(pin, salt)}
            self.wrong, self.locked_until = 0, 0
            self.save()
        return {}

    # -- Changing it --

    def find(self, jellyfin, identity):
        item = jellyfin.call("GET", f"/Items/{identity}", {"userId": jellyfin.user})
        if item["Type"] not in KINDS.split(","):
            raise ApiError(400, "Only films, shows and collections can be hidden")
        return key_of(item["Type"], ids_of(item), identity), item

    def hide(self, jellyfin, body):
        admin = self.person(jellyfin)
        who = EVERYONE if body.get("everyone") else jellyfin.user
        if who == EVERYONE:
            self.check_pin(body.get("pin"))
        key, item = self.find(jellyfin, check_id(body.get("id")))
        with self.lock:
            record = self.items.setdefault(key, {"name": item["Name"], "kind": item["Type"], "who": []})
            if who not in record["who"]:
                record["who"].append(who)
            self.forget_undo(key, [who])
            self.save()
        if admin:
            self.ask_to_write(jellyfin)
        return {}

    def show(self, jellyfin, body):
        """Stop hiding something from this person, which means everyone if that's how it was hidden"""
        admin = self.person(jellyfin)
        self.check_pin(body.get("pin"))
        key, item = self.find(jellyfin, check_id(body.get("id")))
        self.stop(key, [EVERYONE, jellyfin.user], {t.strip().lower() for t in item.get("Tags") or []})
        if admin:
            self.ask_to_write(jellyfin)
        return {}

    def forget_undo(self, key, users):
        left = [w for w in self.undo.get(key, []) if w not in users]
        if left:
            self.undo[key] = left
        else:
            self.undo.pop(key, None)

    def stop(self, key, users, tags=None):
        with self.lock:
            record = self.items.get(key, {"who": []})
            done = [w for w in users if w in record["who"] or (tags and self.tag(w) in tags)]
            record["who"] = [w for w in record["who"] if w not in users]
            if not record["who"]:
                self.items.pop(key, None)
            if done:
                self.undo[key] = sorted({*self.undo.get(key, []), *done})
            self.save()

    def unlock(self, jellyfin, body):
        """What the TV's page of hidden things shows, in order"""
        self.person(jellyfin)
        self.check_pin(body.get("pin"))
        found = self.look(jellyfin, [EVERYONE, jellyfin.user])
        return [{"id": i["id"], "everyone": EVERYONE in i["who"]} for i in sorted(found, key=lambda i: i["name"].lower())]

    # -- The web page, for administrators --

    def for_page(self, jellyfin):
        self.check_admin(jellyfin)
        self.learn_names(jellyfin.call("GET", "/Users"))
        found = self.look(jellyfin, [EVERYONE, *self.names])
        self.ask_to_write(jellyfin)
        return {
            "pin": self.pin is not None,
            "items": [
                {"id": i["id"], "name": i["name"], "who": [None if w == EVERYONE else self.names[w] for w in i["who"]]}
                for i in sorted(found, key=lambda i: i["name"].lower())
            ],
        }

    def show_to_all(self, jellyfin, body):
        self.check_admin(jellyfin)
        key, item = self.find(jellyfin, check_id(body.get("id")))
        self.stop(key, [EVERYONE, *self.names], {t.strip().lower() for t in item.get("Tags") or []})
        self.ask_to_write(jellyfin)
        return {}

    def check_admin(self, jellyfin):
        if not self.person(jellyfin):
            raise ApiError(403, "Only Jellyfin administrators can do that here")

    # -- Writing the tags --

    def difference(self, key, tags):
        """The tags to add and to remove"""
        add = {self.tag(w) for w in self.items.get(key, {}).get("who", [])} - {None} - tags
        remove = {self.tag(w) for w in self.undo.get(key, [])} & tags
        return add, remove

    def ask_to_write(self, jellyfin):
        """Uses the administrator's own sign-in, which is only kept in memory until it's done"""
        library = self.library(jellyfin)
        with self.lock:
            for item in library:
                if any(self.difference(item["key"], item["tags"])):
                    self.waiting[item["id"]] = jellyfin
        if self.waiting:
            self.wake.set()

    def write(self, jellyfin, identity):
        # Asked for again, since it might have changed
        key, item = self.find(jellyfin, identity)
        tags = item.get("Tags") or []
        with self.lock:
            add, remove = self.difference(key, {t.strip().lower() for t in tags})
        if not add and not remove:
            return
        new = [t for t in tags if t.strip().lower() not in remove] + sorted(add)
        jellyfin.call("POST", f"/Items/{identity}", body={**{k: item[k] for k in KEEP if k in item}, "Tags": new})
        self.libraries.clear()

    def write_all(self):
        while True:
            with self.lock:
                if not self.waiting:
                    return
                identity, jellyfin = self.waiting.popitem()
            try:
                self.write(jellyfin, identity)
            except (ApiError, KeyError, TypeError, ValueError, AttributeError) as ex:
                # Tried again the next time an administrator is around. Until then the record is enough
                print(f"Can't change the tags of {identity}: {ex!r}", flush=True)

    def run(self):
        while True:
            self.wake.wait()
            self.wake.clear()
            self.write_all()
