"""Каждый прогон L привязан к одному направлению и одной версии."""
import pytest

from tests.intelligence import timing, trial


def test_profile_is_checked_before_any_database_call(monkeypatch):
    monkeypatch.setattr(timing.load, "status", lambda _: pytest.fail("unexpected database access"))
    with pytest.raises(ValueError, match="профиль"):
        timing.timing("1"*32, "2"*32, ["M3"], profile="../other")


def test_switch_uses_same_profile_for_both_steps():
    paths = []

    def call(path, body, revision):
        paths.append(path)
        assert revision == 3
        if path.endswith("intents"):
            return dict(intentId="id", permission="one-use")
        assert body == dict(intentId="id", permission="one-use")
        return dict(candidateId=None, revision=4)

    assert trial.switch(call, 3, "disable", profile="eco") == 4
    assert paths == ["/models/profiles/eco/intents", "/models/profiles/eco/confirm"]


def test_browser_gets_explicit_profile(monkeypatch, tmp_path):
    def launch(args, **options):
        assert options["env"]["QA_PROFILE"] == "geo"
        assert options["env"]["QA_METHOD"] == "M5"
        assert options["env"]["QA_CANDIDATE"] == "target"
        return timing.subprocess.CompletedProcess(args, 1)

    monkeypatch.setenv("QA_PROFILE", "schemes")
    monkeypatch.setattr(timing.subprocess, "run", launch)
    assert timing.browser(tmp_path, "M5", "target", "geo") == 1

def test_failed_measurement_restores_only_selected_profile(monkeypatch, tmp_path):
    identifier = "1" * 32
    (tmp_path / "load" / identifier).mkdir(parents=True)
    monkeypatch.setattr(timing.load, "STORE", tmp_path)
    monkeypatch.setattr(timing.load, "status", lambda _: {"indexed": 100000})
    monkeypatch.setattr(timing, "assemble", lambda *_: None)
    monkeypatch.setattr(timing.load, "project", lambda _: None)
    docker = []

    def inspect(args):
        docker.append(args[1])
        return "procurement-qa30"

    monkeypatch.setattr(timing.load, "run", inspect)
    actions = []

    def call(path):
        assert path == "/models/profiles/gis"
        return dict(profiles=[dict(profile="gis", candidateId=None, revision=4)])

    def stage(run, method, revision, execute, *, profile):
        assert (run, method, revision, profile) == ("2"*32, "M6", 4, "gis")
        return "target", "report"

    def switch(client, revision, action, candidate=None, report=None, *, profile):
        actions.append((profile, action, revision, candidate, report))
        return revision + 1

    monkeypatch.setattr(trial, "session", lambda *_: call)
    monkeypatch.setattr(trial, "stage", stage)
    monkeypatch.setattr(trial, "switch", switch)
    monkeypatch.setattr(timing, "browser", lambda *_: 1)
    monkeypatch.setattr(timing.sys, "path", list(timing.sys.path))
    with pytest.raises(ValueError, match="Не пройдены замеры M6"):
        timing.timing(identifier, "2"*32, ["M6"], profile="gis")
    assert actions == [("gis", "activate", 4, "target", "report"), ("gis", "disable", 5, None, None)]
    assert docker == ["inspect", "stop"]
