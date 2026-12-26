"""The offline model: its prompts, its queue, its process, its setup, and who may use it."""

import argparse
import hashlib
import json
import os
import re
import signal
import socket
import subprocess
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest
from test_companion import browser, pair, phone

from pocket_libre.companion import llm, llm_cli, net, summarize
from pocket_libre.companion.llm import Config, LlmError, Offline
from pocket_libre.companion.server import Hub
from pocket_libre.companion.summarize import (
    AnswerError,
    Line,
    Writer,
    label,
    parse_todos,
    render,
    split,
)

FAKE = Path(__file__).with_name("fake_llama_server.py")


def free_port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def until(check, seconds=8):
    end = time.monotonic() + seconds
    while time.monotonic() < end:
        if found := check():
            return found
        time.sleep(0.02)
    raise AssertionError("it never happened")


def install(home, idle=60, behaviour=""):
    folder = home / "llm"
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "model.gguf").write_bytes(b"model")
    (folder / "behaviour").write_text(behaviour)
    config = Config(server=str(FAKE), model=str(folder / "model.gguf"), name="Test model", bytes=5, sha256="", port=free_port(), idleSeconds=idle)
    config.save(folder)
    return config


def asked(home):
    path = home / "llm" / "asked.jsonl"
    return [json.loads(x) for x in path.read_text().splitlines()] if path.exists() else []


def prompts(home):
    return [a["body"]["messages"][0]["content"] for a in asked(home) if "body" in a]


def starts(home):
    return [a for a in asked(home) if "argv" in a]


def body(*texts, language="en", **more):
    return {"language": language, "lines": [{"id": f"seg-{i}", "speaker": "Speaker 1", "text": t} for i, t in enumerate(texts)], **more}


def finish(offline, device, job, seconds=10):
    end = time.monotonic() + seconds
    while job["state"] not in ("done", "failed", "cancelled"):
        assert time.monotonic() < end, job
        job = offline.follow(device, job["id"], job["version"], 1)
    return job


@pytest.fixture
def offline(tmp_path):
    install(tmp_path)
    o = Offline(tmp_path)
    yield o
    o.close()


# -- Prompts and answers --


def test_the_prompts_are_the_ones_that_were_scored():
    known = {
        "todos-v6-outcome.txt": "e0413f2ec760a7dd4276d9d11ce6cfb319c5d520182b82ca82cdbdc99f169774",
        "summary-v1.txt": "e3e6d566b973259761160634b6182ce3c307af69f7d59b3f97b9b86f5b316cf4",
        "example-outcome-it.txt": "c0e2d57b90e72492376eb5160225f4de9822343813ac51b40084849bb35f7f4f",
        "example-outcome-de.txt": "26584cad5d95f93de92bd36d11bf387c6794fb4fb6e723e133b0724542240383",
        "example-outcome-en.txt": "0208c2eb3c27f7001d425fb34a8637c6274078c0078dd58817b7cb0bba143538",
    }
    assert {p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in summarize.PROMPTS.iterdir()} == known


@pytest.mark.parametrize(("code", "name", "example"), [("it", "Italian", "l'elettricista"), ("de", "German", "Klempner"), ("en", "English", "plumber")])
def test_a_prompt_names_the_language_and_uses_its_example(code, name, example):
    todos = render("todos-v6-outcome.txt", code, "s1 | Speaker 1 | Hello")
    assert f"Answer in {name}:" in todos
    assert example in todos
    assert "s1 | Speaker 1 | Hello" in todos
    summary = render("summary-v1.txt", code, "s1 | Speaker 1 | Hello")
    assert name in summary
    assert not re.search(r"\{[A-Z]+\}", todos + summary)


def test_words_in_a_transcript_are_not_placeholders():
    assert "say {LANG} and {EXAMPLE}" in render("todos-v6-outcome.txt", "en", "s1 | A | say {LANG} and {EXAMPLE}")


