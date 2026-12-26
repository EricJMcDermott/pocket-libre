"""Two servers that share one store.

The browser one listens on this computer only. The phone one speaks TLS, needs
a paired phone's credential, and is off until someone connects a phone.
"""

from __future__ import annotations

import hmac
import json
import re
import secrets
import ssl
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, unquote, urlsplit

from . import net
from .llm import LlmError, Offline
from .pairing import Pairing
from .qrcodegen import QrCode
from .store import ID, MAC, AudioError, Store

STATIC = Path(__file__).parent / "static"
FILES = {"/": ("index.html", "text/html"), "/app.js": ("app.js", "text/javascript"), "/app.css": ("app.css", "text/css"), "/icon.svg": ("icon.svg", "image/svg+xml")}
PHONE_PORT = 8790
BROWSER_PORT = 8791
MAX_JSON = 8 << 20
MAX_CHUNK = 2 << 20
CSP = "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; media-src 'self'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'"


class Failure(Exception):
    def __init__(self, status: int, message: str = ""):
        super().__init__(message)
        self.status = status


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    request_queue_size = 32

    def __init__(self, address, handler, hub: Hub, context: ssl.SSLContext | None = None):
        self.hub, self.context = hub, context
        super().__init__(address, handler)

    def finish_request(self, request, client_address):
        # The handshake happens here, on the connection's own thread, so a
        # client that never finishes it doesn't hold up the others.
        if self.context:
            request.settimeout(10)
            request = self.context.wrap_socket(request, server_side=True)
        request.settimeout(60)
        try:
            super().finish_request(request, client_address)
        finally:
            if self.context:
                request.close()

    def handle_error(self, request, client_address):
        pass


class Handler(BaseHTTPRequestHandler):
    server: Server
    protocol_version = "HTTP/1.1"
    server_version = "PocketLibre"
    sys_version = ""

    def log_message(self, *_):
        """Nothing about anyone's notes is logged."""

    @property
    def hub(self) -> Hub:
        return self.server.hub

    def _handle(self) -> None:
        self.unread = int(self.headers.get("Content-Length") or 0) if (self.headers.get("Content-Length") or "0").isdigit() else -1
        try:
            if self.unread < 0 or self.headers.get("Transfer-Encoding"):
                raise Failure(400)
            url = urlsplit(self.path)
            query = {k: v[0] for k, v in parse_qs(url.query).items()}
            self.route(unquote(url.path), query)
        except (Failure, AudioError, LlmError) as e:
            self.json({"error": str(e)}, e.status)
        except (ConnectionError, TimeoutError, ssl.SSLError):
            self.close_connection = True
        except Exception:  # noqa: BLE001 - one bad request must not take the app down
            self.json({"error": "unexpected"}, 500)

    do_GET = do_POST = do_PUT = _handle

    def route(self, path: str, query: dict) -> None:
        raise NotImplementedError

    def body(self, limit: int) -> bytes:
        if self.unread > limit:
            raise Failure(413)
        data = self.rfile.read(self.unread)
        self.unread = 0
        return data

    def json_body(self) -> dict:
        try:
            value = json.loads(self.body(MAX_JSON) or b"{}")
        except ValueError:
            raise Failure(400) from None
        if not isinstance(value, dict):
            raise Failure(400)
        return value

    def reply(self, data: bytes, kind: str, status: int = 200, headers: dict | None = None) -> None:
        left = getattr(self, "unread", 0)
        if left:
            # Closing on unread data resets the connection, and the answer is lost with it.
            if 0 < left <= MAX_CHUNK:
                self.rfile.read(left)
            self.unread = 0
            self.close_connection = True
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Referrer-Policy", "no-referrer")
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        if self.close_connection:
            self.send_header("Connection", "close")
        self.end_headers()
        self.wfile.write(data)

    def json(self, value, status: int = 200, headers: dict | None = None) -> None:
        self.reply(json.dumps(value).encode(), "application/json", status, headers)


