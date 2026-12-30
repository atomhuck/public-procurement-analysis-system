"""Внутренний CPU-процесс. Входы и ключи сверяются до любого прогноза."""
from http.server import BaseHTTPRequestHandler,HTTPServer
import json
from pathlib import Path
from time import monotonic
from uuid import UUID

from catboost import CatBoostError
from intelligence.dataset import read
from intelligence.experiments.artifacts import load,signature
from intelligence.experiments.features import Matrix,schema,validate
from intelligence.experiments.predict import predict

MAX_BYTES = 2*1024*1024
FIELDS = set("requestId batchId profile method candidateId artifactHash featureSchema rows".split())


class Fault(ValueError):
    pass


def require(condition,reason="invalid_batch"):
    if not condition:
        raise Fault(reason)


def number(n):
    return type(n) is int and 0<=n<2**31


def canonical(value):
    try:
        return str(UUID(str(value)))==value
    except ValueError:
        return False


class Service:
    def __init__(self,root,deadline=1.5):
        self.root=root
        self.deadline=deadline

    def score(self,body):
        start=monotonic()
        require(type(body) is dict and set(body)==FIELDS)
        method,rows=body["method"],body["rows"]
        require(method in ("M5","M6") and canonical(body["requestId"]) and canonical(body["candidateId"])
                and number(body["batchId"]) and type(rows) is list and 0<len(rows)<=4096)
        require(body["featureSchema"]==signature(method),"artifact_mismatch")
        ids,features=[],[]
        try:
            for row in rows:
                require(isinstance(row,dict) and set(row)=={"rowId","features"} and number(row["rowId"])
                        and type(row["features"]) is list)
                ids.append(row["rowId"])
                features.append(validate(dict(zip(schema(method),row["features"],strict=True)),method))
            require(len(set(ids))==len(ids))
        except (ValueError,TypeError,OverflowError) as exc:
            raise Fault("invalid_batch") from exc
        folder=self.root/body["candidateId"]
        try:
            require(not folder.is_symlink(),"artifact_mismatch")
            meta=read(folder/"manifest.json")
            require(all(body[k]==meta[k] for k in ("method","profile","candidateId")) and
                    body["artifactHash"]==meta["sha256"],"artifact_mismatch")
            model=load(folder,meta)
            raw=predict(model,Matrix(method,ids,features,[1.]*len(ids),[]))
        except OSError as exc:
            raise Fault("model_unavailable") from exc
        except (KeyError,ValueError,CatBoostError,TypeError) as exc:
            raise Fault("artifact_mismatch") from exc
        require(monotonic()-start<self.deadline,"deadline_exceeded")
        return body|dict(rows=[dict(rowId=i,raw=value) for i,value in zip(ids,raw,strict=True)])


def unique(items):
    result=dict(items)
    require(len(items)==len(result))
    return result


class Handler(BaseHTTPRequestHandler):
    service=Service(Path("/registry"))

    def log_message(self,*args):
        pass

    def do_POST(self):
        try:
            self.connection.settimeout(2)
            require(self.path=="/v1/score" and self.headers.get_content_type()=="application/json")
            size=int(self.headers.get("Content-Length","0"))
            require(0<size<=MAX_BYTES)
            content=self.rfile.read(size)
            require(len(content)==size)
            result=self.service.score(json.loads(content,object_pairs_hook=unique))
            status=200
        except Fault as exc:
            result={"code":str(exc)}
            status=400 if str(exc)=="invalid_batch" else 503
        except (OSError,ValueError,RecursionError):
            result,status={"code":"invalid_batch"},400
        encoded=json.dumps(result,allow_nan=False).encode()
        self.send_response(status)
        self.send_header("Content-Type","application/json")
        self.send_header("Content-Length",str(len(encoded)))
        self.send_header("Cache-Control","no-store")
        self.end_headers()
        self.wfile.write(encoded)


if __name__=="__main__":
    HTTPServer(("0.0.0.0",8082),Handler).serve_forever()
