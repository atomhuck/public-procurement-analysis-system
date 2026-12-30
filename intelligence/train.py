"""M4. Обучение получает только train и validation. Выход не меняет указатель приложения."""
from collections import defaultdict
from decimal import Decimal, ROUND_HALF_UP
from math import log2
from pathlib import Path
import sys

import numpy as np

from intelligence.dataset import digest, read, write

GRID = (.05, .10, .15, .20)


def unit(data):
    v = np.asarray(data, dtype=np.float64)
    if v.shape != (384,) or abs(np.linalg.norm(v)-1) > 1e-4 or not np.isfinite(v).all():
        raise ValueError("Неверный вектор")
    return v


def centers(rows):
    by_key = defaultdict(dict)
    for row in rows:
        if row.get("revoked") or row["grade"] is None:
            continue
        by_key[row["key"]][row["grade"] > 0] = row["vector"]
    groups = {True: [], False: []}
    for _, values in sorted(by_key.items()):
        if len(values) == 1:
            label, vector = next(iter(values.items()))
            groups[label].append(unit(vector))
    result = {"counts": [len(groups[True]), len(groups[False])]}
    for label, name in ((True, "positive"), (False, "negative")):
        if len(groups[label]) < 10:
            raise ValueError("Нужно минимум десять уникальных позиций каждого класса")
        mean = np.mean(groups[label], axis=0)
        norm = np.linalg.norm(mean)
        if norm <= 1e-12:
            raise ValueError("Нулевая норма центра")
        result[name] = (mean/norm).tolist()
    if np.linalg.norm(unit(result["positive"])-unit(result["negative"])) <= 1e-6:
        raise ValueError("Центры совпадают")
    return result


def feature(vector, model):
    x = unit(vector)
    pos, neg = unit(model["positive"]), unit(model["negative"])
    return float(np.clip(.5+(x@pos-x@neg)/4, 0., 1.))


def metrics(graded):
    def dcg(values):
        return sum((2**grade-1)/log2(i+2) for i, grade in enumerate(values[:10]))

    ideal = dcg(sorted(graded, reverse=True))
    if not ideal:
        raise ValueError("Нет положительных примеров в задаче")
    return dcg(graded)/ideal, sum(g > 0 for g in graded[:50])/sum(g > 0 for g in graded)


def choose(scores):
    return max(scores, key=lambda a: (*scores[a], -a))


def evaluate(validation, model, alpha):
    tasks = defaultdict(list)
    for row in validation:
        if row["grade"] is None or row.get("revoked"):
            raise ValueError("Неполная проверочная разметка")
        score = (1-alpha)*row["baseline"] + 100*alpha*feature(row["vector"], model)
        exact = Decimal(str(score)).quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP)
        tasks[row["task"]].append((-exact, row["key"], row["grade"]))
    values = [metrics([grade for _, _, grade in sorted(group)]) for _, group in sorted(tasks.items())]
    return tuple(float(x) for x in np.mean(values, axis=0))


def train(rows, validation):
    try:
        if (any(r["split"] != "train" for r in rows) or any(r["split"] != "validation" for r in validation)
                or {r["key"] for r in rows} & {r["key"] for r in validation}
                or len({(r["profile"], r["origin"]) for r in rows+validation}) != 1):
            raise ValueError("Чужая выборка")
        if {r["grade"] > 0 for r in validation if r["grade"] is not None} != {False, True}:
            raise ValueError("В проверочной выборке нужны оба класса")
        model = centers(rows)
        scores = {a: evaluate(validation, model, a) for a in GRID}
        return dict(model, state="draft", alpha=choose(scores), scores={str(k): v for k,v in scores.items()})
    except ValueError as exc:
        return {"state": "insufficient", "reason": str(exc)}


def run(folder, output, run_id, expected):
    manifest = read(folder/"manifest.json")
    if manifest["run"] != run_id or digest(manifest) != expected:
        raise ValueError("Чужой манифест")
    data = {}
    for part in ("train", "validation"):
        rows = read(folder/(part+".json"))
        if digest(rows) != manifest["hashes"][part]:
            raise ValueError("Контрольная сумма не совпала")
        data[part] = rows
    models = {}
    for profile in ("design","schemes","geo","gis","eco"):
        models[profile] = train(*([r for r in data[part] if r["profile"] == profile]
                                 for part in ("train","validation")))
    package = dict(method="M4", run=run_id, dataset=expected, models=models)
    write(output/"m4.json", dict(package=package, digest=digest(package)))


if __name__ == "__main__":
    run(Path("/input"), Path("/output"), *sys.argv[1:])
