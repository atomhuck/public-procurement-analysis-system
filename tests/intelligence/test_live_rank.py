from uuid import uuid4
import pytest

from intelligence.serving.score import Service
from intelligence.tests.test_serving import package
from intelligence.experiments.predict import order


def test_full_order_beyond_first_page(tmp_path):
    request,_ = package(tmp_path,"M6")
    client = Service(tmp_path)
    sequence = list(range(100))
    values = {}
    for batch in range(4):
        rows = [dict(request["rows"][int(i==99)],rowId=i) for i in sequence[25*batch:25*(batch+1)]]
        response = client.score(dict(request,batchId=batch,rows=rows[::-1]))
        for row in response["rows"]:
            values[row["rowId"]] = row["raw"]
    assert order(sequence,[values[i] for i in sequence])==[99,*range(99)]
    with pytest.raises(ValueError):
        order(sequence,list(values.values())[:-1])
