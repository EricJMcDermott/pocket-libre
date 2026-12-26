"""Diarization extra bounds and pyannote Pipeline auth kwargs (#57)."""

import sys
import types
from pathlib import Path
from unittest.mock import MagicMock

from packaging.requirements import Requirement
from packaging.version import Version

try:
    import tomllib
except ModuleNotFoundError:  # Python 3.10
    import tomli as tomllib

from pocket_libre import diarize as diarize_mod
from pocket_libre.diarize import (
    PYANNOTE_PIPELINE,
    SpeakerSegment,
    diarize_pyannote,
    load_pyannote_pipeline,
)

ROOT = Path(__file__).resolve().parents[1]


def _diarize_extras() -> dict[str, Requirement]:
    data = tomllib.loads((ROOT / "pyproject.toml").read_text(encoding="utf-8"))
    reqs = [Requirement(r) for r in data["project"]["optional-dependencies"]["diarize"]]
    return {req.name: req for req in reqs}


def test_diarize_extra_pins_compatible_pyannote_stack():
    """Fresh `pip install '.[diarize]'` must not resolve the broken 4.x / torch 2.6+ stack."""
    extras = _diarize_extras()

    assert set(extras) >= {
        "pyannote.audio",
        "torch",
        "torchaudio",
        "huggingface_hub",
    }

    pyannote = extras["pyannote.audio"].specifier
    assert Version("3.1.0") in pyannote
    assert Version("3.4.0") in pyannote
    assert Version("4.0.0") not in pyannote

    for name in ("torch", "torchaudio"):
        spec = extras[name].specifier
        assert Version("2.0.0") in spec
        assert Version("2.5.1") in spec
        assert Version("2.6.0") not in spec

    hub = extras["huggingface_hub"].specifier
    assert Version("0.13.0") in hub
    assert Version("0.36.2") in hub
    assert Version("1.0.0") not in hub


class _PipelineV3:
    """Mirrors pyannote.audio 3.x: only use_auth_token."""

    @staticmethod
    def from_pretrained(model_id, use_auth_token=None):
        pipe = MagicMock(name="pipeline")
        pipe._model_id = model_id
        pipe._auth = {"use_auth_token": use_auth_token}
        return pipe


class _PipelineV4:
    """Mirrors pyannote.audio 4.x: only token."""

    @staticmethod
    def from_pretrained(model_id, token=None):
        pipe = MagicMock(name="pipeline")
        pipe._model_id = model_id
        pipe._auth = {"token": token}
        return pipe


def test_load_pyannote_pipeline_uses_use_auth_token_on_v3():
    pipeline = load_pyannote_pipeline(_PipelineV3, "hf_test_token")
    assert pipeline._model_id == PYANNOTE_PIPELINE
    assert pipeline._auth == {"use_auth_token": "hf_test_token"}


def test_load_pyannote_pipeline_uses_token_on_v4():
    pipeline = load_pyannote_pipeline(_PipelineV4, "hf_test_token")
    assert pipeline._model_id == PYANNOTE_PIPELINE
    assert pipeline._auth == {"token": "hf_test_token"}


def test_load_pyannote_pipeline_falls_back_when_signature_unavailable(monkeypatch):
    """When inspect cannot read the signature, try token= then use_auth_token=."""
    calls = []

    class Pipeline:
        @staticmethod
        def from_pretrained(model_id, **kwargs):
            calls.append(dict(kwargs))
            if "token" in kwargs:
                raise TypeError(
                    "Pipeline.from_pretrained() got an unexpected keyword argument "
                    "'token'"
                )
            if "use_auth_token" not in kwargs:
                raise TypeError("missing auth")
            pipe = MagicMock()
            pipe._model_id = model_id
            pipe._auth = dict(kwargs)
            return pipe

    monkeypatch.setattr(
        diarize_mod.inspect,
        "signature",
        lambda _fn: (_ for _ in ()).throw(TypeError("no signature")),
    )

    pipeline = load_pyannote_pipeline(Pipeline, "hf_test_token")
    assert pipeline._model_id == PYANNOTE_PIPELINE
    assert pipeline._auth == {"use_auth_token": "hf_test_token"}
    assert calls == [
        {"token": "hf_test_token"},
        {"use_auth_token": "hf_test_token"},
    ]


def test_diarize_pyannote_passes_token_through_loader(monkeypatch):
    turns = [
        (MagicMock(start=0.0, end=1.0), None, "SPEAKER_00"),
        (MagicMock(start=1.0, end=2.0), None, "SPEAKER_01"),
    ]

    class FakeAnnotation:
        def itertracks(self, yield_label=False):
            assert yield_label is True
            yield from turns

    loaded = {}

    class FakePipeline:
        @staticmethod
        def from_pretrained(model_id, use_auth_token=None):
            loaded["model_id"] = model_id
            loaded["kwargs"] = {"use_auth_token": use_auth_token}

            def run(audio_path):
                loaded["audio_path"] = audio_path
                return FakeAnnotation()

            return run

    fake_pkg = types.ModuleType("pyannote")
    fake_audio = types.ModuleType("pyannote.audio")
    fake_audio.Pipeline = FakePipeline
    fake_pkg.audio = fake_audio
    monkeypatch.setitem(sys.modules, "pyannote", fake_pkg)
    monkeypatch.setitem(sys.modules, "pyannote.audio", fake_audio)

    segments = diarize_pyannote("/tmp/rec.mp3", "hf_abc")
    assert loaded["model_id"] == PYANNOTE_PIPELINE
    assert loaded["kwargs"] == {"use_auth_token": "hf_abc"}
    assert loaded["audio_path"] == "/tmp/rec.mp3"
    assert [(s.start, s.end, s.speaker) for s in segments] == [
        (0.0, 1.0, "Speaker 1"),
        (1.0, 2.0, "Speaker 2"),
    ]
    assert all(isinstance(s, SpeakerSegment) for s in segments)


def test_diarize_pyannote_returns_empty_when_not_installed(monkeypatch):
    import builtins

    real_import = builtins.__import__

    def fake_import(name, *args, **kwargs):
        if name == "pyannote.audio" or name.startswith("pyannote."):
            raise ImportError("no pyannote")
        return real_import(name, *args, **kwargs)

    monkeypatch.setattr(builtins, "__import__", fake_import)
    assert diarize_pyannote("/tmp/rec.mp3", "hf_abc") == []
