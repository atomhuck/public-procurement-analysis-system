import pytest
from intelligence.experiments.features import columns, matrix, validate, schema


def sample(**changes):
    return dict(dict(key="1",task="heat",profile="schemes",phrase="q1",grade=2,amount="0",
                     s=1.,l=.5,d=1.,o=0.,planYear=2026,year=None,codes=["71.120","bad"]),**changes)


def test_same_title_different_amount_and_java_reference():
    expected=[1.,.5,1.,0.,1,1,1,0,0,2026,0,0,1,"71"]
    assert columns(sample())==expected
    assert len(schema("M5"))==14 and len(schema("M6"))==16
    assert columns(sample(amount=None))[7:9]==[0,1]
    assert columns(sample(amount="123.50",year=2027))[7:13]==[123.5,0,2026,0,2027,0]
    assert columns(sample(codes=["01.123","01.4"]))[-1]=="01"
    assert columns(sample(codes=["99","71"]))[-1]=="__MULTIPLE__"
    assert columns(sample(l=None,d=None,o=None,codes=[]))[1:7]==[0]*6
    assert columns(sample(codes=[]))[-1]=="__MISSING__"
    assert columns(sample(codes=["93"]))[-1]=="93"
    with pytest.raises(ValueError):
        columns(sample(columns=expected[:-1]+["12"]))


def test_common_keys_values_weights_and_no_target():
    rows=[sample(phrase="q2"),sample(),sample(key="2",grade=0)]
    five=matrix(rows)
    six=matrix(rows,{"1":(.1,.2),"2":(.2,.3)})
    assert five.keys==six.keys
    assert five.weights==six.weights==[.5,.5,1.]
    assert five.labels==six.labels==[1,1,0]
    assert five.values==[v[:14] for v in six.values]
    assert six.values[0][-2:]==[.1,.2]
    for extra in ("rank","label","position_id","score"):
        with pytest.raises(ValueError):
            validate(dict(zip(schema("M5"),five.values[0]))|{extra:0},"M5")
    for bad in [rows+rows,[sample(grade=None)],[sample(),sample(phrase="q2",grade=0)]]:
        with pytest.raises(ValueError):
            matrix(bad)
    for invalid in [sample(s=2),sample(d=-1),sample(amount="NaN")]:
        with pytest.raises(ValueError):
            columns(invalid)
    with pytest.raises(ValueError):
        matrix(rows,{})
