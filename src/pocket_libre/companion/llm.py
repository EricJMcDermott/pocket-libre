"""The offline model: one llama-server on this computer, and a queue in front of it.

The model takes about 12 GB of memory. So it is only there while something is
being written: the first job starts it, one job runs at a time, and some
minutes after the last one it is stopped again.
"""

from __future__ import annotations

import hashlib
import http.client
import json
import os
import secrets
import signal
import socket
import subprocess
import threading
import time
from collections import deque
from collections.abc import Callable
from dataclasses import asdict, dataclass, field
from pathlib import Path

from .summarize import AnswerError, Line, Writer

HOST = "127.0.0.1"  # not a setting: nothing on the network may reach the model
PORT = 8740
CONTEXT = 4096
IDLE_SECONDS = 180

MODEL_NAME = "Qwen3.5 35B-A3B"
MODEL_FILE = "Qwen_Qwen3.5-35B-A3B-IQ2_XXS.gguf"
MODEL_BYTES = 10_676_139_840
MODEL_SHA256 = "479cc80b2500f7ba5f6131986da188ecb406cf7855094c5d8ae0ec332a715105"
MODEL_URL = f"https://huggingface.co/bartowski/Qwen_Qwen3.5-35B-A3B-GGUF/resolve/3d2a22d4eb631b9c8fd2be94599dc2fd84b4a595/{MODEL_FILE}"

START_SECONDS = 600  # reading 11 GB from an old disk
ANSWER_SECONDS = 3_600
MAX_WAITING = 20
MAX_LINES = 20_000
MAX_CHARS = 2_000_000
KEEP_SECONDS = 3_600
WANT = ("summary", "todos")


class LlmError(Exception):
    """[args] is for the user to read. [status] is what a phone gets when it can't even queue."""

    def __init__(self, message: str, status: int = 409):
        super().__init__(message)
        self.status = status


class Stopped(Exception):
    """Somebody stopped the model or gave up the job."""


@dataclass(frozen=True)
class Config:
    server: str
    model: str
    name: str = MODEL_NAME
    bytes: int = MODEL_BYTES
    sha256: str = MODEL_SHA256
    port: int = PORT
    context: int = CONTEXT
    idleSeconds: int = IDLE_SECONDS

    @staticmethod
    def load(folder: Path) -> Config | None:
        """None until setup has finished, and when a part of it is gone."""
        try:
            known = json.loads((folder / "config.json").read_text(encoding="utf-8"))
            config = Config(**{k: v for k, v in known.items() if k in Config.__dataclass_fields__})
            config.check()
            whole = os.access(config.server, os.X_OK) and os.path.getsize(config.model) == config.bytes
        except (OSError, ValueError, TypeError, AttributeError):
            return None
        return config if whole else None

    def check(self) -> None:
        if not 1024 <= self.port <= 65535:
            raise ValueError("The port has to be between 1024 and 65535.")
        if not 4096 <= self.context <= 262_144:
            raise ValueError("The context has to be at least 4096.")
        if not 0 <= self.idleSeconds <= 86_400:
            raise ValueError("The idle time has to be between 0 and 86400 seconds.")

    def save(self, folder: Path) -> None:
        self.check()
        folder.mkdir(parents=True, exist_ok=True)
        fresh = folder / "config.json.new"
        fresh.write_text(json.dumps(asdict(self), indent=2) + "\n", encoding="utf-8")
        os.replace(fresh, folder / "config.json")

    def command(self) -> list[str]:
        return [
            self.server, "-m", self.model, "--host", HOST, "--port", str(self.port),
            "-c", str(self.context), "-ctk", "q8_0", "-ctv", "q8_0", "--reasoning", "off",
            # One at a time, and no store of old prompts, which would take up to 8 GB more.
            "-np", "1", "--cache-ram", "0", "--no-ui", "--offline",
        ]


