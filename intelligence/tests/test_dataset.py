import json
from pathlib import Path
import sys

import pytest

from intelligence import dataset
from intelligence.train import run, metrics, train

RUN = "1" * 32
SHA = "a" * 40


def invoke(monkeypatch, step, arg=SHA, run_id=RUN):
    monkeypatch.setattr(sys, "argv", ["dataset", step, run_id, arg])
    dataset.main()


def setup(root):
    source = dataset.read(root/"input.json")
    data = {"run": RUN, "origin": "synthetic", "cutoff": "2026-01-01T00:00:00Z",
            "positions": [{"key": row["key"], "vector": [1.]+[0.]*383, "profiles": {
                profile: {"baseline": 50} for profile in dataset.TOPICS}} for row in source["positions"]]}
    dataset.write(root/"features.json", data)
    return data


@pytest.fixture
def chain(tmp_path, monkeypatch):
    cfg = dataset.read(Path("tests/intelligence/synthetic.json"))
    for i, part in enumerate(("train","validation","test")):
        cfg["experiment"][part] = [101+i,101+i]
    monkeypatch.chdir(tmp_path)
    Path("tests/intelligence").mkdir(parents=True)
    Path("data/qa30").mkdir(parents=True)
    dataset.write(Path("tests/intelligence/synthetic.json"),cfg)
    invoke(monkeypatch,"prepare")
    folder = Path("data/qa30/runs")/RUN
    setup(folder)
    return folder


def test_chain(chain,monkeypatch):
    invoke(monkeypatch,"seal")
    with pytest.raises(FileExistsError):
        invoke(monkeypatch,"prepare")
    manifest = dataset.read(chain/"manifest.json")
    assert manifest["digest"] == dataset.digest(manifest["manifest"])
    dev=chain/"development"
    assert not (dev/"test.json").exists()
    assert len(dataset.read(chain/"sealed/test.json")) == 50
    output=chain/"trained"
    output.mkdir()
    with pytest.raises(ValueError):
        run(dev,output,"unknown",manifest["digest"])
    with pytest.raises(ValueError):
        run(dev,output,RUN,"other")
    run(dev,output,RUN,manifest["digest"])
    invoke(monkeypatch,"verify","geo")
    with pytest.raises(ValueError):
        invoke(monkeypatch,"verify","other")
    with pytest.raises(ValueError):
        invoke(monkeypatch,"other")
    with pytest.raises(ValueError):
        invoke(monkeypatch,"prepare",run_id="../unsafe")
    (dev/"train.json").write_text("[]",encoding="utf-8")
    with pytest.raises(ValueError):
        run(dev,output,RUN,manifest["digest"])


@pytest.mark.parametrize("change", ["origin","key","run","corpus"])
def test_foreign_input(chain, monkeypatch, change):
    path = chain/("input.json" if change=="corpus" else "features.json")
    data = dataset.read(path)
    if change == "key":
        data["positions"][0]["key"]="broken"
    else:
        data[change]="demo"
    path.write_text(json.dumps(data),encoding="utf-8")
    with pytest.raises(ValueError):
        invoke(monkeypatch,"seal")


def test_unknown_and_incomplete():
    with pytest.raises(ValueError):
        dataset.fixture("unsafe",{})
    with pytest.raises(ValueError):
        dataset.fixture(RUN,{"version":"future"})
    with pytest.raises(ValueError):
        dataset.fixture(RUN,{"version":"synthetic-v1","origin":"demo"})
    with pytest.raises(ValueError):
        metrics([0,0])
    assert train([],[])["state"] == "insufficient"
