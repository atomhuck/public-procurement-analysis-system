from intelligence.split import assign, Insufficient
import numpy as np

from intelligence.dataset import digest
from intelligence.train import centers, unit


def similarities(vector, model):
    x = unit(vector)
    pos, neg = unit(model["positive"]),unit(model["negative"])
    if np.linalg.norm(pos-neg)<=1e-6:
        raise Insufficient("Центры совпадают")
    return [float(np.clip(x@c,-1,1)) for c in (pos,neg)]


def oof(rows):
    mapping = assign(rows)
    result, audit = {}, []
    for fold in range(5):
        used = [r for r in rows if mapping[r["group"]]!=fold]
        excluded = [r for r in rows if mapping[r["group"]]==fold]
        for r in used:
            unit(r["vector"])
        try:
            model = centers(used)
        except ValueError as exc:
            raise Insufficient(str(exc)) from exc
        for row in excluded:
            result[row["key"]] = similarities(row["vector"],model)
        audit.append(dict(fold=fold,counts=model["counts"],centers=digest(model),
                          used=digest(sorted({r["group"] for r in used})),
                          excluded=sorted({r["group"] for r in excluded})))
    return result,audit
