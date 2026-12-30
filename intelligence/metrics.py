"""Единая шкала проверки, без округления до сравнения."""
from math import log2,isfinite
from statistics import mean

METRICS = ("ndcg_at_10","precision_at_10","recall_at_50","mrr")


def score(order, gold):
    if (len(set(order)) != len(order) or set(order)-gold.keys()
            or any(g not in (0,1,2,None) for g in gold.values())):
        raise ValueError("Нарушена выдача или шкала")
    def coverage(keys):
        return [sum(gold[k] is not None for k in keys),len(keys)]
    coverage_data = dict(all=coverage(gold),top10=coverage(order[:10]),top50=coverage(order[:50]))
    positives = sum(bool(g) for g in gold.values())
    if not positives or None in gold.values():
        return dict(dict.fromkeys(METRICS),status="insufficient",coverage=coverage_data,
                    reason="unknown" if None in gold.values() else "empty")
    def dcg(values):
        return sum((2**g-1)/log2(i+2) for i,g in enumerate(values[:10]))
    grades = [gold[k] for k in order]
    hits = [i for i,g in enumerate(grades,1) if g>0]
    return dict(status="measured",coverage=coverage_data,
                ndcg_at_10=dcg(grades)/dcg(sorted(gold.values(),reverse=True)),
                precision_at_10=sum(i<=10 for i in hits)/10,
                recall_at_50=sum(i<=50 for i in hits)/positives,
                mrr=1/hits[0] if hits else 0.)


def aggregate(tasks):
    if not tasks or any(not group or any(row["mrr"] is None for row in group) for group in tasks.values()):
        return dict.fromkeys(METRICS)
    return {m:mean(mean(row[m] for row in group) for group in tasks.values()) for m in METRICS}


def difference(a,b):
    return {m:a[m]-b[m] if a[m] is not None and b[m] is not None else None for m in METRICS}


def threshold(*,positive,negative,plans,customers,ndcg,recall,active_ndcg,active_recall):
    return all(isinstance(v,(int,float)) and isfinite(v) and v>=limit for v,limit in zip(
        (positive,negative,plans,customers,ndcg,recall,active_ndcg,active_recall),(30,30,5,3,.03,-.02,0,-.02)))
