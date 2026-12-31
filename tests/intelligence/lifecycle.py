"""Сверка публичного POST /api/v1/search на копии S. Не выбирает модель и не меняет указатель."""
from dataclasses import dataclass
from decimal import Decimal, ROUND_HALF_UP
from pathlib import Path
import re
from uuid import UUID

from intelligence.dataset import TOPICS, digest, read
from intelligence.experiments.artifacts import load
from intelligence.experiments.boost import GRID
from intelligence.experiments.features import Matrix, matrix, schema, validate
from intelligence.experiments.folds import similarities
from intelligence.experiments.predict import order, predict
from intelligence.experiments.scoring import learned
from seed import positions


ROOT = Path(__file__).resolve().parents[2] / "data/qa30"
# pgvector хранит float32. Допуск действует только для S и двух косинусов.
COSINE_TOLERANCE = 1e-6
RAW_TOLERANCE = 1e-9


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


class ParityError(ValueError):
    """Сохраняет диагностику полного прохода при расхождении порядка или значений."""
    def __init__(self, report):
        self.report = report
        super().__init__(f"Нет паритета {report['method']} на S: {report}")


@dataclass
class Reference:
    method: str
    profile: str
    query: str
    manifest: dict
    rows: dict
    scores: dict
    ranked: list
    artifact_hash: str
    features: dict
    booster: object


def corpus():
    """Те же ограничения, что в seed.py. Индекс заказчика не зависит от identity БД."""
    for plan, version, ikz, _, title, year, amount, kind, cancelled, code in positions():
        if version == 1 and int(plan) <= 50 and kind == "ordinary" and not cancelled:
            codes = [code] if code else []
            if int(ikz) == 1:
                codes.append("71.12.2")
            yield dict(key=f"44:61:{plan}:1:{ikz}", title=title, codes=codes,
                       planYear=2027-int(plan)%2, year=year, amount=amount)


def reference(run, method, profile="schemes"):
    """Только открытый корпус S, замороженный протокол и выбранный на validation артефакт."""
    require(re.fullmatch("[0-9a-f]{32}", run) and method in ("M4", "M5", "M6") and profile in TOPICS,
            "Неверный опыт, метод или профиль")
    folder = ROOT/"experiments"/run
    selection = read(folder/"selection.json")
    protocol = selection["protocol"]
    manifest = protocol["manifest"]
    demo = read(folder/"demo/input.json")
    signals = read(folder/"demo/features.json")
    source = list(corpus())
    require(len(source) == 1000 and demo["positions"] == source and demo["origin"] == "synthetic"
            and manifest["origin"] == "synthetic" and demo["run"] == manifest["run"] == run
            and digest(protocol) == selection["digest"] and digest(demo["queries"]) == manifest["queries"]
            and all(signals[k] == manifest[k] for k in (
                "run", "origin", "encoder", "dictionary", "preferences", "release", "sequence", "schema")),
            "Нарушена привязка S к опыту")
    rows = {}
    for pos, entry in zip(source, signals["positions"], strict=True):
        key = pos["key"]
        require(key == entry["key"] and key not in rows, "Подмена ключа S")
        rows[key] = dict(**pos, **entry["profiles"][profile], profile=profile, task=profile,
                         vector=entry["vector"])
    choice = protocol["results"][profile][method]
    require(choice["state"] == "draft", "Нет обученной версии")
    centers = None
    if method in ("M4", "M6"):
        artifact = read(ROOT/"runs"/run/"trained/m4.json")
        package = artifact["package"]
        require(package["run"] == run and package["dataset"] == digest(manifest)
                and digest(package) == artifact["digest"] == protocol["centers"], "Чужие центры")
        centers = package["models"][profile]
    booster, features = None, {}
    if method == "M4":
        fingerprint = digest(centers)
        require(fingerprint == choice["artifact"], "Другой артефакт M4")
        values = [learned(row, centers) for row in rows.values()]
    else:
        best = choice["best"]
        require(best in {"%d-%d" % pair for pair in GRID}, "Неизвестный вариант")
        meta = choice["variants"][best]["artifact"]
        require(meta["method"] == method and meta["profile"] == profile and meta["run"] == run
                and meta["dataset"] == digest(manifest)
                and meta["centers"] == (digest(centers) if method == "M6" else None), "Чужой пакет")
        fingerprint = meta["sha256"]
        booster = load(folder/profile/method/best, meta)
        cos = {k: similarities(r["vector"], centers) for k, r in rows.items()} if method == "M6" else None
        data = matrix(list(rows.values()), cos, labelled=False)
        features = dict(zip(rows, data.values, strict=True))
        values = predict(booster, data)
    return Reference(method, profile, demo["queries"][profile], manifest, rows,
                     dict(zip(rows, values, strict=True)), order(list(rows), values), fingerprint, features, booster)


