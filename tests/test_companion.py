"""The desktop companion: merging edits, pairing, and who gets in."""

import hashlib
import http.client
import json
import os
import re
import ssl
import threading
import time
import uuid

import pytest

from pocket_libre.companion.pairing import proof
from pocket_libre.companion.server import Hub
from pocket_libre.companion.store import Store


def op(field, value, base=0, entity="recording", eid="r1", rec="r1", **more):
    return {"opId": str(uuid.uuid4()), "entity": entity, "entityId": eid, "recordingId": rec, "field": field, "value": value, "baseRev": base, "kind": "set", **more}


def delete(entity, eid, rec="r1"):
    return op("", None, entity=entity, eid=eid, rec=rec, kind="delete")


@pytest.fixture
def store(tmp_path):
    s = Store(tmp_path)
    yield s
    s.close()


def one(store, o, device="phone"):
    return store.apply([o], device)[0]


def note(store):
    return store.recording("r1")["note"]


def test_same_operation_twice_is_applied_once(store):
    o = op("note", "a")
    first = one(store, o)
    assert first["status"] == "applied"
    assert one(store, o) == {**first, "status": "duplicate"}
    assert store.cursor == first["rev"]


def test_different_fields_merge(store):
    one(store, op("title", "A"))
    one(store, op("note", "from the phone"))
    assert one(store, op("title", "B", base=1), "mac")["status"] == "applied"
    r = store.recording("r1")
    assert (r["title"], r["note"]) == ("B", "from the phone")


def test_same_field_keeps_both_until_someone_chooses(store):
    base = one(store, op("note", "start"))["rev"]
    one(store, op("note", "mac", base), "mac")
    late = op("note", "phone", base)
    assert one(store, late)["status"] == "conflict"
    assert note(store) == "mac"
    clash = store.recording("r1")["conflicts"][0]
    assert (clash["current"], clash["other"], clash["otherDevice"]) == ("mac", "phone", "phone")
    assert one(store, late)["status"] == "conflict", "sent again after a lost answer"
    clash = store.recording("r1")["conflicts"]
    assert len(clash) == 1
    # Someone types on without having seen the clash: it isn't swept away.
    current = store.recording("r1")["revs"]["note"]
    one(store, op("note", "mac more", current), "mac")
    clash = store.recording("r1")["conflicts"][0]
    assert (clash["current"], clash["other"]) == ("mac more", "phone")
    assert one(store, op("note", "mac more\n\nphone", clash["rev"]))["status"] == "applied"
    assert store.recording("r1")["conflicts"] == []
    assert store.changes(0)["changes"][-1]["resolved"] is True


def test_machine_fields_take_the_latest_without_asking(store):
    one(store, op("data", "{}", entity="summary", eid="s1"))
    one(store, op("data", '{"recap":"x"}', base=1, entity="summary", eid="s1"))
    assert one(store, op("data", '{"recap":"y"}', base=1, entity="summary", eid="s1"))["status"] == "applied"


def test_deleted_things_stay_deleted(store):
    one(store, op("title", "A"))
    one(store, op("text", "call", entity="task", eid="t1"))
    one(store, delete("task", "t1"), "mac")
    assert one(store, op("text", "call!", 2, entity="task", eid="t1"))["status"] == "deleted"
    assert store.tasks() == []
    one(store, op("text", "secret", entity="segment", eid="g1"))
    one(store, delete("recording", "r1"), "mac")
    assert one(store, op("text", "late line", entity="segment", eid="g2"))["status"] == "deleted"
    assert store.library() == [] and store.search("secret") == []
    assert "secret" not in json.dumps(store.changes(0))


