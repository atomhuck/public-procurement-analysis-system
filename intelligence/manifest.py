from intelligence.dataset import TOPICS, digest


def freeze(manifest, keys, choices):
    if (not choices or not manifest["controls"] or len(set(keys))!=len(keys) or not keys or
            set(choices)-TOPICS.keys() or set(choices.values())-{"M4","M5","M6"}):
        raise ValueError("Неполная номинация или корпус")
    package = dict(dataset=digest(manifest),keys=digest(sorted(keys)),nomination=choices)
    return dict(package,digest=digest(package))


def verify(frozen, manifest, keys, opened):
    if set(manifest["controls"]) & opened or freeze(manifest,keys,frozen["nomination"]) != frozen:
        raise ValueError("Вскрытая выборка или замена версии")


def verify_report(rows, expected):
    pairs = {(p,f"M{i}") for p in TOPICS for i in range(1,7)}
    if (digest(rows) != expected or len(rows)!=len(pairs)
            or {(r["profile"],r["method"]) for r in rows}!=pairs
            or any(r["status"] not in ("measured","insufficient","failed") or
                   r["status"]!="measured" and not r["reason"] for r in rows)):
        raise ValueError("Нарушена сводка")
