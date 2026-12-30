"""Однократная проверка технического опыта S. Отчёт не включает рабочую модель."""
import csv
from pathlib import Path
import re
import sys

from intelligence.dataset import TOPICS, read, write, digest
from intelligence.manifest import verify, verify_report
from intelligence.metrics import METRICS, score, difference, threshold, aggregate

FIELDS = "manifest_hash,profile,method,status,reason,ndcg_at_10,precision_at_10,recall_at_50,mrr,label_coverage,vector_coverage,p50_ms,p95_ms,errors,details_ref".split(",")
PAIRS = (("M1","M2"),("M1","M3"),("M2","M3"),("M3","M4"),("M3","M5"),("M4","M6"),("M5","M6"),
         ("withoutSemantic","M3"),("M5","sharedSettings"))


def profile_report(p, rows, orders, protocol):
    gold = {r["key"]:r["grade"] for r in rows}
    keys = set(gold)
    if not keys or len(keys)!=len(rows) or any(set(x["order"])!=keys for m,x in orders.items() if m!="M1"):
        raise ValueError("Разные корпуса")
    metrics = {m:score(x["order"],gold) for m,x in orders.items()}
    for m,item in metrics.items():
        rank = orders[m]["order"]
        item.update(ms=orders[m]["ms"],returned=len(rank),
                    missed=[k for k,g in gold.items() if g and k not in rank[:50]],
                    false_hits=[k for k in rank[:10] if gold[k]==0])
    counts = dict(positive=sum(bool(g) for g in gold.values()),negative=sum(g==0 for g in gold.values()),
                  plans=len({r["plan"] for r in rows}),customers=len({r["customer"] for r in rows}))
    deltas = {b+"-"+a:difference(metrics[b],metrics[a]) for a,b in PAIRS if a in metrics and b in metrics}
    pointer = next(r for r in protocol["manifest"]["pointers"] if r["profile"]==p)
    candidate = protocol.get("frozen",{}).get("nomination",{}).get(p)
    gate = dict(candidate=candidate,pointer=pointer,approved=False,quality=False,reason="synthetic")
    if pointer["candidate"] is not None:
        gate.update(reason="active_unavailable")
    elif candidate in metrics:
        change = difference(metrics[candidate],metrics["M3"])
        gate.update(active="M3",versusActive=change,versusM3=change,
                    quality=threshold(**counts,ndcg=change["ndcg_at_10"],recall=change["recall_at_50"],
                                      active_ndcg=change["ndcg_at_10"],active_recall=change["recall_at_50"]))
    return dict(counts=counts,metrics=metrics,deltas=deltas,gate=gate,task=rows[0]["task"])


def summarize(data, protocol, payload):
    details,summary = {},[]
    for p in TOPICS:
        rows = [r for r in data if r["profile"]==p]
        details[p] = profile_report(p,rows,payload["predictions"][p],protocol)
        for i in range(1,7):
            m = f"M{i}"
            values = details[p]["metrics"].get(m)
            status = values or protocol["results"][p][m]
            summary.append(dict(profile=p,method=m,manifest_hash=digest(protocol["manifest"]),
                                status=status.get("status",status.get("state")),reason=status.get("reason",""),
                                label_coverage=sum(r["grade"] is not None for r in rows)/len(rows),
                                vector_coverage=sum(len(r["vector"])==384 for r in rows)/len(rows),
                                errors=int(status.get("state")=="failed"),details_ref=f"summary.json#/details/{p}/metrics/{m}",
                                **{k:status.get(k) for k in METRICS}))
    macro = {m:aggregate({r["profile"]:[r] for r in summary if r["method"]==m}) for m in {r["method"] for r in summary}}
    return dict(details=details,rows=summary,macro=macro,selection=payload["selection"],predictions=digest(payload),
                digest=digest(summary),origin="synthetic",limits=["single query","offline timing only","no expert labels"])


def evaluate(root, folder):
    selection = read(folder/"selection.json")
    protocol = selection["protocol"]
    dataset = protocol["manifest"]
    predictions = read(folder/"scored/predictions.json")
    payload = predictions["payload"]
    if (dataset["origin"]!="synthetic" or read(root/"manifest.json")["manifest"]!=dataset or
            digest(protocol)!=selection["digest"] or payload["selection"]!=selection["digest"] or
            digest(payload)!=predictions["digest"]):
        raise ValueError("Чужая версия или изменены прогнозы")
    if "frozen" in protocol:
        verify(protocol["frozen"],dataset,[dataset["scoring"]],set())
    write(root/"opened.json",dict(selection=selection["digest"],predictions=predictions["digest"]))
    data = read(root/"sealed/test.json")
    if (digest(data)!=dataset["hashes"]["test"] or
            digest([{k:v for k,v in r.items() if k!="grade"} for r in data])!=dataset["scoring"]):
        raise ValueError("Нарушена контрольная разметка")
    result = summarize(data,protocol,payload)
    verify_report(result["rows"],result["digest"])
    write(folder/"summary.json",result)
    with (folder/"summary.csv").open("x",encoding="utf-8",newline="") as stream:
        writer = csv.DictWriter(stream,FIELDS)
        writer.writeheader()
        writer.writerows(result["rows"])
    write(folder/"complete.json",dict(summary=digest(result),selection=selection["digest"],predictions=predictions["digest"]))


def report(root,folder):
    result = read(folder/"summary.json")
    complete = read(folder/"complete.json")
    verify_report(result["rows"],result["digest"])
    if (digest(result)!=complete["summary"] or read(root/"opened.json")!=
            dict(selection=complete["selection"],predictions=complete["predictions"]) or
            digest(read(folder/"scored/predictions.json")["payload"])!=complete["predictions"] or
            digest(read(folder/"selection.json")["protocol"])!=complete["selection"]):
        raise ValueError("Отчёт изменён")
    return result


def main():
    step,run = sys.argv[1:]
    if step not in ("evaluate","report") or not re.fullmatch("[0-9a-f]{32}",run):
        raise ValueError("Неверная команда")
    root,folder = (Path("data/qa30")/area/run for area in ("runs","experiments"))
    if step=="evaluate":
        evaluate(root,folder)
    for row in report(root,folder)["rows"]:
        print(row["profile"],row["method"],row["status"],row["ndcg_at_10"],row["recall_at_50"],row["reason"])


if __name__=="__main__":
    main()
