"""Сводим первичные счётчики. Решение принимается до округления, отдельно для каждого слоя."""
import argparse
from collections import defaultdict
from hashlib import sha256
import json
from pathlib import Path
import re
import subprocess
import xml.etree.ElementTree as ET

BASE = "915687e95de1d0675b8d81a4488ec8d25cf1253a"
CONFIG = ["backend/pom.xml", "frontend/package-lock.json", "frontend/vitest.config.ts",
          "collector/requirements-test.txt", "tests/quality/python.toml", "tests/quality/measure_python.py"]
REPORTS = {"backend": "backend/target/site/jacoco/jacoco.xml", "frontend": "frontend/coverage/lcov.info",
           **{k: f"coverage/{k}.json" for k in ("ops", "collector", "intelligence")}}
CRITICAL = re.compile(r"^(collector|intelligence|ops)/|/(plans|intake|monitoring|subscriptions|notifications|"
                      r"catalog|search|models)/|/web/(LocalSecurity|OwnerSession|.*Controller)\.java|/api/client\.ts")


def changes(patch):
    """Только новые номера строк. Удалённая сторона и контекст в знаменатель не входят."""
    result = defaultdict(set)
    current = None
    for line in patch.splitlines():
        if line.startswith("+++ "):
            current = line[6:] if line.startswith("+++ b/") else None
        match = re.match(r"@@ -\d+(?:,\d+)? \+(\d+)(?:,(\d+))? @@", line)
        if current and match:
            start, count = int(match[1]), int(match[2] or 1)
            result[current].update(range(start, start + count))
    return dict(result)


def report(layer, path, root=None):
    """Строка → покрыто строк, всего строк, пройдено исходов, всего исходов."""
    files = {}
    if layer == "backend":
        for package in ET.parse(path).findall("package"):
            for src in package.findall("sourcefile"):
                key = "backend/src/main/java/" + package.get("name") + "/" + src.get("name")
                files[key] = {int(row.get("nr")): [int(int(row.get("ci")) > 0), 1, int(row.get("cb")),
                              int(row.get("cb")) + int(row.get("mb"))] for row in src.findall("line")}
    elif layer == "frontend":
        for line in path.read_text(encoding="utf-8").splitlines():
            if line.startswith("SF:"):
                key = "frontend/" + line[3:].replace("\\", "/").removeprefix("./")
                if key in files:
                    raise ValueError(f"Дублирован отчёт {key}")
                files[key] = rows = defaultdict(lambda: [0, 0, 0, 0])
            if line.startswith("DA:"):
                n, hit, *_ = line[3:].split(",")
                rows[int(n)][:2] = [int(int(hit) > 0), 1]
            if line.startswith("BRDA:"):
                n, _, _, hit = line[5:].split(",")
                rows[int(n)][2] += int(hit not in {"-", "0"})
                rows[int(n)][3] += 1
    else:
        data = json.loads(path.read_text(encoding="utf-8"))
        if not data["meta"]["branch_coverage"]:
            raise ValueError("Отключено измерение ветвей")
        for key, src in data["files"].items():
            files[key.replace("\\", "/")] = rows = defaultdict(lambda: [0, 0, 0, 0])
            statements = None
            if root is not None:
                # Coverage.py регистрирует события интерпретатора и на строках docstring.
                # В знаменатель включены только statements из того же анализатора.
                from coverage import Coverage
                statements = set(Coverage(config_file=False, data_file=None).analysis2(str(root/key.replace(chr(92), "/")))[1])
            for hit, state in enumerate(("missing", "executed")):
                for n in src[state + "_lines"]:
                    if statements is None or n in statements:
                        rows[n][:2] = [hit, 1]
                for n, _ in src[state + "_branches"]:
                    rows[n][2] += hit
                    rows[n][3] += 1
            if "summary" in src:
                actual = total(rows.values())
                if actual != [src["summary"][k] for k in ("covered_lines", "num_statements",
                                                          "covered_branches", "num_branches")]:
                    raise ValueError(f"Исходники и отчёт различаются: {key} {actual}")
    return files


def total(rows):
    return [sum(col) for col in zip(*rows)] or [0, 0, 0, 0]


def gate(counts, critical=False):
    for i, limit in zip((0, 2), (90, 85) if critical else (85, 75)):
        if counts[i] * 100 < limit * counts[i+1]:
            raise ValueError(f"Ниже {limit}%: {counts[i]}/{counts[i+1]}")


