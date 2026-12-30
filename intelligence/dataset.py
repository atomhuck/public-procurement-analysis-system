"""Синтетический опыт S. Контрольные ответы отделяются до передачи файлов исполнителю."""
from hashlib import sha256
import json
from pathlib import Path
import re
import sys

from intelligence.split import partition, assign

TOPICS = {
    "design": ("Проектирование сетей водоснабжения", "Инженерные изыскания для реконструкции водовода"),
    "schemes": ("Уточнение схемы теплоснабжения", "Программа комплексного развития коммунальной инфраструктуры"),
    "geo": ("Топографическая съёмка", "Геодезические работы"),
    "gis": ("Сопровождение муниципальной ГИС водоканала", "Обновление геопортала"),
    "eco": ("Оценка воздействия на окружающую среду", "Экологический мониторинг"),
}
VERSION = "synthetic-v1"


def digest(value):
    return sha256(json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"),
                             allow_nan=False).encode()).hexdigest()


def write(path, value):
    with path.open("x", encoding="utf-8") as file:
        json.dump(value, file, ensure_ascii=False, sort_keys=True, separators=(",", ":"), allow_nan=False)


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def fixture(run, spec):
    if not re.fullmatch("[0-9a-f]{32}", run) or spec["version"] != VERSION or spec["origin"] != "synthetic":
        raise ValueError("Неверная цепочка опыта")
    positions = []
    design = spec["experiment"]
    for part in ("train", "validation", "test"):
        start, end = design[part]
        for plan in range(start, end+1):
            number = f"{plan:018}"
            # Сдвиг тем исключает постоянное соответствие номера позиции и класса.
            for index in range(10):
                topic = list(TOPICS)[(plan+index) % 5]
                item = plan*100+index
                positions.append(dict(key=f"44:61:{number}:1:{item:036}", plan=number, group=number,
                                      split=part, customer=str(1 + plan % 17),
                                      title=f"{TOPICS[topic][index//5]} в районе {plan}",
                                      codes=[] if item % 7 == 0 else ["71.12.1" if index % 3 else "71.120"],
                                      amount=None if item % 11 == 0 else str(item*10),
                                      planYear=2026+plan % 2, year=2027+index % 2))
    return dict(run=run, origin="synthetic", positions=positions, queries=spec["queries"])


def prepare(root, run, spec):
    data = fixture(run, spec)
    root.mkdir(exist_ok=False)
    write(root/"input.json", data)


def seal(root, run, spec, sha):
    source, features = read(root/"input.json"), read(root/"features.json")
    if source != fixture(run, spec) or features["run"] != run or features["origin"] != "synthetic":
        raise ValueError("Цепочка или источник не совпали")
    rows = []
    for pos, entry in zip(source["positions"], features.pop("positions"), strict=True):
        if pos["key"] != entry["key"]:
            raise ValueError("Порядок признаков изменён")
        for profile in TOPICS:
            # Правило искусственных ответов живёт только на этапе подготовки.
            index = int(pos["key"].split(":")[-1]) % 100
            target = list(TOPICS)[(int(pos["plan"])+index) % 5]
            grade = (2 if index < 5 else 1) if profile == target else 0
            rows.append(dict(**pos, **entry["profiles"][profile], profile=profile, task=profile,
                             grade=grade, observed=features["cutoff"], origin="synthetic", vector=entry["vector"]))
    parts = partition(rows, features["cutoff"], "synthetic", {f"{i:018}" for i in range(1, 53)})
    scoring = [{k:v for k,v in row.items() if k != "grade"} for row in parts["test"]]
    groups = sorted({row["group"] for row in scoring})
    folds = assign(parts["train"]) if len({r["group"] for r in parts["train"]})>=5 else {}
    (root/"scoring").mkdir()
    write(root/"scoring"/"positions.json",scoring)
    manifest = dict(controls=groups, scoring=digest(scoring), folds=folds, **features, corpus=digest(source["positions"]), queries=digest(source["queries"]),
                    labels=VERSION, instructions=VERSION, split=digest(spec["experiment"]), sha=sha,
                    hashes={k: digest(v) for k, v in parts.items()})
    for area in ("development", "sealed"):
        (root/area).mkdir()
    for part, values in parts.items():
        write(root/("sealed" if part == "test" else "development")/(part+".json"), values)
    write(root/"development"/"manifest.json", manifest)
    write(root/"manifest.json", dict(manifest=manifest, digest=digest(manifest)))


def main():
    command, run, sha = sys.argv[1:]
    if not re.fullmatch("[0-9a-f]{32}", run):
        raise ValueError("Неверный RunId")
    root = Path("data/qa30/runs")/run
    spec = read(Path("tests/intelligence/synthetic.json"))
    if command == "prepare":
        root.parent.mkdir(exist_ok=True)
        prepare(root, run, spec)
    elif command == "verify":
        artifact = read(root/"trained"/"m4.json")
        package = artifact["package"]
        if (package["run"] != run or sha not in package["models"] or digest(package) != artifact["digest"]
                or package["dataset"] != digest(read(root/"manifest.json")["manifest"])):
            raise ValueError("Нарушена привязка пакета")
        print(artifact["digest"])
    elif command == "seal":
        seal(root, run, spec, sha)
    else:
        raise ValueError("Неизвестный шаг")


if __name__ == "__main__":
    main()
