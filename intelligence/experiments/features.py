"""Единая граница между экспортом и Pool. Идентификаторы не входят в признаки."""
from collections import Counter
from dataclasses import dataclass
from math import isfinite
import re

BASE = "semantic lexical dictionary okpd_match has_lexical has_dictionary has_okpd_map amount_rub amount_missing plan_year plan_year_missing position_year position_year_missing okpd_group".split()
CATEGORIES = {f"{i:02}" for i in range(100)} | {"__MISSING__", "__MULTIPLE__"}


def schema(method):
    return BASE + {"M5": [], "M6": ["cos_positive", "cos_negative"]}[method]


def validate(features, method):
    if list(features) != schema(method):
        raise ValueError("Состав или порядок признаков")
    values = list(features.values())
    if (values[13] not in CATEGORIES or
            any(type(x) not in (int,float) or not isfinite(x) for x in values[:13]+values[14:]) or
            any(not 0 <= x <= 1 for x in values[:4]) or any(abs(x)>1 for x in values[14:])):
        raise ValueError("Недопустимый признак")
    for value, flag in zip((1,2,3,7,9,11),(4,5,6,8,10,12)):
        if values[flag] not in (0,1) or (values[flag] == int(flag>=8) and values[value] != 0):
            raise ValueError("Несогласованный флаг")
    return values


def columns(row):
    codes = {c[:2] for c in row["codes"] if re.fullmatch(r"[0-9]{2}(?:[.][0-9]+)*",c)}
    group = "__MISSING__" if not codes else next(iter(codes)) if len(codes)==1 else "__MULTIPLE__"
    factors = [row[k] for k in ("l","d","o")]
    result = [row["s"], *(0 if x is None else x for x in factors), *(int(x is not None) for x in factors)]
    for name in ("amount","planYear","year"):
        value = row[name]
        result.extend((0 if value is None else float(value), int(value is None)))
    result.append(group)
    if row.get("columns",result) != result:
        raise ValueError("Расхождение с экспортом Java")
    return validate(dict(zip(BASE,result,strict=True)), "M5")


@dataclass
class Matrix:
    method: str
    keys: list
    values: list
    weights: list
    labels: list


def key(row):
    return (row.get("dataset",""),row["profile"],row["task"],row["key"],row.get("phrase",""))


def matrix(rows, cosines=None, *, labelled=True):
    method = "M5" if cosines is None else "M6"
    keys = [key(r) for r in rows]
    if len(set(keys)) != len(rows) or cosines is not None and set(cosines) != {k[3] for k in keys}:
        raise ValueError("Нарушена парность ключей")
    counts = Counter(k[:-1] for k in keys)
    values, labels, decisions = [], [], {}
    for k,row in zip(keys,rows):
        if labelled:
            grade = row["grade"]
            if grade not in (0,1,2) or row.get("revoked") or decisions.setdefault(k[3],grade>0) != (grade>0):
                raise ValueError("Нет однозначного решения")
            labels.append(int(grade>0))
        v = columns(row)
        if cosines is not None:
            v.extend(cosines[k[3]])
        values.append(validate(dict(zip(schema(method),v,strict=True)),method))
    return Matrix(method,keys,values,[1/counts[k[:-1]] for k in keys],labels)