class PhoneHandler(Handler):
    def route(self, path: str, query: dict) -> None:
        hub, method = self.hub, self.command
        if path == "/v1/enroll" and method == "POST":
            b = self.json_body()
            parts = [b.get(k) for k in ("deviceId", "deviceName", "nonce", "proof")]
            if b.get("v") != 1 or not all(isinstance(p, str) and 0 < len(p) <= 200 for p in parts) or not ID.match(parts[0]) or parts[0] == MAC:
                raise Failure(400)
            answer = hub.pairing.enroll(*parts)
            if answer is None:
                time.sleep(0.5)
                raise Failure(403)
            return self.json(answer)
        if path.startswith("/v1/enroll/") and method == "GET":
            state = hub.pairing.poll(path.rsplit("/", 1)[1], self.headers.get("X-Proof") or "")
            if state is None:
                raise Failure(403)
            if state["status"] == "approved":
                state.update(hubId=hub.store.hub_id, name=hub.name)
            return self.json(state)

        scheme, _, credential = (self.headers.get("Authorization") or "").partition(" ")
        device = hub.store.device_for(credential.strip()) if scheme == "Bearer" and credential else None
        if device is None:
            raise Failure(401)

        if path == "/v1/status" and method == "GET":
            return self.json({"name": hub.name, "hubId": hub.store.hub_id, "cursor": hub.store.cursor, "audio": True, "llm": hub.llm.status()})
        if path == "/v1/ops" and method == "POST":
            ops = self.json_body().get("ops")
            if not isinstance(ops, list) or len(ops) > 1000 or not all(isinstance(o, dict) for o in ops):
                raise Failure(400)
            return self.json({"results": hub.store.apply(ops, device), "cursor": hub.store.cursor})
        if path == "/v1/changes" and method == "GET":
            answer = hub.store.changes(number(query, "since"), min(number(query, "wait"), 30), device=device)
            if not hub.store.is_paired(device):
                raise Failure(401)  # unpaired while it was waiting
            return self.json({**answer, "llm": hub.llm.status()})
        if path == "/v1/unpair" and method == "POST":
            hub.store.remove_device(device)
            hub.llm.forget(device)
            return self.json({})
        if path == "/v1/llm" and method == "GET":
            return self.json(hub.llm.status())
        if path == "/v1/llm/jobs" and method == "POST":
            return self.json(hub.llm.submit(device, self.json_body()), 202)
        if found := re.fullmatch(r"/v1/llm/jobs/([\w-]{1,64})(/cancel)?", path):
            if found[2] and method == "POST":
                job = hub.llm.cancel(device, found[1])
            elif not found[2] and method == "GET":
                job = hub.llm.follow(device, found[1], number(query, "since"), min(number(query, "wait"), 30))
            else:
                raise Failure(404)
            if job is None or not hub.store.is_paired(device):
                raise Failure(404 if hub.store.is_paired(device) else 401)
            return self.json(job)
        if path.startswith("/v1/audio/") and method in ("GET", "PUT"):
            recording, sha256, size = path.rsplit("/", 1)[1], query.get("sha256", ""), number(query, "size")
            if not ID.match(recording) or not re.fullmatch(r"[0-9a-f]{64}", sha256) or not 0 < size <= 4 << 30:
                raise Failure(400)
            if method == "GET":
                return self.json(hub.store.audio_status(recording, size, sha256))
            return self.json(hub.store.audio_write(recording, size, sha256, number(query, "offset"), self.body(MAX_CHUNK)))
        raise Failure(404)


def number(query: dict, key: str) -> int:
    text = query.get(key, "0")
    if not re.fullmatch(r"\d{1,15}", text):
        raise Failure(400)
    return int(text)


