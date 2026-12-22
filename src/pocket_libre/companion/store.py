"""The companion's copy of the notes, and the rules for merging edits.

Every field has a revision. An edit names the revision it was made on; if the
field has moved on since, both versions are kept until someone picks one.
"""

from __future__ import annotations

import hashlib
import hmac
import json
import os
import re
import secrets
import sqlite3
import threading
import time
import uuid
from pathlib import Path

MAC = "mac"

FIELDS = {
    "recording": {"title", "meta", "note"},
    "segment": {"base", "text", "speaker"},
    "speaker": {"label", "name"},
    "bookmark": {"time", "label"},
    "task": {"text", "done", "link"},
    "summary": {"data"},
}
# Written by people, so two versions are worth asking about. For the rest the latest wins.
HUMAN = {
    ("recording", "title"), ("recording", "note"), ("segment", "text"),
    ("speaker", "name"), ("bookmark", "label"), ("task", "text"),
}
MAX_VALUE = 1_000_000
ID = re.compile(r"[A-Za-z0-9_-]{1,64}\Z")
SESSION_DAYS = 30

SCHEMA = """
CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY, v TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS fields(
  entity TEXT, entityId TEXT, field TEXT, recordingId TEXT NOT NULL,
  value TEXT, rev INTEGER NOT NULL, device TEXT NOT NULL,
  PRIMARY KEY(entity, entityId, field));
CREATE INDEX IF NOT EXISTS fields_recording ON fields(recordingId);
CREATE TABLE IF NOT EXISTS tombstones(entityId TEXT PRIMARY KEY, ts INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS conflicts(
  entity TEXT, entityId TEXT, field TEXT, recordingId TEXT NOT NULL,
  other TEXT, otherDevice TEXT NOT NULL, rev INTEGER NOT NULL,
  PRIMARY KEY(entity, entityId, field));
CREATE TABLE IF NOT EXISTS log(
  seq INTEGER PRIMARY KEY AUTOINCREMENT, topic TEXT NOT NULL,
  entity TEXT NOT NULL, entityId TEXT NOT NULL, field TEXT NOT NULL, body TEXT NOT NULL,
  UNIQUE(topic, entity, entityId, field));
CREATE TABLE IF NOT EXISTS ops(opId TEXT PRIMARY KEY, rev INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS devices(
  id TEXT PRIMARY KEY, name TEXT NOT NULL, secret TEXT NOT NULL, added INTEGER NOT NULL, seen INTEGER);
CREATE TABLE IF NOT EXISTS sessions(hash TEXT PRIMARY KEY, created INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS audio(recordingId TEXT PRIMARY KEY, sha256 TEXT NOT NULL, size INTEGER NOT NULL);
"""


class AudioError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status


def _hash(secret: str) -> str:
    return hashlib.sha256(secret.encode()).hexdigest()