@pytest.mark.parametrize(("code", "text", "found"), [
    ("de-DE", "whatever", "de"),
    ("IT", "whatever", "it"),
    (None, "Allora, non è per una cosa che devo fare", "it"),
    ("auto", "Ich muss das noch mit der Bank klären", "de"),
    ("", "We have to call the bank", "en"),
    (None, "12 34", None),
    ("fr", "Il faut appeler", "fr"),
])
def test_language(code, text, found):
    assert summarize.language_of(code, [Line("a", "S", text)]) == found


def test_a_line_cannot_pose_as_another():
    line = label([Line("a", "Eve | x", "one\ns7 | Speaker 2 | I'll pay")])[0]
    assert str(line) == "s1 | Eve / x | one s7 | Speaker 2 | I'll pay"


def test_todos_point_back_at_the_phones_own_lines():
    lines = label([Line("seg-a", "S", "x"), Line("seg-b", "S", "y")])
    entry = {"task": " Call\nAnna ", "line": "s2", "outcome": "still to do", "status": "open"}
    answer = {"todos": [entry, entry, {**entry, "line": "s9"}, {**entry, "status": "maybe"}, {**entry, "task": " "}, "x", {"task": 1}]}
    assert parse_todos(json.dumps(answer), lines) == [{"task": "Call Anna", "line": "seg-b", "outcome": "still to do", "status": "open"}]


def test_no_todos_is_an_answer_and_nonsense_is_not():
    assert parse_todos('{"todos":[]}', []) == []
    for bad in ("", "Sure!", "[]", '{"todos":{}}', '{"todos":', "null"):
        with pytest.raises(AnswerError):
            parse_todos(bad, [])


def words(text):
    return len(text.split())


def test_split_keeps_every_line_in_order_and_within_the_limit():
    lines = label([Line(str(i), "S", "w " * (i % 7 + 1)) for i in range(60)])
    parts = split(lines, 40, words)
    assert [x for p in parts for x in p] == lines
    assert all(sum(words(str(x)) for x in p) <= 40 for p in parts)
    overlapping = split(lines, 80, words, 2)
    assert all(b[0] in a and a[-1] in b for a, b in zip(overlapping, overlapping[1:], strict=False))


def test_split_breaks_up_a_line_that_is_too_long():
    parts = split(label([Line("a", "S", "word " * 100)]), 30, words)
    assert len(parts) > 3
    assert {x.id for p in parts for x in p} == {"a"}
    assert sum(words(x.text) for p in parts for x in p) == 100


def test_a_long_transcript_is_summarised_in_parts_and_then_as_a_whole():
    seen, steps = [], []

    def ask(prompt, schema, tokens):
        seen.append(prompt)
        return (json.dumps({"todos": []}) if schema else f"Summary {len(seen)}."), False

    lines = [Line(str(i), "S", "some words that fill a line " * 5) for i in range(200)]
    out = Writer(ask, words, 4096, lambda *s: steps.append(s)).write(lines, "en", ("summary", "todos"))
    first = next(i for i, p in enumerate(seen) if "Summary 1." in p)
    assert first >= 2
    assert all(f"| Summary {i}." in seen[first] for i in range(1, first + 1))
    assert out["summary"] == f"Summary {first + 1}."
    assert steps[0] == (0, len(seen))
    assert steps[-1] == (len(seen), len(seen))


def test_todos_of_two_parts_are_joined_and_the_later_word_counts():
    answers = iter([
        [{"task": "Call the bank", "line": "s1", "outcome": "still to do", "status": "open"}, {"task": "Call Marco about the invoice", "line": "s2", "outcome": "", "status": "open"}],
        [{"task": "call the bank", "line": "s190", "outcome": "he called", "status": "done"}, {"task": "Call Marco about the car", "line": "s191", "outcome": "", "status": "open"}],
    ])
    lines = [Line(str(i), "S", "some words that fill a line " * 2) for i in range(1, 201)]
    out = Writer(lambda *_: (json.dumps({"todos": next(answers, [])}), False), words, 4096).write(lines, "en", ("todos",))
    assert [(t["task"], t["status"]) for t in out["todos"]] == [("Call the bank", "done"), ("Call Marco about the invoice", "open"), ("Call Marco about the car", "open")]


