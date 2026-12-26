"""What the front and the worker share: talking to Jellyfin and answering requests"""

import json
import urllib.error
import urllib.parse
import urllib.request
import uuid
from http.server import BaseHTTPRequestHandler

VERSION = "0.6"
MAX_BODY = 2 * 1024 * 1024
MAX_UPLOAD = 12 * 1024 * 1024

FOREVER = "public, max-age=31536000, immutable"


class ApiError(Exception):
    def __init__(self, status, message):
        super().__init__(message)
        self.status = status
        self.message = message


class Raw:
    """An answer that isn't JSON, such as an image"""

    def __init__(self, data, content_type, forever=False):
        self.data = data
        # Whether it can be kept, because it never changes
        self.forever = forever
        self.content_type = content_type


class Jellyfin:
    """The parts of the Jellyfin API used here, as one signed-in person"""

    # Jellyfin is on the local network, so ignore any proxy settings
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def __init__(self, url, token=None, user=None):
        self.url = url.rstrip("/")
        self.token = token
        self.user = user

    def call(self, method, path, query=None, body=None):
        data, _ = self.send(method, path, query, body)
        return json.loads(data) if data else None

    def download(self, path, query=None):
        return self.send("GET", path, query, accept="image/*")

    def send(self, method, path, query=None, body=None, accept="application/json"):
        """Returns the response and its type"""
        params = {"Client": "Freeatre Companion", "Version": VERSION, "DeviceId": "freeatre-companion", "Device": "Web"}
        if self.token:
            params["Token"] = self.token
        header = "MediaBrowser " + ", ".join(f'{k}="{urllib.parse.quote(v, safe="")}"' for k, v in params.items())
        url = self.url + path
        if query:
            url += "?" + urllib.parse.urlencode(query)
        request = urllib.request.Request(
            url,
            method=method,
            data=None if body is None else json.dumps(body).encode(),
            headers={"Authorization": header, "Content-Type": "application/json", "Accept": accept},
        )
        try:
            with self.opener.open(request, timeout=60) as response:
                return response.read(), response.headers.get_content_type()
        except urllib.error.HTTPError as ex:
            messages = {
                401: "Sign in again",
                403: "Your Jellyfin account isn't allowed to do that",
                404: "Jellyfin couldn't find that",
            }
            status = ex.code if ex.code in messages else 502
            raise ApiError(status, messages.get(ex.code, f"Jellyfin returned an error ({ex.code})")) from ex
        except (urllib.error.URLError, OSError) as ex:
            raise ApiError(502, "Can't reach Jellyfin. Check that it's running and that the companion has the right address") from ex

    def items(self, **query):
        return self.call("GET", "/Items", {"userId": self.user, **query})["Items"]

    def playlist_items(self, playlist):
        return self.call("GET", f"/Playlists/{playlist}/Items", {"userId": self.user, "enableImages": "false"})["Items"]

    def episodes(self, series):
        query = {"userId": self.user, "isMissing": "false", "enableImages": "false"}
        found = self.call("GET", f"/Shows/{series}/Episodes", query)["Items"]
        return [e for e in found if e.get("LocationType") != "Virtual"]

    def me(self):
        return self.call("GET", "/Users/Me")

    # "Freeatre" is shared with the TV app, see WatchOrderService.kt
    def freeatre_prefs(self, user=None):
        """Jellyfin only lets administrators ask for someone else's"""
        query = {"userId": user or self.user, "client": "Freeatre"}
        return self.call("GET", "/DisplayPreferences/default", query)

    def save_freeatre_prefs(self, prefs, user=None):
        query = {"userId": user or self.user, "client": "Freeatre"}
        self.call("POST", "/DisplayPreferences/default", query, prefs)


def check_id(value):
    """Ids go into URLs, so only accept real ones"""
    try:
        return uuid.UUID(str(value)).hex
    except ValueError as ex:
        raise ApiError(400, "That isn't a valid id") from ex


def as_user(jellyfin_url, headers):
    """Jellyfin as whoever sent the request. Jellyfin itself checks that the token is good"""
    token, user = headers.get("X-Freeatre-Token"), headers.get("X-Freeatre-User")
    if not token or not user:
        raise ApiError(401, "Sign in again")
    return Jellyfin(jellyfin_url, token, check_id(user))


class Handler(BaseHTTPRequestHandler):
    """Answers with JSON from route(), turning errors into messages"""

    server_version = "FreeatreCompanion"
    sys_version = ""
    # Give up on connections that go quiet, so they can't pile up
    timeout = 90

    def do_GET(self):
        self.api()

    def do_POST(self):
        self.api()

    def do_PUT(self):
        self.api()

    def route(self):
        raise NotImplementedError

    def api(self):
        try:
            result = self.route()
            if isinstance(result, Raw):
                self.reply(200, result.data, result.content_type, result.forever)
            else:
                self.reply_json(200, result)
        except ApiError as ex:
            self.reply_json(ex.status, {"error": ex.message})
        except (KeyError, TypeError, ValueError, AttributeError) as ex:
            self.log_error("%s %s: %r", self.command, self.path, ex)
            self.reply_json(500, {"error": "Something unexpected went wrong. The companion's log has the details"})

    def read_raw(self):
        if self.command == "GET":
            return b""
        # Browsers can't send this type from another website without permission
        if self.headers.get_content_type() != "application/json":
            raise ApiError(415, "Expected JSON")
        length = int(self.headers.get("Content-Length") or 0)
        if length > (MAX_UPLOAD if self.path == "/api/art/upload" else MAX_BODY):
            self.close_connection = True
            raise ApiError(413, "That's too large")
        return self.rfile.read(length)

    def read_body(self):
        if self.command == "GET":
            return {}
        try:
            body = json.loads(self.read_raw())
        except ValueError as ex:
            raise ApiError(400, "Expected JSON") from ex
        if not isinstance(body, dict):
            raise ApiError(400, "Expected a JSON object")
        return body

    def reply_json(self, status, data):
        self.reply(status, json.dumps(data).encode(), "application/json")

    def reply(self, status, data, content_type, forever=False):
        self.send_response(status)
        self.send_header("Content-Type", content_type if content_type.startswith(("image/", "font/")) else f"{content_type}; charset=utf-8")
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", FOREVER if forever else "no-store")
        self.send_header("Content-Security-Policy", "default-src 'self'; img-src 'self' blob: https://image.tmdb.org; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        self.end_headers()
        self.wfile.write(data)

    def log_request(self, code="-", size="-"):
        pass
