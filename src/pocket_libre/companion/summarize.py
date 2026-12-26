"""What the offline model is asked, and what is accepted as an answer.

The prompts in `prompts/` were tuned and scored on Italian, German and English
transcripts. Changing a byte of them makes those scores meaningless.
"""

from __future__ import annotations

import json
import re
from collections.abc import Callable
from dataclasses import dataclass, replace
from pathlib import Path

PROMPTS = Path(__file__).parent / "prompts"
LANGUAGES = {"it": "Italian", "de": "German", "en": "English"}
STATUSES = ("open", "done", "cancelled", "only_an_idea")
SUMMARY_TOKENS = 400
TODO_TOKENS = 1_200
# The chat template's own tokens, and some room for counting line by line.
MARGIN = 96
# An agreement right after a cut needs the question before it.
OVERLAP = 4

TODO_SCHEMA = {
    "type": "object",
    "properties": {
        "todos": {
            "type": "array",
            "items": {
                "type": "object",
                "properties": {
                    "task": {"type": "string"},
                    "line": {"type": "string", "pattern": "^s[0-9]{1,5}$"},
                    "outcome": {"type": "string"},
                    "status": {"type": "string", "enum": list(STATUSES)},
                },
                "required": ["task", "line", "outcome", "status"],
                "additionalProperties": False,
            },
        },
    },
    "required": ["todos"],
    "additionalProperties": False,
}

# Common words that the other two languages don't have.
_TELLING = {
    "it": {"il", "che", "di", "non", "è", "per", "una", "sono", "con", "poi", "anche", "gli", "della", "ho", "ma", "questo", "devo", "allora"},
    "de": {"der", "und", "das", "ist", "nicht", "ich", "wir", "ein", "eine", "mit", "auf", "auch", "noch", "dann", "haben", "aber", "muss", "zu"},
    "en": {"the", "and", "is", "of", "that", "it", "you", "we", "have", "this", "for", "not", "with", "are", "but", "what", "will", "to"},
}


class AnswerError(Exception):
    """The model answered, but not with something that can be used."""


@dataclass(frozen=True)
class Line:
    id: str
    speaker: str
    text: str
    label: str = ""

    def __str__(self) -> str:
        return f"{self.label} | {self.speaker} | {self.text}"


# Prompt, JSON schema or None, most tokens to write -> answer, and whether it was cut short.
Ask = Callable[[str, "dict | None", int], "tuple[str, bool]"]
Count = Callable[[str], int]


def detect(lines: list[Line]) -> str | None:
    words = re.findall(r"\w+", " ".join(x.text for x in lines).casefold())
    hits = {code: sum(w in telling for w in words) for code, telling in _TELLING.items()}
    best = max(hits, key=lambda code: hits[code])
    return best if hits[best] else None


def language_of(code: str | None, lines: list[Line]) -> str | None:
    """The phone knows what is spoken. Without its word for it, common words decide."""
    code = (code or "").lower().split("-")[0]
    return code if code and code != "auto" else detect(lines)


def render(name: str, language: str | None, transcript: str) -> str:
    example = PROMPTS / f"example-outcome-{language if language in LANGUAGES else 'en'}.txt"
    values = {
        "LANG": LANGUAGES.get(language or "", "the language of the transcript"),
        "EXAMPLE": example.read_text(encoding="utf-8").strip(),
        "TRANSCRIPT": transcript.strip(),
    }
    # In one pass, so that braces in a transcript stay what they are.
    template = (PROMPTS / name).read_text(encoding="utf-8")
    return re.sub(r"\{(LANG|EXAMPLE|TRANSCRIPT)\}", lambda m: values[m[1]], template)


def label(lines: list[Line]) -> list[Line]:
    """Numbers the lines and keeps each on one line, so none can pose as another."""
    return [
        replace(x, label=f"s{i}", text=" ".join(x.text.split()), speaker=" ".join(x.speaker.replace("|", "/").split()) or "Speaker")
        for i, x in enumerate(lines, 1)
    ]


def split(lines: list[Line], room: int, count: Count, overlap: int = 0) -> list[list[Line]]:
    """Parts of at most [room] tokens. Each starts with the last [overlap] lines of the one before, if they fit."""
    pieces: list[tuple[Line, int]] = []
    todo = list(reversed(lines))
    while todo:
        line = todo.pop()
        cost = count(f"{line}\n")
        if cost > room and len(line.text) > 1:
            middle = len(line.text) // 2
            cut = line.text.rfind(" ", 1, middle) if " " in line.text[1:middle] else middle
            todo += [replace(line, text=line.text[cut:].strip()), replace(line, text=line.text[:cut])]
        else:
            pieces.append((line, cost))
    parts: list[list[tuple[Line, int]]] = [[]]
    for piece in pieces:
        if parts[-1] and sum(c for _, c in parts[-1]) + piece[1] > room:
            tail = parts[-1][-overlap:] if overlap else []
            while tail and sum(c for _, c in tail) + piece[1] > room // 2:
                tail = tail[1:]
            parts.append(list(tail))
        parts[-1].append(piece)
    return [[line for line, _ in part] for part in parts]