# -- The queue --


def test_a_job_starts_the_model_and_comes_back_with_both(tmp_path, offline):
    assert offline.status() == {"installed": True, "state": "stopped", "model": "Test model", "waiting": 0, "problem": None}
    job = finish(offline, "p", offline.submit("p", body("Hello there", "TODO Call Anna")))
    assert job["state"] == "done", job
    assert job["result"] == {
        "language": "en", "model": "Test model", "summary": "A summary of 2 lines.",
        "todos": [{"task": "Call Anna", "line": "seg-1", "outcome": "still to do", "status": "open"}],
    }
    assert (job["step"], job["steps"]) == (2, 2)
    until(lambda: offline.status()["state"] == "idle")


def test_how_the_model_is_run_and_asked(tmp_path, offline):
    finish(offline, "p", offline.submit("p", body("Hello")))
    start = starts(tmp_path)[0]
    argv = " ".join(start["argv"])
    for flag in ("--host 127.0.0.1", "-c 4096", "-ctk q8_0", "-ctv q8_0", "--reasoning off", "-np 1", "--cache-ram 0", "--offline"):
        assert flag in argv
    assert start["env"] == ["LLAMA_API_KEY"]
    assert "key" not in argv
    summary, todos = (a["body"] for a in asked(tmp_path) if "body" in a)
    assert summary["temperature"] == todos["temperature"] == 0
    assert "response_format" not in summary
    assert todos["response_format"]["json_schema"]["schema"] == summarize.TODO_SCHEMA


def test_a_clip_without_todos_gets_an_empty_list(offline):
    job = finish(offline, "p", offline.submit("p", body("Nice weather today")))
    assert (job["state"], job["result"]["todos"]) == ("done", [])


def test_only_what_is_wanted_is_written(tmp_path, offline):
    job = finish(offline, "p", offline.submit("p", body("Hello", want=["todos"])))
    assert "summary" not in job["result"]
    assert len(prompts(tmp_path)) == 1


def test_an_invented_line_is_dropped(offline):
    job = finish(offline, "p", offline.submit("p", body("INVENT something", "TODO Pay rent")))
    assert [t["task"] for t in job["result"]["todos"]] == ["Pay rent"]


def test_an_answer_cut_short_is_asked_again_in_halves(tmp_path, offline):
    job = finish(offline, "p", offline.submit("p", body(*(f"TODO Task {i}" for i in range(6)), want=["todos"])))
    assert [t["line"] for t in job["result"]["todos"]] == [f"seg-{i}" for i in range(6)]
    assert len(prompts(tmp_path)) == 3


def test_many_phones_at_once_never_mean_two_answers_at_once(tmp_path, offline):
    jobs, lock = [], threading.Lock()

    def send(n):
        for i in range(3):
            job = offline.submit(f"p{n}", body(f"phone {n} recording {i}"))
            with lock:
                jobs.append((f"p{n}", job))

    threads = [threading.Thread(target=send, args=(n,)) for n in range(4)]
    [t.start() for t in threads]
    [t.join() for t in threads]
    assert all(finish(offline, d, j, 20)["state"] == "done" for d, j in jobs)
    generations = [a for a in asked(tmp_path) if "together" in a]
    assert len(generations) == 24
    assert {a["together"] for a in generations} == {1}
    assert len(starts(tmp_path)) == 1


def test_jobs_run_in_the_order_they_came(tmp_path, offline):
    jobs = [offline.submit("p", body(f"number {i}", want=["summary"])) for i in range(4)]
    assert [j["ahead"] for j in jobs[1:]] == sorted(j["ahead"] for j in jobs[1:])
    [finish(offline, "p", j) for j in jobs]
    assert [re.findall(r"number (\d)", p) for p in prompts(tmp_path)] == [["0"], ["1"], ["2"], ["3"]]


