"""The Mac's certificate and its place on the network."""

from __future__ import annotations

import base64
import hashlib
import ipaddress
import json
import os
import re
import shutil
import socket
import ssl
import subprocess
import sys
import threading
import urllib.request
from pathlib import Path


def certificate(home: Path) -> tuple[Path, Path, str]:
    """Creates a self-signed certificate once. Phones pin exactly this one."""
    cert, key = home / "cert.pem", home / "key.pem"
    if not (cert.exists() and key.exists()):
        tool = "/usr/bin/openssl" if os.path.exists("/usr/bin/openssl") else shutil.which("openssl")
        if not tool:
            raise RuntimeError("openssl is missing")
        fresh = [home / "cert.new", home / "key.new"]
        # Works with the LibreSSL that macOS ships as well as with OpenSSL.
        old = os.umask(0o077)
        try:
            subprocess.run(
                [tool, "req", "-x509", "-newkey", "rsa:2048", "-sha256", "-nodes", "-days", "7300", "-subj", "/CN=Pocket Libre companion", "-out", str(fresh[0]), "-keyout", str(fresh[1])],
                check=True, capture_output=True,
            )
        finally:
            os.umask(old)
        os.replace(fresh[1], key)
        os.replace(fresh[0], cert)
    der = ssl.PEM_cert_to_DER_cert(cert.read_text())
    return cert, key, base64.urlsafe_b64encode(hashlib.sha256(der).digest()).rstrip(b"=").decode()


def computer_name() -> str:
    if sys.platform == "darwin":
        try:
            found = subprocess.run(["/usr/sbin/scutil", "--get", "ComputerName"], capture_output=True, text=True, timeout=3)
            if found.stdout.strip():
                return found.stdout.strip()[:40]
        except (OSError, subprocess.SubprocessError):
            pass
    return socket.gethostname().split(".")[0][:40] or "Mac"


def addresses() -> list[str]:
    """This computer's private IPv4 addresses, the one in use first."""
    found = []
    for target in ("192.168.255.255", "10.255.255.255", "8.8.8.8"):
        # Connecting a UDP socket sends nothing; it only picks the way out.
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            try:
                s.connect((target, 9))
                found.append(s.getsockname()[0])
            except OSError:
                pass
    try:
        out = subprocess.run(["/sbin/ifconfig"], capture_output=True, text=True, timeout=3).stdout
        found += re.findall(r"inet (?:addr:)?(\d+\.\d+\.\d+\.\d+)", out)
    except (OSError, subprocess.SubprocessError):
        pass
    good = [a for a in dict.fromkeys(found) if (ip := ipaddress.ip_address(a)).is_private and not ip.is_loopback and not ip.is_link_local]
    return good[:4]


class Beacon:
    """Tells a paired phone where this Mac is now. Says nothing to anyone who doesn't know its id."""

    def __init__(self, port: int, hub_id: str):
        self.question, self.reply = f"pocket-libre-find {hub_id}".encode(), f"pocket-libre-here {hub_id}".encode()
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.socket.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.socket.bind(("0.0.0.0", port))
        self.socket.settimeout(1)
        self.running = True
        self.thread = threading.Thread(target=self._run, daemon=True)
        self.thread.start()

    def _run(self) -> None:
        while self.running:
            try:
                data, sender = self.socket.recvfrom(256)
                if data == self.question:
                    self.socket.sendto(self.reply, sender)
            except TimeoutError:
                continue
            except OSError:
                if not self.running:
                    return

    def close(self) -> None:
        self.running = False
        self.thread.join(2)
        self.socket.close()


def ask_running(home: Path, path: str, body: dict) -> dict | None:
    """What the copy that is already running answers, with its port. None if there is none."""
    try:
        state = json.loads((home / "running.json").read_text())
        request = urllib.request.Request(f"http://127.0.0.1:{state['port']}{path}", data=json.dumps(body).encode(), headers={"X-Launch": state["secret"]})
        # Straight to this computer, whatever proxy is set.
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=3 if path == "/local/open" else 20) as r:
            return {**json.load(r), "port": state["port"]}
    except (OSError, ValueError, KeyError, TypeError):
        return None
