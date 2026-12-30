"""Повторяйте на копии. В режиме score закрытые ответы не подключены."""
from collections import defaultdict
from pathlib import Path
from statistics import median
import sys
import json


def prepare(folder, run):
    from seed import positions
    rows = []
    for plan,version,ikz,_,title,year,amount,kind,cancelled,code in positions():
        if version!=1 or kind!="ordinary" or cancelled or int(plan)>50:
            continue
        codes = [code] if code else []
        if int(ikz)==1:
            codes.append("71.12.2")
        rows.append(dict(key=f"44:61:{plan}:{version}:{ikz}",title=title,codes=codes,
                         planYear=2027-int(plan)%2,year=year,amount=amount))
    if len(rows)!=1000:
        raise ValueError("Ожидался полный набор S")
    queries = json.loads(Path(__file__).with_name("synthetic.json").read_text(encoding="utf-8"))["queries"]
    folder.mkdir()
    with (folder/"input.json").open("x",encoding="utf-8") as file:
        json.dump(dict(positions=rows,run=run,queries=queries,origin="synthetic"),file,ensure_ascii=False)


def reproduce():
    from intelligence.dataset import TOPICS, read, write, digest
    from intelligence.experiments.scoring import run, rank
    from intelligence.experiments.folds import oof
    from intelligence.train import centers
    from time import process_time,perf_counter
    import resource

    output,models,trained = Path("/output"),Path("/models"),Path("/centers")
    protocol = read(models/"selection.json")["protocol"]
    dataset = protocol["manifest"]
    run(Path("/input"),trained,models,output,dataset["run"],digest(dataset))
    first = read(models/"scored/predictions.json")["payload"]["predictions"]
    replay = read(output/"predictions.json")["payload"]["predictions"]
    full = read(trained/"m4.json")["package"]["models"]
    positions = read(Path("/input/positions.json"))
    train = read(Path("/development/train.json"))
    values = {}
    for p in TOPICS:
        rows = [r for r in positions if r["profile"]==p]
        learn = [r for r in train if r["profile"]==p]
        times = defaultdict(list)
        start = perf_counter()
        centers(learn)
        mid = perf_counter()
        oof(learn)
        end = perf_counter()
        variants = protocol["results"][p]
        cpu = process_time()
        for _ in range(20):
            result = rank(rows,full[p],variants,models/p)
            for name,method in result.items():
                a,b = first[p][name],replay[p][name]
                if method["order"]!=a["order"] or a["order"]!=b["order"]:
                    raise ValueError("Изменился порядок")
                if any(abs(x-y)>1e-9 for x,y in zip(a.get("values",[]),b.get("values",[]),strict=True)):
                    raise ValueError("Изменилось значение")
                times[name].append(method["ms"])
        sizes = {str(f.relative_to(models/p)):f.stat().st_size for f in (models/p).rglob("*.cbm")}
        values[p] = dict(centers=mid-start,folds=end-mid,modelBytes=sizes,scoringCpu=process_time()-cpu,
                         rssKiB=resource.getrusage(resource.RUSAGE_SELF).ru_maxrss,
                         offline={m:dict(p50=median(t),p95=sorted(t)[18],maximum=max(t),raw=t,errors=0)
                                  for m,t in times.items()})
    write(output/"timings.json",values)

    demo = read(Path("/demo/input.json"))
    signals = read(Path("/demo/features.json"))
    if any(signals[k]!=dataset[k] for k in ("encoder","dictionary","preferences","release","run","sequence")):
        raise ValueError("Другая версия S")
    rows = []
    for pos,entry in zip(demo["positions"],signals["positions"],strict=True):
        if pos["key"]!=entry["key"]:
            raise ValueError("Другой ключ S")
        rows.append(dict(**pos,**entry["profiles"]["schemes"],profile="schemes",task="schemes",vector=entry["vector"]))
    # B0 с sort=dateDesc, внутри плана по возрастанию локального id.
    rows.sort(key=lambda r:(-int(r["key"].split(":")[2]),r["key"]))
    results = rank(rows,full["schemes"],protocol["results"]["schemes"],models/"schemes")
    demo_rows = {}
    for row in rows:
        key = row["key"]
        if int(key.split(":")[-1])<=6:
            ranks = {k:v["order"].index(key)+1 if key in v["order"] else None for k,v in results.items()}
            scores = {k:v["values"][rows.index(row)] for k,v in results.items() if "values" in v}
            demo_rows[key] = dict(title=row["title"],ranks=ranks,scores=scores,columns=row["columns"])
    write(output/"demo.json",demo_rows)


def verify(run):
    from intelligence.dataset import digest,read
    from intelligence.evaluate import report,summarize,METRICS
    import re
    if not re.fullmatch("[a-f0-9]{32}",run):
        raise ValueError("Неверный номер опыта")
    root,folder = (Path("data/qa30")/area/run for area in ("runs","experiments"))
    baseline = report(root,folder)
    protocol = read(folder/"selection.json")["protocol"]
    replay = read(folder/"replay/predictions.json")
    data = read(root/"sealed/test.json")
    if (replay["digest"]!=digest(replay["payload"]) or replay["payload"]["selection"]!=baseline["selection"]
            or digest(data)!=protocol["manifest"]["hashes"]["test"]):
        raise ValueError("Подмена повтора")
    check = summarize(data,protocol,replay["payload"])
    for a,b in zip(baseline["rows"],check["rows"],strict=True):
        if any(round(a[m],4)!=round(b[m],4) for m in METRICS):
            raise ValueError("Изменились метрики")
    print("OK",len(check["rows"]),digest(check["rows"]))


if __name__=="__main__":
    if sys.argv[1]=="prepare":
        prepare(Path(sys.argv[2]),sys.argv[3])
    elif sys.argv[1]=="verify":
        verify(sys.argv[2])
    else:
        reproduce()