def customer(key):
    return (int(key.split(":")[2])-1) % 10 + 1


def summary(rows):
    amounts = [Decimal(r["amount"]) for r in rows.values() if r["amount"] is not None]
    return dict(positions=len(rows), customers=len({customer(k) for k in rows}),
                missing=len(rows)-len(amounts), total=f"{sum(amounts):.2f}")


def cases(customers):
    # ID заказчика берём с копии, принадлежность строк независимо известна из seed.py.
    yield "customer", {"customerId": customers[1], "maxAmount": "1040.05"}, lambda r: (
        customer(r["key"]) == 1 and r["amount"] is not None and Decimal(r["amount"]) <= Decimal("1040.05"))
    yield "prefix", {"okpdPrefix": "71.12"}, lambda r: any(c.startswith("71.12") for c in r["codes"])
    yield "zero", {"maxAmount": "0"}, lambda r: r["amount"] == "0.00"
    yield "empty", {"year": "2030"}, lambda r: r["year"] == 2030
    yield "combined", dict(planYear="2026", year="2027", minAmount="1002.05", maxAmount="1098.05",
                           exclude="Схемы;программы"), lambda r: (
        r["planYear"] == 2026 and r["year"] == 2027 and r["amount"] is not None
        and Decimal("1002.05") <= Decimal(r["amount"]) <= Decimal("1098.05")
        and all(word not in r["title"].lower() for word in ("схемы", "программы")))


def pages(search, ref, versions, filters, rows):
    body = dict(mode="hybrid", query=ref.query, profile=ref.profile, filters=filters)
    totals = summary(rows)
    count = len(rows)
    for start in range(0, max(1, count), 25):
        page = start//25 + 1
        result = search(dict(body, page=page))
        require(result["requestedMode"] == "hybrid" and result["effectiveMode"] == ref.method
                and result["configuredMethod"] == ref.method and result["fallbackReason"] is None
                and all(result["versions"][k] == v for k, v in versions.items()),
                f"Изменились версия или метод на странице {page}, получен {result['effectiveMode']}")
        snapshot = result["snapshot"]
        require(re.fullmatch("[a-f0-9]{64}", snapshot) and body.setdefault("snapshot", snapshot) == snapshot
                and result["page"] == page and result["pageSize"] == 25
                and result["hasNext"] is (start+25 < count) and len(result["items"]) == min(count-start, 25),
                f"Снимок или пагинация на странице {page}")
        coverage = result["coverage"]
        index = coverage["index"]
        require(result["summary"] == totals,
                f"Сводка на странице {page}, ожидалось {totals}, получено {result['summary']}")
        require(not result["warnings"] and coverage["eligible"] == coverage["indexed"] == count
                and index["eligible"] == index["indexed"] == 1000
                and index["version"] == ref.manifest["release"]
                and index["localSequence"] == str(ref.manifest["sequence"])
                and {y["planYear"] for y in coverage["years"]} == {2026, 2027}
                and all(c["pending"] == c["failed"] == 0 and c["state"] == "ready" for c in (coverage, index)),
                f"Охват на странице {page}, ожидалось {count} строк, доступно {coverage['indexed']}")
        require(result["capabilities"]["feedback"] is True, "Оценки недоступны")
        for rank, item in enumerate(result["items"], start+1):
            require(item["rank"] == rank and item["contextToken"] and item["feedback"] is not None,
                    f"Место или контекст в строке {rank}")
            yield item


def check_card(item, expected, customers):
    card, key = item["position"], item["key"]
    require(f"44:61:{card['planNumber']}:{card['version']}:{card['ikz']}" == key
            and card["amount"] == expected["amount"] and card["title"] == expected["title"]
            and card["planYear"] == expected["planYear"] and card["plannedYear"] == expected["year"]
            and set(card["codes"]) == set(expected["codes"])
            and customers.setdefault(customer(key), card["customerId"]) == card["customerId"]
            and re.fullmatch("[1-9][0-9]*", card["customerId"]), f"Карточка на месте {item['rank']}")


