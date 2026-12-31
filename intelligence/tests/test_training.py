import numpy as np
import pytest

from intelligence.train import train, centers, feature, metrics, choose


def vector(n, sign=1):
    values = [0.] * 384
    values[n] = float(sign)
    return values


def examples(part="train"):
    return [dict(key=str(i), grade=int(i < 10), task="heat", profile="schemes", split=part,
                 vector=vector(int(i >= 10)), s=.5, l=None, d=None, o=None, baseline=50., origin="synthetic") for i in range(20)]


def test_symmetric_training_invariant_to_order_and_priority():
    rows = examples()
    result = centers(rows)
    assert result == centers(rows[::-1])
    assert result["counts"] == [10, 10]
    assert feature(vector(0), result) == .75
    assert feature(vector(1), result) == .25
    assert feature(vector(2), result) == .5
    assert feature(vector(0,-1), result) == .25
    assert result == centers(rows + [dict(rows[0], grade=2, task="variant")])
    assert result == centers(rows + [dict(rows[0], grade=None, key="uncertain")])


@pytest.mark.parametrize("mode", ["positive", "negative", "size", "empty", "equal", "zero", "conflict",
                                  "revoked", "unknown", "wrong", "mixed", "validation"])
def test_insufficient_or_invalid(mode):
    rows = examples()
    validation = examples("validation")
    for row in validation:
        row["key"] = "validation-" + row["key"]
    if mode == "positive":
        rows = rows[:10]
    if mode == "negative":
        rows = rows[10:]
    if mode == "size":
        rows.pop()
    if mode == "empty":
        validation.clear()
    if mode == "equal":
        for row in rows:
            row["vector"] = vector(0)
    if mode == "zero":
        for row in rows[:5]:
            row["vector"] = vector(0, -1)
    if mode == "conflict":
        rows.append(dict(rows[0], task="variant", grade=0))
    if mode == "revoked":
        rows[0]["revoked"] = True
    if mode == "unknown":
        rows[0]["grade"] = None
    if mode == "wrong":
        rows[0]["split"] = "test"
    if mode == "mixed":
        rows[0]["profile"] = "eco"
    if mode == "validation":
        validation = validation[:10]
    result = train(rows, validation)
    assert result["state"] == "insufficient"
    assert result["reason"]
    assert "positive" not in result


@pytest.mark.parametrize("bad", [[0.]*384, [1.], [np.nan]*384, [float("inf")]*384, [2.]*384])
def test_bad_vectors(bad):
    with pytest.raises(ValueError):
        feature(bad, centers(examples()))


def test_grid_and_ties():
    assert metrics([2, 1, 0]) == (1., 1.)
    assert metrics([0]*50+[1]) == (0., 0.)
    assert choose({.05: (.9, .8), .10: (.9, .9), .15: (.9, .9), .20: (.8, 1)}) == .10
    rows = examples("validation")
    for row in rows:
        row["key"] = "validation-" + row["key"]
    result = train(examples(), rows)
    assert result["state"] == "draft"
    assert result["alpha"] == .05
    assert result == train(examples()[::-1], rows[::-1])
    assert len(result["scores"]) == 4
    rows[0]["split"] = "test"
    assert train(examples(), rows)["state"] == "insufficient"

def test_m4_cosine_matches_pinned_pgvector():
    # Эталон S на x86_64. Используются ненулевые компоненты во всех 384 измерениях.
    x, p, n = [v / np.linalg.norm(v) for v in
               (np.arange(1, 385), np.arange(385, 1, -1), np.arange(-87, 297))]
    assert feature(x, dict(positive=p, negative=n)) == pytest.approx(
        0.3865830898284912, rel=0, abs=1e-14)


def test_m4_rounds_only_final_score(monkeypatch):
    from intelligence.experiments import scoring
    import intelligence.train as training
    row = dict(vector=vector(0), s=.9093801257199028, l=0., d=0., o=0., baseline=45.469006)
    monkeypatch.setattr(training, "feature", lambda *args: .500510320036988)
    assert scoring.learned(row, dict(alpha=.05)) == 45.698108
