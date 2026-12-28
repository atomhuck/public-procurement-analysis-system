"""Проверки повторной обработки без внешней сети."""
import pytest

from src import quarantine as q

KEY = ("202601583000326003", 5, 2026, "https://example.invalid/form")


@pytest.fixture
def archive(tmp_path, monkeypatch):
    monkeypatch.setattr(q, "ROOT", tmp_path)
    paths = []
    for digit in "ab":
        path = tmp_path / KEY[0] / "5" / (digit * 64) / "manifest.json"
        path.parent.mkdir(parents=True)
        path.touch()
        paths.append(path)

    def form(path):
        meta = dict(zip(("number", "version", "year", "url"), KEY))
        meta["sha256"] = path.parent.name
        return meta, "форма"

    monkeypatch.setattr(q, "local", form)
    return paths


def test_fingerprint(archive, monkeypatch):
    assert q.manifests(KEY) == archive
    original = q.marker(KEY, archive)
    assert original == q.marker(KEY, q.manifests(KEY))
    assert q.marker(KEY, archive[:1]) != original
    monkeypatch.setattr(q, "PARSER", b"v2")
    assert q.marker(KEY, archive) != original


def test_ambiguous_or_unrelated(archive):
    with pytest.raises(ValueError):
        q.prepare(KEY, archive)
    with pytest.raises(ValueError):
        q.prepare((*KEY[:3], "other"), archive[:1])


def test_timeout_and_valid_form(archive, monkeypatch):
    read = q.local

    def load(path):
        meta, html = read(path)
        if path == archive[0]:
            return meta, "<title>Превышен лимит времени ожидания.</title>"
        return meta, html

    monkeypatch.setattr(q, "local", load)
    monkeypatch.setattr(q, "adapt", lambda *args: args)
    assert q.prepare(KEY, archive)[1:] == ("форма", 0, "replay", "quarantine")


def test_wrong_directory_hash(archive, monkeypatch):
    monkeypatch.setattr(q, "local", lambda path: ({"sha256": "wrong"}, "форма"))
    with pytest.raises(ValueError, match="Хеш"):
        q.prepare(KEY, archive[:1])


def test_outstanding_receipt_blocks_next_job():
    class Waiting:
        def execute(self, query, params):
            assert "intake_state" in query
            return self

        def fetchall(self):
            return [(1, None)]

    assert q.finish(Waiting()) is False
