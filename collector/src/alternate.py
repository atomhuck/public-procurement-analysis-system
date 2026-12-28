"""Восстановление порядка столбцов по многоуровневой шапке ЕИС."""
import re
from bs4 import BeautifulSoup
from .print_form import clean, parse

# Соответствие должно быть взаимно однозначным. Не угадываем неизвестные поля.
HEADINGS = ("№ п/п", "Идентификационный код закупки", "Код", "Наименование",
            "Наименование объекта закупки", "Планируемый год", "Всего",
            "на текущий финансовый год", "на первый год", "на второй год",
            "последующие годы", "Информация о проведении обязательного",
            "Наименование уполномоченного", "Наименование организатора")


def columns(rows):
    """Раскрываем rowspan/colspan заголовков, сохраняя самые нижние подписи."""
    occupied, names = set(), {}
    for y, row in enumerate(rows):
        x = 0
        for cell in row.find_all(["td", "th"], recursive=False):
            while (y, x) in occupied:
                x += 1
            w, h = int(cell.get("colspan", 1)), int(cell.get("rowspan", 1))
            if not (1 <= w <= 14-x and 1 <= h <= 12):
                raise ValueError("Недопустимый размер объединения")
            for col in range(x, x+w):
                for line in range(y, y+h):
                    if (line, col) in occupied:
                        raise ValueError("Пересечение заголовков")
                    occupied.add((line, col))
                label = clean(cell.get_text(" "))
                if label:
                    names[col] = label.casefold()
            x += w
    order = []
    for name in HEADINGS:
        exact = name.casefold()
        matches = [i for i, label in names.items() if label == exact or
                   (len(name) >= 15 and label.startswith(exact+" "))]
        if len(matches) != 1:
            raise ValueError("Неоднозначные заголовки таблицы")
        order.append(matches[0])
    if len(set(order)) != 14:
        raise ValueError("Повтор заголовка")
    return order


def alternate(html, year, meta):
    """Меняем только копию DOM. Исходный SHA и все проверки основного парсера остаются."""
    soup = BeautifulSoup(html, "lxml")
    rows = soup.select("tr")
    start, = [i for i, r in enumerate(rows) if any(
        clean(t.get_text(" ")) == HEADINGS[1] for t in r.find_all(["td","th"], recursive=False))]
    end = next((i for i in range(start+1, len(rows)) if
                clean(rows[i].get_text(" ")).startswith("Всего для осуществления закупок")), None)
    if end is None:
        raise ValueError("Нет контрольной суммы")
    body = next((i for i in range(start+1, min(start+13, end)) if
                 any(re.fullmatch(r"\d{36}", clean(t.get_text(" ")))
                     for t in rows[i].find_all(["td","th"], recursive=False))), None)
    if body is None:
        raise ValueError("Нет строк для восстановления")
    numbers = [str(x) for x in range(1,15)]
    numbered = [clean(t.get_text(" ")) for t in rows[body-1].find_all(["td","th"], recursive=False)]
    has_numbers = sorted(numbered) == sorted(numbers)
    order = columns(rows[start:body-int(has_numbers)])
    if set(order[6:11]) != set(range(6,11)):
        raise ValueError("Неоднозначное положение финансовых итогов")
    if has_numbers:
        for cell, n in zip(rows[body-1].find_all(["td","th"], recursive=False), numbers, strict=True):
            cell.string = n
    for row in rows[body:end]:
        cells = []
        for t in row.find_all(["td","th"], recursive=False):
            span = int(t.get("colspan", 1))
            if int(t.get("rowspan") or 1) != 1 or not 1 <= span <= 14 or (span > 1 and clean(t.get_text(" "))):
                raise ValueError("Объединены значения нескольких полей")
            cells.append(t)
            cells.extend(soup.new_tag("td") for _ in range(span-1))
        if len(cells) != 14:
            raise ValueError("Неполная строка таблицы")
        row.clear()
        for i in order:
            row.append(cells[i])
    totals = rows[end].find_all(["td","th"], recursive=False)
    if len(totals) < 6 or int(totals[0].get("colspan",1)) != 6:
        raise ValueError("Неоднозначный контрольный итог")
    rows[end].clear()
    for cell in [totals[0], *(totals[i-5] for i in order[6:11]), *totals[6:]]:
        rows[end].append(cell)
    return parse(str(soup), year, meta)
