from math import log2
import pytest

from intelligence.metrics import score, aggregate, threshold, difference


def test_manual_and_missing_tail():
    gold = {"a": 0, "b": 1, "c": 2}
    result = score(["a","b","c"],gold)
    assert result["ndcg_at_10"] == pytest.approx((1/log2(3)+3/2)/(3+1/log2(3)))
    assert result["precision_at_10"] == .2
    assert result["recall_at_50"] == 1
    assert result["mrr"] == .5
    assert score(["c"],gold)["recall_at_50"] == .5
    assert score([],gold)["mrr"] == 0
    assert score([],gold)["precision_at_10"] == 0
    assert score(["a"], {"a":0})["mrr"] is None
    assert score([], {})["recall_at_50"] is None
    assert score([], {})["coverage"]["all"] == [0,0]
    long = {str(i):int(i==50) for i in range(51)}
    assert score(list(long),long)["mrr"] == 1/51
    assert score(list(long),long)["recall_at_50"] == 0


def test_unknown_is_not_a_negative():
    partial = score(["a","b"],{"a":None,"b":1,"c":0})
    assert partial["status"] == "insufficient"
    assert partial["ndcg_at_10"] is None
    assert partial["coverage"]["top10"] == [1,2]
    assert partial["coverage"]["all"] == [2,3]
    for order, gold in [(["a","a"],{"a":1}),(["x"],{"a":1}),([],{"a":3})]:
        with pytest.raises(ValueError):
            score(order,gold)


def test_weight_tasks_before_profile():
    good,bad = score(["a"],{"a":1}),score([],{"a":1})
    assert aggregate({"a":[good,good,good],"b":[bad]})["mrr"] == .5
    assert aggregate({})["mrr"] is None
    assert aggregate({"a":[score([],{"a":None})]})["mrr"] is None
    assert difference(good,bad)["mrr"] == 1
    assert difference(good,score([],{}))["mrr"] is None


def test_gate_no_rounding():
    params = dict(positive=30,negative=30,plans=5,customers=3,ndcg=.03,recall=-.02,
                  active_ndcg=0,active_recall=-.02)
    assert threshold(**params)
    for name in params:
        assert not threshold(**(params | {name:params[name]-.000000001}))
    assert not threshold(**(params | {"ndcg":float("nan")}))
