from copy import deepcopy

import pytest

from intelligence.split import partition

CUTOFF = "2026-01-02T00:00:00Z"


def rows():
    return [dict(key=str(i), plan=str(i), group=str(i), split=part, origin="synthetic",
                 observed="2026-01-01T00:00:00Z", profile="schemes", task="heat")
            for i, part in enumerate(("train", "validation", "test"), 101)]


def test_splits_are_disjoint_and_deterministic():
    sample = rows()
    second = dict(sample[0], key="another", profile="geo")
    sample.append(second)
    before = deepcopy(sample)
    result = partition(sample, CUTOFF, "synthetic")
    assert result == partition(reversed(sample), CUTOFF, "synthetic")
    assert len(result["train"]) == 2
    assert sample == before


@pytest.mark.parametrize("change", [
    {"origin": "demo"}, {"origin": "working"}, {"split": "all"}, {"observed": "2026-01-02T00:00:01Z"},
    {"plan": "101"}, {"group": "101"}, {"known": True}, {"key": ""}, {"group": ""},
    {"observed": "2026-01-01"}, {"plan": ""}, {"key": "101"}, {"task": ""},
])
def test_rejects_leakage(change):
    sample = rows()
    sample[-1].update(change)
    with pytest.raises(ValueError):
        partition(sample, CUTOFF, "synthetic")


def test_demo_cannot_be_a_training_source():
    with pytest.raises(ValueError):
        partition([], CUTOFF, "demo")
    with pytest.raises(ValueError):
        partition(rows(), "2026-01-01", "synthetic")
    with pytest.raises(ValueError):
        partition(rows(), CUTOFF, "synthetic", demo_plans={"103"})
