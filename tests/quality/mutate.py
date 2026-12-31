"""Проверить чувствительность тестов в новых каталогах. Рабочие исходники не меняются."""
from pathlib import Path
import shutil
import subprocess
import sys
from uuid import uuid4

CASES = (
    ("tests/quality/check.py", "(90, 85)", "(89, 84)", "tests/quality/test_check.py::Gates::test_exact"),
    ("tests/intelligence/test_candidate_gate.py", 'sample["ms"]<=2000', 'sample["ms"]<=2001',
     "tests/intelligence/test_candidate_gate.py::test_all_positions_and_timing"),
    ("intelligence/experiments/predict.py", "(-p[1],p[0])", "(p[1],p[0])",
     "tests/intelligence/test_live_rank.py::test_full_order_beyond_first_page"),
)


def run():
    target = Path("data/qa30/mutations") / uuid4().hex
    target.mkdir(parents=True)
    for folder in ("intelligence", "tests/quality", "tests/intelligence"):
        shutil.copytree(folder, target / folder, ignore=shutil.ignore_patterns("__pycache__", "*.pyc"))
    for source, old, new, case in CASES:
        file = target / source
        original = file.read_text(encoding="utf-8")
        if original.count(old) != 1:
            raise ValueError(f"Изменилась проверяемая строка {source}")
        for mutated in (False, True):
            file.write_text(original.replace(old, new) if mutated else original, encoding="utf-8")
            result = subprocess.run([sys.executable, "-B", "-m", "pytest", "-q", "-p", "no:cacheprovider", case],
                                    cwd=target, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=100)
            if result.returncode != int(mutated) or (mutated and b"1 failed" not in result.stdout):
                raise RuntimeError(f"Неверный результат {source}, mutation={mutated}: {result.stdout[-600:]}")
        file.write_text(original, encoding="utf-8")
        print("Искажение обнаружено", source)


if __name__ == "__main__":
    run()
