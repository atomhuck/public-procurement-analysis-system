"""Сверка вывода performance30.spec.ts. Порог регрессии применяется к каталогу, журналу дан 1 с."""
import argparse
import json
from pathlib import Path
import re

CATALOG = {"/?", "/?q=тепл", "/?q=георадар", "/?planYear=2026&year=2027",
           "/?sort=amountDesc&page=400", "/?okpdPrefix=71&minAmount=100&maxAmount=1000000",
           "/?q=нетрезультата"}
JOURNAL = {"/imports/1", "/imports/1?tab=documents&page=1", "/imports/1?tab=documents&page=200",
           "/imports/1?tab=receipts&page=1", "/imports/1?tab=receipts&page=400"}


def parse(lines):
    """Пересчитать p95 по исходным попыткам, без прогрева и без удаления медленных ответов."""
    controls, times = {}, {}
    for line in lines:
        if line.startswith("CONTROL "):
            _, path, checksum = line.split()
            if path in controls or not re.fullmatch("[0-9a-f]{64}", checksum):
                raise ValueError("Неверная или повторная контрольная сумма")
            controls[path] = checksum
        elif line.startswith("RESULT "):
            row = json.loads(line[7:])
            path, samples = row["path"], row["samplesMs"]
            if path in times or len(samples) != 20 or any(type(t) is not int or t < 0 for t in samples):
                raise ValueError("Ожидалась одна серия из 20 измерений в миллисекундах")
            times[path] = sorted(samples)[18]
            if times[path] != row["p95Ms"]:
                raise ValueError("Неверный p95")
    if controls.keys() != CATALOG or times.keys() != CATALOG | JOURNAL:
        raise ValueError("Неполный набор сценариев L/J")
    return controls, times


def compare(before, after):
    """Проверить содержимое до сравнения времени. Для B0 действуют оба ограничения."""
    if before[0] != after[0]:
        raise ValueError("Содержание каталога изменилось")
    failed = []
    for path, current in after[1].items():
        baseline = before[1][path]
        if path in CATALOG:
            exceeded = current > 2000 or 100*(current-baseline) > max(5000, 15*baseline)
        else:
            exceeded = current > 1000
        if exceeded:
            failed.append(path)
    return failed


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    args = parser.parse_args()
    before, after = [parse(p.read_text(encoding="utf-8-sig").splitlines())
                     for p in (args.baseline, args.candidate)]
    failures = compare(before, after)
    for path, value in after[1].items():
        print(path, before[1][path], value, "FAIL" if path in failures else "OK")
    raise SystemExit(int(bool(failures)))