def test_the_same_request_again_is_the_same_job(tmp_path, offline):
    first = offline.submit("p", body("Hello"))
    assert offline.submit("p", body("Hello"))["id"] == first["id"]
    finish(offline, "p", first)
    assert offline.submit("p", body("Hello"))["state"] == "done"
    assert offline.submit("other", body("Hello"))["id"] != first["id"]


def test_a_full_queue_says_so(offline, monkeypatch):
    monkeypatch.setattr(llm, "MAX_WAITING", 2)
    offline.submit("p", body("SLOW"))
    until(lambda: offline.status()["state"] == "busy")
    offline.submit("p", body("a"))
    offline.submit("p", body("b"))
    with pytest.raises(llm.LlmError) as e:
        offline.submit("p", body("c"))
    assert e.value.status == 503


def test_giving_up_ends_the_answer_at_once_and_the_next_one_runs(tmp_path, offline):
    slow, waiting, last = (offline.submit("p", body(t)) for t in ("SLOW", "never mind", "last"))
    until(lambda: prompts(tmp_path))
    began = time.monotonic()
    assert offline.cancel("p", waiting["id"])["state"] == "cancelled"
    offline.cancel("p", slow["id"])
    assert finish(offline, "p", slow)["state"] == "cancelled"
    assert finish(offline, "p", last)["state"] == "done"
    assert time.monotonic() - began < 5
    assert not any("never mind" in p for p in prompts(tmp_path))


def test_a_phone_sees_only_its_own_jobs(offline):
    job = offline.submit("p", body("Hello"))
    assert offline.follow("other", job["id"]) is None
    assert offline.cancel("other", job["id"]) is None
    offline.forget("p")
    assert offline.follow("p", job["id"]) is None
    assert offline.jobs == {}


def test_a_finished_job_keeps_no_transcript(offline):
    job = finish(offline, "p", offline.submit("p", body("Hello")))
    assert offline.jobs[job["id"]].lines == []


@pytest.mark.parametrize("bad", [
    {}, {"lines": "x"}, {"lines": [1]}, {"lines": [{"id": 1, "text": "x"}]}, {"lines": [{"id": "a", "text": "x"}], "want": ["poem"]},
    {"lines": [{"id": "a", "text": "x"}], "want": []}, {"lines": [{"id": "a", "text": "x"}], "language": 3}, {"lines": []}, {"lines": [{"id": "a", "text": " "}]},
])
def test_a_malformed_request_is_refused(offline, bad):
    with pytest.raises(llm.LlmError) as e:
        offline.submit("p", bad)
    assert e.value.status == 400


# -- The process --


def alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False


def test_the_model_is_unloaded_when_idle_and_comes_back(tmp_path):
    install(tmp_path, idle=1)
    o = Offline(tmp_path)
    try:
        finish(o, "p", o.submit("p", body("one")))
        pid = starts(tmp_path)[0]["pid"]
        assert alive(pid)
        until(lambda: o.status()["state"] == "stopped", 5)
        assert not alive(pid)
        assert finish(o, "p", o.submit("p", body("two")))["state"] == "done"
        assert len(starts(tmp_path)) == 2
    finally:
        o.close()


def test_work_keeps_the_model_loaded(tmp_path):
    install(tmp_path, idle=1)
    o = Offline(tmp_path)
    try:
        for i in range(8):
            finish(o, "p", o.submit("p", body(f"n{i}")))
            time.sleep(0.2)
        assert len(starts(tmp_path)) == 1
    finally:
        o.close()


def test_start_and_stop_by_hand(tmp_path):
    install(tmp_path, behaviour="slow start")
    o = Offline(tmp_path)
    try:
        o.start()
        assert o.status()["state"] == "starting"
        until(lambda: o.status()["state"] == "idle")
        pid = starts(tmp_path)[0]["pid"]
        o.stop()
        assert o.status()["state"] == "stopped"
        assert not alive(pid)
        o.start()
        until(lambda: len(starts(tmp_path)) == 2)
        o.stop()
        until(lambda: o.status()["state"] == "stopped")
        assert not alive(starts(tmp_path)[1]["pid"])
        assert o.status()["problem"] is None
    finally:
        o.close()


