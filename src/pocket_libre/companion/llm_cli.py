"""`llm setup`, `status`, `start` and `stop`: the offline model from Terminal."""

from __future__ import annotations

import argparse
import fcntl
import hashlib
import os
import shutil
import subprocess
import sys
import time
from pathlib import Path

from . import llm, net
from .llm import Config, LlmError

TRIES = 6  # in a row without a single new byte
PAUSE = 5.0
SPARE = 1 << 30
STATES = {
    "missing": "not set up",
    "stopped": "not loaded; it loads when a recording needs it",
    "starting": "loading",
    "idle": "loaded, waiting for work",
    "busy": "writing",
}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        while block := f.read(4 << 20):
            digest.update(block)
    return digest.hexdigest()


def verify(path: Path) -> bool:
    return path.stat().st_size == llm.MODEL_BYTES and sha256(path) == llm.MODEL_SHA256


def size(path: Path) -> int:
    return path.stat().st_size if path.exists() else 0


def download(part: Path) -> None:
    """Fills [part], from where an earlier attempt left off."""
    without = 0
    while (have := size(part)) != llm.MODEL_BYTES:
        if have > llm.MODEL_BYTES:
            part.unlink()
            continue
        # curl rather than Python: it uses the system's certificates and proxy.
        # And one run of it per attempt, because its own --retry starts the file over.
        code = subprocess.run(
            ["curl", "-fL", "--progress-bar", "--connect-timeout", "30", "--speed-limit", "1", "--speed-time", "60", "-C", "-", "-o", str(part), llm.MODEL_URL]
        ).returncode
        if code == 33:  # the server can't continue a file
            part.unlink(missing_ok=True)
        elif size(part) > have:
            without = 0
            continue
        elif code == 0:
            raise LlmError("The server sent an incomplete file. Run this again later.")
        without += 1
        if without >= TRIES:
            raise LlmError("The download stopped. Run this again to continue where it left off.")
        time.sleep(PAUSE)


def fetch_model(folder: Path) -> Path:
    model, part = folder / llm.MODEL_FILE, folder / f"{llm.MODEL_FILE}.part"
    if model.exists():
        print("Checking the model that is already here", flush=True)
        if verify(model):
            return model
        model.unlink()
    print(f"Downloading {llm.MODEL_NAME} ({llm.MODEL_BYTES / 1e9:.1f} GB)", flush=True)
    download(part)
    print("Checking the download", flush=True)
    if not verify(part):
        part.unlink()
        raise LlmError("The download is damaged and was deleted: its SHA-256 is wrong. Run this again.")
    os.replace(part, model)
    return model


def setup(folder: Path, args: argparse.Namespace) -> None:
    own = args.model and args.model.expanduser().resolve()
    old = Config.load(folder)
    config = Config(
        server=str(args.server.expanduser().resolve()),
        model=str(own or folder / llm.MODEL_FILE),
        name=llm.MODEL_NAME, bytes=llm.MODEL_BYTES, sha256=llm.MODEL_SHA256,
        port=args.port or (old.port if old else llm.PORT),
        idleSeconds=args.idle_seconds if args.idle_seconds is not None else old.idleSeconds if old else llm.IDLE_SECONDS,
    )
    try:
        config.check()
    except ValueError as e:
        raise LlmError(str(e)) from None
    if own and not own.is_file():
        raise LlmError(f"There is no file {own}.")
    if not own and not (folder / llm.MODEL_FILE).exists():
        there = next(p for p in (folder, *folder.parents) if p.exists())
        need = llm.MODEL_BYTES - size(folder / f"{llm.MODEL_FILE}.part") + SPARE
        free = shutil.disk_usage(there).free
        if free < need:
            raise LlmError(f"The model needs {need / 1e9:.1f} GB of free disk space. There are {free / 1e9:.1f} GB.")
    if args.dry_run:
        print(f"Model:    {llm.MODEL_URL}\nSHA-256:  {config.sha256}\nTo:       {config.model}\nCommand:  {' '.join(config.command())}")
        return
    if not os.access(config.server, os.X_OK):
        raise LlmError(f"There is no program {config.server}.")
    folder.mkdir(parents=True, exist_ok=True)
    with open(folder / "setup.lock", "w") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise LlmError("The setup is already running in another window.") from None
        if own:
            print("Checking the model", flush=True)
            if not verify(own):
                raise LlmError(f"{own} isn't {llm.MODEL_FILE}: its size or SHA-256 is different.")
        else:
            fetch_model(folder)
        config.save(folder)
    print(f"{llm.MODEL_NAME} is ready. It loads by itself when a recording needs it.")


def show(status: dict) -> None:
    print(f"{status['model'] or llm.MODEL_NAME}: {STATES.get(status['state'], status['state'])}")
    if status["waiting"]:
        print(f"Waiting: {status['waiting']}")
    if status["problem"]:
        print(f"Last problem: {status['problem']}")


def switch(home: Path, action: str) -> int:
    if action == "start" and not Config.load(home / "llm"):
        print("The offline model isn't set up on this Mac.")
        return 1
    status = net.ask_running(home, "/local/llm", {"action": action})
    if status is None:
        if action == "status":
            show({"model": None, "state": "stopped" if Config.load(home / "llm") else "missing", "waiting": 0, "problem": None})
        print("Pochette isn't running." + (" Start it first." if action == "start" else ""))
        return 1 if action == "start" else 0
    while action == "start" and status and status["state"] == "starting":
        time.sleep(1)
        status = net.ask_running(home, "/local/llm", {"action": "status"})
    if status is None:
        print("Pochette isn't running any more.")
        return 1
    show(status)
    return 1 if action == "start" and status["state"] not in ("idle", "busy") else 0


def main(argv: list[str], home: Path) -> int:
    parser = argparse.ArgumentParser(prog="pocket-libre-companion llm", description="The offline model that writes summaries and to-dos.")
    parser.add_argument("--home", type=Path, default=home, help="where notes are kept")
    commands = parser.add_subparsers(dest="command", required=True)
    s = commands.add_parser("setup", help="download the model, check it, and remember where things are")
    s.add_argument("--server", type=Path, required=True, help="the llama-server program")
    s.add_argument("--model", type=Path, help=f"a copy of {llm.MODEL_FILE} to use instead of downloading it")
    s.add_argument("--port", type=int, help=f"port on this computer only (default {llm.PORT})")
    s.add_argument("--idle-seconds", type=int, help=f"unload after this long without work (default {llm.IDLE_SECONDS})")
    s.add_argument("--dry-run", action="store_true", help="show what would happen")
    commands.add_parser("status", help="whether it is set up, loaded or writing")
    commands.add_parser("start", help="load it now")
    commands.add_parser("stop", help="unload it now, and drop what is waiting")
    args = parser.parse_args(argv)
    if args.command != "setup":
        return switch(args.home, args.command)
    try:
        setup(args.home / "llm", args)
    except (LlmError, OSError) as e:
        print(e, file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("\nStopped. Run this again to continue where it left off.", file=sys.stderr)
        return 130
    return 0