def test_catching_up_gives_each_field_once_in_pages(store):
    for i in range(30):
        one(store, op("note", str(i), base=i))
    store.apply([op("text", "x", entity="segment", eid=f"g{i}") for i in range(10)], "phone")
    assert [c["value"] for c in store.changes(0)["changes"] if c["field"] == "note"] == ["29"]
    seen, since = [], 0
    while True:
        page = store.changes(since, limit=4)
        seen += page["changes"]
        since = page["cursor"]
        if not page["more"]:
            break
    assert len(seen) == 11 and since == store.cursor


def test_waiting_ends_when_something_changes(store):
    threading.Timer(0.2, lambda: one(store, op("note", "now"))).start()
    start = time.monotonic()
    assert store.changes(0, wait=5)["changes"][0]["value"] == "now"
    assert time.monotonic() - start < 2


def test_everything_survives_a_restart(tmp_path):
    s = Store(tmp_path)
    one(s, op("note", "kept"))
    hub_id, cursor = s.hub_id, s.cursor
    s.close()
    s = Store(tmp_path)
    assert (s.hub_id, s.cursor, note(s)) == (hub_id, cursor, "kept")
    s.close()


def test_nonsense_is_rejected_not_stored(store):
    bad = [op("password", "x"), op("title", "x", entity="wifi"), op("title", 5), op("title", "x", eid="../../etc"), op("title", "x" * 1_000_001), {"opId": 1}, {}]
    assert {r["status"] for r in store.apply(bad, "phone")} == {"rejected"}
    assert store.cursor == 0


def test_the_list_and_search_name_the_language(store):
    one(store, op("title", "Gärtnerei"))
    assert store.library()[0]["lang"] is None
    one(store, op("meta", json.dumps({"startedAt": 1, "durationMs": 2, "lang": "de"})))
    assert store.library()[0]["lang"] == "de" and store.search("gärt")[0]["lang"] == "de"


def test_search_folds_case_and_matches_word_starts(store):
    one(store, op("title", "Gärtnerei"))
    one(store, op("text", "Die Hecke braucht Wasser", entity="segment", eid="g1"))
    assert store.search("GÄRT")[0]["hits"][0]["kind"] == "recording"
    assert store.search("wass heck")[0]["hits"][0]["id"] == "g1"
    assert store.search("ecke") == [] and store.search("%") == []


# -- Over the network --


@pytest.fixture
def hub(tmp_path):
    h = Hub(tmp_path, phone_port=0, browser_port=0, name="Test Mac")
    yield h
    h.close()


def phone(hub, method, path, body=None, credential=None, **headers):
    context = ssl._create_unverified_context()  # the pin is checked by the phone's own tests
    c = http.client.HTTPSConnection("127.0.0.1", hub.phone_port, context=context, timeout=10)
    if credential:
        headers["Authorization"] = f"Bearer {credential}"
    c.request(method, path, body if isinstance(body, bytes) or body is None else json.dumps(body), {k.replace("_", "-"): v for k, v in headers.items()})
    r = c.getresponse()
    data = r.read()
    c.close()
    return r.status, json.loads(data) if data else None


def browser(hub, method, path, body=None, **headers):
    c = http.client.HTTPConnection("127.0.0.1", hub.browser_port, timeout=10)
    home = f"127.0.0.1:{hub.browser_port}"
    all_headers = {"Host": home, **({"Origin": f"http://{home}", "X-Pocket-Libre": "1"} if method == "POST" else {}), **{k.replace("_", "-"): v for k, v in headers.items()}}
    c.request(method, path, json.dumps(body) if body is not None else None, {k: v for k, v in all_headers.items() if v is not None})
    r = c.getresponse()
    data = r.read()
    c.close()
    return r.status, dict(r.getheaders()), data


def enroll(hub, code, device="phone-1", name="Pixel 8", nonce="n" * 24):
    return phone(hub, "POST", "/v1/enroll", {"v": 1, "deviceId": device, "deviceName": name, "nonce": nonce, "proof": proof(code, "phone", hub.fingerprint, device, name, nonce)})