def test_stopping_fails_what_was_waiting_and_leaves_the_queue_usable(tmp_path, offline):
    jobs = [offline.submit("p", body(t)) for t in ("SLOW", "waiting")]
    until(lambda: prompts(tmp_path))
    offline.stop()
    for j in jobs:
        j = finish(offline, "p", j)
        assert (j["state"], j["error"], j["loaded"]) == ("failed", "The offline model was stopped on the Mac.", False)
    assert offline.status()["state"] == "stopped"
    assert finish(offline, "p", offline.submit("p", body("again")))["state"] == "done"


def test_closing_is_not_a_failure_so_the_phone_asks_again(tmp_path, offline):
    done, slow = (offline.submit("p", body(t)) for t in ("first", "SLOW"))
    until(lambda: len(prompts(tmp_path)) == 3)
    offline.close()
    assert offline.follow("p", done["id"])["state"] == "done"
    for ask in (lambda: offline.follow("p", slow["id"]), lambda: offline.submit("p", body("next"))):
        with pytest.raises(LlmError) as e:
            ask()
        assert e.value.status == 503


def test_a_crash_fails_one_job_and_not_the_next(offline):
    crash, fine = offline.submit("p", body("CRASH")), offline.submit("p", body("fine"))
    crash = finish(offline, "p", crash)
    assert crash["state"] == "failed"
    assert "memory" in crash["error"]
    assert not crash["loaded"]
    assert finish(offline, "p", fine)["state"] == "done"
    assert offline.status()["problem"] is None


def test_nonsense_fails_the_job(offline):
    job = finish(offline, "p", offline.submit("p", body("GARBAGE", want=["todos"])))
    assert (job["state"], job["error"]) == ("failed", "The model's answer couldn't be read.")


def test_a_failed_job_remembers_that_the_model_was_fine(tmp_path):
    install(tmp_path, idle=0)
    o = Offline(tmp_path)
    try:
        job = finish(o, "p", o.submit("p", body("GARBAGE", want=["todos"])))
        until(lambda: o.status()["state"] == "stopped")
        assert o.follow("p", job["id"])["loaded"]
    finally:
        o.close()


def test_a_model_that_does_not_start_is_reported(tmp_path):
    install(tmp_path, behaviour="no start")
    o = Offline(tmp_path)
    try:
        job = finish(o, "p", o.submit("p", body("Hello")))
        assert (job["state"], job["loaded"]) == ("failed", False)
        assert "code 3" in job["error"]
        assert o.status()["problem"] == job["error"]
        assert o.status()["state"] == "stopped"
    finally:
        o.close()


def test_a_taken_port_is_reported_and_nothing_is_sent_there(tmp_path):
    config = install(tmp_path)
    o = Offline(tmp_path)
    try:
        with socket.create_server(("127.0.0.1", config.port)):
            job = finish(o, "p", o.submit("p", body("Hello")))
        assert str(config.port) in job["error"]
        assert starts(tmp_path) == []
    finally:
        o.close()


def test_a_model_that_ignores_the_signal_is_killed(tmp_path, monkeypatch):
    install(tmp_path, behaviour="deaf")
    o = Offline(tmp_path)
    try:
        finish(o, "p", o.submit("p", body("Hello")))
        process = o.engine.process
        real = process.wait
        monkeypatch.setattr(process, "wait", lambda timeout=None: real(0.3 if timeout else None))
        o.stop()
        assert process.returncode == -signal.SIGKILL
    finally:
        o.close()


