from math import isfinite
from intelligence.experiments.boost import pool


def order(keys, scores):
    if len(set(keys)) != len(keys) or not all(isfinite(x) for x in scores):
        raise ValueError("Ключи или оценки")
    return [k for k,_ in sorted(zip(keys,scores,strict=True),key=lambda p:(-p[1],p[0]))]


def predict(model, data):
    values = model.predict(pool(data),prediction_type="RawFormulaVal",thread_count=1).tolist()
    order(data.keys,values)
    return values