class Store:
    def __init__(self, home: Path):
        self.home = home
        home.mkdir(parents=True, exist_ok=True)
        os.chmod(home, 0o700)
        self.audio_dir = home / "audio"
        self.audio_dir.mkdir(exist_ok=True)
        self.lock = threading.RLock()
        self.changed = threading.Condition(self.lock)
        self.closing = False
        self.db = sqlite3.connect(home / "notes.db", check_same_thread=False, isolation_level=None)
        os.chmod(home / "notes.db", 0o600)
        self.db.row_factory = sqlite3.Row
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.executescript(SCHEMA)
        if self.get("hubId") is None:
            self.put("hubId", str(uuid.uuid4()))

    def close(self) -> None:
        with self.changed:
            self.closing = True
            self.changed.notify_all()
            self.db.close()

    def get(self, key: str, default: str | None = None) -> str | None:
        with self.lock:
            row = self.db.execute("SELECT v FROM kv WHERE k=?", (key,)).fetchone()
        return row["v"] if row else default

    def put(self, key: str, value: str) -> None:
        with self.lock:
            self.db.execute("INSERT OR REPLACE INTO kv VALUES(?,?)", (key, value))

    @property
    def hub_id(self) -> str:
        return self.get("hubId") or ""

    @property
    def cursor(self) -> int:
        with self.lock:
            row = self.db.execute("SELECT seq FROM sqlite_sequence WHERE name='log'").fetchone()
        return row["seq"] if row else 0

    # -- Edits --

    def _log(self, topic: str, entity: str, entity_id: str, field: str, body: dict) -> int:
        """Only the latest state of each field is kept: catching up needs no history."""
        self.db.execute("DELETE FROM log WHERE topic=? AND entity=? AND entityId=? AND field=?", (topic, entity, entity_id, field))
        cur = self.db.execute("INSERT INTO log(topic,entity,entityId,field,body) VALUES(?,?,?,?,?)", (topic, entity, entity_id, field, json.dumps(body)))
        return int(cur.lastrowid or 0)

    def is_deleted(self, *ids: str) -> bool:
        with self.lock:
            return any(i and self.db.execute("SELECT 1 FROM tombstones WHERE entityId=?", (i,)).fetchone() for i in ids)

    def apply(self, ops: list[dict], device: str) -> list[dict]:
        results = []
        with self.changed:
            before = self.cursor
            self.db.execute("BEGIN IMMEDIATE")
            try:
                for op in ops:
                    status, rev = self._apply(op, device)
                    results.append({"opId": str(op.get("opId", "")), "status": status, "rev": rev})
                self.db.execute("COMMIT")
            except BaseException:
                self.db.execute("ROLLBACK")
                raise
            for op, result in zip(ops, results, strict=True):
                if op.get("kind") == "delete" and op.get("entity") == "recording" and result["status"] == "applied":
                    self._drop_audio(op["entityId"])
            if self.cursor != before:
                self.changed.notify_all()
        return results

    def _apply(self, op: dict, device: str) -> tuple[str, int]:
        op_id, entity, entity_id = op.get("opId"), op.get("entity"), op.get("entityId")
        recording, field, value = op.get("recordingId") or "", op.get("field") or "", op.get("value")
        kind, base = op.get("kind", "set"), op.get("baseRev", 0)
        if not (isinstance(op_id, str) and ID.match(op_id)):
            return "rejected", 0
        seen = self.db.execute("SELECT rev FROM ops WHERE opId=?", (op_id,)).fetchone()
        if seen:
            return "duplicate", seen["rev"]
        if (
            entity not in FIELDS
            or not (isinstance(entity_id, str) and ID.match(entity_id))
            or not (isinstance(recording, str) and (not recording or ID.match(recording)))
            or not isinstance(base, int)
        ):
            return "rejected", 0

        if kind == "delete":
            rev = self._delete(entity, entity_id, recording, device)
        elif kind != "set" or field not in FIELDS[entity] or not (value is None or isinstance(value, str)) or len(value or "") > MAX_VALUE:
            return "rejected", 0
        elif self.is_deleted(entity_id, recording):
            return "deleted", 0
        else:
            status, rev = self._set(entity, entity_id, recording, field, value, base, device)
            if status == "conflict":
                # Not remembered as done: the same edit repeated finds the same conflict.
                return status, rev
        self.db.execute("INSERT INTO ops VALUES(?,?)", (op_id, rev))
        return "applied", rev

    def _set(self, entity: str, entity_id: str, recording: str, field: str, value: str | None, base: int, device: str) -> tuple[str, int]:
        key = (entity, entity_id, field)
        now = self.db.execute("SELECT * FROM fields WHERE entity=? AND entityId=? AND field=?", key).fetchone()
        clash = self.db.execute("SELECT * FROM conflicts WHERE entity=? AND entityId=? AND field=?", key).fetchone()
        rev = now["rev"] if now else 0
        head = {"kind": "set", "entity": entity, "entityId": entity_id, "recordingId": recording, "field": field, "device": device}
        if now is None or now["value"] != value:
            if now is not None and base < rev and (entity, field) in HUMAN:
                rev = self._log("conflict", *key, {
                    **head, "kind": "conflict", "value": now["value"], "device": now["device"], "other": value, "otherDevice": device,
                })
                self.db.execute("INSERT OR REPLACE INTO conflicts VALUES(?,?,?,?,?,?,?)", (*key, recording, value, device, rev))
                return "conflict", rev
            rev = self._log("set", *key, {**head, "value": value})
            self.db.execute("INSERT OR REPLACE INTO fields VALUES(?,?,?,?,?,?,?)", (*key, recording, value, rev, device))
        if clash and base >= clash["rev"]:
            self.db.execute("DELETE FROM conflicts WHERE entity=? AND entityId=? AND field=?", key)
            self._log("conflict", *key, {**head, "kind": "conflict", "resolved": True})
        elif clash and (now is None or now["value"] != value):
            # Edited by someone who hasn't seen the clash yet: it stays, next to the new text.
            seq = self._log("conflict", *key, {**head, "kind": "conflict", "value": value, "other": clash["other"], "otherDevice": clash["otherDevice"]})
            self.db.execute("UPDATE conflicts SET rev=? WHERE entity=? AND entityId=? AND field=?", (seq, *key))
        return "applied", rev

    def _delete(self, entity: str, entity_id: str, recording: str, device: str) -> int:
        gone = [entity_id]
        if entity == "recording":
            gone += [r["entityId"] for r in self.db.execute("SELECT DISTINCT entityId FROM fields WHERE recordingId=?", (entity_id,))]
        for one in gone:
            self.db.execute("INSERT OR IGNORE INTO tombstones VALUES(?,?)", (one, int(time.time())))
            for table in ("fields", "conflicts", "log"):
                self.db.execute(f"DELETE FROM {table} WHERE entityId=?", (one,))  # noqa: S608
        return self._log("delete", entity, entity_id, "", {"kind": "delete", "entity": entity, "entityId": entity_id, "recordingId": recording, "device": device})

    def changes(self, since: int, wait: float = 0, limit: int = 500, device: str | None = None) -> dict:
        deadline = time.monotonic() + wait
        with self.changed:
            while not self.closing and self.cursor <= since and (device is None or self.is_paired(device)):
                left = deadline - time.monotonic()
                if left <= 0:
                    break
                self.changed.wait(left)
            if self.closing:
                return {"changes": [], "cursor": since, "more": False}
            rows = self.db.execute("SELECT seq, body FROM log WHERE seq>? ORDER BY seq LIMIT ?", (since, limit + 1)).fetchall()
            more = len(rows) > limit
            rows = rows[:limit]
            cursor = rows[-1]["seq"] if more else max(self.cursor, since)
        return {"changes": [{**json.loads(r["body"]), "seq": r["seq"], "rev": r["seq"]} for r in rows], "cursor": cursor, "more": more}

    def wait_past(self, since: int, seconds: float) -> int:
        """Holds until something is newer than [since], and says how far things are."""
        with self.changed:
            if not self.closing and self.cursor <= since:
                self.changed.wait(seconds)
            return since if self.closing else self.cursor

    # -- Reading --

    def _entities(self, where: str, args: tuple) -> dict[str, dict[str, dict]]:
        out: dict[str, dict[str, dict]] = {}
        for r in self.db.execute(f"SELECT * FROM fields WHERE {where}", args):  # noqa: S608
            item = out.setdefault(r["entity"], {}).setdefault(r["entityId"], {"id": r["entityId"], "recordingId": r["recordingId"], "revs": {}})
            item[r["field"]] = r["value"]
            item["revs"][r["field"]] = r["rev"]
        return out

    @staticmethod
    def _json(text: str | None) -> dict:
        try:
            value = json.loads(text or "")
        except ValueError:
            return {}
        return value if isinstance(value, dict) else {}

    def _line(self, r: dict) -> dict:
        meta = self._json(r.get("meta"))
        return {
            "id": r["id"], "title": r.get("title") or "Recording", "note": r.get("note") or "", "revs": r["revs"],
            "startedAt": meta.get("startedAt", 0), "durationMs": meta.get("durationMs", 0), "lang": meta.get("lang"),
        }

    def library(self) -> list[dict]:
        with self.lock:
            found = self._entities("entity='recording'", ()).get("recording", {})
            audio = {r["recordingId"] for r in self.db.execute("SELECT recordingId FROM audio")}
            lines = []
            for r in found.values():
                line = self._line(r)
                texts = self.db.execute(
                    "SELECT t.value FROM fields t JOIN fields b ON b.entity='segment' AND b.entityId=t.entityId AND b.field='base' "
                    "WHERE t.recordingId=? AND t.entity='segment' AND t.field='text' ORDER BY json_extract(b.value,'$.i') LIMIT 3",
                    (r["id"],),
                )
                line.update(excerpt=" ".join(t["value"] or "" for t in texts)[:180], audio=r["id"] in audio)
                lines.append(line)
        return sorted(lines, key=lambda x: -x["startedAt"])

    def recording(self, recording_id: str) -> dict | None:
        with self.lock:
            found = self._entities("recordingId=?", (recording_id,))
            r = found.get("recording", {}).get(recording_id)
            if r is None:
                return None
            clashes = [dict(c) for c in self.db.execute("SELECT * FROM conflicts WHERE recordingId=?", (recording_id,))]
            for c in clashes:
                row = self.db.execute("SELECT value FROM fields WHERE entity=? AND entityId=? AND field=?", (c["entity"], c["entityId"], c["field"])).fetchone()
                c["current"] = row["value"] if row else None
            audio = self.db.execute("SELECT 1 FROM audio WHERE recordingId=?", (recording_id,)).fetchone()
        segments = []
        for s in found.get("segment", {}).values():
            base = self._json(s.get("base"))
            segments.append({"id": s["id"], "i": base.get("i", 0), "s": base.get("s", 0), "e": base.get("e", 0), "text": s.get("text") or "", "speaker": s.get("speaker"), "revs": s["revs"]})
        speakers = [
            {"id": s["id"], "number": int(s.get("label") or 0), "name": s.get("name"), "revs": s["revs"]}
            for s in found.get("speaker", {}).values()
        ]
        bookmarks = [{"id": b["id"], "time": int(b.get("time") or 0), "label": b.get("label") or "", "revs": b["revs"]} for b in found.get("bookmark", {}).values()]
        summary = next(iter(found.get("summary", {}).values()), None)
        return {
            **self._line(r), "audio": audio is not None, "conflicts": clashes,
            "segments": sorted(segments, key=lambda s: (s["i"], s["s"])),
            "speakers": sorted(speakers, key=lambda s: s["number"]),
            "bookmarks": sorted(bookmarks, key=lambda b: b["time"]),
            "tasks": self._tasks(found.get("task", {}).values()),
            "summary": self._json(summary.get("data")) if summary else None,
        }

    def _tasks(self, rows) -> list[dict]:
        out = []
        for t in rows:
            link = self._json(t.get("link"))
            out.append({"id": t["id"], "recordingId": t["recordingId"], "text": t.get("text") or "", "done": t.get("done") == "true", "timeMs": link.get("timeMs"), "revs": t["revs"]})
        return sorted(out, key=lambda t: (t["done"], min(t["revs"].values(), default=0)))

    def tasks(self) -> list[dict]:
        with self.lock:
            tasks = self._tasks(self._entities("entity='task'", ()).get("task", {}).values())
            for t in tasks:
                row = self.db.execute("SELECT value FROM fields WHERE entity='recording' AND entityId=? AND field='title'", (t["recordingId"],)).fetchone()
                t["title"] = row["value"] if row else None
        return tasks

    def search(self, query: str) -> list[dict]:
        words = [w for w in re.split(r"\W+", query.casefold()) if w][:8]
        if not words:
            return []
        rank = {("recording", "title"): 0, ("recording", "note"): 1, ("speaker", "name"): 2, ("bookmark", "label"): 3, ("task", "text"): 4, ("segment", "text"): 5}
        hits: dict[str, list[dict]] = {}
        with self.lock:
            for r in self.db.execute("SELECT entity,entityId,field,recordingId,value FROM fields WHERE value IS NOT NULL AND field IN ('title','note','name','label','text')"):
                key = (r["entity"], r["field"])
                if key not in rank:
                    continue
                text = r["value"].casefold()
                if all(re.search(r"(?<!\w)" + re.escape(w), text) for w in words):
                    hits.setdefault(r["recordingId"], []).append({"kind": r["entity"] if r["field"] != "note" else "note", "id": r["entityId"], "text": r["value"][:300], "rank": rank[key]})
            lines = {x["id"]: x for x in self.library() if x["id"] in hits}
        out = [{**lines[i], "hits": sorted(h, key=lambda x: x["rank"])[:20]} for i, h in hits.items() if i in lines]
        return sorted(out, key=lambda x: -x["startedAt"])

    # -- Phones --

    def add_device(self, device_id: str, name: str) -> str:
        credential = secrets.token_urlsafe(32)
        with self.lock:
            self.db.execute("INSERT OR REPLACE INTO devices VALUES(?,?,?,?,NULL)", (device_id, name, _hash(credential), int(time.time())))
        return credential

    def device_for(self, credential: str) -> str | None:
        wanted = _hash(credential)
        with self.lock:
            for row in self.db.execute("SELECT id, secret FROM devices").fetchall():
                if hmac.compare_digest(row["secret"], wanted):
                    self.db.execute("UPDATE devices SET seen=? WHERE id=?", (int(time.time()), row["id"]))
                    return row["id"]
        return None

    def is_paired(self, device_id: str) -> bool:
        with self.lock:
            return self.db.execute("SELECT 1 FROM devices WHERE id=?", (device_id,)).fetchone() is not None

    def devices(self) -> list[dict]:
        with self.lock:
            return [dict(r) for r in self.db.execute("SELECT id,name,added,seen FROM devices ORDER BY added")]

    def remove_device(self, device_id: str) -> None:
        with self.changed:
            self.db.execute("DELETE FROM devices WHERE id=?", (device_id,))
            self.changed.notify_all()

    # -- The browser --

    def add_session(self) -> str:
        token = secrets.token_urlsafe(32)
        with self.lock:
            self.db.execute("DELETE FROM sessions WHERE created<?", (int(time.time()) - SESSION_DAYS * 86400,))
            self.db.execute("INSERT INTO sessions VALUES(?,?)", (_hash(token), int(time.time())))
        return token

    def has_session(self, token: str) -> bool:
        with self.lock:
            return self.db.execute("SELECT 1 FROM sessions WHERE hash=? AND created>?", (_hash(token), int(time.time()) - SESSION_DAYS * 86400)).fetchone() is not None

    # -- Audio --

    def audio_path(self, recording_id: str) -> Path | None:
        with self.lock:
            known = self.db.execute("SELECT 1 FROM audio WHERE recordingId=?", (recording_id,)).fetchone()
        path = self.audio_dir / recording_id
        return path if known and path.exists() else None

    def _drop_audio(self, recording_id: str) -> None:
        self.db.execute("DELETE FROM audio WHERE recordingId=?", (recording_id,))
        for path in (self.audio_dir / recording_id, self.audio_dir / f"{recording_id}.part"):
            path.unlink(missing_ok=True)

    def audio_status(self, recording_id: str, size: int, sha256: str) -> dict:
        """Where to go on. Audio of a recording deleted here counts as done, so the phone doesn't keep offering it."""
        with self.lock:
            row = self.db.execute("SELECT * FROM audio WHERE recordingId=?", (recording_id,)).fetchone()
            if self.is_deleted(recording_id) or (row and row["sha256"] == sha256 and self.audio_path(recording_id)):
                return {"received": size, "complete": True}
            part = self.audio_dir / f"{recording_id}.part"
            have = part.stat().st_size if part.exists() else 0
            if have > size:
                part.unlink()
                have = 0
        return {"received": have, "complete": False}

    def audio_write(self, recording_id: str, size: int, sha256: str, offset: int, data: bytes) -> dict:
        with self.lock:
            state = self.audio_status(recording_id, size, sha256)
            if state["complete"] or offset != state["received"]:
                return state
            if offset + len(data) > size:
                raise AudioError(400, "too much data")
            part = self.audio_dir / f"{recording_id}.part"
            try:
                with open(part, "ab") as f:
                    f.write(data)
            except OSError as e:
                raise AudioError(507, "no space") from e
            if offset + len(data) < size:
                return {"received": offset + len(data), "complete": False}
            digest = hashlib.sha256()
            with open(part, "rb") as f:
                while block := f.read(1 << 20):
                    digest.update(block)
            if digest.hexdigest() != sha256:
                part.unlink()
                raise AudioError(422, "checksum mismatch")
            os.replace(part, self.audio_dir / recording_id)
            self.db.execute("INSERT OR REPLACE INTO audio VALUES(?,?,?)", (recording_id, sha256, size))
            self.changed.notify_all()
        return {"received": size, "complete": True}