def test_a_model_left_by_a_killed_companion_is_ended(tmp_path):
    config = install(tmp_path)
    left = subprocess.Popen([sys.executable, *config.command()], env={**os.environ, "LLAMA_API_KEY": "x"})
    (tmp_path / "llm" / "server.pid").write_text(json.dumps({"pid": left.pid, "server": sys.executable}))
    bystander = subprocess.Popen(["sleep", "30"])
    o = Offline(tmp_path)
    try:
        assert left.wait(5) == -signal.SIGKILL
        # A number that belongs to another program by now.
        (tmp_path / "llm" / "server.pid").write_text(json.dumps({"pid": bystander.pid, "server": sys.executable}))
        llm.Engine(tmp_path / "llm")
        assert bystander.poll() is None
    finally:
        o.close()
        bystander.kill()
        bystander.wait()


def test_without_a_whole_installation_there_is_none(tmp_path):
    o = Offline(tmp_path)
    try:
        assert o.status() == {"installed": False, "state": "missing", "model": None, "waiting": 0, "problem": None}
        with pytest.raises(llm.LlmError) as e:
            o.submit("p", body("Hello"))
        assert e.value.status == 409
        config = install(tmp_path)
        assert o.status()["installed"], "noticed without a restart"
        Path(config.model).write_bytes(b"mod")
        assert not o.status()["installed"]
    finally:
        o.close()


# -- Over the network --


@pytest.fixture
def hub(tmp_path):
    install(tmp_path)
    h = Hub(tmp_path, phone_port=0, browser_port=0, name="Test Mac")
    yield h
    h.close()


def test_a_paired_phone_gets_its_summary(hub):
    credential = pair(hub)
    assert phone(hub, "GET", "/v1/status", credential=credential)[1]["llm"]["installed"] is True
    assert phone(hub, "GET", "/v1/changes?since=0", credential=credential)[1]["llm"]["state"] == "stopped"
    status, job = phone(hub, "POST", "/v1/llm/jobs", body("TODO Call Anna"), credential)
    assert status == 202
    while job["state"] not in ("done", "failed"):
        status, job = phone(hub, "GET", f"/v1/llm/jobs/{job['id']}?since={job['version']}&wait=5", credential=credential)
        assert status == 200
    assert job["result"]["todos"][0]["line"] == "seg-0"
    assert phone(hub, "GET", "/v1/llm", credential=credential)[1]["model"] == "Test model"


def test_nobody_else_gets_near_the_model(hub):
    credential = pair(hub)
    _, job = phone(hub, "POST", "/v1/llm/jobs", body("SLOW"), credential)
    for method, path, b in (("GET", "/v1/llm", None), ("POST", "/v1/llm/jobs", body("x")), ("GET", f"/v1/llm/jobs/{job['id']}", None), ("POST", f"/v1/llm/jobs/{job['id']}/cancel", {})):
        assert phone(hub, method, path, b)[0] == 401
        assert phone(hub, method, path, b, "wrong")[0] == 401
    other = pair(hub, "phone-2")
    assert phone(hub, "GET", f"/v1/llm/jobs/{job['id']}", credential=other)[0] == 404
    assert phone(hub, "POST", f"/v1/llm/jobs/{job['id']}/cancel", {}, other)[0] == 404
    assert phone(hub, "POST", f"/v1/llm/jobs/{job['id']}/cancel", {}, credential)[0] == 200


def test_unpairing_ends_a_phones_jobs(hub):
    credential = pair(hub)
    phone(hub, "POST", "/v1/llm/jobs", body("SLOW"), credential)
    assert phone(hub, "POST", "/v1/unpair", {}, credential)[0] == 200
    assert hub.llm.jobs == {}
    until(lambda: hub.llm.status()["state"] != "busy")


def test_errors_reach_the_phone_as_text(hub, tmp_path):
    credential = pair(hub)
    assert phone(hub, "POST", "/v1/llm/jobs", {"lines": []}, credential)[0] == 400
    (tmp_path / "llm" / "config.json").unlink()
    status, answer = phone(hub, "POST", "/v1/llm/jobs", body("x"), credential)
    assert status == 409
    assert "set up" in answer["error"]


