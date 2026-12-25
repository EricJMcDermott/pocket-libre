"""Starts the companion, or brings a running one to the front."""

from __future__ import annotations

import argparse
import json
import os
import signal
import sys
import time
import webbrowser
from pathlib import Path

from . import llm_cli, net
from .server import BROWSER_PORT, PHONE_PORT, Hub


def default_home() -> Path:
    if os.environ.get("POCKET_LIBRE_HOME"):
        return Path(os.environ["POCKET_LIBRE_HOME"])
    if sys.platform == "darwin":
        return Path.home() / "Library/Application Support/Pocket Libre"
    return Path(os.environ.get("XDG_DATA_HOME") or Path.home() / ".local/share") / "pocket-libre-companion"


def running(home: Path) -> str | None:
    """A one-time address for the copy that is already running, if there is one."""
    answer = net.ask_running(home, "/local/open", {})
    return f"http://127.0.0.1:{answer['port']}/#enter={answer['token']}" if answer else None


def show(url: str, browser: bool) -> None:
    if not browser or not webbrowser.open(url):
        print("Open this address in your browser (it works once):\n\n  " + url + "\n", flush=True)


def main() -> int:
    if sys.argv[1:2] == ["llm"]:
        return llm_cli.main(sys.argv[2:], default_home())
    parser = argparse.ArgumentParser(prog="pocket-libre-companion", description="Your notes from the phone, on this computer.", epilog="The offline model has its own commands: see `llm --help`.")
    parser.add_argument("--home", type=Path, default=default_home(), help="where notes are kept")
    parser.add_argument("--phone-port", type=int, default=PHONE_PORT)
    parser.add_argument("--browser-port", type=int, default=BROWSER_PORT)
    parser.add_argument("--no-browser", action="store_true", help="print the address instead of opening it")
    args = parser.parse_args()

    url = running(args.home)
    if url:
        show(url, not args.no_browser)
        return 0
    try:
        hub = Hub(args.home, args.phone_port, args.browser_port)
    except OSError as e:
        print(f"Pochette couldn't start: {e.strerror or e}. Another program may be using port {args.browser_port}.", file=sys.stderr)
        return 1
    state = args.home / "running.json"
    fd = os.open(state, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w") as f:
        json.dump({"port": hub.browser_port, "secret": hub.launch_secret, "pid": os.getpid()}, f)
    for name in (signal.SIGINT, signal.SIGTERM):
        signal.signal(name, lambda *_: hub.stopped.set())
    show(f"http://127.0.0.1:{hub.browser_port}/#enter={hub.one_time_token()}", not args.no_browser)
    hub.stopped.wait()
    time.sleep(0.2)  # let the page hear that it worked
    state.unlink(missing_ok=True)
    hub.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
