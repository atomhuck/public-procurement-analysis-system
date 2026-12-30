from hashlib import sha256
"""Проверка уже закреплённых границ. Выбор лучшего разбиения по ответам запрещён."""
from datetime import datetime


def instant(value):
    stamp = datetime.fromisoformat(value)
    if stamp.utcoffset() is None:
        raise ValueError("Время среза должно включать часовой пояс")
    return stamp


def partition(rows, cutoff, origin, demo_plans=()):
    if origin not in ("expert", "working", "synthetic"):
        raise ValueError("Недопустимый источник")
    limit = instant(cutoff)
    result = {part: [] for part in ("train", "validation", "test")}
    assignments = {}
    seen = set()
    for row in rows:
        part = row["split"]
        pair = (row["profile"], row["task"], row.get("phrase",row["task"]), row["key"])
        if not all(pair) or pair in seen or part not in result:
            raise ValueError("Неверная пара или повтор")
        seen.add(pair)
        if row["origin"] != origin or instant(row["observed"]) > limit:
            raise ValueError("Источник или момент решения не соответствуют срезу")
        if row["plan"] in demo_plans or row.get("known") and part != "train":
            raise ValueError("Демонстрационные или ранее просмотренные данные")
        for field in ("plan", "group", "key"):
            identity = (field, row[field])
            if not row[field] or assignments.setdefault(identity, part) != part:
                raise ValueError("Пересечение планов или связанных дублей")
        result[part].append(row)
    for data in result.values():
        data.sort(key=lambda r: (r["profile"], r["task"], r["key"]))
    return result


class Insufficient(ValueError):
    """Корректный набор с недостаточным количеством примеров."""


def assign(rows):
    groups, plans, keys = {}, {}, {}
    for row in rows:
        group, plan = row["group"],row["plan"]
        if (row["split"] != "train" or plans.setdefault(plan,group) != group
                or keys.setdefault(row["key"],plan) != plan):
            raise ValueError("Пересечение групп")
        groups[group] = min(plan,groups.get(group,plan))
    if len(groups)<5:
        raise Insufficient("Нужно пять групп")
    def priority(group):
        return sha256(("30|"+groups[group]).encode()).digest(), groups[group]
    return {g:i%5 for i,g in enumerate(sorted(groups,key=priority))}
