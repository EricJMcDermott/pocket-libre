"""Pairing: a short-lived code, a proof from both sides, and a click on the Mac."""

from __future__ import annotations

import base64
import hashlib
import hmac
import secrets
import threading
import time
from urllib.parse import quote, urlencode

LIFETIME_S = 300
MAX_WRONG = 5
# No letters that look like digits.
ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"


def proof(code: str, who: str, fingerprint: str, *parts: str) -> str:
    text = "\n".join(("pocket-libre-pair-1", who, fingerprint, *parts))
    digest = hmac.new(code.encode(), text.encode(), hashlib.sha256).digest()
    return base64.urlsafe_b64encode(digest).rstrip(b"=").decode()


class Pairing:
    def __init__(self, fingerprint: str, on_change=lambda: None):
        self.fingerprint = fingerprint
        self.lock = threading.Lock()
        self.on_change = on_change
        self.codes: tuple[str, ...] = ()
        self.until = 0.0
        self.wrong = 0
        self.request: dict | None = None

    def open(self) -> None:
        with self.lock:
            typed = "".join(secrets.choice(ALPHABET) for _ in range(12))
            self.codes = (secrets.token_urlsafe(24), typed)
            self.until = time.monotonic() + LIFETIME_S
            self.wrong = 0
            self.request = None

    def close(self) -> None:
        with self.lock:
            self.codes = ()
            if self.request and self.request["status"] == "pending":
                self.request["status"] = "declined"

    def _open(self) -> bool:
        return bool(self.codes) and time.monotonic() < self.until

    def view(self, hosts: list[str], port: int, name: str) -> dict:
        with self.lock:
            waiting = self.request
            if waiting and waiting["status"] == "pending" and time.monotonic() < waiting["until"]:
                return {"state": "asking", "id": waiting["id"], "name": waiting["name"]}
            if not self._open():
                return {"state": waiting["status"] if waiting else "closed"}
            token, typed = self.codes
            query = urlencode({"v": 1, "h": ",".join(hosts), "p": port, "f": self.fingerprint, "t": token, "n": name}, quote_via=quote)
            return {
                "state": "open", "qr": f"pocketlibre://pair?{query}", "address": f"{hosts[0]}:{port}" if hosts else None,
                "code": "-".join(typed[i:i + 4] for i in range(0, 12, 4)), "seconds": int(self.until - time.monotonic()),
            }

    def enroll(self, device_id: str, name: str, nonce: str, given: str) -> dict | None:
        """None means no: wrong code, too late, or already used."""
        with self.lock:
            if not self._open():
                return None
            for code in self.codes:
                if hmac.compare_digest(proof(code, "phone", self.fingerprint, device_id, name, nonce), given):
                    break
            else:
                self.wrong += 1
                if self.wrong >= MAX_WRONG:
                    self.codes = ()
                return None
            self.codes = ()
            request_id = secrets.token_urlsafe(16)
            self.request = {
                "id": request_id, "device": device_id, "name": name, "code": code,
                "status": "pending", "credential": None, "until": time.monotonic() + LIFETIME_S,
            }
            answer = {"requestId": request_id, "proof": proof(code, "mac", self.fingerprint, request_id, nonce)}
        self.on_change()
        return answer

    def poll(self, request_id: str, given: str) -> dict | None:
        with self.lock:
            r = self.request
            if not r or time.monotonic() > r["until"] or not hmac.compare_digest(r["id"].encode(), request_id.encode()):
                return None
            if not hmac.compare_digest(proof(r["code"], "poll", self.fingerprint, request_id), given):
                return None
            return {"status": r["status"], "credential": r["credential"]}

    def answer(self, request_id: str, allow: bool, add_device) -> bool:
        with self.lock:
            r = self.request
            if not r or r["id"] != request_id or r["status"] != "pending" or time.monotonic() > r["until"]:
                return False
            if allow:
                r["credential"] = add_device(r["device"], r["name"])
            r["status"] = "approved" if allow else "declined"
            return True
