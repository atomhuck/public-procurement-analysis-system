"""Запускать из корня измеряемой копии с отдельным окружением Python 3.12."""
import json
import os
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

from coverage import Coverage

HERE = Path(__file__).resolve()
SOURCES = {"collector": Path("collector/src"), "ops": Path("ops")}


def offline(event, args):
    """Защита от случайного запуска браузера, Docker и сетевых вызовов в тестах."""
    if event in {"socket.connect", "socket.getaddrinfo", "subprocess.Popen", "os.system"}:
        raise RuntimeError(f"В модульном прогоне запрещён вызов {event}")


def run_tests(layer):
    """Нет тестов, пропуск или отсутствие контрольной пары означают неполный прогон."""
    if layer == "ops":
        suite = unittest.defaultTestLoader.discover("ops", pattern="test_*.py")
        result = unittest.TextTestRunner().run(suite)
        if not result.testsRun or not result.wasSuccessful() or result.skipped:
            raise SystemExit("Тесты ops не пройдены полностью")
        return

    import pytest
    for version in (0, 1):
        file = Path(f"backend/src/test/resources/snapshots/html-{version}.json")
        if not file.is_file():
            raise SystemExit(f"Нет контрольной пары {file}")
    sys.path.insert(0, str(Path("collector").resolve()))
    skipped = []

    class Results:
        def pytest_runtest_logreport(self, report):
            if report.skipped:
                skipped.append(report.nodeid)

    code = pytest.main(["-q", "-p", "no:cacheprovider", "collector/tests"], plugins=[Results()])
    if code or skipped:
        raise SystemExit(f"Тесты сборщика не пройдены полностью, код {code}, пропуски {skipped}")


def measure(layer):
    """Раздельные файлы данных и имена модулей от корня проверяемого дерева."""
    source = SOURCES[layer]
    out = Path("coverage")
    out.mkdir(exist_ok=True)
    cov = Coverage(config_file=str(HERE.with_name("python.toml")),
                   source=[str(source)], data_file=str(out / f".coverage.{layer}"))
    sys.addaudithook(offline)
    with patch("psycopg.connect", side_effect=RuntimeError("Доступ к БД запрещён")), cov.collect():
        run_tests(layer)
    cov.save()
    target = out / f"{layer}.json"
    cov.json_report(outfile=str(target))
    report = json.loads(target.read_text(encoding="utf-8"))
    files = {Path(p) for p in report["files"]}
    expected = {p for p in source.rglob("*.py") if not (layer == "ops" and p.match("test_*.py"))}
    if not expected or files != expected or not report["meta"]["branch_coverage"]:
        raise SystemExit(f"Неполный отчёт {layer}, расхождения {files ^ expected}")
    totals = report["totals"]
    print(f"{layer}: {totals['covered_lines']}/{totals['num_statements']} строк, "
          f"{totals['covered_branches']}/{totals['num_branches']} ветвей")


if __name__ == "__main__":
    if len(sys.argv) > 1:
        measure(sys.argv[1])
    else:
        # Каждый слой начинается с чистого импорта и без учётных данных рабочего окружения.
        env = {k: os.environ[k] for k in ("SYSTEMROOT", "TEMP", "TMP", "LANG") if k in os.environ}
        for name in SOURCES:
            subprocess.run([sys.executable, "-IB", "-X", "utf8", str(HERE), name],
                           env={**env, "PYTEST_DISABLE_PLUGIN_AUTOLOAD": "1"}, check=True)