class BrowserHandler(Handler):
    def route(self, path: str, query: dict) -> None:
        hub, method = self.hub, self.command
        # Anything but this exact address is another site trying to reach in.
        port = self.server.server_address[1]
        hosts = {f"127.0.0.1:{port}", f"localhost:{port}"}
        if self.headers.get("Host") not in hosts:
            raise Failure(403)
        origin = self.headers.get("Origin")
        if origin is not None and origin not in {f"http://{h}" for h in hosts}:
            raise Failure(403)
        if method != "GET" and (origin is None or self.headers.get("X-Pocket-Libre") != "1"):
            # The launcher isn't a browser; it shows the secret from the owner's own folder.
            if not (path in ("/local/open", "/local/llm") and hmac.compare_digest(self.headers.get("X-Launch") or "", hub.launch_secret)):
                raise Failure(403)
            return self.json({"token": hub.one_time_token()} if path == "/local/open" else hub.switch_llm(self.json_body().get("action")))

        if path in FILES and method == "GET":
            name, kind = FILES[path]
            return self.reply((STATIC / name).read_bytes(), f"{kind}; charset=utf-8", headers={"Content-Security-Policy": CSP, "Cross-Origin-Resource-Policy": "same-origin"})
        if path == "/api/enter" and method == "POST":
            if not hub.redeem(str(self.json_body().get("token", ""))):
                raise Failure(401)
            cookie = f"pocket_libre={hub.store.add_session()}; Path=/; HttpOnly; SameSite=Strict; Max-Age={30 * 86400}"
            return self.json({}, headers={"Set-Cookie": cookie})

        token = re.search(r"(?:^|;\s*)pocket_libre=([\w-]+)", self.headers.get("Cookie") or "")
        if not token or not hub.store.has_session(token.group(1)):
            raise Failure(401)
        self.api(method, path, query)

    def api(self, method: str, path: str, query: dict) -> None:
        hub, store = self.hub, self.hub.store
        parts = path.strip("/").split("/")
        route = (method, *parts[1:2])
        if parts[0] != "api":
            raise Failure(404)
        if route == ("GET", "changes"):
            # Only says that something changed; the page then asks for what it shows.
            return self.json({"cursor": store.wait_past(number(query, "since"), min(number(query, "wait"), 25)), "phones": hub.phones()})
        if route == ("GET", "library"):
            return self.json({"recordings": store.library(), "cursor": store.cursor, "phones": hub.phones(), "name": hub.name})
        if route == ("GET", "recording") and len(parts) == 3:
            found = store.recording(parts[2])
            if found is None:
                raise Failure(404)
            return self.json(found)
        if route == ("GET", "tasks"):
            return self.json({"tasks": store.tasks()})
        if route == ("GET", "search"):
            return self.json({"results": store.search(query.get("q", ""))})
        if route == ("GET", "audio") and len(parts) == 3:
            return self.audio(parts[2])
        if route == ("GET", "llm"):
            return self.json(hub.llm.status())
        if route == ("GET", "pair"):
            return self.json(hub.pairing_view())
        if route == ("GET", "qr"):
            view = hub.pairing_view()
            if view["state"] != "open":
                raise Failure(404)
            return self.reply(svg(view["qr"]).encode(), "image/svg+xml")
        if method != "POST":
            raise Failure(404)

        b = self.json_body()
        if route == ("POST", "edit"):
            ops = b.get("ops")
            if not isinstance(ops, list) or not all(isinstance(o, dict) for o in ops) or len(ops) > 500:
                raise Failure(400)
            for op in ops:
                op.setdefault("opId", str(uuid.uuid4()))
            return self.json({"results": store.apply(ops, MAC)})
        if route == ("POST", "pair"):
            if b.get("action") == "open":
                try:
                    hub.listen()
                except OSError:
                    raise Failure(409, "The connection for phones couldn't be opened. Is another copy of Pochette running?") from None
                hub.pairing.open()
            elif b.get("action") == "close":
                hub.pairing.close()
                hub.rest()
            elif b.get("action") in ("allow", "decline"):
                hub.pairing.answer(str(b.get("id")), b["action"] == "allow", store.add_device)
                hub.rest()
            return self.json(hub.pairing_view())
        if route == ("POST", "llm"):
            return self.json(hub.switch_llm(b.get("action")))
        if route == ("POST", "forget"):
            store.remove_device(str(b.get("id")))
            hub.llm.forget(str(b.get("id")))
            hub.rest()
            return self.json({"phones": hub.phones()})
        if route == ("POST", "quit"):
            self.json({})
            hub.stopped.set()
            return
        raise Failure(404)

    def audio(self, recording: str) -> None:
        path = self.hub.store.audio_path(recording) if ID.match(recording) else None
        if path is None:
            raise Failure(404)
        size = path.stat().st_size
        wanted = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range") or "")
        start = int(wanted.group(1)) if wanted else 0
        end = min(int(wanted.group(2)), size - 1) if wanted and wanted.group(2) else size - 1
        if start > end:
            raise Failure(416)
        with open(path, "rb") as f:
            head = f.read(12)
            kind = "audio/wav" if head[:4] == b"RIFF" else "audio/mp4" if head[4:8] == b"ftyp" else "audio/ogg" if head[:4] == b"OggS" else "audio/mpeg"
            self.send_response(206 if wanted else 200)
            self.send_header("Content-Type", kind)
            self.send_header("Content-Length", str(end - start + 1))
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Content-Type-Options", "nosniff")
            if wanted:
                self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
            self.end_headers()
            f.seek(start)
            left = end - start + 1
            while left > 0 and (block := f.read(min(1 << 16, left))):
                self.wfile.write(block)
                left -= len(block)