def parse_todos(answer: str, lines: list[Line]) -> list[dict]:
    """Only entries that point at a line the model was given; anything else has no ground."""
    try:
        entries = json.loads(answer)["todos"]
    except (ValueError, KeyError, TypeError):
        raise AnswerError("The model's answer couldn't be read.") from None
    if not isinstance(entries, list):
        raise AnswerError("The model's answer couldn't be read.")
    known = {x.label: x.id for x in lines}
    out: list[dict] = []
    for e in entries:
        if not isinstance(e, dict) or not all(isinstance(e.get(k), str) for k in ("task", "line", "status")):
            continue
        task, line = " ".join(e["task"].split()), e["line"]
        if not task or line not in known or e["status"] not in STATUSES:
            continue
        found = {"task": task, "line": known[line], "outcome": str(e.get("outcome") or "").strip(), "status": e["status"]}
        if found not in out:
            out.append(found)
    return out


def _alike(a: dict, b: dict) -> bool:
    """The same words, or most of them about the same line. "Call Marco about the invoice" isn't "Call Marco about the car"."""
    x, y = (set(re.findall(r"\w+", t["task"].casefold())) for t in (a, b))
    return x == y or (a["line"] == b["line"] and len(x & y) >= 0.5 * max(len(x), len(y)))


class Writer:
    """Fits a transcript of any length into the model's context, one question after the other."""

    def __init__(self, ask: Ask, count: Count, context: int, progress: Callable[[int, int], None] = lambda step, steps: None):
        self.ask, self.count, self.context, self.progress = ask, count, context, progress
        self.step = self.steps = 0

    def _room(self, name: str, language: str | None, answer: int) -> int:
        room = self.context - self.count(render(name, language, "")) - answer - MARGIN
        if room < 256:
            raise AnswerError("The model's context is too small for the prompt.")
        return room

    def _asked(self, prompt: str, schema: dict | None, tokens: int) -> tuple[str, bool]:
        answer = self.ask(prompt, schema, tokens)
        self.step += 1
        self.progress(self.step, self.steps)
        return answer

    def write(self, lines: list[Line], code: str | None, want: tuple[str, ...]) -> dict:
        lines = label(lines)
        language = language_of(code, lines)
        texts = split(lines, self._room("summary-v1.txt", language, SUMMARY_TOKENS), self.count) if "summary" in want else []
        lists = split(lines, self._room("todos-v6-outcome.txt", language, TODO_TOKENS), self.count, OVERLAP) if "todos" in want else []
        self.steps = len(texts) + (len(texts) > 1) + len(lists)
        self.progress(0, self.steps)
        out: dict = {"language": language}
        if "summary" in want:
            out["summary"] = self._summary(texts, language)
        if "todos" in want:
            out["todos"] = self._todos(lists, language)
        return out

    def _summary(self, parts: list[list[Line]], language: str | None) -> str:
        while True:
            texts = []
            for part in parts:
                text, cut = self._asked(render("summary-v1.txt", language, "\n".join(map(str, part))), None, SUMMARY_TOKENS)
                if cut:
                    text = re.sub(r"(?s)(.*[.!?]).*", r"\1", text)
                if not text.strip():
                    raise AnswerError("The model gave no answer.")
                texts.append(text.strip())
            if len(texts) == 1:
                return texts[0]
            # A summary of the summaries, which ends because each is much shorter than its part.
            merged = label([Line("", f"Part {i}", t) for i, t in enumerate(texts, 1)])
            parts = split(merged, self._room("summary-v1.txt", language, SUMMARY_TOKENS), self.count)
            self.steps = max(self.steps, self.step + len(parts) + (len(parts) > 1))

    def _todos(self, parts: list[list[Line]], language: str | None) -> list[dict]:
        out: list[dict] = []
        for part in parts:
            before = len(out)
            for t in self._extract(part, language):
                same = next((o for o in out[:before] if _alike(t, o)), None)
                if same is None:
                    out.append(t)
                else:
                    # Seen in the part before as well. This one knows more about how it ended.
                    same.update(outcome=t["outcome"], status=t["status"])
        return out

    def _extract(self, part: list[Line], language: str | None) -> list[dict]:
        answer, cut = self._asked(render("todos-v6-outcome.txt", language, "\n".join(map(str, part))), TODO_SCHEMA, TODO_TOKENS)
        if not cut:
            return parse_todos(answer, part)
        if len(part) < 2:
            raise AnswerError("The model's answer was too long.")
        self.steps += 2
        half = len(part) // 2
        return self._extract(part[:half], language) + self._extract(part[half:], language)
