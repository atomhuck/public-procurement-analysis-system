from unittest.mock import patch
import pytest

from intelligence.experiments.boost import fit,settings
from intelligence.experiments.features import matrix,validate,schema
from intelligence.experiments.artifacts import save,load
from intelligence.tests.test_boost import examples


def test_failed_publication(tmp_path):
    data = matrix(examples())
    model = fit(data,settings(4,100))
    with pytest.raises(ValueError,match="Параметры модели"):
        fit(data,dict(settings(4,100),one_hot_max_size=101))
    identity = dict(profile="schemes",method="M5",run="test")
    path = tmp_path/"output"
    with patch("intelligence.experiments.artifacts.predict",side_effect=[[0.]*24,[1.]*24]):
        with pytest.raises(ValueError):
            save(path,model,identity,data)
    assert not path.exists()
    with pytest.raises(FileNotFoundError):
        load(path,{})
    save(path,model,identity,data)
    with pytest.raises(FileExistsError):
        save(path,model,identity,data)
    with pytest.raises(ValueError):
        settings(2,250)
    for i,value in ((13,"123"),(8,3),(4,0)):
        values = data.values[1].copy()
        values[i] = value
        if i==4:
            values[1] = .3
        with pytest.raises(ValueError):
            validate(dict(zip(schema("M5"),values)),"M5")