def pair(hub, device="phone-1"):
    hub.listen()
    hub.pairing.open()
    code = hub.pairing.codes[1]
    _, answer = enroll(hub, code, device)
    assert hub.pairing.answer(answer["requestId"], True, hub.store.add_device)
    status, state = phone(hub, "GET", f"/v1/enroll/{answer['requestId']}", X_Proof=proof(code, "poll", hub.fingerprint, answer["requestId"]))
    assert (status, state["status"], state["name"]) == (200, "approved", "Test Mac")
    return state["credential"]


def test_nothing_listens_for_phones_until_asked(hub):
    assert hub.phone is None
    hub.listen()
    hub.pairing.open()
    hub.pairing.close()
    hub.rest()
    assert hub.phone is None


def test_a_code_works_once_and_needs_a_click(hub):
    hub.listen()
    hub.pairing.open()
    code = hub.pairing.codes[1]
    status, answer = enroll(hub, code)
    assert status == 200
    assert answer["proof"] == proof(code, "mac", hub.fingerprint, answer["requestId"], "n" * 24)
    assert enroll(hub, code, "someone-else")[0] == 403
    path, good = f"/v1/enroll/{answer['requestId']}", proof(code, "poll", hub.fingerprint, answer["requestId"])
    assert phone(hub, "GET", path, X_Proof="x")[0] == 403
    assert phone(hub, "GET", path, X_Proof=good)[1] == {"status": "pending", "credential": None}
    hub.pairing.answer(answer["requestId"], False, hub.store.add_device)
    assert phone(hub, "GET", path, X_Proof=good)[1]["status"] == "declined"
    assert hub.store.devices() == []


def test_guessing_closes_the_door(hub):
    hub.listen()
    hub.pairing.open()
    code = hub.pairing.codes[1]
    for _ in range(5):
        assert enroll(hub, "WRONGWRONG12")[0] == 403
    assert enroll(hub, code)[0] == 403


def test_an_old_code_is_refused(hub):
    hub.listen()
    hub.pairing.open()
    hub.pairing.until = time.monotonic() - 1
    assert enroll(hub, hub.pairing.codes[0])[0] == 403


def test_two_phones_and_unpairing_one(hub):
    a, b = pair(hub), pair(hub, "phone-2")
    assert phone(hub, "GET", "/v1/status")[0] == 401
    assert phone(hub, "GET", "/v1/status", credential="wrong")[0] == 401
    assert phone(hub, "POST", "/v1/ops", {"ops": [op("note", "from a")]}, a)[1]["results"][0]["status"] == "applied"
    assert phone(hub, "GET", "/v1/changes?since=0&wait=0", credential=b)[1]["changes"][0]["device"] == "phone-1"
    hub.store.remove_device("phone-1")
    assert phone(hub, "GET", "/v1/status", credential=a)[0] == 401
    assert phone(hub, "POST", "/v1/unpair", b"", b)[0] == 200
    assert phone(hub, "GET", "/v1/status", credential=b)[0] == 401


def test_credentials_are_not_stored_readably(hub, tmp_path):
    credential = pair(hub)
    hub.store.db.execute("PRAGMA wal_checkpoint(FULL)")
    assert all(credential.encode() not in f.read_bytes() for f in tmp_path.iterdir() if f.is_file())
    if os.name == "posix":
        assert (tmp_path / "key.pem").stat().st_mode & 0o077 == 0
        assert (tmp_path / "notes.db").stat().st_mode & 0o077 == 0


def test_relaunch_keeps_certificate_and_phone(tmp_path):
    h = Hub(tmp_path, 0, 0, "Test Mac")
    credential, fingerprint = pair(h), h.fingerprint
    h.close()
    h = Hub(tmp_path, 0, 0)
    assert h.fingerprint == fingerprint and h.phone is not None
    assert phone(h, "GET", "/v1/status", credential=credential)[0] == 200
    h.close()


