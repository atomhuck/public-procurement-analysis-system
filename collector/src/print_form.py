"""Разбор структурированной печатной формы 44-ФЗ без сетевых обращений."""
from decimal import Decimal
import re
from bs4 import BeautifulSoup


def money(raw: str) -> Decimal | None:
    value = "".join(raw.split()).replace(",", ".")
    if value in ("", "-", "—"):
        return None
    if not re.fullmatch(r"\d+(\.\d{1,2})?", value):
        raise ValueError("Неверная сумма в форме")
    return Decimal(value).quantize(Decimal("0.01"))


def clean(text: str) -> str:
    return " ".join(text.split())


def classify(title: str, codes: dict) -> tuple[str, str]:
    # Только явные групповые формулировки. Пустой классификатор не доказывает тип.
    if re.match(r"Закупк[аи].{0,32}в соответствии с (?:п\.|частью).{0,22}(?:ст\.|статьи) 93", title, re.I):
        return "special", "Групповая строка по статье 93"
    if codes and title and not re.match(r"Закупки за счет субсидий", title, re.I):
        return "ordinary", "Предмет и классификатор"
    return "unknown", "Требуется сверка с вкладками ЕИС"


def parse(html: str, year: int, meta: dict | None = None) -> tuple[list, list]:
    """Допускаем только известный порядок колонок. КВР не прибавляем к платежам."""
    soup = BeautifulSoup(html, "lxml")
    text = clean(soup.get_text(" "))
    headers = ("Идентификационный код закупки", "Наименование объекта закупки", "Всего")
    if not re.search(fr"на {year} финансовый год", text, re.I) or any(h not in text for h in headers):
        raise ValueError("Год или структура печатной формы не совпадают")
    items, seen, totals = [], {}, []
    numbered = [str(i) for i in range(1, 15)]
    previous = None
    customer_seen = False
    empty_layout = False
    grid_header = False
    for row in soup.select("tr"):
        cells = row.find_all(["td", "th"], recursive=False)
        if not cells:
            continue
        v = [clean(c.get_text(" ")) for c in cells]
        if meta is not None and v[0] == "Полное наименование" and len(v) >= 4:
            if clean(meta["customer"]).casefold() != v[1].casefold():
                raise ValueError("В форме другой заказчик")
            if meta.get("inn") and meta["inn"] != v[3]:
                raise ValueError("ИНН формы не совпадает с карточкой")
            meta["inn"] = v[3] or None
            customer_seen = True
        if meta is not None and v[0] == "КПП" and len(v) >= 2 and v[1]:
            meta.setdefault("kpp", v[1])
        if v == numbered:
            grid_header = True
        if v[0].startswith("Всего для осуществления закупок"):
            if totals:
                raise ValueError("Несколько контрольных итогов")
            # Для нулевого плана между нумерацией граф и итогом нет ни одной строки.
            empty_layout = grid_header and previous == numbered and not any(v[6:])
            totals = [money(x) for x in v[1:6]]
            continue
        previous = v
        if grid_header and not totals and v != numbered and (len(v) < 2 or not re.fullmatch(r"\d{36}", v[1])):
            raise ValueError("Неизвестная строка в таблице закупок")
        if totals and len(v) > 1 and re.fullmatch(r"\d{36}", v[1]):
            raise ValueError("Позиция после контрольного итога")
        if len(v) < 2 or not (re.fullmatch(r"\d{4,}", v[0]) or re.fullmatch(r"\d{36}", v[1])):
            continue
        if len(v) < 11 or not v[0] or not re.fullmatch(r"\d{36}", v[1]):
            raise ValueError("Неполная строка или неверный ИКЗ")
        if v[1] in seen:
            # Сводим лишь две соседние, полностью одинаковые строки. Все пять итогов
            # ниже должны подтвердить именно двойной вклад. Исходная форма неизменна.
            item = items[-1]
            if (item["ikz"] != v[1] or seen[v[1]] != str(row)
                    or any(x is None for x in item["amounts"]) or len(v) != 14):
                raise ValueError("Повтор ИКЗ с неоднозначными данными. Требуется сверка с ЕИС")
            seen[v[1]] = None
            item["basis"] += f' · В ЕИС две одинаковые строки по {item["amounts"][0]:.2f} ₽, сумма по итогу формы'
            item["amounts"] = [2*x for x in item["amounts"]]
            continue
        seen[v[1]] = str(row)
        codes = {}
        labels = list(cells[3].stripped_strings)
        for i, code in enumerate(cells[2].stripped_strings):
            if re.fullmatch(r"\d{2}(?:\.\d{1,3})*", code):
                codes[code] = clean(labels[i]) if i < len(labels) else None
        kind, basis = classify(v[4], codes)
        amounts = [money(x) for x in v[6:11]]
        if amounts[0] is None or sum(x for x in amounts[1:] if x is not None) != amounts[0]:
            raise ValueError("Не сходятся платежи позиции")
        if v[5] and not re.fullmatch(r"\d{4}", v[5]):
            raise ValueError("Неверный год позиции")
        items.append(dict(number=v[0], ikz=v[1], title=v[4], codes=codes,
                          year=int(v[5]) if v[5] else None, amounts=amounts,
                          kind=kind, basis=basis, cancelled=True if row.select_one("del,s,strike") else None))
    if len(totals) != 5 or totals[0] is None:
        raise ValueError("Нет контрольной суммы")
    if not items and not (empty_layout and totals == [0]*5):
        raise ValueError("Не подтверждён пустой план")
    if None in seen.values() and None in totals:
        raise ValueError("Неполные итоги при повторе ИКЗ")
    for idx, total in enumerate(totals):
        if total is not None and sum(x["amounts"][idx] or 0 for x in items) != total:
            raise ValueError("Не сходятся итоги формы")
    if meta is not None and not customer_seen:
        raise ValueError("Не подтверждён заказчик формы")
    return items, totals