def no_drop(counts, baseline):
    for i in (0, 2):
        if baseline[i+1] and (not counts[i+1] or counts[i]*baseline[i+1] < baseline[i]*counts[i+1]):
            raise ValueError(f"Снижение покрытия {counts} относительно {baseline}")


def require_files(files, expected):
    if not expected or files.keys() != expected or not any(any(r[0] for r in rows.values()) for rows in files.values()):
        raise ValueError(f"Пустой или неполный отчёт, расхождения {expected ^ files.keys()}")


def config():
    return {f: sha256(Path(f).read_bytes().replace(b"\r\n", b"\n")).hexdigest() for f in CONFIG}


def verify_base(base):
    if base.get("sha") != BASE or base.get("config") != config():
        raise ValueError("Другой коммит или настройки эталона")
    # Защита от случайного редактирования числителей между прогонами.
    if fingerprint(base["layers"]) != base.get("checksum") or base.get("checksum") != (
            "29b41cec8f423b5ac17f07495887724c629619b66f9a66d3b1b2f8dec277b7bb"):
        raise ValueError("Изменены данные эталона")


def fingerprint(layers):
    return sha256(json.dumps(layers, sort_keys=True).encode()).hexdigest()


def sources(root, layer):
    folder, glob = {"backend": ("backend/src/main/java", "*.java"), "frontend": ("frontend/src", "*.ts*"),
                    "collector": ("collector/src", "*.py")}.get(layer, (layer, "*.py"))
    return {p.relative_to(root).as_posix() for p in (root/folder).rglob(glob)
            if not (p.name.endswith((".d.ts", ".test.ts", ".test.tsx")) or p.name.startswith("test_")
                    or "tests" in p.relative_to(root).parts)}


def measure(root, ref=BASE):
    """Возвращает и абсолютные числители, и покрытие изменения относительно ref."""
    diff = subprocess.check_output(["git", "-c", "core.quotepath=false", "diff", "--find-renames",
                                    "--unified=0", ref, "--"], encoding="utf-8")
    changed = changes(diff)
    if root == Path("."):
        unknown = subprocess.check_output(["git", "ls-files", "--others", "--exclude-standard"],
                                          encoding="utf-8").splitlines()
        for layer in REPORTS:
            if set(unknown) & sources(root, layer):
                raise ValueError("Сначала добавьте новые исходники в индекс Git")
    result = {}
    for layer, path in REPORTS.items():
        expected = sources(root, layer)
        if layer == "intelligence" and not expected:
            if root == Path(".") and subprocess.check_output(
                    ["git", "ls-files", "intelligence/*.py", ":!intelligence/tests/**"]):
                raise ValueError("Исчез пакет интеллектуального поиска")
            continue
        files = report(layer, root/path, root)
        require_files(files, expected)
        absolute = total(r for rows in files.values() for r in rows.values())
        delta = {key: total(v for n, v in rows.items() if n in changed.get(key, ()))
                 for key, rows in files.items() if key in changed}
        result[layer] = {"all": absolute, "changed": total(delta.values()),
                         "critical": {k: v for k, v in delta.items() if CRITICAL.search(k)}}
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--baseline-tree", type=Path)
    parser.add_argument("--ref", default=BASE)
    args = parser.parse_args()
    if args.baseline_tree:
        root = args.baseline_tree
        if (root.parent/"base.sha").read_text().strip() != BASE:
            raise ValueError("Эталон должен быть распакован из закреплённого коммита")
        layers = {key: v["all"] for key, v in measure(root).items()}
        print(json.dumps({"sha": BASE, "config": config(), "layers": layers, "checksum": fingerprint(layers)}, indent=2))
        return
    base = json.loads(Path(__file__).with_name("baseline.json").read_text(encoding="utf-8"))
    verify_base(base)
    errors = []
    for ref in dict.fromkeys((BASE, args.ref)):
        print("База сравнения", ref)
        for layer, values in measure(Path("."), ref).items():
            print(layer, json.dumps(values, ensure_ascii=False))
            try:
                no_drop(values["all"], base["layers"].get(layer, [0]*4))
                gate(values["changed"])
            except ValueError as exc:
                errors.append(f"{layer}: {exc}")
            for name, counts in values["critical"].items():
                try:
                    gate(counts, True)
                except ValueError as exc:
                    errors.append(f"{name}: {exc}")
    if errors:
        raise SystemExit("\n".join(errors))


if __name__ == "__main__":
    main()