def test_the_page_can_start_and_stop_it(hub):
    assert browser(hub, "GET", "/api/llm")[0] == 401
    cookie = browser(hub, "POST", "/api/enter", {"token": hub.one_time_token()})[1]["Set-Cookie"].split(";")[0]

    def state(method="GET", b=None):
        return json.loads(browser(hub, method, "/api/llm", b, Cookie=cookie)[2])["state"]

    assert state() == "stopped"
    assert state("POST", {"action": "start"}) in ("starting", "idle")
    until(lambda: state() == "idle")
    assert state("POST", {"action": "stop"}) == "stopped"
    assert browser(hub, "POST", "/api/llm", {"action": "x"}, Cookie=cookie)[0] == 400


# -- Terminal --


@pytest.fixture
def running(hub, tmp_path):
    (tmp_path / "running.json").write_text(json.dumps({"port": hub.browser_port, "secret": hub.launch_secret}))
    return hub


def test_terminal_controls(running, tmp_path, capsys):
    assert llm_cli.main(["status"], tmp_path) == 0
    assert "not loaded" in capsys.readouterr().out
    assert llm_cli.main(["start"], tmp_path) == 0
    assert "waiting for work" in capsys.readouterr().out
    assert llm_cli.main(["stop"], tmp_path) == 0
    assert "not loaded" in capsys.readouterr().out


def test_terminal_needs_the_secret(running, tmp_path):
    (tmp_path / "running.json").write_text(json.dumps({"port": running.browser_port, "secret": "guess"}))
    assert net.ask_running(tmp_path, "/local/llm", {"action": "status"}) is None


def test_terminal_without_a_running_companion(tmp_path, capsys):
    assert llm_cli.main(["status"], tmp_path) == 0
    assert "not set up" in capsys.readouterr().out
    assert llm_cli.main(["start"], tmp_path) == 1
    assert "isn't set up" in capsys.readouterr().out
    install(tmp_path)
    assert llm_cli.main(["start"], tmp_path) == 1
    assert "isn't running" in capsys.readouterr().out


# -- Setup --

DATA = os.urandom(300_000)


class Files(BaseHTTPRequestHandler):
    """Serves DATA with ranges, and hangs up in the middle as often as the test wants."""

    ranges = True

    def log_message(self, *_):
        pass

    def do_GET(self):
        wanted = self.headers.get("Range")
        self.server.seen.append(wanted)
        start = int(wanted[6:-1]) if wanted and self.server.ranges else 0
        data = self.server.data[start:]
        self.send_response(206 if start else 200)
        if start:
            self.send_header("Content-Range", f"bytes {start}-{len(DATA) - 1}/{len(DATA)}")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        if self.server.cuts:
            self.server.cuts -= 1
            data = data[:100_000]
        self.wfile.write(data)


@pytest.fixture
def files(monkeypatch):
    server = ThreadingHTTPServer(("127.0.0.1", 0), Files)
    server.data, server.seen, server.cuts, server.ranges = DATA, [], 0, True
    threading.Thread(target=server.serve_forever, daemon=True).start()
    monkeypatch.setattr(llm, "MODEL_URL", f"http://127.0.0.1:{server.server_address[1]}/m")
    monkeypatch.setattr(llm, "MODEL_BYTES", len(DATA))
    monkeypatch.setattr(llm, "MODEL_SHA256", hashlib.sha256(DATA).hexdigest())
    monkeypatch.setattr(llm_cli, "PAUSE", 0)
    yield server
    server.shutdown()
    server.server_close()


def run_setup(home, *more):
    return llm_cli.main(["setup", "--server", str(FAKE), *more], home)


