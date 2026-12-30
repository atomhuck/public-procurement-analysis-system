"""Расчёт всех мест на корпусе без эталона и без сетевых обращений."""
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path
import sys
from time import perf_counter

from intelligence.dataset import TOPICS, read, write, digest
from intelligence.experiments.artifacts import load
from intelligence.experiments.features import matrix
from intelligence.experiments.folds import similarities
from intelligence.experiments.predict import predict,order
from intelligence.experiments.select import nominate
from intelligence.manifest import verify
from intelligence.train import feature


def learned(row, model):
    a = model["alpha"]
    value = (1-a)*row["baseline"]+100*a*feature(row["vector"],model)
    return float(Decimal(str(value)).quantize(Decimal("0.000001"),rounding=ROUND_HALF_UP))


def rank(rows, model, selection, folder):
    keys = [r["key"] for r in rows]
    results = {}
    def record(name, generate):
        start = perf_counter()
        values = generate()
        ranked = order(keys,values)
        results[name] = dict(order=ranked,values=values,ms=1000*(perf_counter()-start))
    start = perf_counter()
    results["M1"] = dict(order=[r["key"] for r in rows if r["ruleMatch"]],ms=1000*(perf_counter()-start))
    record("M2",lambda:[r["semantic"] for r in rows])
    record("M3",lambda:[r["baseline"] for r in rows])
    if all(r["withoutSemantic"] is not None for r in rows):
        record("withoutSemantic",lambda:[r["withoutSemantic"] for r in rows])
    if selection["M4"]["state"]=="draft":
        record("M4",lambda:[learned(r,model) for r in rows])
    for method in ("M5","M6"):
        chosen = selection[method]
        if chosen["state"]!="draft":
            continue
        def calculate():
            meta = chosen["variants"][variant]["artifact"]
            if meta["profile"]!=rows[0]["profile"] or meta["method"]!=method or (method=="M6" and
                    meta["centers"]!=digest(model)):
                raise ValueError("Чужая модель")
            booster = load(folder/method/variant,meta)
            cos = {r["key"]:similarities(r["vector"],model) for r in rows} if method=="M6" else None
            return predict(booster,matrix(rows,cos,labelled=False))
        variant = chosen["best"]
        record(method,calculate)
        if "control" in chosen:
            variant = chosen["control"]
            record("sharedSettings",calculate)
    return results


def run(folder, trained, models, output, run_id, expected):
    bundle = read(models/"selection.json")
    protocol = bundle["protocol"]
    dataset = protocol["manifest"]
    package = read(trained/"m4.json")["package"]
    data = read(folder/"positions.json")
    if (digest(protocol)!=bundle["digest"] or digest(dataset)!=expected or run_id!=dataset["run"]
            or digest(package)!=protocol["centers"] or digest(data)!=dataset["scoring"]
            or any("grade" in r or r["split"]!="test" for r in data)):
        raise ValueError("Нарушена фиксация")
    if "frozen" in protocol:
        verify(protocol["frozen"],dataset,[digest(data)],set())
    predictions = {}
    for p in TOPICS:
        result = protocol["results"][p]
        if nominate(result)!=protocol.get("frozen",{}).get("nomination",{}).get(p):
            raise ValueError("Подмена номинанта")
        rows = [r for r in data if r["profile"]==p]
        if len({(r["task"],r.get("phrase")) for r in rows})!=1:
            raise ValueError("Для S ожидается одна формулировка на профиль")
        predictions[p] = rank(rows,package["models"][p],result,models/p)
    payload = dict(predictions=predictions,selection=bundle["digest"])
    write(output/"predictions.json",dict(payload=payload,digest=digest(payload)))


if __name__=="__main__":
    run(Path("/input"),Path("/centers"),Path("/models"),Path("/output"),*sys.argv[1:])
