from uuid import uuid4
import pytest

from intelligence.serving.score import Service,Fault
from intelligence.experiments.artifacts import save,signature
from intelligence.experiments.boost import fit,settings
from intelligence.experiments.features import matrix
from intelligence.experiments.predict import predict
from intelligence.tests.test_boost import examples


def package(root,method):
    rows = examples()
    data = matrix(rows,{r["key"]:[0.,1.] for r in rows} if method=="M6" else None)
    model = fit(data,settings(4,100))
    cid = str(uuid4())
    meta = save(root/cid,model,dict(profile="schemes",method=method,candidateId=cid),data)
    request = dict(requestId=str(uuid4()),batchId=0,profile="schemes",method=method,
                   candidateId=cid,artifactHash=meta["sha256"],featureSchema=signature(method),
                   rows=[dict(rowId=i,features=v) for i,v in enumerate(data.values)])
    return request,predict(model,data)


@pytest.mark.parametrize("method",["M5","M6"])
def test_match_and_refuse_malformed(tmp_path,method):
    body,expected = package(tmp_path,method)
    service = Service(tmp_path)
    for batch in [body,dict(body,rows=body["rows"][::-1])]:
        response = service.score(batch)
        assert response["artifactHash"]==batch["artifactHash"]
        assert {r["rowId"]:r["raw"] for r in response["rows"]}==pytest.approx(dict(enumerate(expected)),abs=1e-9)
    first = body["rows"][0]
    for mutation in [dict(profile="eco"),dict(candidateId="../x"),dict(candidateId=str(uuid4())),
                     dict(artifactHash="1"*64),dict(featureSchema="0"*64),dict(batchId=-1),
                     dict(path="file"),dict(rows=[]),dict(rows=[first]*4097),dict(rows=[first,first]),
                     dict(rows=[dict(first,features=first["features"]+[0])]),
                     dict(rows=[dict(first,rowId=-1)]),dict(rows=[dict(first,label=1)])]:
        with pytest.raises(Fault):
            service.score(body|mutation)
    (tmp_path/body["candidateId"]/"model.cbm").write_bytes(b"bad")
    with pytest.raises(Fault):
        service.score(body)


def test_http(tmp_path):
    import http.client
    import json
    from threading import Thread
    from http.server import HTTPServer
    from intelligence.serving.score import Handler

    body,_=package(tmp_path,"M5")
    with pytest.raises(Fault,match="deadline"):
        Service(tmp_path,deadline=0).score(body)
    class Local(Handler):
        service=Service(tmp_path)
    with HTTPServer(("127.0.0.1",0),Local) as httpd:
        worker=Thread(target=httpd.serve_forever)
        worker.start()
        try:
            for data,expected in [(json.dumps(body),200),('{"a":1,"a":2}',400),('bad',400),
                    (json.dumps(body|{"candidateId":str(uuid4())}),503)]:
                client=http.client.HTTPConnection(*httpd.server_address,timeout=5)
                client.request("POST","/v1/score",data,{"Content-Type":"application/json"})
                result=client.getresponse()
                assert result.status==expected
                assert json.loads(result.read())
                client.close()
        finally:
            httpd.shutdown()
            worker.join()


def test_entry_point(monkeypatch):
    from pathlib import Path
    from http.server import HTTPServer
    from runpy import run_path
    calls=[]
    monkeypatch.setattr(HTTPServer,"__init__",lambda self,address,handler:calls.append(address))
    monkeypatch.setattr(HTTPServer,"serve_forever",lambda self:calls.append("serve"))
    run_path(str(Path("intelligence/serving/score.py")),run_name="__main__")
    assert calls==[("0.0.0.0",8082),"serve"]
