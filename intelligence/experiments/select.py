"""Подбор только по открытой части. Каталог с эталоном не монтируется."""
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path
import platform
import sys
from time import perf_counter

import catboost
import numpy as np
from catboost import CatBoostError

from intelligence.dataset import TOPICS, read, write, digest
from intelligence.experiments.artifacts import save
from intelligence.experiments.boost import fit, GRID, select, settings
from intelligence.experiments.features import matrix
from intelligence.experiments.folds import assign, oof, similarities
from intelligence.experiments.predict import predict,order
from intelligence.manifest import freeze
from intelligence.metrics import score, aggregate
from intelligence.split import Insufficient
from intelligence.train import centers


def validation(rows, values):
    grouped = defaultdict(dict)
    for row,value in zip(rows,values,strict=True):
        grouped[row["task"],row.get("phrase","")][row["key"]] = row["grade"],value
    tasks = defaultdict(list)
    for (task,_),items in grouped.items():
        ranked = order(list(items),[v for _,v in items.values()])
        tasks[task].append(score(ranked,{k:g for k,(g,_) in items.items()}))
    result = aggregate(tasks)
    if result["mrr"] is None or {r["grade"]>0 for r in rows}!={True,False}:
        raise Insufficient("Неполная validation")
    return [result["ndcg_at_10"],result["recall_at_50"]]


def grid(folder, train, valid, rows, identity):
    write(folder/"matrix.json",vars(train))
    results, scores = {}, {}
    for pair in GRID:
        name = "%d-%d"%pair
        start = perf_counter()
        params = settings(*pair)
        model = fit(train,params)
        scores[pair] = validation(rows,predict(model,valid))
        meta = save(folder/name,model,dict(identity,settings=params),valid)
        results[name] = dict(artifact=meta,metrics=scores[pair],seconds=perf_counter()-start)
    best = select(scores)
    return dict(state="draft",variants=results,best="%d-%d"%best,metrics=scores[best])


def topic(folder, train, valid, model, identity, selected=("M5","M6")):
    results = {}
    if model["state"]=="draft":
        results["M4"] = dict(state="draft",metrics=model["scores"][str(model["alpha"])],artifact=digest(model))
    else:
        results["M4"] = model
    for method in ("M5","M6"):
        if method not in selected:
            continue
        try:
            target = folder/method
            target.mkdir(parents=True)
            plain = matrix(train)
            if method == "M6":
                if model["state"]!="draft":
                    raise Insufficient(model["reason"])
                full = centers(train)
                if any(model[k]!=v for k,v in full.items()):
                    raise ValueError("Подмена центров")
                cross,audit = oof(train)
                write(target/"folds.json",dict(groups=assign(train),audit=audit))
                data = matrix(train,cross)
                check = matrix(valid,{r["key"]:similarities(r["vector"],model) for r in valid},labelled=False)
                if (data.keys,data.weights,data.labels,[v[:14] for v in data.values]) != (
                        plain.keys,plain.weights,plain.labels,plain.values):
                    raise ValueError("Нарушена парность")
            else:
                data, check = plain,matrix(valid,labelled=False)
            common = digest([plain.keys,plain.labels,plain.weights,plain.values])
            results[method] = grid(target,data,check,valid,dict(identity,method=method,common=common,
                                  centers=digest(model) if method=="M6" else None))
        except (ValueError,OSError,MemoryError,CatBoostError) as exc:
            results[method] = dict(state="insufficient" if isinstance(exc,Insufficient) else "failed",
                                   reason=type(exc).__name__+" "+str(exc))
    if results.get("M5",{}).get("best") and results.get("M6",{}).get("best") and results["M5"]["best"]!=results["M6"]["best"]:
        results["M6"]["control"] = results["M5"]["best"]
    return results


def nominate(results):
    available = [k for k,v in results.items() if v["state"]=="draft"]
    return min(available,key=lambda k:(-results[k]["metrics"][0],-results[k]["metrics"][1],k),default=None)


def run(folder, trained, output, run_id, expected):
    manifest = read(folder/"manifest.json")
    artifact = read(trained/"m4.json")
    package = artifact["package"]
    if (manifest["run"]!=run_id or digest(manifest)!=expected or package["run"]!=run_id
            or package["dataset"]!=expected or digest(package)!=artifact["digest"]):
        raise ValueError("Нарушена цепочка")
    train,valid = (read(folder/(p+".json")) for p in ("train","validation"))
    for name,rows in (("train",train),("validation",valid)):
        if (digest(rows)!=manifest["hashes"][name] or any(r["split"]!=name for r in rows)
                or set(manifest["controls"]) & {r["group"] for r in rows}):
            raise ValueError("Пересечение выборок или нарушение отпечатка")
    if ({r["group"] for r in train} & {r["group"] for r in valid} or
            manifest["folds"] and assign(train)!=manifest["folds"]):
        raise ValueError("Подмена групп")
    results, choices = {}, {}
    for p in TOPICS:
        results[p] = topic(output/p,[r for r in train if r["profile"]==p],[r for r in valid if r["profile"]==p],
                           package["models"][p],dict(profile=p,dataset=expected,run=run_id))
        candidate = nominate(results[p])
        if candidate:
            choices[p] = candidate
    protocol = dict(manifest=manifest,centers=artifact["digest"],results=results,baseline="M3",
                    rule="nDCG@10, Recall@50, M4/M5/M6",time=datetime.now(timezone.utc).isoformat(),
                    system=[platform.platform(),platform.python_version(),catboost.__version__,np.__version__])
    if choices:
        protocol["frozen"] = freeze(manifest,[manifest["scoring"]],choices)
    write(output/"selection.json",dict(protocol=protocol,digest=digest(protocol)))


if __name__=="__main__":
    run(Path("/input"),Path("/centers"),Path("/output"),*sys.argv[1:])
