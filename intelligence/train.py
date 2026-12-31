"""M4. Обучение получает только train и validation. Выход не меняет указатель приложения."""
from collections import defaultdict
from decimal import Decimal, ROUND_HALF_UP
from intelligence.metrics import score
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
    """F для закреплённой сборки pgvector на x86-64. Другую сборку сверяют заново."""
    x, p, n = [unit(v).astype(np.float32).astype(np.float64)
               for v in (vector, model["positive"], model["negative"])]
    # Пять скалярных произведений за проход. У pgvector восемь независимых
    # аккумуляторов. Произведение float32 точно представимо в float64.
    # Возвращаемся в float32 после сложения, затем сводим попарно как в AVX2.
    products = np.stack((x*p, x*n, x*x, p*p, n*n)).reshape(5, 48, 8)
    sums = np.zeros((5, 8), dtype=np.float32)
    for block in products.transpose(1, 0, 2):
        np.add(sums, block, out=sums)
    four = sums[:, :4] + sums[:, 4:]
    two = four[:, :2] + four[:, 2:]
    xp, xn, xx, pp, nn = (two[:, 0] + two[:, 1]).astype(np.float64)
    positive = np.clip(xp / np.sqrt(xx * pp), -1., 1.)
    negative = np.clip(xn / np.sqrt(xx * nn), -1., 1.)
    return float(.5 + ((1 - negative) - (1 - positive)) / 4)


def canonical(row, model, alpha):
    """Как в SQL, округляем H1 один раз. Поле baseline уже округлено для M3."""
    values = [(weight, Decimal(str(row[key]))) for key, weight in zip("sldo", (45, 20, 15, 10))
              if row[key] is not None]
    h0 = 100 * sum(w*v for w, v in values) / sum(w for w, _ in values)
    a = Decimal(str(alpha))
    f = Decimal(str(feature(row["vector"], model)))
    return ((1-a)*h0 + 100*a*f).quantize(Decimal("0.000001"), rounding=ROUND_HALF_UP)


def metrics(graded):
    result = score(list(range(len(graded))),dict(enumerate(graded)))
    if result["status"] != "measured":
        raise ValueError("Нет положительных примеров в задаче")
    return result["ndcg_at_10"],result["recall_at_50"]


def choose(scores):
    return max(scores, key=lambda a: (*scores[a], -a))


def evaluate(validation, model, alpha):
    tasks = defaultdict(list)
    for row in validation:
        if row["grade"] is None or row.get("revoked"):
            raise ValueError("Неполная проверочная разметка")
        exact = canonical(row, model, alpha)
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
