"""Повтор подбора в отдельном контейнере без test. Время, RSS и размер артефактов."""
from pathlib import Path
from time import perf_counter, process_time
from resource import getrusage, RUSAGE_SELF
import signal
import sys

from intelligence import train
from intelligence.dataset import TOPICS, read, write, digest
from intelligence.experiments import select


def measure(stage, call, *args):
    start, cpu = perf_counter(),process_time()
    result = call(*args)
    stage.append(dict(action=call.__name__,seconds=perf_counter()-start,cpu=process_time()-cpu,
                      rssKiB=getrusage(RUSAGE_SELF).ru_maxrss))
    return result


def main():
    source = Path("/input")
    target = Path("/output")
    limits = dict(seconds=300,cpu=1,threads=1,ramMiB=1000,tmpMiB=64,artifactMiB=256)
    write(target/"limits.json",limits)
    signal.alarm(limits["seconds"])
    dataset = read(source/"manifest.json")
    if digest(dataset)!=sys.argv[1] or dataset["origin"]!="synthetic":
        raise ValueError("Неверный источник")
    rows = {k:read(source/(k+".json")) for k in ("train","validation")}
    if any(digest(rows[k])!=dataset["hashes"][k] for k in rows):
        raise ValueError("Неверная выборка")
    timings = {}
    for p in TOPICS:
        stage = []
        a,b = ([r for r in rows[k] if r["profile"]==p] for k in ("train","validation"))
        m4 = measure(stage,train.train,a,b)
        if m4["state"]!="draft":
            raise ValueError("Нет центров")
        common = measure(stage,select.matrix,a)
        cross,_ = measure(stage,select.oof,a)
        extended = measure(stage,select.matrix,a,cross)
        for data in (common,extended):
            method = data.method
            cos = {r["key"]:select.similarities(r["vector"],m4) for r in b} if method=="M6" else None
            valid = select.matrix(b,cos,labelled=False)
            options = {}
            for depth,it in select.GRID:
                variant = f"{depth}-{it}"
                folder = target/p/method/variant
                start = len(stage)
                booster = measure(stage,select.fit,data,select.settings(depth,it))
                pred = measure(stage,select.predict,booster,valid)
                options[depth,it] = measure(stage,select.validation,b,pred)
                measure(stage,select.save,folder,booster,dict(profile=p,method=method,run=dataset["run"]),valid)
                for event in stage[start:]:
                    event.update(method=method,variant=variant)
                stage[-1].update(bytes=(folder/"model.cbm").stat().st_size)
                if sum(f.stat().st_size for f in target.rglob("*") if f.is_file())>limits["artifactMiB"]*1024**2:
                    raise ValueError("Превышен бюджет хранения")
            measure(stage,select.select,options)
        timings[p] = stage
    write(target/"training.json",timings)


if __name__=="__main__":
    main()
