import pytest
from intelligence.experiments.boost import fit, GRID, settings, select
from intelligence.experiments.features import matrix
from intelligence.experiments.artifacts import save, load
from intelligence.experiments.predict import predict, order


def examples():
    return [dict(profile="schemes",task="a",key=str(i),grade=i%2,s=float(i%2),l=None,o=None,d=None,
                 amount="0",codes=["01"],planYear=2026,year=2027) for i in range(24)]


def test_small_real_classifier_and_artifact(tmp_path):
    data=matrix(examples())
    assert len(GRID)==4
    params=settings(4,100)
    assert params["one_hot_max_size"]==102
    model=fit(data,params)
    values=predict(model,data)
    assert values[1]>values[0]
    meta=save(tmp_path,model,{"profile":"schemes","method":"M5","run":"demo"},data)
    assert predict(load(tmp_path,meta),data)==pytest.approx(values,abs=1e-9)
    with pytest.raises(ValueError):
        load(tmp_path,meta|{"profile":"eco"})
    with pytest.raises(ValueError):
        load(tmp_path,meta|{"run":"other"})
    (tmp_path/"model.cbm").write_bytes(b"corrupt")
    with pytest.raises(ValueError):
        load(tmp_path,meta)
    with pytest.raises(ValueError):
        fit(matrix(examples()[:19]),params)


def test_validation_ties():
    assert select({(6,250):(.8,.6),(4,250):(.8,.6),(4,100):(.8,.6),(6,100):(.8,.5)})==(4,100)
    assert order(["a","b","c"],[.1,.10000001,.1])==["b","a","c"]
    with pytest.raises(ValueError):
        order(["a"],[float("nan")])
