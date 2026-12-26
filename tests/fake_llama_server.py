#!/usr/bin/env python3
"""Stands in for llama-server: same arguments, same HTTP, no model.

What it does is steered by words in the transcript and by a `behaviour` file
next to the model. Everything it is asked goes to `asked.jsonl` there.
"""

import json
import os
import re
import signal
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

args = dict(zip(sys.argv[1:], [*sys.argv[2:], ""], strict=True))
folder = Path(args["-m"]).parent
behaviour = (folder / "behaviour").read_text() if (folder / "behaviour").exists() else ""
lock = threading.Lock()
running = 0
ready_at = time.monotonic() + (0.6 if "slow start" in behaviour else 0)


def note(**what):
    with lock, open(folder / "asked.jsonl", "a") as f:
        f.write(json.dumps(what) + "\n")


class Fake(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_):
        pass

    def answer(self, body, status=200):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        ready = time.monotonic() > ready_at
        self.answer({"status": "ok" if ready else "loading model"}, 200 if ready else 503)

    def do_POST(self):
        global running
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if self.headers["Authorization"] != f"Bearer {os.environ['LLAMA_API_KEY']}":
            return self.answer({"error": "key"}, 401)
        if self.path == "/tokenize":
            return self.answer({"tokens": list(range(len(re.findall(r"\w+|[^\w\s]", body["content"]))))})
        with lock:
            running += 1
            together = running
        try:
            self.generate(body, together)
        finally:
            with lock:
                running -= 1

    def generate(self, body, together):
        prompt = body["messages"][0]["content"]
        todos = "response_format" in body
        # The to-do prompt has an example of its own first.
        lines = re.findall(r"^(s\d+) \| ([^|\n]*) \| (.*)$", prompt.rsplit("ranscript:\n", 1)[-1], re.M)
        note(body=body, together=together, start=time.time())
        if "CRASH" in prompt:
            os.kill(os.getpid(), signal.SIGKILL)
        if "SLOW" in prompt:
            for _ in range(100):
                time.sleep(0.1)
        time.sleep(0.05)
        reason = "stop"
        if "GARBAGE" in prompt:
            text = "I'd rather not."
        elif todos:
            found = [{"task": t.split("TODO ")[1], "line": i, "outcome": "still to do", "status": "open"} for i, _, t in lines if "TODO " in t]
            if len(found) > 3:
                reason, text = "length", '{"todos":[{"task":"cut'
            else:
                if "INVENT" in prompt:
                    found.append({"task": "made up", "line": "s999", "outcome": "", "status": "open"})
                text = json.dumps({"todos": found})
        else:
            text = f"A summary of {len(lines)} lines."
        self.answer({"choices": [{"message": {"role": "assistant", "content": text}, "finish_reason": reason}]})


note(start=time.time(), pid=os.getpid(), argv=sys.argv[1:], env=sorted(k for k in os.environ if k.startswith("LLAMA_")))
if "no start" in behaviour:
    sys.exit(3)
if "deaf" in behaviour:
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
ThreadingHTTPServer((args["--host"], int(args["--port"])), Fake).serve_forever()