class Engine:
    """The llama-server process. One thread starts it and asks; any thread may stop it."""

    def __init__(self, folder: Path):
        self.folder = folder
        self.lock = threading.RLock()
        self.process: subprocess.Popen | None = None
        self.config: Config | None = None
        self.ready = False
        self.key = ""
        self.asking: socket.socket | None = None
        self.idle_unloaded = False
        self._end_leftover()

    @property
    def running(self) -> bool:
        with self.lock:
            return self.process is not None and self.process.poll() is None

    @property
    def usable(self) -> bool:
        return self.running and self.ready

    def start(self, config: Config, given_up: Callable[[], bool]) -> None:
        """Returns once the model is loaded."""
        with self.lock:
            if self.usable and self.config == config:
                return
        self.stop()
        with self.lock:
            if given_up():
                raise Stopped
            self._check_port(config.port)
            self.key = secrets.token_urlsafe(24)
            # Any page in a browser can reach a local port, so the server asks for a key as well.
            # It goes in the environment because everyone on the computer can read a command line.
            env = {k: v for k, v in os.environ.items() if not k.startswith("LLAMA_")} | {"LLAMA_API_KEY": self.key}
            with open(self.folder / "server.log", "wb") as log:
                try:
                    process = subprocess.Popen(config.command(), stdin=subprocess.DEVNULL, stdout=log, stderr=log, env=env, start_new_session=True)
                except OSError as e:
                    raise LlmError(f"The model couldn't be started: {e.strerror or e}.") from None
            self.process, self.config, self.ready = process, config, False
            (self.folder / "server.pid").write_text(json.dumps({"pid": process.pid, "server": config.server}))
        end = time.monotonic() + START_SECONDS
        while not self._healthy(config.port):
            if given_up() or self.process is not process:
                self.stop()
                raise Stopped
            if process.poll() is not None:
                raise LlmError(self._why(process.returncode))
            if time.monotonic() > end:
                self.stop()
                raise LlmError("The model took too long to load.")
            time.sleep(0.2)
        with self.lock:
            if self.process is not process:
                raise Stopped
            self.ready = True

    def stop(self, idle: bool = False) -> None:
        with self.lock:
            process, self.process, self.ready = self.process, None, False
            self.idle_unloaded = idle and process is not None and process.poll() is None
            if self.asking:
                _hang_up(self.asking)
        if process is None:
            return
        process.terminate()
        try:
            process.wait(10)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait()
        with self.lock:
            if self.process is None:
                (self.folder / "server.pid").unlink(missing_ok=True)

    def hang_up(self) -> None:
        """Ends the running answer; llama-server stops writing when nobody listens."""
        with self.lock:
            if self.asking:
                _hang_up(self.asking)

    def ask(self, path: str, body: dict, given_up: Callable[[], bool]) -> dict:
        with self.lock:
            process, config = self.process, self.config
        if process is None or config is None:
            raise Stopped
        c = http.client.HTTPConnection(HOST, config.port, timeout=ANSWER_SECONDS)
        try:
            c.connect()
            with self.lock:
                self.asking = c.sock
                if given_up() or self.process is not process:
                    raise Stopped
            c.request("POST", path, json.dumps(body), {"Content-Type": "application/json", "Authorization": f"Bearer {self.key}"})
            r = c.getresponse()
            data = r.read()
            if r.status != 200:
                raise LlmError(f"The model refused the request ({r.status}).")
            answer = json.loads(data)
            if not isinstance(answer, dict):
                raise ValueError
            return answer
        except TimeoutError:
            raise LlmError("The model took too long to answer.") from None
        except (OSError, http.client.HTTPException, ValueError):
            if given_up() or self.process is not process:
                raise Stopped from None
            try:
                raise LlmError(self._why(process.wait(2))) from None
            except subprocess.TimeoutExpired:
                raise LlmError("The model's answer broke off.") from None
        finally:
            with self.lock:
                self.asking = None
            c.close()

    def _healthy(self, port: int) -> bool:
        c = http.client.HTTPConnection(HOST, port, timeout=5)
        try:
            c.request("GET", "/health")
            return c.getresponse().status == 200
        except (OSError, http.client.HTTPException):
            return False
        finally:
            c.close()

    @staticmethod
    def _check_port(port: int) -> None:
        with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                s.bind((HOST, port))
            except OSError:
                raise LlmError(f"Another program uses port {port}, which the model needs.") from None

    @staticmethod
    def _why(code: int) -> str:
        if code == -signal.SIGKILL:
            return "The system ended the model, most likely because memory ran out. Close some programs and try again."
        return f"The model stopped unexpectedly (code {code}). Its last words are in llm/server.log."

    def _end_leftover(self) -> None:
        """A companion that was killed couldn't stop its model, which still holds the memory and the port."""
        note = self.folder / "server.pid"
        try:
            left = json.loads(note.read_text())
            pid, server = int(left["pid"]), str(left["server"])
            command = subprocess.run(["ps", "-ww", "-o", "command=", "-p", str(pid)], capture_output=True, text=True, timeout=5).stdout
            if pid > 1 and command.startswith(server):
                os.kill(pid, signal.SIGKILL)
        except (OSError, ValueError, KeyError, TypeError, subprocess.SubprocessError):
            pass
        note.unlink(missing_ok=True)


def _hang_up(s: socket.socket) -> None:
    try:
        s.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass


@dataclass(eq=False)
class Job:
    id: str
    device: str
    key: str
    lines: list[Line]
    language: str | None
    want: tuple[str, ...]
    state: str = "queued"  # queued, loading, writing, done, failed, cancelled
    version: int = 1
    step: int = 0
    steps: int = 0
    result: dict | None = None
    error: str | None = None
    ended: float = 0.0
    given_up: threading.Event = field(default_factory=threading.Event)

    @property
    def over(self) -> bool:
        return self.state in ("done", "failed", "cancelled")