def check_model(item, ref, candidate):
    row = ref.rows[item["key"]]
    codes = "SLDOF" if ref.method == "M4" else "SLDO"
    factors = {part["code"]: part for part in item["factors"]}
    require(len(item["factors"]) == len(codes) and set(factors) == set(codes)
            and all(part["applicable"] is (code == "F" or row[code.lower()] is not None)
                    and part["explanation"] and isinstance(part["fragments"], list) and part["version"]
                    for code, part in factors.items()), f"Неверные пояснения на месте {item['rank']}")
    actual = factors["O"]["actualCode"]
    require((actual in row["codes"] if row["o"] else actual is None)
            and factors["D"]["version"] == ref.manifest["dictionary"]
            and factors["O"]["version"] == ref.manifest["preferences"], "Не совпали сведения о правилах")
    if ref.method == "M4":
        require(factors["F"]["version"] == candidate
                and all((type(p["contribution"]) is int if p["applicable"] else p["contribution"] is None)
                        for p in factors.values())
                and sum(p["contribution"] or 0 for p in factors.values()) == item["score"]
                and type(item["score"]) is int and 0 <= item["score"] <= 100, "Неверные вклады M4")
        return item["score"]
    require(item["score"] is None and all(p["contribution"] is None for p in item["factors"]),
            "Ложный балл или вклад CatBoost")
    return validate(dict(zip(schema(ref.method), item["features"], strict=True)), ref.method)


def compare(ref, observed):
    keys = list(observed)
    places = {k: i for i, k in enumerate(keys, 1)}
    moved = [(i, places[k]) for i, k in enumerate(ref.ranked, 1) if i != places[k]]
    report = dict(positions=len(keys), pages=max(1, (len(keys)+24)//25), orderDigest=digest(keys),
                  referenceOrderDigest=digest(ref.ranked), sameOrder=not moved, moved=len(moved),
                  firstMoves=moved[:10], places=[places[k] for k in list(ref.rows)[:6]])
    if ref.method == "M4":
        differences = [places[k] for k, v in observed.items()
                       if v != Decimal(str(ref.scores[k])).quantize(Decimal(1), rounding=ROUND_HALF_UP)]
        return report | dict(columns=0, sameFeatures=None, differentDisplayScores=len(differences),
                             firstScoreDifferences=differences[:10], maxCosineError=None)
    # Публичный ответ содержит входы. Пересчитываем raw из них локально тем же замороженным cbm.
    data = Matrix(ref.method, keys, list(observed.values()), [1.0]*len(keys), [])
    replay = predict(ref.booster, data)
    errors = [abs(ref.scores[k]-value) for k, value in zip(keys, replay, strict=True)]
    maxima = {}
    for i, name in enumerate(schema(ref.method)):
        pairs = ((ref.features[k][i], observed[k][i]) for k in keys)
        maxima[name] = max(float(a != b) if name == "okpd_group" else abs(a-b) for a, b in pairs)
    cosine = {"semantic", "cos_positive", "cos_negative"}
    different = [name for name, value in maxima.items() if value > (COSINE_TOLERANCE if name in cosine else 0)]
    return report | dict(columns=len(maxima), sameFeatures=not different,
                         maxCosineError=max(v for k, v in maxima.items() if k in cosine),
                         columnErrors={k: v for k, v in maxima.items() if v}, differentColumns=different,
                         maxRawReplayError=max(errors), replaySameOrder=order(keys, replay) == ref.ranked)


def verify_catalog(search, run, method, candidate_id, revision, profile="schemes"):
    """search(body) отправляет JSON POST /api/v1/search с сессией копии и возвращает JSON ответа 200."""
    ref = reference(run, method, profile)
    candidate = str(UUID(str(candidate_id)))
    versions = {k: ref.manifest[k] for k in ("encoder", "dictionary", "preferences")}
    versions.update(candidateId=candidate, profileRevision=revision, normalization="nfc-space-v1",
                    scoring="hybrid-1" if method == "M4" else method)
    customers = {}

    def collect(filters, rows):
        observed = {}
        for item in pages(search, ref, versions, filters, rows):
            key = item["key"]
            require(key in rows and key not in observed, f"Лишний или повторный ключ на месте {item['rank']}")
            check_card(item, rows[key], customers)
            observed[key] = check_model(item, ref, candidate)
        require(observed.keys() == rows.keys(), "Потеря позиции")
        return observed

    full = collect({}, ref.rows)
    require(len(set(customers.values())) == 10, "Нарушена группировка заказчиков")
    report = compare(ref, full) | dict(run=run, method=method, profile=profile, candidateId=candidate,
                                      revision=revision, artifactHash=ref.artifact_hash, filters={},
                                      summary=summary(ref.rows))
    for name, filters, keep in cases(customers):
        rows = {k: v for k, v in ref.rows.items() if keep(v)}
        actual = collect(filters, rows)
        report["filters"][name] = summary(rows) | dict(sameOrder=list(actual) == [k for k in ref.ranked if k in rows],
                                                      sameValues=all(actual[k] == full[k] for k in rows))
    if (not report["sameOrder"] or report.get("differentDisplayScores")
            or report["sameFeatures"] is False or report.get("maxRawReplayError", 0) > RAW_TOLERANCE
            or not report.get("replaySameOrder", True)
            or any(not f["sameOrder"] or not f["sameValues"] for f in report["filters"].values())):
        raise ParityError(report)
    return report
