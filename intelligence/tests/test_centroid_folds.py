import pytest
from intelligence.experiments.folds import assign, oof, similarities


def examples():
    return [dict(plan=str(i),group=str(i),key=f"{i}-{j}",grade=int(j<5),split="train",
                 vector=[float(j<5),float(j>=5)]+[0.]*382) for i in range(10) for j in range(10)]


def test_exact_exclusion():
    data=examples()
    result,audit=oof(data)
    assert result["0-0"]==pytest.approx([1.,0.])
    assert len(audit)==5
    mapping=assign(data)
    assert mapping==assign(data[::-1])
    fold=mapping["0"]
    for row in data:
        if mapping[row["plan"]]==fold:
            row["grade"]=1-row["grade"]
    changed,_=oof(data)
    assert changed["0-0"]==result["0-0"]
    assert changed["0-6"]==result["0-6"]


def test_invalid_groups_and_single_class():
    data=examples()
    for bad in [data[:20],data+[dict(data[0],group="another")],data+[dict(data[0],split="validation")]]:
        with pytest.raises(ValueError):
            oof(bad)
    mapping=assign(data)
    for row in data:
        if mapping[row["plan"]]!=0:
            row["grade"]=0
    with pytest.raises(ValueError):
        oof(data)
    with pytest.raises(ValueError):
        similarities([1.]+[0.]*383,{"positive":[1.]+[0.]*383,"negative":[1.]+[0.]*383})