class Offline:
    """What the rest of the companion talks to: status, start, stop, and jobs in the order they came."""

    def __init__(self, home: Path):
        self.folder = home / "llm"
        self.engine = Engine(self.folder)
        self.changed = threading.Condition()
        self.waiting: deque[Job] = deque()
        self.jobs: dict[str, Job] = {}
        self.current: Job | None = None
        self.warm: threading.Event | None = None  # set when a start by hand is taken back
        self.used = 0.0
        self.problem: str | None = None
        self.closing = False
        self.thread = threading.Thread(target=self._work, daemon=True)
        self.thread.start()

    # -- Status and switches --

    def status(self) -> dict:
        config = Config.load(self.folder)
        with self.changed:
            busy, warming, waiting = self.current is not None, self.warm is not None, len(self.waiting)
            problem = self.problem
        if config is None:
            state = "missing"
        elif (busy or warming) and not self.engine.usable:
            state = "starting"
        elif busy:
            state = "busy"
        else:
            state = "idle" if self.engine.usable else "stopped"
        answer = {"installed": config is not None, "state": state, "model": config.name if config else None, "waiting": waiting, "problem": problem}
        if state == "stopped" and self.engine.idle_unloaded:
            answer["idleUnloaded"] = True
        return answer

    def start(self) -> None:
        """Loads the model ahead of time. It is unloaded again when nothing comes."""
        self._config()
        with self.changed:
            if self.current is None and self.warm is None:
                self.warm, self.problem = threading.Event(), None
                self.changed.notify_all()

    def stop(self) -> None:
        """Gives the memory back now. What was queued fails, or it would load the model again."""
        with self.changed:
            for job in list(self.waiting):
                self._end(job, "failed", error="The offline model was stopped on the Mac.")
            self.waiting.clear()
            if self.current:
                self.current.error = "The offline model was stopped on the Mac."
                self.current.given_up.set()
            if self.warm:
                self.warm.set()
            self.problem = None
        self.engine.stop()

    def close(self) -> None:
        with self.changed:
            self.closing = True
            self.changed.notify_all()
        self.stop()
        self.thread.join(15)

    # -- Jobs --

    def submit(self, device: str, body: dict) -> dict:
        lines, language, want = _read(body)
        self._config()
        key = hashlib.sha256(json.dumps([device, language, want, [(x.id, x.speaker, x.text) for x in lines]]).encode()).hexdigest()
        with self.changed:
            self._refuse_when_closing()
            now = time.monotonic()
            self.jobs = {i: j for i, j in self.jobs.items() if not j.over or now - j.ended < KEEP_SECONDS}
            # Asked again after a lost answer. The model always writes the same, so there's no need to run it twice.
            job = next((j for j in self.jobs.values() if j.key == key and j.state not in ("failed", "cancelled") and not j.given_up.is_set()), None)
            if job is None:
                if len(self.waiting) >= MAX_WAITING:
                    raise LlmError("The Mac already has many recordings waiting. Try again later.", 503)
                job = Job(secrets.token_urlsafe(12), device, key, lines, language, want)
                self.jobs[job.id] = job
                self.waiting.append(job)
                self.changed.notify_all()
            return self._view(job)

    def follow(self, device: str, job_id: str, since: int = 0, wait: float = 0) -> dict | None:
        """Holds until the job is past version [since]. None if this device has no such job."""
        end = time.monotonic() + wait
        with self.changed:
            job = self.jobs.get(job_id)
            if job is None or job.device != device:
                return None
            while job.version <= since and not self.closing:
                left = end - time.monotonic()
                if left <= 0:
                    break
                self.changed.wait(left)
            if job.state != "done":
                self._refuse_when_closing()
            return self._view(job)

    def _refuse_when_closing(self) -> None:
        """A job that ends because the companion closes hasn't failed: the phone asks again when it is back."""
        if self.closing:
            raise LlmError("Pochette is closing on the Mac.", 503)

    def cancel(self, device: str, job_id: str) -> dict | None:
        with self.changed:
            job = self.jobs.get(job_id)
            if job is None or job.device != device:
                return None
            self._give_up(job)
            return self._view(job)

    def forget(self, device: str) -> None:
        """After unpairing: nothing more for this phone, and nothing of it is kept."""
        with self.changed:
            for job in [j for j in self.jobs.values() if j.device == device]:
                self._give_up(job)
                del self.jobs[job.id]

    def _give_up(self, job: Job) -> None:
        if job.over:
            return
        job.given_up.set()
        if job is self.current:
            self.engine.hang_up()
        else:
            self.waiting.remove(job)
            self._end(job, "cancelled")

    def _view(self, job: Job) -> dict:
        ahead = self.waiting.index(job) + (self.current is not None) if job in self.waiting else 0
        return {"id": job.id, "state": job.state, "version": job.version, "ahead": ahead, "step": job.step, "steps": job.steps, "result": job.result, "error": job.error}

    def _config(self) -> Config:
        config = Config.load(self.folder)
        if config is None:
            raise LlmError("The offline model isn't set up on this Mac.")
        return config

    # -- The one thread that uses the model --

    def _change(self, job: Job, **values) -> None:
        with self.changed:
            for k, v in values.items():
                setattr(job, k, v)
            job.version += 1
            self.changed.notify_all()

    def _end(self, job: Job, state: str, **values) -> None:
        # The transcript isn't needed any more.
        self._change(job, state=state, ended=time.monotonic(), lines=[], **values)

    def _idle_left(self) -> float | None:
        if not self.engine.running:
            return None
        config = self.engine.config
        return self.used + (config.idleSeconds if config else 0) - time.monotonic()

    def _work(self) -> None:
        while True:
            with self.changed:
                while not self.closing and not self.waiting and self.warm is None:
                    left = self._idle_left()
                    if left is not None and left <= 0:
                        break
                    self.changed.wait(left)
                if self.closing:
                    return
                job = self.current = self.waiting.popleft() if self.waiting else None
                warm = self.warm
                if job or warm:
                    self.engine.idle_unloaded = False
            if job:
                self._run(job)
            elif warm:
                self._load(warm.is_set)
            else:
                self.engine.stop(idle=True)
            with self.changed:
                self.current = None
                if warm and self.warm is warm:
                    self.warm = None
                self.used = time.monotonic()

    def _load(self, given_up: Callable[[], bool]) -> bool:
        """For a start by hand. What went wrong is shown in the status."""
        try:
            self.engine.start(self._config(), given_up)
            return True
        except LlmError as e:
            self.problem = str(e)
        except Stopped:
            pass
        except Exception:  # noqa: BLE001 - this thread has to outlive any one failure
            self.problem = "The model couldn't be started."
        return False

    def _run(self, job: Job) -> None:
        given_up = job.given_up.is_set
        try:
            config = self._config()
            if not self.engine.usable:
                self._change(job, state="loading")
            self.engine.start(config, given_up)
            self._change(job, state="writing")

            def ask(prompt: str, schema: dict | None, tokens: int) -> tuple[str, bool]:
                body = {"messages": [{"role": "user", "content": prompt}], "temperature": 0, "max_tokens": tokens}
                if schema:
                    body["response_format"] = {"type": "json_schema", "json_schema": {"name": "answer", "strict": True, "schema": schema}}
                choice = self.engine.ask("/v1/chat/completions", body, given_up)["choices"][0]
                return choice["message"].get("content") or "", choice.get("finish_reason") == "length"

            def count(text: str) -> int:
                return len(self.engine.ask("/tokenize", {"content": text}, given_up)["tokens"])

            writer = Writer(ask, count, config.context, lambda step, steps: self._change(job, step=step, steps=steps))
            result = writer.write(job.lines, job.language, job.want)
            if given_up():
                raise Stopped
            self.problem = None
            self._end(job, "done", result={**result, "model": config.name}, error=None)
        except Stopped:
            # Stopping the model on the Mac leaves a reason; giving up on the phone needs none.
            self._end(job, "failed" if job.error else "cancelled")
        except (LlmError, AnswerError) as e:
            if isinstance(e, LlmError):
                self.problem = str(e)
            self._end(job, "failed", error=str(e))
        except Exception:  # noqa: BLE001 - this thread has to outlive any one failure
            self._end(job, "failed", error="The model gave an answer that couldn't be used.")


def _read(body: dict) -> tuple[list[Line], str | None, tuple[str, ...]]:
    bad = LlmError("The request can't be read.", 400)
    rows, language, want = body.get("lines"), body.get("language"), body.get("want", list(WANT))
    if not isinstance(rows, list) or not isinstance(want, list) or not want or not all(w in WANT for w in want):
        raise bad
    if not (language is None or (isinstance(language, str) and len(language) <= 35)):
        raise bad
    lines = []
    for r in rows:
        if not isinstance(r, dict) or not isinstance(r.get("id"), str) or not isinstance(r.get("text"), str) or not isinstance(r.get("speaker") or "", str):
            raise bad
        if r["text"].strip():
            lines.append(Line(r["id"][:64], (r.get("speaker") or "")[:80], r["text"]))
    if not lines:
        raise LlmError("There is no text to work with.", 400)
    if len(lines) > MAX_LINES or sum(len(x.text) for x in lines) > MAX_CHARS:
        raise LlmError("This recording is too long for the offline model.", 413)
    return lines, language, tuple(w for w in WANT if w in want)
