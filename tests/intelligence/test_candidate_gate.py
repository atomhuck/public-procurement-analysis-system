"""Сверка измерений закрытой копии. Запросить скрытую версию через публичный API нельзя."""
from math import isfinite
import pytest


def check(reference,observed,artifact,revision,attempts):
    if (len(reference)!=100000 or len(set(reference))!=len(reference) or reference!=observed or len(attempts)!=20):
        raise ValueError("Нарушена полнота")
    def success(sample):
        return (sample["hash"]==artifact and sample["revision"]==revision and sample["ok"]
                and not sample["fallback"] and isfinite(sample["ms"]) and 0<sample["ms"]<=2000)
    return dict(positions=len(reference),withinTwoSeconds=sum(success(r) for r in attempts),attempts=20,
                sameOrder=True,artifactHash=artifact,revision=revision)


def test_all_positions_and_timing():
    keys=list(range(100000))
    row=dict(hash="hash",revision=1,ok=True,fallback=False,ms=2000)
    def run(rows):
        return check(keys,keys.copy(),"hash",1,rows)["withinTwoSeconds"]
    assert run([row]*20)==20
    for bad in (dict(ms=2000.1),dict(hash="other"),dict(revision=2),dict(fallback=True),dict(ok=False)):
        assert run([row]*19+[row|bad])==19
        assert run([row]*18+[row|bad]*2)==18
    for other in (keys[:-1],keys[::-1],[0]*100000):
        with pytest.raises(ValueError):
            check(keys,other,"hash",1,[row]*20)