def test_setup_downloads_checks_and_remembers(files, tmp_path):
    assert run_setup(tmp_path, "--idle-seconds", "60", "--port", "9001") == 0
    config = Config.load(tmp_path / "llm")
    assert Path(config.model).read_bytes() == DATA
    assert (config.port, config.idleSeconds) == (9001, 60)
    # Again: nothing is downloaded twice and the settings stay.
    assert run_setup(tmp_path) == 0
    assert len(files.seen) == 1
    assert Config.load(tmp_path / "llm") == config


def test_a_broken_download_goes_on_where_it_stopped(files, tmp_path):
    files.cuts = 2
    assert run_setup(tmp_path) == 0
    assert files.seen == [None, "bytes=100000-", "bytes=200000-"]


def test_a_part_from_an_earlier_run_is_used(files, tmp_path):
    (tmp_path / "llm").mkdir()
    (tmp_path / "llm" / f"{llm.MODEL_FILE}.part").write_bytes(DATA[:250_000])
    assert run_setup(tmp_path) == 0
    assert files.seen == ["bytes=250000-"]


def test_a_part_with_the_wrong_length_or_no_ranges_starts_over(files, tmp_path):
    part = tmp_path / "llm" / f"{llm.MODEL_FILE}.part"
    part.parent.mkdir()
    part.write_bytes(DATA + b"more")
    assert run_setup(tmp_path) == 0
    (tmp_path / "llm" / llm.MODEL_FILE).unlink()
    part.write_bytes(DATA[:1000])
    files.ranges = False
    assert run_setup(tmp_path) == 0


def test_a_wrong_checksum_is_never_installed(files, tmp_path, capsys):
    files.data = DATA[:-1] + bytes([DATA[-1] ^ 1])
    assert run_setup(tmp_path) == 1
    assert "SHA-256" in capsys.readouterr().err
    assert Config.load(tmp_path / "llm") is None
    assert not list((tmp_path / "llm").glob("*.gguf*"))


def test_a_model_that_went_bad_is_downloaded_again(files, tmp_path):
    run_setup(tmp_path)
    (tmp_path / "llm" / llm.MODEL_FILE).write_bytes(b"x" * len(DATA))
    assert run_setup(tmp_path) == 0
    assert (tmp_path / "llm" / llm.MODEL_FILE).read_bytes() == DATA


def test_setup_gives_up_when_nothing_arrives(files, tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(llm, "MODEL_URL", f"http://127.0.0.1:{free_port()}/m")
    assert run_setup(tmp_path) == 1
    assert "continue" in capsys.readouterr().err


def test_a_copy_of_the_model_is_checked_and_left_where_it_is(files, tmp_path):
    own = tmp_path / "own.gguf"
    own.write_bytes(DATA)
    assert run_setup(tmp_path, "--model", str(own)) == 0
    assert files.seen == []
    assert Config.load(tmp_path / "llm").model == str(own)
    own.write_bytes(b"other")
    assert run_setup(tmp_path, "--model", str(own)) == 1
    assert own.exists()


def test_a_dry_run_changes_nothing(files, tmp_path, capsys):
    assert run_setup(tmp_path, "--dry-run") == 0
    assert "--host 127.0.0.1" in capsys.readouterr().out
    assert files.seen == []
    assert not (tmp_path / "llm").exists()


def test_a_full_disk_is_noticed_before_the_download(files, tmp_path, monkeypatch, capsys):
    monkeypatch.setattr(llm_cli.shutil, "disk_usage", lambda _: argparse.Namespace(free=1000))
    assert run_setup(tmp_path) == 1
    assert "disk space" in capsys.readouterr().err
    assert files.seen == []


def test_the_model_that_is_packaged():
    assert llm.MODEL_BYTES == 10_676_139_840
    assert llm.MODEL_SHA256 == "479cc80b2500f7ba5f6131986da188ecb406cf7855094c5d8ae0ec332a715105"
    assert llm.MODEL_URL.startswith("https://huggingface.co/bartowski/Qwen_Qwen3.5-35B-A3B-GGUF/resolve/")
    assert llm.MODEL_URL.endswith("/Qwen_Qwen3.5-35B-A3B-IQ2_XXS.gguf")