def svg(text: str) -> str:
    code = QrCode.encode_text(text, QrCode.Ecc.MEDIUM)
    n = code.get_size()
    d = "".join(f"M{x + 4},{y + 4}h1v1h-1z" for y in range(n) for x in range(n) if code.get_module(x, y))
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {n + 8} {n + 8}" shape-rendering="crispEdges"><rect width="100%" height="100%" fill="#fff"/><path d="{d}" fill="#000"/></svg>'


class Hub:
    def __init__(self, home: Path, phone_port: int = PHONE_PORT, browser_port: int = BROWSER_PORT, name: str | None = None):
        self.store = Store(home)
        self.name = name or net.computer_name()
        cert, key, self.fingerprint = net.certificate(home)
        self.context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        self.context.minimum_version = ssl.TLSVersion.TLSv1_2
        self.context.load_cert_chain(cert, key)
        self.pairing = Pairing(self.fingerprint)
        self.launch_secret = secrets.token_urlsafe(32)
        self.stopped = threading.Event()
        self.tokens: dict[str, float] = {}
        self.lock = threading.Lock()
        self.phone_port = phone_port
        self.phone: Server | None = None
        self.beacon: net.Beacon | None = None
        self.browser = Server(("127.0.0.1", browser_port), BrowserHandler, self)
        self.browser_port = self.browser.server_address[1]
        # Only now is it certain that no other copy runs here, whose model this would end.
        self.llm = Offline(home)
        threading.Thread(target=self.browser.serve_forever, daemon=True).start()
        if self.store.devices():
            try:
                self.listen()
            except OSError:
                pass  # shown in the page as "not listening"

    def listen(self) -> None:
        """Opens the phone's door on the local network. Only after someone asked for it."""
        with self.lock:
            if self.phone:
                return
            self.phone = Server(("0.0.0.0", self.phone_port), PhoneHandler, self, self.context)
            self.phone_port = self.phone.server_address[1]
            threading.Thread(target=self.phone.serve_forever, daemon=True).start()
            try:
                self.beacon = net.Beacon(self.phone_port, self.store.hub_id)
            except OSError:
                self.beacon = None  # phones still find the Mac at its last address

    def rest(self) -> None:
        """Closes it again when no phone is paired or about to be."""
        if not self.store.devices() and self.pairing.view([], 0, "")["state"] not in ("open", "asking"):
            self._close_phone()

    def _close_phone(self) -> None:
        with self.lock:
            phone, self.phone = self.phone, None
            beacon, self.beacon = self.beacon, None
        if phone:
            phone.shutdown()
            phone.server_close()
        if beacon:
            beacon.close()

    def phones(self) -> list[dict]:
        now = time.time()
        return [{**d, "here": bool(d["seen"]) and now - d["seen"] < 40, "listening": self.phone is not None} for d in self.store.devices()]

    def pairing_view(self) -> dict:
        return self.pairing.view(net.addresses(), self.phone_port, self.name)

    def switch_llm(self, action) -> dict:
        if action == "start":
            self.llm.start()
        elif action == "stop":
            self.llm.stop()
        elif action != "status":
            raise Failure(400)
        return self.llm.status()

    def one_time_token(self) -> str:
        token = secrets.token_urlsafe(24)
        with self.lock:
            now = time.monotonic()
            self.tokens = {t: u for t, u in self.tokens.items() if u > now}
            self.tokens[token] = now + 120
        return token

    def redeem(self, token: str) -> bool:
        with self.lock:
            return self.tokens.pop(token, 0) > time.monotonic()

    def close(self) -> None:
        self._close_phone()
        self.browser.shutdown()
        # Before the port is free: the next copy ends whatever model it finds.
        self.llm.close()
        self.browser.server_close()
        self.store.close()
