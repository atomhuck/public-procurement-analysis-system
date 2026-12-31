"""Граничные условия сравнительного прогона каталога B0 и журнала."""
import json

import pytest

from tests.intelligence.compare_load import compare, parse


def series(changed=None, counts=20, checksum="a"):
    lines = []
    for path in ("/?", "/?q=тепл", "/?q=георадар", "/?planYear=2026&year=2027",
                 "/?sort=amountDesc&page=400", "/?okpdPrefix=71&minAmount=100&maxAmount=1000000",
                 "/?q=нетрезультата", "/imports/1", "/imports/1?tab=documents&page=1",
                 "/imports/1?tab=documents&page=200", "/imports/1?tab=receipts&page=1",
                 "/imports/1?tab=receipts&page=400"):
        if path.startswith("/?"):
            lines.append(f"CONTROL {path} {checksum*64}")
        ms = (changed or {}).get(path, 200)
        lines.append("RESULT " + json.dumps(dict(path=path, samplesMs=[ms]*(counts-1)+[3000], p95Ms=ms)))
    return lines


def test_nearest_rank_and_inclusive_limits():
    before = parse(series({"/?": 400, "/?q=тепл": 2000}))
    assert compare(before, parse(series({"/?": 460, "/?q=тепл": 2000, "/?q=георадар": 250,
                                         "/imports/1": 1000}))) == []
    after = parse(series({"/?": 461, "/?q=тепл": 2001, "/?q=георадар": 251, "/imports/1": 1001}))
    assert set(compare(before, after)) == {"/?", "/?q=тепл", "/?q=георадар", "/imports/1"}


def test_incomplete_or_changed_catalog_fails():
    for bad in (series()[1:], series()[:-1], series()*2, series(counts=19),
                [s.replace('"p95Ms": 200', '"p95Ms": 199') for s in series()]):
        with pytest.raises(ValueError):
            parse(bad)
    with pytest.raises(ValueError):
        compare(parse(series()), parse(series(checksum="b")))

def test_catalog_runs_entire_matrix_without_old_environment(monkeypatch, tmp_path):
    from tests.intelligence import timing

    for key in ("QA_CATALOG", "QA_JOURNAL", "QA_BASE"):
        monkeypatch.setenv(key, "1")

    def capture(args, *, cwd, stdout, stderr, env):
        assert args[args.index("-g")+1] == "Измерения L и J"
        assert env["PILOT_PORT"] == "18303" and env["QA_METHOD"] == "M1"
        assert env["QA_PROFILE"] == "schemes"
        assert not {"QA_CATALOG", "QA_JOURNAL", "QA_BASE"}.intersection(env)
        stdout.write(b"output")
        return timing.subprocess.CompletedProcess(args, 0)

    monkeypatch.setattr(timing.subprocess, "run", capture)
    assert timing.browser(tmp_path, "M1", "") == 0
    assert (tmp_path/"M1.log").read_bytes() == b"output"
