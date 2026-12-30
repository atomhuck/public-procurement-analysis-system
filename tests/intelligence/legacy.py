"""Независимый контроль B0 на одной учебной БД до и после замены JAR."""
import argparse
from hashlib import sha256
import json
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import build_opener, ProxyHandler, HTTPRedirectHandler


class LocalOnly(HTTPRedirectHandler):
    def redirect_request(self, *args):
        raise ValueError("Перенаправление за пределы проверки запрещено")


def inspect():
    """Сравниваем все страницы, исходный порядок, суммы и охват. В отчёт идут только хеши."""
    opener = build_opener(ProxyHandler({}), LocalOnly())

    def read(path):
        with opener.open("http://127.0.0.1:18300/api/v1/" + path, timeout=8) as response:
            return json.load(response)

    def digest(obj):
        return sha256(json.dumps(obj, sort_keys=True, ensure_ascii=False).encode()).hexdigest()

    checks = {}
    for filters in ({}, {"q": "тепл"}, {"profile": "schemes"}, {"planYear": 2026, "year": 2027},
                    {"year": 2026}, {"sort": "amountDesc", "minAmount": 0, "maxAmount": 2000},
                    {"okpdPrefix": "71.12"}, {"exclude": "поставка;ремонт"}, {"customerId": "1"},
                    {"q": "несуществующееслово"}):
        rows = []
        for n in range(1, 42):
            page = read("catalog?" + urlencode({**filters, "page": n}))
            if not filters and (page["summary"]["positions"] != 1000 or
                                page["summary"]["total"] != "1468999.95" or page["summary"]["missing"] != 20):
                raise ValueError("Требуется исходный набор S")
            if n == 1:
                summary = page["summary"]
            if page["summary"] != summary or page["page"] != n:
                raise ValueError("Изменение среза")
            rows += page["items"]
            if not page["hasNext"]:
                break
        if len({r["id"] for r in rows}) != len(rows) or len(rows) != summary["positions"]:
            raise ValueError("Дублирование или потеря строк")
        checks[urlencode(filters) or "all"] = digest([rows, summary, page["years"], page["coverage"]])
    for name in ("profiles", "quarantine", "notifications", "favorites", "imports"):
        checks[name] = digest(read(name))
    return checks


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--record", action="store_true", help="снять эталон при запущенном приложении 915687e")
    target = Path("data/qa30/legacy.json")
    record = parser.parse_args().record
    values = inspect()
    if record:
        with target.open("x", encoding="utf-8") as file:
            json.dump(values, file, indent=2)
    else:
        original = json.loads(target.read_text(encoding="utf-8"))
        if values != original:
            raise SystemExit("Расхождение " + str([k for k in original if original[k] != values.get(k)]))
    print("B0", len(values), "контрольных сумм")
