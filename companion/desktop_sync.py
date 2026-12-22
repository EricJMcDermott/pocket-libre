#!/usr/bin/env python3
"""Pocket Libre desktop sync companion for an older MacBook.

One-command LAN sync endpoint with TLS, short-lived pairing QR, and a
loopback browser UI. No Pocket Bluetooth connection required on the Mac.

Usage:
  python3 companion/desktop_sync.py

Requires Python 3.10+. Pins are listed in companion/requirements.txt.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import os
import secrets
import ssl
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path.home() / ".pocket-libre" / "desktop-sync"
ROOT.mkdir(parents=True, exist_ok=True)
DATA = ROOT / "data.json"
CREDS = ROOT / "credentials.json"
CERT = ROOT / "cert.pem"
KEY = ROOT / "key.pem"


def _load_json(path: Path, default):
    if not path.exists():
        return default
    try:
        return json.loads(path.read_text())
    except (OSError, ValueError):
        return default


def _save_json(path: Path, value) -> None:
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(value, indent=2, sort_keys=True) + "\n")
    tmp.replace(path)


def ensure_cert() -> None:
    if CERT.exists() and KEY.exists():
        return
    # Prefer openssl; fall back message
    import subprocess

    subprocess.check_call(
        [
            "openssl",
            "req",
            "-x509",
            "-newkey",
            "rsa:2048",
            "-keyout",
            str(KEY),
            "-out",
            str(CERT),
            "-days",
            "3650",
            "-nodes",
            "-subj",
            "/CN=PocketLibreDesktopSync",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )


def cert_fingerprint() -> str:
    pem = CERT.read_bytes()
    # DER between headers
    import re

    b64 = b"".join(re.findall(rb"-----BEGIN CERTIFICATE-----\n(.*?)\n-----END CERTIFICATE-----", pem, re.S))
    der = base64.b64decode(b64)
    return hashlib.sha256(der).hexdigest()


class State:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.data = _load_json(DATA, {"records": {}, "cursor": 0})
        self.creds = _load_json(CREDS, {"devices": {}, "enrollment": None})
        self.enabled = False

    def mint_enrollment(self) -> dict:
        token = secrets.token_urlsafe(24)
        enrollment = {
            "token": token,
            "expires": time.time() + 300,
            "used": False,
        }
        with self.lock:
            self.creds["enrollment"] = enrollment
            _save_json(CREDS, self.creds)
        return enrollment

    def pair(self, token: str, device_name: str) -> str | None:
        with self.lock:
            enr = self.creds.get("enrollment") or {}
            if enr.get("used") or enr.get("token") != token or time.time() > float(enr.get("expires", 0)):
                return None
            cred = secrets.token_urlsafe(32)
            device_id = secrets.token_hex(8)
            self.creds["devices"][device_id] = {
                "credential": cred,
                "name": device_name,
                "created": time.time(),
            }
            enr["used"] = True
            self.creds["enrollment"] = enr
            _save_json(CREDS, self.creds)
            return f"{device_id}:{cred}"

    def authorize(self, header: str | None) -> bool:
        if not header or not header.startswith("Bearer "):
            return False
        token = header[7:]
        if ":" not in token:
            return False
        device_id, cred = token.split(":", 1)
        with self.lock:
            stored = self.creds.get("devices", {}).get(device_id)
        if not stored:
            return False
        return hmac.compare_digest(stored.get("credential", ""), cred)

    def apply_ops(self, ops: list) -> list:
        acks = []
        with self.lock:
            for op in ops:
                oid = op.get("id")
                if not oid:
                    continue
                # Idempotent apply
                records = self.data.setdefault("records", {})
                key = f"{op.get('entityType')}:{op.get('entityId')}"
                prev = records.get(key)
                if prev and prev.get("revision", 0) > op.get("revision", 0):
                    acks.append(oid)
                    continue
                if op.get("operation") == "delete":
                    records.pop(key, None)
                else:
                    records[key] = op
                self.data["cursor"] = int(self.data.get("cursor", 0)) + 1
                acks.append(oid)
            _save_json(DATA, self.data)
        return acks


STATE = State()


HTML = """<!doctype html>
<html lang="en"><meta charset="utf-8"/>
<title>Pocket Libre · Desktop</title>
<style>
 body{font-family:ui-sans-serif,system-ui;margin:2rem;background:#FAF9F5;color:#202421;max-width:40rem}
 h1{font-weight:600;font-size:1.6rem}
 button{background:#185D4A;color:#FAF9F5;border:0;padding:.7rem 1rem;border-radius:4px}
 .muted{color:#4A524C;font-size:.9rem}
 pre{white-space:pre-wrap;background:#F0EEE6;padding:1rem}
</style>
<body>
<h1>Pocket Libre</h1>
<p class="muted">Notes sync for your Mac. Bound to this computer. Enable LAN pairing only when you need the phone.</p>
<p>Status: <strong id="st">loading</strong></p>
<button id="en">Enable pairing (5 min)</button>
<pre id="qr"></pre>
<script>
async function refresh(){
  const r=await fetch('/local/status'); const j=await r.json();
  document.getElementById('st').textContent=j.enabled?'LAN sync on':'LAN sync off';
  document.getElementById('qr').textContent=j.pairing||'';
}
document.getElementById('en').onclick=async()=>{await fetch('/local/enable',{method:'POST'}); refresh();};
refresh(); setInterval(refresh,3000);
</script>
</body></html>
"""


class Handler(BaseHTTPRequestHandler):
    def log_message(self, fmt, *args):  # quieter
        pass

    def _json(self, code: int, obj):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        host = self.headers.get("Host", "")
        if self.path in ("/", "/index.html"):
            # Loopback UI only
            if not host.startswith("127.0.0.1") and not host.startswith("localhost"):
                self.send_error(403, "Browser UI is loopback-only")
                return
            body = HTML.encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return
        if self.path == "/local/status":
            if not host.startswith("127.0.0.1") and not host.startswith("localhost"):
                self.send_error(403)
                return
            pairing = None
            enr = STATE.creds.get("enrollment")
            if STATE.enabled and enr and not enr.get("used") and time.time() < float(enr.get("expires", 0)):
                payload = {
                    "endpoint": f"https://{self._lan_ip()}:{self.server.server_address[1]}/sync",
                    "fingerprint": cert_fingerprint(),
                    "token": enr["token"],
                }
                pairing = json.dumps(payload, indent=2)
            self._json(200, {"enabled": STATE.enabled, "pairing": pairing})
            return
        if self.path.startswith("/sync/pull"):
            if not STATE.authorize(self.headers.get("Authorization")):
                self.send_error(401)
                return
            self._json(200, {"cursor": STATE.data.get("cursor", 0), "records": STATE.data.get("records", {})})
            return
        self.send_error(404)

    def do_POST(self):
        length = int(self.headers.get("Content-Length", 0))
        raw = self.rfile.read(length) if length else b"{}"
        try:
            body = json.loads(raw.decode() or "{}")
        except ValueError:
            self.send_error(400)
            return
        host = self.headers.get("Host", "")
        if self.path == "/local/enable":
            if not host.startswith("127.0.0.1") and not host.startswith("localhost"):
                self.send_error(403)
                return
            STATE.enabled = True
            STATE.mint_enrollment()
            self._json(200, {"ok": True})
            return
        if self.path == "/sync/pair":
            if not STATE.enabled:
                self.send_error(403, "Pairing disabled")
                return
            cred = STATE.pair(body.get("token", ""), body.get("name", "Android"))
            if not cred:
                self.send_error(403, "Invalid or expired token")
                return
            self._json(200, {"credential": cred, "fingerprint": cert_fingerprint()})
            return
        if self.path == "/sync/push":
            if not STATE.authorize(self.headers.get("Authorization")):
                self.send_error(401)
                return
            # Reject audio and secrets
            ops = []
            for op in body.get("ops", []):
                if op.get("entityType") in ("audio", "api_key", "session_key", "embedding"):
                    continue
                ops.append(op)
            acks = STATE.apply_ops(ops)
            self._json(200, {"acks": acks})
            return
        self.send_error(404)

    def _lan_ip(self) -> str:
        import socket

        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
        except OSError:
            return "127.0.0.1"
        finally:
            s.close()


def main():
    parser = argparse.ArgumentParser(description="Pocket Libre desktop sync")
    parser.add_argument("--port", type=int, default=8787)
    parser.add_argument("--bind", default="0.0.0.0", help="Use 127.0.0.1 to disable LAN")
    args = parser.parse_args()
    ensure_cert()
    httpd = ThreadingHTTPServer((args.bind, args.port), Handler)
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.load_cert_chain(CERT, KEY)
    httpd.socket = ctx.wrap_socket(httpd.socket, server_side=True)
    print(f"Desktop sync ready.")
    print(f"  Browser UI (this Mac only): https://127.0.0.1:{args.port}/")
    print(f"  Cert SHA-256: {cert_fingerprint()}")
    print("  Accept the self-signed warning in the browser once.")
    print("  Click Enable pairing, then enter the JSON on your phone (Settings → Desktop sync).")
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        print("\nStopped.")


if __name__ == "__main__":
    main()