def test_audio_resumes_and_is_checked(hub):
    credential = pair(hub)
    data = os.urandom(300_000)
    path = f"/v1/audio/r1?size={len(data)}&sha256={hashlib.sha256(data).hexdigest()}"
    assert phone(hub, "PUT", path + "&offset=0", data[:200_000], credential)[1] == {"received": 200_000, "complete": False}
    assert phone(hub, "PUT", path + "&offset=0", data[:200_000], credential)[1]["received"] == 200_000
    assert hub.store.audio_path("r1") is None, "half a file is not offered"
    assert phone(hub, "GET", path, credential=credential)[1]["received"] == 200_000
    assert phone(hub, "PUT", path + "&offset=200000", data[200_000:], credential)[1]["complete"]
    assert hub.store.audio_path("r1").read_bytes() == data
    wrong = f"/v1/audio/r2?size=3&sha256={'0' * 64}&offset=0"
    assert phone(hub, "PUT", wrong, b"abc", credential)[0] == 422
    assert not list(hub.store.audio_dir.glob("r2*"))
    assert phone(hub, "PUT", "/v1/audio/%2E%2E?size=3&sha256=" + "0" * 64, b"abc", credential)[0] == 400


def test_the_page_needs_the_one_time_link(hub):
    assert browser(hub, "GET", "/api/library")[0] == 401
    token = hub.one_time_token()
    status, headers, _ = browser(hub, "POST", "/api/enter", {"token": token})
    assert status == 200 and "HttpOnly" in headers["Set-Cookie"] and "SameSite=Strict" in headers["Set-Cookie"]
    cookie = headers["Set-Cookie"].split(";")[0]
    assert browser(hub, "POST", "/api/enter", {"token": token})[0] == 401
    assert browser(hub, "GET", "/api/library", Cookie=cookie)[0] == 200
    # Another site, a rebound name, and a form post.
    assert browser(hub, "GET", "/api/library", Cookie=cookie, Origin="https://evil.example")[0] == 403
    assert browser(hub, "GET", "/api/library", Cookie=cookie, Host="evil.example")[0] == 403
    assert browser(hub, "POST", "/api/edit", {"ops": []}, Cookie=cookie, X_Pocket_Libre=None)[0] == 403
    assert browser(hub, "POST", "/api/edit", {"ops": []}, Cookie=cookie, Origin=None)[0] == 403
    assert browser(hub, "POST", "/api/edit", {"ops": [op("note", "hi")]}, Cookie=cookie)[0] == 200


def test_the_page_is_not_served_to_the_network(hub):
    pair(hub)
    assert hub.browser.server_address[0] == "127.0.0.1"
    for path in ("/", "/api/library", "/api/pair"):
        assert phone(hub, "GET", path)[0] == 401


def test_page_shows_the_code_that_pairs(hub):
    cookie = browser(hub, "POST", "/api/enter", {"token": hub.one_time_token()})[1]["Set-Cookie"].split(";")[0]
    view = json.loads(browser(hub, "POST", "/api/pair", {"action": "open"}, Cookie=cookie)[2])
    assert re.fullmatch(r"([0-9A-Z]{4}-){2}[0-9A-Z]{4}", view["code"]) and view["qr"].startswith("pocketlibre://pair?v=1&h=")
    assert b"<svg" in browser(hub, "GET", "/api/qr", Cookie=cookie)[2]
    assert enroll(hub, view["code"].replace("-", ""))[0] == 200
    view = json.loads(browser(hub, "GET", "/api/pair", Cookie=cookie)[2])
    assert (view["state"], view["name"]) == ("asking", "Pixel 8")


def test_a_stuck_client_does_not_block_others(hub):
    import socket

    credential = pair(hub)
    with socket.create_connection(("127.0.0.1", hub.phone_port)):
        start = time.monotonic()
        assert phone(hub, "GET", "/v1/status", credential=credential)[0] == 200
        assert time.monotonic() - start < 3
